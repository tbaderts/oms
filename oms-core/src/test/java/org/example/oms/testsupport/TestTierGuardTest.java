package org.example.oms.testsupport;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.example.oms.OmsApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/** SPEC-0091: which test classes the unit {@code test} task refuses because they need Docker. */
class TestTierGuardTest {

    @Testcontainers
    static class WithTestcontainers {}

    static class WithStaticContainer {
        static PostgreSQLContainer<?> postgres;
    }

    @SpringBootTest(classes = OmsApplication.class)
    static class FullApplicationContext {}

    @SpringBootTest
    static class DefaultSpringBootTest {}

    static class SubclassOfADockerBase extends WithTestcontainers {}

    static class WithInstanceContainer {
        PostgreSQLContainer<?> startedInBeforeEach;
    }

    static class WithStartableField {
        static org.testcontainers.lifecycle.Startable compose;
    }

    static class Plain {
        String name;
    }

    @Test
    void needsDockerForTestcontainersAndFullContexts() {
        assertTrue(TestTierGuard.needsDocker(WithTestcontainers.class), "@Testcontainers");
        assertTrue(TestTierGuard.needsDocker(WithStaticContainer.class), "a static container");
        assertTrue(TestTierGuard.needsDocker(FullApplicationContext.class), "the full OmsApplication context");
        assertTrue(TestTierGuard.needsDocker(DefaultSpringBootTest.class), "a @SpringBootTest finding OmsApplication");
        assertTrue(TestTierGuard.needsDocker(SubclassOfADockerBase.class), "inherited from a base class");
        assertTrue(TestTierGuard.needsDocker(WithInstanceContainer.class), "a container field started per test");
        assertTrue(TestTierGuard.needsDocker(WithStartableField.class), "any Testcontainers Startable, e.g. a compose container");
    }

    @Test
    void needsDockerNotForPlainTests() {
        assertFalse(TestTierGuard.needsDocker(Plain.class), "a plain class");
        assertFalse(TestTierGuard.needsDocker(TestTierGuardTest.class), "this test");
    }
}
