package org.example.oms.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** SPEC-0101 AC-1: the load report records which commit and which images it measured. */
class ProvenanceTest {

    private static final String SHA = "7b71ce34a1b2c3d4e5f60718293a4b5c6d7e8f90";

    @Test
    void parsesGitAndDockerOutput() {
        Map<String, Provenance.Result> outputs = Map.of(
                "git rev-parse HEAD", ok(SHA + "\n"),
                "git log -1 --format=%cI HEAD", ok("2026-12-08T09:15:00+01:00\n"),
                "git status --porcelain", ok(""),
                "git merge-base --is-ancestor HEAD origin/main", ok(""),
                "docker inspect --format {{.Image}} oms-core", ok("sha256:aaaa\n"),
                "docker inspect --format {{.Image}} oms-exchange-simulator", ok("sha256:bbbb\n"),
                "docker image inspect --format {{.Created}} sha256:aaaa", ok("2026-12-08T09:20:01.123456789Z\n"),
                "docker image inspect --format {{.Created}} sha256:bbbb", ok("2026-12-08T09:21:00Z\n"),
                "docker version --format {{.Server.Version}}", ok("28.1.1\n"));

        Provenance p = Provenance.capture(command -> {
            Provenance.Result result = outputs.get(String.join(" ", command));
            if (result == null) {
                throw new IOException("unexpected " + command);
            }
            return result;
        });

        assertEquals(SHA, p.gitSha());
        assertEquals(Instant.parse("2026-12-08T08:15:00Z"), p.commitTime());
        assertEquals(Boolean.TRUE, p.treeClean());
        assertEquals(Boolean.TRUE, p.onOriginMain());
        assertEquals("sha256:aaaa", p.omsCoreImage());
        assertEquals(Instant.parse("2026-12-08T09:20:01.123456789Z"), p.omsCoreImageCreated());
        assertEquals("sha256:bbbb", p.simulatorImage());
        assertEquals(Instant.parse("2026-12-08T09:21:00Z"), p.simulatorImageCreated());
        assertTrue(p.host().contains("docker 28.1.1"), p.host());
        assertTrue(p.complete());
    }

    @Test
    void dirtyTreeAndNotOnOriginMainAreFalse() {
        Provenance p = Provenance.capture(command -> switch (String.join(" ", command)) {
            case "git status --porcelain" -> ok(" M build.gradle\n");
            case "git merge-base --is-ancestor HEAD origin/main" -> new Provenance.Result(1, "");
            default -> ok("");
        });

        assertEquals(Boolean.FALSE, p.treeClean());
        assertEquals(Boolean.FALSE, p.onOriginMain());
    }

    @Test
    void missingToolGivesNullNotException() {
        Provenance p = Provenance.capture(command -> {
            throw new IOException("Cannot run program \"" + command.getFirst() + "\"");
        });

        assertNull(p.gitSha());
        assertNull(p.commitTime());
        assertNull(p.treeClean());
        assertNull(p.onOriginMain());
        assertNull(p.omsCoreImage());
        assertNull(p.omsCoreImageCreated());
        assertNull(p.simulatorImage());
        assertNull(p.simulatorImageCreated());
        assertNotNull(p.host());
        assertFalse(p.complete());
    }

    @Test
    void shortOrGarbageShaIsNull() {
        Provenance p = Provenance.capture(command -> List.of("git", "rev-parse", "HEAD").equals(command)
                ? ok("fatal: not a git repository\n")
                : ok(""));

        assertNull(p.gitSha());
    }

    private static Provenance.Result ok(String out) {
        return new Provenance.Result(0, out);
    }
}
