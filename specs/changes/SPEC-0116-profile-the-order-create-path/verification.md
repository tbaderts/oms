# Verification — SPEC-0116: Profile the order create path

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Page gives the full commit sha (origin/main, clean tree) and the trace query | `oms-knowledge-base/architecture/assessments/create-path-profile-2026-12-09.md`, Run configuration: `ad2308a45b52f4fed66dfaadad1d36d02678013a`, tree clean, on origin/main (`treeClean`/`onOriginMain` true in all three load reports), and the TraceQL query. `ProfileReportWriterTest#writesProvenanceQueryAndWindow` (evidence/oms-core-1.log). | PASS |
| AC-2 | Per-span median and p99 duration at c8 and c1, ≥ 100 creates each, unattributed median | `oms-knowledge-base/architecture/assessments/create-path-profile-2026-12-09.md`: full per-path tables, 500 creates at c8 and 200 at c1, each with the median and p99 of duration and self time plus the unattributed median and p99. The reviewer matched all 38 rows to the committed profile JSON. `CreatePathProfileTest` (9) and `ProfileReportWriterTest` (5) (evidence/oms-core-1.log). | PASS |
| AC-3 | Names the span(s) covering ≥ 50% of the c8 median, and whether they grow from c1 to c8 | `limits account-lock`: 107.35 of 137.26 ms (78.2%), 0.74 → 107.35 ms from c1 to c8, ratio 145.63, so it **grows** (create-path-comparison-20261209-150840.json in the page's reports folder). `CreatePathProfileTest#namesShortestPrefixReachingHalfTheMedian`, `#fallsBackToMeansWhenMediansFallShort`, `#growthWhenRatioAtLeastTwoAndDeltaAtLeastOneMs`. | PASS |
| AC-4 | `./gradlew check` passes; the new spans appear in Tempo; no existing name changed | `.\gradlew.bat check` exit 0: 1115 unit tests and 502 integration tests, 0 failures (evidence/oms-core-1.log). `PreTradeLimitServiceTest#openExposureRecordsLockAndSumObservations` and `#openExposureSumFailureIsRecordedAndRethrown`. Both reviewers found `limits account-lock` and `limits open-exposure` under `task ValidateOrderTask` in Tempo (e.g. trace 55ed48dab88b521f30aeae4479dfaa0). The ad2308a main diff only adds names. | PASS |
| AC-5 | okf-check exits 0; index lists the page; the 2026-12-08 baseline links to it | `node tools/okf-check/okf-check.mjs oms-knowledge-base`: 0 errors. `architecture/assessments/index.md` lists the page. The Recommendation of `load-baseline-2026-12-08.md` links to it. | PASS |


## Goal Assessment

The Goal: find where the synchronous create path spends its time, using the Tempo spans, before tuning anything. It is met.

- **8 in flight, the load shape of the 2026-12-08 baseline:** a create spends 78% of its median waiting for the account limit row lock (`limits account-lock`, 107 ms). That time grows 146-fold from 1 in flight, so it is contention: every load order uses the same `load-account`.
- **1 in flight:** about 43 ms of the 59 ms median comes before the order processor starts, probably during request intake, before `receivedTime`. The cause is unproven, and the page says so and recommends how to find it. As a result, the 1-in-flight create time overstates the server's own work.

Nothing was tuned, as the Goal asks; the tuning and the next instrumentation are follow-ups.

Deviations from the design, stated openly:
- **Measurement procedure.** The design's procedure rebuilds only the oms-core image. Two attempts were rejected before the valid runs:
  - First, the load suite marked the runs invalid, because the exchange-simulator image predated the commit.
  - Second, both Dockerfiles copy a prebuilt jar, and the jars were from 2026-12-06. Those runs passed the provenance check but ran old code without the new spans.

  The valid runs rebuilt both jars (`bootJar`) and both images. That as-run procedure is in tasks.md Notes and on the page. The invalid runs were discarded, and none of their numbers is used.
- **Added in review:** the per-create gaps before and after the processor (`ProcessorGaps`), and the filter that keeps only creates starting within the run, which the first pass lacked (it caught 11 creates of the next run). Both have unit tests. The design does not describe them.
- **SPEC-0101's 2026-12-08 baseline** was measured on the same 2026-12-06 jar, so its "committed build" claim does not hold. A dated correction note was added to that page, and its numbers are unchanged.


## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-02 | Specification before code, generated models only | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-03 | Never edit generated code | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-04 | Contracts evolve compatibly | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-05 | Every state change is recorded in the event log | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-06 | Kafka only through the transactional outbox | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-07 | Schema changes through new Liquibase changesets | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-08 | Concurrency and idempotency are explicit | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-09 | Commands and queries stay separate | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-11 | Layering and conventions | PASS | The observations sit in `PreTradeLimitService`. The profiler is test-side code in `org.example.oms.profile`. |
| P-12 | Jackson 3 only | PASS | The profile code uses Jackson 3 (`tools.jackson`) only. |
| P-13 | Errors and validation follow the framework specs | N/A | N/A: spike; no contract, data, event or state-machine change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were written first for the spans and for every profile computation, including the gaps and the in-run filter added in review. Each AC is traced to tests or to the committed reports. |
| P-15 | Observability | PASS | Two new spans and timers (`oms.limits.account-lock`, `oms.limits.open-exposure`), named in `infrastructure/observability.md`. No existing name is changed. |
| P-16 | Security | PASS | The profiler reads Tempo; an optional auth header comes from the environment. The fixture trace holds no tokens or user data (checked before commit ad2308a). |
| P-17 | Simplicity and dependencies | PASS | No new dependency. |
| P-18 | Modules build standalone | PASS | oms-core `./gradlew check` passes on its own. |
| P-19 | Documentation follows behaviour | PASS | The assessment page, the index entry, the correction note on `load-baseline-2026-12-08.md`, and `observability.md`. okf-check reports 0 errors. |

## Independent Review

**First review: NOT MET.**

1. Blocking: the page placed the 1-in-flight time after the pipeline, while Tempo puts about 42.5 ms of it before the processor. **Fixed:** the profiler now reports the gaps before and after the processor for every create (1 in flight: 42.57 / 5.92 ms median; 8 in flight: 1.64 / 8.84 ms). The page's finding, Reading section, row label and Recommendation 2 are corrected, and the cause is labelled unproven.
2. Major: AC-2 asked for each span's duration median and p99. **Fixed:** the page now has full per-path tables, with the reports linked.
3. Minor: the c8 profile held 11 creates of the next run. **Fixed:** an in-run filter was added and both profiles and the comparison regenerated from Tempo. The numbers moved by under 1 ms, and the verdict is unchanged.
4. Minor: the policy check scope missed the committed `PreTradeLimitService` diff. **Fixed:** `spec check --base 000b3d9` passes.
5. Minor: the test did not show that the refresh happens inside the account-lock observation. **Fixed:** the test now records the order of calls.
6. Minor: the design's procedure is stale. **Recorded** under Goal Assessment.

**Second review: MET**, conditional on the running verify, which then passed. Its remaining minor findings:
1. The evidence predated the fixes. **Resolved:** the verify at 15:23:36Z covers the current tree.
2. `outsideRun` also counts incomplete traces, so `skipped` is now always 0. This run is unaffected (the 11 were shown to be next-run creates). **Follow-up.**
3. The in-run filter compares the host clock with container span times, and nothing warns if fewer than `orderCount` creates are kept. This run is unaffected (500 and 200 kept exactly). **Follow-up.**
4. The design does not describe the gaps or the filter. **Recorded** under Goal Assessment.


## Automated Evidence

`spec verify SPEC-0116` at 2026-12-09T15:23:36Z, result pass, fingerprint f9763789691c8d52.

- Module oms-core: `.\gradlew.bat check` exit 0 after 683 s, with 1115 unit tests (4 skipped, all gated runners) and 502 integration tests, 0 failures (evidence/oms-core-1.log).
- Its policy check covers changes since ad2308a. `node specs/tools/spec.mjs check --base 000b3d9`, which also covers the committed code, passes.
- okf-check reports 0 errors.

The measured runs were on ad2308a, with the tree clean and on origin/main, on a fresh stack with fresh jars and images. The load reports are load-baseline-20261209-144342 (warm-up), -144409 (c8) and -144429 (c1), all with empty `invalidReasons`. They are copied into the page's reports folder.


## Follow-ups

- Shorten or remove the account-row lock hold (tuning ticket), and add a multi-account load shape.
- Instrument the request intake (from `secured request` to the controller), or check the load client's TCP behaviour, to explain the ~43 ms before the processor.
- Load provenance should check the jar's build-info git SHA, or the image build should run Gradle. The measurement procedure should rebuild both jars and images.
- Profiler: count incomplete traces separately from out-of-run ones, and warn when fewer than `orderCount` creates are kept (clock skew).


## Verdict

Verdict: GOAL MET
