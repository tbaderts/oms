package org.example.oms.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The metric names, Prometheus style, that the OMS services register in their main sources
 * (SPEC-0133 AC-6). The provisioned dashboards cover all OMS services, not only oms-core, so the
 * dashboard tests know the meters of the other modules from their sources, read as text only: no
 * build dependency on them (P-18).
 *
 * <p>A name counts when it has the OMS shape ({@code oms.}, {@code simulator.} or
 * {@code kafka.dead.letters}) and it is
 * <ul>
 *   <li>the first string literal in the arguments of a registration call ({@code builder(},
 *       {@code counter(}, {@code timer(}, {@code gauge(}, {@code summary(},
 *       {@code createNotStarted(}, {@code @Observed(}, {@code @Timed(}), or</li>
 *   <li>the value of a {@code static final String} constant in a file that imports Micrometer,
 *       unless it ends with {@code .} (a prefix, not a name).</li>
 * </ul>
 * A name built only at run time is not found; the live checks ({@code dashboard-panel-check.ps1})
 * cover those. {@code SourceMetersTest} pins the forms this understands.
 */
public final class SourceMeters {

    /** The service modules whose meters the dashboards show, relative to oms-core (the test working directory). */
    private static final List<Path> REPOSITORY = Stream.of(
                    "oms-core", "oms-streaming-service", "oms-exchange-simulator", "oms-price-service", "oms-kafka-errors")
            .map(module -> Path.of("..", module, "src", "main", "java"))
            .toList();

    private static final String SHAPE = "(?:oms|simulator)\\.[a-z0-9_.\\-]*[a-z0-9]|kafka\\.dead\\.letters[a-z0-9_.\\-]*";
    private static final Pattern NAME = Pattern.compile(SHAPE);
    private static final Pattern CALL = Pattern.compile(
            "(?:\\b(?:builder|counter|timer|gauge|summary|createNotStarted)|@Observed|@Timed)\\s*\\(");
    private static final Pattern FIRST_LITERAL = Pattern.compile("^[^\")]*\"([^\"]*)\"");
    private static final Pattern CONSTANT = Pattern.compile("static\\s+final\\s+String\\s+\\w+\\s*=\\s*\"(" + SHAPE + ")\"\\s*;");
    private static final Pattern MICROMETER = Pattern.compile("^import\\s+(?:static\\s+)?io\\.micrometer\\.", Pattern.MULTILINE);

    private final List<Path> roots;

    public SourceMeters(List<Path> roots) {
        this.roots = roots;
    }

    /** The service modules of this repository. */
    public static SourceMeters ofRepository() {
        for (Path root : REPOSITORY) {
            if (!Files.isDirectory(root)) {
                throw new IllegalStateException("module sources not found: " + root.toAbsolutePath().normalize());
            }
        }
        return new SourceMeters(REPOSITORY);
    }

    public Set<String> names() {
        Set<String> names = new TreeSet<>();
        for (Path root : roots) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(file -> file.toString().endsWith(".java")).forEach(file -> names.addAll(names(read(file))));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return names;
    }

    static Set<String> names(String source) {
        Set<String> names = new TreeSet<>();
        Matcher call = CALL.matcher(source);
        while (call.find()) {
            Matcher literal = FIRST_LITERAL.matcher(source.substring(call.end()));
            if (literal.find() && NAME.matcher(literal.group(1)).matches()) {
                names.add(prometheus(literal.group(1)));
            }
        }
        if (MICROMETER.matcher(source).find()) {
            Matcher constant = CONSTANT.matcher(source);
            while (constant.find()) {
                names.add(prometheus(constant.group(1)));
            }
        }
        return names;
    }

    private static String prometheus(String name) {
        return name.replace('.', '_').replace('-', '_');
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
