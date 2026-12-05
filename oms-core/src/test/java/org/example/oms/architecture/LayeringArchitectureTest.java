package org.example.oms.architecture;

import static org.example.oms.architecture.ArchitectureRules.CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE;
import static org.example.oms.architecture.ArchitectureRules.NO_FIELD_INJECTION;
import static org.example.oms.architecture.ArchitectureRules.NO_SETTER_INJECTION;
import static org.example.oms.architecture.ArchitectureRules.PRODUCTION_PACKAGES;
import static org.example.oms.architecture.ArchitectureRules.REPOSITORIES_DO_NOT_DEPEND_UPWARDS;
import static org.example.oms.architecture.ArchitectureRules.assertViolation;

import org.example.archfixtures.P11FieldInjectionFixture;
import org.example.archfixtures.P11MisplacedFixture;
import org.example.archfixtures.P11SetterInjectionFixture;
import org.example.archfixtures.api.P11ControllerRepositoryFixture;
import org.example.archfixtures.repository.P11RepositoryServiceFixture;
import org.junit.jupiter.api.Test;

/** SPEC-0109 AC-4: P-11 layering and conventions. */
class LayeringArchitectureTest {

    @Test
    void productionClassesComply() {
        CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE.check(OmsCoreClasses.get());
        REPOSITORIES_DO_NOT_DEPEND_UPWARDS.check(OmsCoreClasses.get());
        NO_FIELD_INJECTION.check(OmsCoreClasses.get());
        NO_SETTER_INJECTION.check(OmsCoreClasses.get());
        PRODUCTION_PACKAGES.check(OmsCoreClasses.get());
    }

    @Test
    void reportsControllerUsingRepository() {
        assertViolation(CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE, "P-11", P11ControllerRepositoryFixture.class);
    }

    @Test
    void reportsRepositoryUsingService() {
        assertViolation(REPOSITORIES_DO_NOT_DEPEND_UPWARDS, "P-11", P11RepositoryServiceFixture.class);
    }

    @Test
    void reportsFieldInjection() {
        assertViolation(NO_FIELD_INJECTION, "P-11", P11FieldInjectionFixture.class);
    }

    @Test
    void reportsSetterInjection() {
        assertViolation(NO_SETTER_INJECTION, "P-11", P11SetterInjectionFixture.class);
    }

    @Test
    void reportsClassOutsideAllowedPackages() {
        assertViolation(PRODUCTION_PACKAGES, "P-11", P11MisplacedFixture.class);
    }
}
