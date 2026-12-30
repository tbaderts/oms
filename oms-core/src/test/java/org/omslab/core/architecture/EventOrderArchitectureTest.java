package org.omslab.core.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.omslab.core.architecture.ArchitectureRules.ORDER_EVENTS_NOT_ORDERED_BY_ID;
import static org.omslab.core.architecture.ArchitectureRules.assertViolation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.archfixtures.repository.P08AllowedQueriesFixture;
import org.omslab.archfixtures.repository.P08EventIdConditionFixture;
import org.omslab.archfixtures.repository.P08EventIdNativeQueryFixture;
import org.omslab.archfixtures.repository.P08EventIdQueryFixture;
import org.omslab.archfixtures.repository.P08EventIdSortFixture;

import com.tngtech.archunit.core.importer.ClassFileImporter;

/** SPEC-0188 AC-6: P-08, no repository query compares or orders by the id of an order event. */
class EventOrderArchitectureTest {

    @Test
    void productionClassesComply() {
        ORDER_EVENTS_NOT_ORDERED_BY_ID.check(OmsCoreClasses.get());
    }

    @Test
    void reportsQueryComparingEventIds() {
        assertViolation(ORDER_EVENTS_NOT_ORDERED_BY_ID, "P-08", P08EventIdQueryFixture.class);
    }

    @Test
    void reportsNativeQuerySortingByEventId() {
        assertViolation(ORDER_EVENTS_NOT_ORDERED_BY_ID, "P-08", P08EventIdNativeQueryFixture.class);
    }

    @Test
    void reportsDerivedConditionOnEventId() {
        assertViolation(ORDER_EVENTS_NOT_ORDERED_BY_ID, "P-08", P08EventIdConditionFixture.class);
    }

    @Test
    void reportsDerivedSortByEventId() {
        assertViolation(ORDER_EVENTS_NOT_ORDERED_BY_ID, "P-08", P08EventIdSortFixture.class);
    }

    @Test
    void allowsVersionsSelectedIdsAndOrderIds() {
        ORDER_EVENTS_NOT_ORDERED_BY_ID.check(new ClassFileImporter().importClasses(P08AllowedQueriesFixture.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "SELECT version FROM order_events e WHERE order_id = :o ORDER BY id DESC",
        "SELECT version FROM order_events e WHERE id > :x",
        "SELECT order_events.version FROM order_events, orders o WHERE order_events.id > 5",
        "select e from OrderEvent e where (e.timeStamp, e.id) > (:t, :i)",
        "select e from OrderEvent e where :x between e.id and 5",
        "select e from OrderEvent e where :x < e.id",
        "select e from OrderEvent e where id(e) > :x",
        "select e from OrderEvent as e order by coalesce(e.timeStamp, :t), e.id",
        "select max(e.id) from OrderEvent e where e.orderId = :o",
        "SELECT order_id, row_number() OVER (PARTITION BY order_id ORDER BY id DESC) AS rn FROM order_events",
        "SELECT (array_agg(version ORDER BY id DESC))[1] FROM order_events WHERE order_id = :o",
        "select count(case when e.id > :x then 1 end) from OrderEvent e where e.orderId = :o",
        "select o from Order o where exists (select 1 from OrderEvent e where e.orderId = o.orderId and e.id >= :x)"
    })
    void findsEventIdUsedAsOrder(String query) {
        assertTrue(ArchitectureRules.usesOrderEventIdAsOrder(query), query);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "select e.version, e.id from OrderEvent e where e.orderId = :id order by e.version",
        "select o from Order o where o.id > :id order by o.id",
        "SELECT e.id AS id FROM order_events e JOIN orders o ON o.order_id = e.order_id WHERE o.id = :id"
    })
    void allowsOtherUses(String query) {
        assertFalse(ArchitectureRules.usesOrderEventIdAsOrder(query), query);
    }
}
