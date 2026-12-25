package org.example.streaming.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SPEC-0149 AC-11: for an order, a version at or below the last one is not new. */
class LateVersionFilterTest {

    @Test
    void dropsAtOrBelowTheLastVersion() {
        LateVersionFilter filter = new LateVersionFilter(10);

        assertThat(filter.isNew("A", 4L)).isTrue();
        assertThat(filter.isNew("A", 5L)).isTrue();
        assertThat(filter.isNew("A", 4L)).isFalse();
        assertThat(filter.isNew("A", 5L)).isFalse();
        assertThat(filter.isNew("A", 7L)).as("a gap is not late").isTrue();
        assertThat(filter.isNew("B", 1L)).as("another order").isTrue();
        assertThat(filter.isNew("A", null)).as("cannot be judged").isTrue();
    }

    @Test
    void forgetsTheLeastRecentlyUsedOrder() {
        LateVersionFilter filter = new LateVersionFilter(2);
        filter.isNew("A", 5L);
        filter.isNew("B", 5L);
        filter.isNew("A", 5L); // used again, though dropped

        filter.isNew("C", 5L);

        assertThat(filter.isNew("A", 5L)).as("kept").isFalse();
        assertThat(filter.isNew("B", 5L)).as("forgotten").isTrue();
    }
}
