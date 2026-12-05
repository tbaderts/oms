package org.example.kafka.errors;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SPEC-0107 AC-2/AC-3: the Kafka error policy lives only in this library. A service module that
 * carries its own copy of one of the five classes (or of their unit tests) fails this library's
 * {@code check}, naming the file. Every sibling module's {@code src} is scanned, so modules added
 * later are covered too.
 */
class NoServiceCopiesTest {

    static final List<String> NAMES = List.of("ErrorClassifier", "ErrorPolicyProperties",
            "DeadLetters", "DeadLetterMetrics", "DeadLetterTopicProvisioner");

    static final String LIBRARY = "oms-kafka-errors";

    static final Set<String> FILE_NAMES = NAMES.stream()
            .flatMap(n -> Stream.of(n + ".java", n + "Test.java"))
            .collect(Collectors.toUnmodifiableSet());

    /**
     * Files under {@code <module>/src} of every module in {@code repoRoot} other than this library
     * that are named after one of {@link #NAMES} or their tests. Paths relative to {@code repoRoot}.
     */
    static List<String> copiesIn(Path repoRoot) throws IOException {
        List<String> copies = new ArrayList<>();
        try (Stream<Path> modules = Files.list(repoRoot)) {
            for (Path module : modules.filter(Files::isDirectory)
                    .filter(m -> !m.getFileName().toString().equals(LIBRARY))
                    .toList()) {
                Path src = module.resolve("src");
                if (!Files.isDirectory(src)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(src)) {
                    files.filter(Files::isRegularFile)
                            .filter(p -> FILE_NAMES.contains(p.getFileName().toString()))
                            .map(p -> repoRoot.relativize(p).toString().replace('\\', '/'))
                            .forEach(copies::add);
                }
            }
        }
        return copies.stream().sorted().toList();
    }

    @Test
    void noServiceCarriesACopy() throws IOException {
        assertThat(copiesIn(Path.of("..").toAbsolutePath().normalize()))
                .as("The Kafka error policy lives only in oms-kafka-errors (SPEC-0107). Delete these copies "
                        + "and import org.example.kafka.errors instead")
                .isEmpty();
    }

    @Test
    void aCopyIsReportedByPath(@TempDir Path root) throws IOException {
        Path copy = root.resolve("oms-x/src/main/java/a/DeadLetters.java");
        Files.createDirectories(copy.getParent());
        Files.writeString(copy, "package a; class DeadLetters {}");
        Path own = root.resolve(LIBRARY + "/src/main/java/org/example/kafka/errors/DeadLetters.java");
        Files.createDirectories(own.getParent());
        Files.writeString(own, "package org.example.kafka.errors; class DeadLetters {}");
        Path unrelated = root.resolve("oms-x/src/main/java/a/DeadLetterSender.java");
        Files.writeString(unrelated, "package a; class DeadLetterSender {}");

        assertThat(copiesIn(root)).containsExactly("oms-x/src/main/java/a/DeadLetters.java");
    }
}
