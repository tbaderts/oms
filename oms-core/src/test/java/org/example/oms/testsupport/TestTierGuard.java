package org.example.oms.testsupport;

import java.lang.reflect.Field;
import java.util.Arrays;

import org.example.oms.OmsApplication;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.testcontainers.lifecycle.Startable;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Keeps the unit {@code test} task free of Docker (SPEC-0091). Tests that need Testcontainers
 * Postgres or Kafka carry {@code @Tag("integration")} and run in {@code integrationTest}; the
 * {@code test} task excludes that tag. A class that needs Docker but lacks the tag would quietly run
 * in {@code test} and make the quick build slow again, so this extension fails it instead.
 *
 * <p>Registered through {@code META-INF/services} and active only where the build turns on extension
 * autodetection and sets {@code oms.test.tier=unit}: the {@code test} task in oms-core/build.gradle.
 */
public class TestTierGuard implements BeforeAllCallback {

    static final String TIER_PROPERTY = "oms.test.tier";

    @Override
    public void beforeAll(ExtensionContext context) {
        if (!"unit".equals(System.getProperty(TIER_PROPERTY))) {
            return;
        }
        Class<?> testClass = context.getRequiredTestClass();
        if (needsDocker(testClass)) {
            throw new IllegalStateException(testClass.getName()
                    + " needs Docker (Testcontainers, or a full OmsApplication context, which needs Postgres)"
                    + " but runs in the unit test task. Tag it @Tag(\"integration\") so that it runs in"
                    + " integrationTest (SPEC-0091).");
        }
    }

    /**
     * Whether the class, or a superclass, is annotated {@code @Testcontainers}, declares a field of a
     * Testcontainers {@code Startable} type such as a container (static, or started per test), or is a {@code @SpringBootTest} of the whole application. Reads
     * annotations and field types only: no class is initialised, so no container starts.
     */
    public static boolean needsDocker(Class<?> testClass) {
        for (Class<?> type = testClass; type != null && type != Object.class; type = type.getSuperclass()) {
            if (type.isAnnotationPresent(Testcontainers.class)) {
                return true;
            }
            for (Field field : type.getDeclaredFields()) {
                if (Startable.class.isAssignableFrom(field.getType())) {
                    return true;
                }
            }
            SpringBootTest springBootTest = type.getAnnotation(SpringBootTest.class);
            if (springBootTest != null && (springBootTest.classes().length == 0
                    || Arrays.asList(springBootTest.classes()).contains(OmsApplication.class))) {
                return true;
            }
        }
        return false;
    }
}
