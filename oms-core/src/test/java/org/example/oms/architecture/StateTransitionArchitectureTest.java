package org.example.oms.architecture;

import static org.example.oms.architecture.ArchitectureRules.ORDER_STATE_ONLY_IN_TASKS;
import static org.example.oms.architecture.ArchitectureRules.ORDER_STATE_WRITE;
import static org.example.oms.architecture.ArchitectureRules.STATE_WRITE_EXCEPTIONS;
import static org.example.oms.architecture.ArchitectureRules.assertViolation;
import static org.example.oms.architecture.ArchitectureRules.topLevel;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.example.archfixtures.P10CancelStateFixture;
import org.example.archfixtures.P10MethodReferenceFixture;
import org.example.archfixtures.P10SetterFixture;
import org.example.archfixtures.P10StateWriteFixture;
import org.junit.jupiter.api.Test;

/** SPEC-0109 AC-3: P-10 Order state is set only by pipeline tasks, plus a shrinking exception list. */
class StateTransitionArchitectureTest {

    @Test
    void productionClassesComply() {
        ORDER_STATE_ONLY_IN_TASKS.check(OmsCoreClasses.get());
    }

    @Test
    void reportsStateWriteOutsideTask() {
        assertViolation(ORDER_STATE_ONLY_IN_TASKS, "P-10", P10StateWriteFixture.class);
    }

    @Test
    void reportsSetterStateWriteOutsideTask() {
        assertViolation(ORDER_STATE_ONLY_IN_TASKS, "P-10", P10SetterFixture.class);
    }

    @Test
    void reportsCancelStateWriteOutsideTask() {
        assertViolation(ORDER_STATE_ONLY_IN_TASKS, "P-10", P10CancelStateFixture.class);
    }

    @Test
    void reportsStateWriteByMethodReferenceOutsideTask() {
        assertViolation(ORDER_STATE_ONLY_IN_TASKS, "P-10", P10MethodReferenceFixture.class);
    }

    @Test
    void exceptionListHasNoStaleEntries() {
        for (Map.Entry<Class<?>, String> exception : STATE_WRITE_EXCEPTIONS.entrySet()) {
            String name = exception.getKey().getName();
            assertFalse(exception.getValue().isBlank(), () -> name + " is on STATE_WRITE_EXCEPTIONS without a reason");
            boolean stillWritesState = OmsCoreClasses.get().stream()
                    .filter(javaClass -> topLevel(javaClass).getName().equals(name))
                    .flatMap(javaClass -> javaClass.getAccessesFromSelf().stream())
                    .anyMatch(ORDER_STATE_WRITE);
            assertTrue(stillWritesState, () -> name + " no longer sets Order state: remove " + name
                    + " from STATE_WRITE_EXCEPTIONS (the P-10 exception list may only shrink)");
        }
    }
}
