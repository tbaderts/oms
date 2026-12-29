package org.omslab.core.archive;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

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
 *       existing history over; from then on inserts and updates follow, deletes do not.</li>
 * </ol>
 * A replica that cannot be reached is logged and does not stop oms-core: archiving then refuses,
 * because it cannot verify the replica holds an order.
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ReplicaSchema implements ApplicationRunner {

    static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    private final ReplicaDatabase replica;
    /** Set once the replica is migrated and subscribed in this run; the heartbeat waits for it (SPEC-0021). */
    private volatile boolean ready;

    public ReplicaSchema(ReplicaDatabase replica) {
        this.replica = replica;
    }

    @Override
    public void run(ApplicationArguments args) {
        ReplicaDatabase.ReplicaProperties p = replica.properties();
        try {
            migrate(p);
            subscribe(p);
            ready = true;
            log.info("[replica] subscription {} active", p.subscription());
        } catch (Exception e) {
            log.warn("[replica] not ready, archiving will refuse until it is: {}", e.toString());
        }
    }

    private static void migrate(ReplicaDatabase.ReplicaProperties p) throws Exception {
        Scope.child(
                Map.of(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor()),
                () -> new CommandScope("update")
                        .addArgumentValue("changelogFile", CHANGELOG)
                        .addArgumentValue("url", p.url())
                        .addArgumentValue("username", p.username())
                        .addArgumentValue("password", p.password())
                        .addArgumentValue("contexts", "replica")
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
            try (PreparedStatement exists = connection.prepareStatement("select 1 from pg_subscription where subname = ?")) {
                exists.setString(1, p.subscription());
                try (ResultSet rs = exists.executeQuery()) {
                    if (rs.next()) {
                        refresh(connection, p.subscription());
                        return;
                    }
                }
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
