package org.example.oms.load;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * What a load run measured (SPEC-0101 AC-1): the commit, whether the tree was clean and on
 * {@code origin/main}, and the images of the running oms-core and exchange-simulator containers.
 * Captured by running {@code git} and {@code docker}; any field that cannot be read is null, shown
 * as {@code n/a}, and makes the run invalid.
 *
 * @param gitSha {@code git rev-parse HEAD}, 40 hex characters
 * @param commitTime {@code git log -1 --format=%cI HEAD}
 * @param treeClean {@code git status --porcelain} printed nothing
 * @param onOriginMain {@code git merge-base --is-ancestor HEAD origin/main} exited 0
 * @param omsCoreImage the image id ({@code sha256:…}) of the running {@code oms-core} container
 * @param omsCoreImageCreated that image's {@code Created}
 * @param simulatorImage the image id of the running {@code oms-exchange-simulator} container
 * @param simulatorImageCreated that image's {@code Created}
 * @param host operating system, processors and Docker server version
 */
public record Provenance(
        String gitSha,
        Instant commitTime,
        Boolean treeClean,
        Boolean onOriginMain,
        String omsCoreImage,
        Instant omsCoreImageCreated,
        String simulatorImage,
        Instant simulatorImageCreated,
        String host) {

    static final String OMS_CORE_CONTAINER = "oms-core";
    static final String SIMULATOR_CONTAINER = "oms-exchange-simulator";

    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final long TIMEOUT_SECONDS = 10;

    /** A command's exit code and standard output. */
    public record Result(int exitCode, String out) {}

    /** Runs a command; throws when it cannot be started or does not finish in time. */
    @FunctionalInterface
    public interface CommandRunner {
        Result run(List<String> command) throws IOException, InterruptedException;
    }

    /** True when every field was read. */
    public boolean complete() {
        return gitSha != null && commitTime != null && treeClean != null && onOriginMain != null
                && omsCoreImage != null && omsCoreImageCreated != null
                && simulatorImage != null && simulatorImageCreated != null;
    }

    /** Captures the provenance of the working directory and the running containers. */
    public static Provenance capture() {
        return capture(Provenance::exec);
    }

    static Provenance capture(CommandRunner runner) {
        String sha = trimmed(output(runner, "git", "rev-parse", "HEAD"));
        Instant commitTime = instant(output(runner, "git", "log", "-1", "--format=%cI", "HEAD"));
        String status = output(runner, "git", "status", "--porcelain");
        Integer ancestor = exitCode(runner, "git", "merge-base", "--is-ancestor", "HEAD", "origin/main");
        String omsCoreImage = image(runner, OMS_CORE_CONTAINER);
        String simulatorImage = image(runner, SIMULATOR_CONTAINER);
        String docker = trimmed(output(runner, "docker", "version", "--format", "{{.Server.Version}}"));
        String host = String.format(Locale.ROOT, "%s %s, %d processors, docker %s",
                System.getProperty("os.name"), System.getProperty("os.version"),
                Runtime.getRuntime().availableProcessors(), docker == null ? "n/a" : docker);
        return new Provenance(
                sha != null && SHA.matcher(sha).matches() ? sha : null,
                commitTime,
                status == null ? null : status.isBlank(),
                ancestor == null ? null : ancestor == 0,
                omsCoreImage,
                created(runner, omsCoreImage),
                simulatorImage,
                created(runner, simulatorImage),
                host);
    }

    private static String image(CommandRunner runner, String container) {
        return trimmed(output(runner, "docker", "inspect", "--format", "{{.Image}}", container));
    }

    private static Instant created(CommandRunner runner, String image) {
        return image == null ? null : instant(output(runner, "docker", "image", "inspect", "--format", "{{.Created}}", image));
    }

    /** The command's output when it exited 0, else null. */
    private static String output(CommandRunner runner, String... command) {
        try {
            Result result = runner.run(List.of(command));
            return result.exitCode() == 0 ? result.out() : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static Integer exitCode(CommandRunner runner, String... command) {
        try {
            return runner.run(List.of(command)).exitCode();
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static String trimmed(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Instant instant(String value) {
        String text = trimmed(value);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Result exec(List<String> command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> {
            try {
                return process.getInputStream().readAllBytes();
            } catch (IOException e) {
                return new byte[0];
            }
        });
        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException(String.join(" ", command) + " did not finish in " + TIMEOUT_SECONDS + " s");
        }
        return new Result(process.exitValue(), new String(out.join(), StandardCharsets.UTF_8));
    }
}
