package org.example.oms.testsupport;

import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Proves that a failing integration test fails {@code check} (SPEC-0091 AC-3). It always fails, so
 * {@code integrationTest} excludes it unless the build is run with {@code -PtestSplitCanary};
 * oms-core/scripts/test-split-check.ps1 does that.
 */
@Tag("integration")
class TestSplitCanaryTest {

    @Test
    void failsOnPurpose() {
        fail("SPEC-0091 canary: an integration test failed, so check must fail");
    }
}
