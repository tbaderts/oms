package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * SPEC-0204: changelog 040 makes {@code orders.order_id} unique on a database that holds orders, and keeps
 * them. No Spring context.
 */
@Tag("integration")
class OrderIdUniqueMigrationIntegrationTest {

    private static final String BEFORE = MigrationDatabase.BEFORE_ORDER_ID_USED_ONCE;

    private MigrationDatabase db;
    private JdbcTemplate jdbc;

    /** One database for all tests; each finds it at the tag, with the same two orders. */
    @BeforeEach
    void databaseWithOrdersBefore040() {
        db = MigrationDatabase.fresh("order_id_unique");
        db.migrateTo(BEFORE);
        jdbc = db.jdbc();
        if (indexes().contains("uq_orders_order_id")) {
            db.rollBackTo(BEFORE);
        }
        jdbc.update("delete from orders");
        jdbc.update("insert into orders (id, order_id, version) values (1, 'ORD-1', 3), (2, 'ORD-2', 1)");
    }

    @Test
    void existingOrdersAreKeptAndTheirIdsBecomeUnique() {
        List<String> orders = orders();
        List<String> indexesBefore = indexes();
        assertThat(indexesBefore).contains("idx_orders_order_id");

        db.migrateToHead();

        assertThat(orders()).isEqualTo(orders);
        assertThat(indexes()).contains("uq_orders_order_id").doesNotContain("idx_orders_order_id");
        assertThatThrownBy(() -> jdbc.update("insert into orders (id, order_id, version) values (3, 'ORD-1', 1)"))
                .isInstanceOf(DuplicateKeyException.class).hasMessageContaining("uq_orders_order_id");
        assertThat(jdbc.queryForObject("select count(*) from archived_order_ids", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from pg_publication_tables where tablename = 'archived_order_ids'",
                Integer.class)).as("not replicated").isZero();

        db.rollBackTo(BEFORE);
        assertThat(orders()).isEqualTo(orders);
        assertThat(indexes()).isEqualTo(indexesBefore);
        assertThat(jdbc.queryForObject("select to_regclass('archived_order_ids')::text", String.class)).isNull();
    }

    /** A build that failed leaves an invalid index of the same name; the next start builds it again. */
    @Test
    void anInvalidIndexIsBuiltAgain() {
        jdbc.execute("create unique index uq_orders_order_id on orders (order_id)");
        jdbc.update("update pg_index set indisvalid = false where indexrelid = 'uq_orders_order_id'::regclass");
        assertThat(indexes()).doesNotContain("uq_orders_order_id");

        db.migrateToHead();

        assertThat(indexes()).contains("uq_orders_order_id");
    }

    private List<String> orders() {
        return jdbc.queryForList("select to_jsonb(o)::text from orders o order by id", String.class);
    }

    /** The valid indexes of orders. */
    private List<String> indexes() {
        return jdbc.queryForList("select indexrelid::regclass::text from pg_index "
                + "where indrelid = 'orders'::regclass and indisvalid order by 1", String.class);
    }
}
