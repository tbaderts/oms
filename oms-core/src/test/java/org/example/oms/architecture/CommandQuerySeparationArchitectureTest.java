package org.example.oms.architecture;

import static org.example.oms.architecture.ArchitectureRules.COMMAND_CONTROLLER_HAS_NO_QUERY_MODELS;
import static org.example.oms.architecture.ArchitectureRules.QUERY_SIDE_IS_READ_ONLY;
import static org.example.oms.architecture.ArchitectureRules.assertViolation;

import org.example.archfixtures.P09CommandControllerFixture;
import org.example.archfixtures.P09FixtureQueryService;
import org.example.archfixtures.P09QueryControllerFixture;
import org.junit.jupiter.api.Test;

/** SPEC-0109 AC-2: P-09 commands and queries stay separate, in both directions. */
class CommandQuerySeparationArchitectureTest {

    @Test
    void productionClassesComply() {
        QUERY_SIDE_IS_READ_ONLY.check(OmsCoreClasses.get());
        COMMAND_CONTROLLER_HAS_NO_QUERY_MODELS.check(OmsCoreClasses.get());
    }

    @Test
    void reportsQueryControllerReachingCommandPath() {
        assertViolation(QUERY_SIDE_IS_READ_ONLY, "P-09", P09QueryControllerFixture.class);
    }

    @Test
    void reportsQueryServiceUsingCommandModel() {
        assertViolation(QUERY_SIDE_IS_READ_ONLY, "P-09", P09FixtureQueryService.class);
    }

    @Test
    void reportsCommandControllerUsingQueryModel() {
        assertViolation(COMMAND_CONTROLLER_HAS_NO_QUERY_MODELS, "P-09", P09CommandControllerFixture.class);
    }
}
