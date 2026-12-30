package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * SPEC-0113 AC-3: the classes that timed out under load, and the test support they extend or call,
 * wait on conditions, not on the clock. The only {@code Thread.sleep(} is the polling step in
 * {@link Await}, and every deadline and quiet window in the named classes is a {@link TestWindows}
 * constant. A {@code consumer.poll(...)} timeout is not a deadline.
 */
class WaitDisciplineTest {

    static final Path PACKAGE = Path.of("src/test/java/org/omslab/core/integration");

    /** The classes SPEC-0113 stabilised. */
    static final List<String> NAMED = List.of(
            "OutboxNudgeIntegrationTest",
            "ReplicaIntegrationTest",
            "TwoInstanceIntegrationTest",
            "PointerOutboxIntegrationTest",
            "OrderExecutionStagingIntegrationTest");

    /** The support the named classes extend or call; the world bases (Abstract*) are added by name. */
    static final List<String> SUPPORT = List.of(
            "TestWindows", "Await", "TestConsumers", "TestCommands",
            "SecondInstance", "QueryInstance", "ReplicaTestSupport");

    static final Pattern SLEEP = Pattern.compile("Thread\\.sleep\\(");
    /** A literal Duration, unless it is the argument of a poll(...). */
    static final Pattern LITERAL_DURATION = Pattern.compile("(?<!poll\\()Duration\\.of(Nanos|Millis|Seconds|Minutes|Hours)\\(");
    /** A future or latch awaited for a literal time. */
    static final Pattern LITERAL_TIMEOUT = Pattern.compile("\\b(get|await)\\(\\s*[0-9_]+L?\\s*,\\s*(java\\.util\\.concurrent\\.)?TimeUnit");

    @Test
    void onlyTheWaitHelperSleeps() throws IOException {
        List<String> sleeps = new ArrayList<>();
        for (Path file : scope()) {
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                if (SLEEP.matcher(lines.get(i)).find()) {
                    sleeps.add(file.getFileName() + ":" + (i + 1));
                }
            }
        }
        assertEquals(1, sleeps.size(), "Thread.sleep( outside the one polling step in Await: " + sleeps);
        assertEquals("Await.java", sleeps.getFirst().substring(0, sleeps.getFirst().indexOf(':')), "the sleep is Await's: " + sleeps);
    }

    @Test
    void namedClassesUseTestWindowsDeadlines() throws IOException {
        List<String> literals = new ArrayList<>();
        for (String name : NAMED) {
            Path file = PACKAGE.resolve(name + ".java");
            List<String> lines = Files.readAllLines(file);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                Matcher duration = LITERAL_DURATION.matcher(line);
                if (duration.find() || LITERAL_TIMEOUT.matcher(line).find()) {
                    literals.add(name + ":" + (i + 1) + ": " + line.strip());
                }
            }
        }
        assertEquals(List.of(), literals, "a wait deadline or window that is not a TestWindows constant");
    }

    private static List<Path> scope() throws IOException {
        List<Path> files = new ArrayList<>();
        for (String name : NAMED) {
            files.add(PACKAGE.resolve(name + ".java"));
        }
        for (String name : SUPPORT) {
            Path file = PACKAGE.resolve(name + ".java");
            if (Files.exists(file)) {
                files.add(file);
            }
        }
        try (Stream<Path> bases = Files.list(PACKAGE)) {
            bases.filter(p -> p.getFileName().toString().matches("Abstract.*IntegrationTest\\.java"))
                    .filter(p -> !p.getFileName().toString().equals("AbstractOrderTreeIntegrationTest.java"))
                    .forEach(files::add);
        }
        return files;
    }
}
