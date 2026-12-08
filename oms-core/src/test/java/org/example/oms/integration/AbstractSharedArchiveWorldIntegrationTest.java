package org.example.oms.integration;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The shared archive world (SPEC-0113): one cached context, primary database {@code oms_archive} and
 * replica database {@code replica_archive} subscribed to it, for the archive classes that need no
 * properties of their own. Each class asserts on its own order ids, so they share one subscription,
 * {@link #SUBSCRIPTION}; it is not dropped between classes.
 *
 * <p>A class here declares no context configuration of its own (no {@code @DynamicPropertySource},
 * {@code @TestPropertySource}, spy, mock or {@code @Import}), or it would start a context of its own.
 */
abstract class AbstractSharedArchiveWorldIntegrationTest extends AbstractArchiveIntegrationTest {

    /** This world's name: its primary is {@code oms_archive}, its replica {@code replica_archive}. */
    static final String WORLD = "archive";

    /** The replica's subscription to this world's primary. */
    static final String SUBSCRIPTION = "oms_history_" + WORLD;

    @DynamicPropertySource
    static void sharedArchiveWorld(DynamicPropertyRegistry registry) {
        archiveWorld(registry, WORLD);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-" + WORLD);
    }
}
