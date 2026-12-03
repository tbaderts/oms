package org.example.common.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import io.github.jaspeen.ulid.ULID;

/** SPEC-0087: order ids are compact, monotonic ULIDs. */
class OrderIdsTest {

    /** AC-3: consecutive ids sort in creation order and encode the time they were made. */
    @Test
    void idsSortInCreationOrder() {
        String previous = null;
        for (int i = 0; i < 1_000; i++) {
            long before = System.currentTimeMillis();
            String id = OrderIds.next();
            assertTrue(OrderIds.ULID.matcher(id).matches(), id);
            assertEquals(26, id.length());
            assertTrue(Math.abs(ULID.fromString(id).getTimestamp() - before) < 5_000, "timestamp within 5 s");
            if (previous != null) {
                assertTrue(id.compareTo(previous) > 0, previous + " then " + id);
            }
            previous = id;
        }
    }

    /** AC-4: 8 threads × 10,000 ids are all distinct and well-formed. */
    @Test
    void concurrentIdsAreDistinct() throws Exception {
        int threads = 8;
        int perThread = 10_000;
        Set<String> ids = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        String id = OrderIds.next();
                        assertTrue(OrderIds.ULID.matcher(id).matches(), id);
                        ids.add(id);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(threads * perThread, ids.size());
    }
}
