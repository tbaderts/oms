package org.omslab.core.archive;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.resource.ClassLoaderResourceAccessor;
import lombok.extern.slf4j.Slf4j;

/**
 * Prepares the archive replica at start-up (SPEC-0052), after the primary is migrated:
 * <ol>
 *   <li>migrates it with the primary's own changelog, in context {@code replica}, so its schema is the
 *       primary's (DDL is not replicated) without the changesets that only belong on the primary,
 *       such as the publication;</li>
 *   <li>empties its {@code instrument} table if the subscription is about to copy it (SPEC-0182): the
 *       changelog filled it here too, and those rows would hit the copy's primary key;</li>
 *   <li>subscribes it to the primary's {@code oms_history} publication, once. The initial copy brings
 *       existing history over; from then on inserts and updates follow, deletes do not;</li>
 *   <li>drops the tables the primary no longer publishes, once the replica has applied everything the
 *       primary wrote before it dropped them (SPEC-0191): context {@code replica_drained}.</li>
 * </ol>
 * A replica that cannot be reached is logged and does not stop oms-core: archiving then refuses,
 * because it cannot verify the replica holds an order.
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ReplicaSchema implements ApplicationRunner {

    static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    private static final String REPLICA = "replica";
    /** Also the changesets that are safe only when no older change is on its way to the replica. */
    private static final String REPLICA_DRAINED = "replica,replica_drained";
    /** The table changelog 038 drops in context {@code replica_drained}. */
    private static final String UNPUBLISHED_TABLE = "order_execution_projection";
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(10);

    /**
     * Changes are applied in commit order, so with the marker everything older has arrived, unless a table
     * is still being copied: a copy brings rows ahead of the changes before them. The marker itself, not a
     * later beat: a beat from before the primary's clock was set back would look later.
     */
    private static final String DRAINED = """
            select exists (select 1 from replication_heartbeat where beat_at = ?)
               and not exists (select 1 from pg_subscription_rel r join pg_subscription s on s.oid = r.srsubid
                               where s.subname = ? and r.srsubstate <> 'r')""";

    private final ReplicaDatabase replica;
    private final JdbcTemplate primary;
    private final String changelog;
    /** Set once the replica is migrated and subscribed in this run; the heartbeat waits for it (SPEC-0021). */
    private volatile boolean ready;

    public ReplicaSchema(ReplicaDatabase replica, JdbcTemplate primary) {
        this(replica, primary, CHANGELOG);
    }

    /** With an earlier state of the changelog, for the tests of an upgrade. */
    public ReplicaSchema(ReplicaDatabase replica, JdbcTemplate primary, String changelog) {
        this.replica = replica;
        this.primary = primary;
        this.changelog = changelog;
    }

    @Override
    public void run(ApplicationArguments args) {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        boolean subscribed;
        try {
            subscribed = subscribed(p);
            migrate(p, REPLICA);
            subscribe(p);
            log.info("[replica] subscription {} active", p.subscription());
        } catch (Exception e) {
            log.warn("[replica] not ready, archiving will refuse until it is: {}", e.toString());
            return;
        }
        try {
            dropUnpublishedTable(p, subscribed);
        } catch (Exception e) {
            log.warn("[replica] {} stays until the next start: {}", UNPUBLISHED_TABLE, e.toString());
        }
        ready = true; // only now: a beat would overwrite the marker
    }

    /** On a connection of its own: the pool would wait for a replica that cannot be reached, and hold up the start. */
    private static boolean subscribed(ReplicaDatabase.ReplicaProperties p) throws SQLException {
        try (Connection connection = DriverManager.getConnection(p.url(), p.username(), p.password())) {
            return exists(connection, p.subscription());
        }
    }

    private static boolean exists(Connection connection, String subscription) throws SQLException {
        try (PreparedStatement exists = connection.prepareStatement("select 1 from pg_subscription where subname = ?")) {
            exists.setString(1, subscription);
            try (ResultSet rs = exists.executeQuery()) {
                return rs.next();
            }
        }
    }

    /**
     * Drops the table changelog 038 dropped on the primary, once the replica has caught up with it. A
     * change to a table the replica lacks stops replication of every table, so while the replica is behind
     * the table stays; it does no harm there, and the next start tries again. A replica that was not
     * subscribed before this start has nothing to catch up with: the publication lacks the table by now.
     */
    private void dropUnpublishedTable(ReplicaDatabase.ReplicaProperties p, boolean subscribed) throws Exception {
        if (replica.jdbc().queryForObject("select to_regclass(?)::text", String.class, UNPUBLISHED_TABLE) == null) {
            return;
        }
        if (subscribed && !caughtUp(p)) {
            log.warn("[replica] still behind after {} s, {} stays until the next start", DRAIN_LIMIT.toSeconds(), UNPUBLISHED_TABLE);
            return;
        }
        migrate(p, REPLICA_DRAINED);
        log.info("[replica] {} dropped", UNPUBLISHED_TABLE);
    }

    private boolean caughtUp(ReplicaDatabase.ReplicaProperties p) throws InterruptedException {
        Timestamp marker = primary.queryForObject(ReplicationHeartbeat.UPSERT + " returning beat_at", Timestamp.class);
        long deadline = System.nanoTime() + DRAIN_LIMIT.toNanos();
        while (!Boolean.TRUE.equals(replica.jdbc().queryForObject(DRAINED, Boolean.class, marker, p.subscription()))) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(100);
        }
        return true;
    }

    private void migrate(ReplicaDatabase.ReplicaProperties p, String contexts) throws Exception {
        Scope.child(
                Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                () -> new CommandScope("update")
                        .addArgumentValue("changelogFile", changelog)
                        .addArgumentValue("url", p.url())
                        .addArgumentValue("username", p.username())
                        .addArgumentValue("password", p.password())
                        .addArgumentValue("contexts", contexts)
                        .execute());
    }

    private static void subscribe(ReplicaDatabase.ReplicaProperties p) throws SQLException {
        if (!IDENTIFIER.matcher(p.subscription()).matches()) {
            throw new IllegalArgumentException("oms.replica.subscription must be a lower-case identifier: " + p.subscription());
        }
        // CREATE SUBSCRIPTION cannot run in a transaction block: a plain autocommit connection.
        try (Connection connection = DriverManager.getConnection(p.url(), p.username(), p.password())) {
            lock(connection);
            emptyInstrumentForCopy(connection, p.subscription());
            if (exists(connection, p.subscription())) {
                refresh(connection, p.subscription());
                return;
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE SUBSCRIPTION " + p.subscription()
                        + " CONNECTION '" + p.primaryConninfo().replace("'", "''") + "'"
                        + " PUBLICATION oms_history WITH (copy_data = true)");
            }
        }
    }

    /**
     * Until the connection closes, one instance at a time (SPEC-0182): a second one that starts now would
     * otherwise empty the table after the first has filled it. It waits 30 s at most, so that a lock left
     * by a lost host does not hold up the start.
     */
    private static void lock(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET lock_timeout = '30s'");
            statement.execute("SELECT pg_advisory_lock(hashtext('oms_replica_schema'))");
        }
    }

    /**
     * PostgreSQL copies a table when the subscription learns it: at creation, with the upgrade that
     * publishes it, and again after a rollback that took it out of the publication. Exactly then the
     * rows here must go. A table that was copied is never copied again, so it stays. While its copy is
     * pending (states i and d), rows are visible only if they were there before, as after the start of a
     * version that did not empty the table: the copy fails on them until they go. A
     * database that publishes {@code oms_history} is a primary, whatever the URL says: never emptied.
     */
    private static void emptyInstrumentForCopy(Connection connection, String subscription) throws SQLException {
        try (PreparedStatement keep = connection.prepareStatement("""
                select 1 from pg_publication where pubname = 'oms_history'
                union all
                select 1 from pg_subscription_rel r join pg_subscription s on s.oid = r.srsubid
                where s.subname = ? and r.srrelid = 'instrument'::regclass
                  and not (r.srsubstate in ('i', 'd') and exists (select 1 from instrument))""")) {
            keep.setString(1, subscription);
            try (ResultSet rs = keep.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE TABLE instrument");
        }
        log.info("[replica] instrument emptied for the copy from the primary");
    }

    /**
     * Subscribes an existing subscription to tables added to the publication since it was created
     * (SPEC-0021: {@code replication_heartbeat}; any later one too), copying their rows. A
     * subscription never picks up new tables by itself. Cheap when nothing is new.
     */
    private static void refresh(Connection connection, String subscription) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER SUBSCRIPTION " + subscription + " REFRESH PUBLICATION WITH (copy_data = true)");
        }
    }

    /**
     * Whether this run migrated the replica and created or refreshed its subscription. Until then the
     * replica may lack a newly published table, and a change to it would stall its apply worker for
     * every table, so ReplicationHeartbeat waits for this (SPEC-0021).
     */
    public boolean ready() {
        return ready;
    }
}
