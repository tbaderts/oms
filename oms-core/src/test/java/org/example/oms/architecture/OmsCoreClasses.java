package org.example.oms.architecture;

import java.net.URISyntaxException;
import java.nio.file.Path;

import org.example.oms.OmsApplication;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;

/**
 * SPEC-0109: oms-core's production classes, imported once per JVM for the architecture tests.
 *
 * <p>Imports exactly the directory {@link OmsApplication} was loaded from ({@code build/classes/java/main}),
 * so the rules check oms-core's own main classes, generated sources compiled into oms-core included.
 * Test classes, the fixtures in {@code org.example.archfixtures} and jars (oms-contracts,
 * oms-kafka-errors, Spring) are not checked; they are only resolved as dependency targets.
 */
final class OmsCoreClasses {

    private OmsCoreClasses() {
    }

    static JavaClasses get() {
        return Holder.CLASSES;
    }

    static Path mainOutputDirectory() {
        try {
            return Path.of(OmsApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Cannot locate oms-core's main classes", e);
        }
    }

    private static final class Holder {
        static final JavaClasses CLASSES = new ClassFileImporter().importPath(mainOutputDirectory());
    }
}
