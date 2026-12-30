package org.omslab.core.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import liquibase.change.core.RawSQLChange;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * SPEC-0189 AC-4: the index on {@code orders.parent_order_id} is built concurrently and outside a
 * transaction, so writes to {@code orders} go on while it is built.
 */
public class ParentOrderIndexChangelogTest {

    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    @Test
    void buildsConcurrentlyOutsideATransaction() throws Exception {
        ChangeSet changeSet = changeSet();

        assertThat(changeSet.isRunInTransaction()).isFalse();
        assertThat(changeSet.getContextFilter().isEmpty()).as("runs on the replica too").isTrue();
        assertThat(statements(changeSet)).hasSize(4);
        assertThat(statements(changeSet).get(0)).contains("lock_timeout");
        assertThat(statements(changeSet).subList(1, 4)).containsExactly(
                "DROP INDEX CONCURRENTLY IF EXISTS idx_orders_parent_order_id",
                "CREATE INDEX CONCURRENTLY idx_orders_parent_order_id "
                        + "ON orders (parent_order_id) WHERE parent_order_id IS NOT NULL",
                "RESET lock_timeout");
    }

    /** The statement that raises the lock limit, for the test that runs it. */
    public static String raiseLockLimit() throws Exception {
        return statements(changeSet()).getFirst();
    }

    private static ChangeSet changeSet() throws Exception {
        ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor();
        DatabaseChangeLog changelog = ChangeLogParserFactory.getInstance().getParser(MASTER, resources)
                .parse(MASTER, new ChangeLogParameters(), resources);
        List<ChangeSet> changeSets = changelog.getChangeSets().stream()
                .filter(changeSet -> changeSet.getId().equals("037-orders-parent-order-id-index")).toList();
        assertThat(changeSets).hasSize(1);
        return changeSets.getFirst();
    }

    private static List<String> statements(ChangeSet changeSet) {
        return changeSet.getChanges().stream().map(change -> ((RawSQLChange) change).getSql().strip()).toList();
    }
}
