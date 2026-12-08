# Verification — SPEC-0101: Rerun the load baseline on a committed build

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The unit tests named below are all in `oms-core/src/test/java/org/example/oms/load/` and passed in
the `spec verify` run of 2026-12-08T14:20:54Z (`evidence/oms-core-1.log`, oms-core `./gradlew check`
exit 0). The page is `oms-knowledge-base/architecture/assessments/load-baseline-2026-12-08.md`, and
its figures are checked against the committed JSON in `load-baseline-2026-12-08-reports/`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Page gives the full sha on origin/main, a clean tree, image digests, and images built after the commit | `ProvenanceTest` (4 cases), `LoadReportTest#invalidWhenTreeDirtyNotOnOriginMainOrImageOlderThanCommit`, `#invalidWhenProvenanceMissing`, `LoadReportWriterTest#writesProvenanceSection`. Page: sha `40f1007928f3fd2b02a6d81049f4b6afa505639a`, and `git merge-base --is-ancestor 40f1007… origin/main` exits 0. Commit time 2026-12-08T12:23:46Z; the four image ids were created 13:09:58Z–13:14:10Z, after it. Every run JSON has `treeClean: true` and `onOriginMain: true`. | PASS |
| AC-2 | Per count: one discarded warm-up and three measured runs, with throughput, commands applied, FILLED/submitted, both timers' p50/p95/p99, medians, and links to the reports | `BaselineSummaryTest#mediansOfThreeRuns`, `#rejectsOtherThanThreeRunsOrMixedOrderCounts`, `#writesJsonThatReadsBack`, `LoadReportWriterTest#marksWarmupDiscarded`, `#writesJsonSidecarWithSameFigures`. Page: both results tables. The reviewer recomputed every figure from the committed JSON, which is byte-identical to `oms-core/build/load-reports/`. Each run links its committed JSON and names its `build/load-reports/` path in a code span (design: Report links). | PASS |
| AC-3 | Every order terminal; non-FILLED counted by state with reason; an invalid run is replaced | `LoadReportTest#invalidUnlessEveryOrderFilled`, `LoadReportWriterTest#writesNonFilledByStateWithReason`, `BaselineSummaryTest#refusesInvalidReport`. All 8 run JSONs: FILLED = N, `nonFilled` empty, `invalidReasons` empty. No run was replaced (page, Final states). | PASS |
| AC-4 | Per hop and run: rate in msg/s, peak and end backlog, each naming its source | `HopSamplerTest` (5), `KafkaLagTest#sumsLogEndMinusCommittedPerPartition`, `PrometheusSnapshotTest#sumsByPrefixAndSuffix`, `LoadReportWriterTest#writesPerHopSectionWithSources`. Page: "Asynchronous leg per hop" table, with its sources listed (`oms_outbox_publish_*_count`, `oms_outbox_pending`, `simulator_orders_received_total`, Kafka AdminClient lag of `exchange-simulator`/`oms_orders` and `orders-group`/`commands`, `oms_commands_consumed_total`). | PASS |
| AC-5 | Names the limiting hop per count (or that it differs), the rule, and the median numbers | Judged against the accepted outcome (requester decision 2026-12-08, design D8, note under AC-5): "no asynchronous hop is the limit; the synchronous create path limits". `LimitingHopRuleTest` (6, including `noneWhenNoHopSignificant` and `thresholdIsMaxOfTenAndFivePercent`), `BaselineSummaryTest#verdictFromMediansAndPerRunVerdictsListed`. Page: the rule is quoted. The median peaks against thresholds are 32/125, 0/25, 14/50 at 500 orders and 34/1250, 0/250, 14/500 at 5000, matching the summary JSONs. All six per-run verdicts are "none". | PASS |
| AC-6 | Throughput and OMS-processing p99 against 2026-11-08 in %, and whether the change exceeds the spread | `BaselineSummaryTest#comparesWithReferenceInPercent`, `#flagsChangeExceedingSpread`. Page: throughput 79.25 → 138.67 (+75.0%, spread 19.3%, exceeds); p99 24.12 → 198.13 ms (+721.4%, spread 25.1%, exceeds). The reviewer recomputed both. The host class is the same, so the comparison is not labelled indicative. | PASS |
| AC-7 | okf-check exits 0; the index lists the page; §8 names it the current baseline; the 2026-11-08 page says it is superseded | `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 (0 errors). `assessments/index.md` lists the page. `context/exchange-simulator.md` §8 says "The **current baseline** is [Load Baseline (2026-12-08)]". `load-baseline-2026-11-08.md` says "Superseded" in its Provenance paragraph and closing line, linking the new page in both. | PASS |
| AC-8 | Any production change passes `check` and adds a metric without renaming any | No production change (design D3): `git show --name-only 40f1007` and `git diff --name-only HEAD -- '*src/main*'` show no `src/main` file. oms-core check exit 0 (822 s) and oms-exchange-simulator check exit 0 (5 s) in the 14:20 verify run, and up to date in the 14:26 re-run (`evidence/last-run.json`). The new-metric clause is not triggered. | PASS |

## Goal Assessment

The goal was to rerun the load suite on a committed build, three runs each at 500 and 5000
orders, and record which hop limits throughput: the outbox relay, the simulator or the command
consumer.
- **Runs.** They were made on committed, pushed `40f1007`, from a fresh stack per count, after a
  discarded warm-up. All six measured runs were valid on the first attempt, and the provenance is
  recorded by the suite itself rather than by hand.
- **Answer.** The question of which hop limits throughput is answered with evidence: none of the
  three. Every hop's backlog stays inside the in-flight window and does not grow with the order
  count. The limit is upstream of the leg. The requester accepted this as AC-5's outcome (D8).
- **Gap left on purpose.** The spike does not pin down how much of the remaining limit is oms-core's
  create path rather than the suite's own polling. The run's duration includes the poll phase, so
  the per-create figures are upper bounds, and the page says so. That, and the move of OMS
  processing p99 from 24 to 153–198 ms, is handed to the follow-up SPEC-0116.
- **Out of scope.** No tuning, per the proposal.

## Policy Review

The diff reviewed is commit `40f1007` (suite code, the D7 change included) plus the
knowledge-base and spec changes in the working tree since then.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract file touched. |
| P-02 | Specification before code, generated models only | N/A | No API or message change; the suite posts the existing command JSON. |
| P-03 | Never edit generated code | N/A | Nothing generated touched. |
| P-04 | Contracts evolve compatibly | N/A | No contract change. |
| P-05 | Every state change is recorded in the event log | N/A | No state-change code; the run's orders go through the normal command path. |
| P-06 | Kafka only through the transactional outbox | PASS | The suite never produces to Kafka. `KafkaLag` is a read-only Admin client that never joins a group (`KafkaLagTest` verifies that no offset is altered or deleted). |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. |
| P-08 | Concurrency and idempotency are explicit | N/A | No command, entity or consumer change; the Admin client commits no offsets. |
| P-09 | Commands and queries stay separate | PASS | Writes only through `/api/command/execute`, reads through `/api/query/**`, the actuator and JDBC reads, as before. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition or task change. |
| P-11 | Layering and conventions | PASS | New classes sit beside the suite in `org.example.oms.load` (test scope): records, static helpers, env-configured, gated runners. |
| P-12 | Jackson 3 only | PASS | The JSON sidecar and summary use `tools.jackson.databind.json.JsonMapper`; there is no `com.fasterxml.jackson.databind` in the load package. |
| P-13 | Errors and validation follow the framework specs | N/A | No API error path changed; the suite only reads Problem `detail`/`title`. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every computation behind AC-1..AC-6 has unit tests, all green. AC-7 is shown by okf-check and AC-8 by `check`. Page figures trace to committed JSON. The AC-6 row is computed by tested code but is not serialized into the summary JSON, so the page shows how to recompute it (reviewer finding 4). |
| P-15 | Observability | PASS | No production change needed (D3): every hop's rate and backlog come from existing metrics and Kafka offsets. |
| P-16 | Security | PASS | Tokens come from the dev identity provider or env and are never written to reports or the page; the page names roles only. Nothing is opened or weakened. |
| P-17 | Simplicity and dependencies | PASS | No new dependency (`kafka-clients` was already on the test classpath), and no build, compose or CI change. The non-decisive rate cross-check was dropped (D7). |
| P-18 | Modules build standalone | PASS | Only oms-core test sources changed. `./gradlew check` passed in oms-core and oms-exchange-simulator. |
| P-19 | Documentation follows behaviour | PASS | `exchange-simulator.md` §8 documents the new report sections, env vars and baseline procedure, and names the new page. |

## Independent Review

The spec-reviewer agent's verdict was MET, with every AC proven and no blocking finding. Its findings:

1. **Major, non-blocking: the per-create figures are upper bounds.** The page derived about 173 ms
   and 128 ms per create from the whole run duration, which includes the suite's poll phase.
   - **Fixed** (page only). The Finding section now calls these "upper bounds and an inference, not
     a measurement", explains why, and hands timing the submit phase separately to SPEC-0116.
2. **Minor: the "none" verdict leans on the 5% share, not the 10-message floor.**
   - **Fixed.** The Finding adds the stronger argument: peaks that do not grow from 500 to 5000
     orders, peaks within the in-flight window (8 × 5 outbox rows, 8 × 2 commands), and an oldest
     outbox age of at most 0.17 s.
3. **Minor: the 500-order warm-up's own verdict was not stated.**
   - **Fixed.** The page now says the rule named the command consumer for that cold start, and
     "none" for the 5000-order warm-up.
4. **Minor: the AC-6 comparison is not serialized in the summary JSON.**
   - **Fixed** on the page with a note and the recomputation from the committed medians. Not
     changed in code, to avoid touching code after verify; noted for the future.
5. **Minor: "submitting client" against "synchronous create path" wording.**
   - **Fixed.** Both the page and §8 now say the limit is upstream of the leg: the client's creates
     in flight times the synchronous create latency.
6. **Minor: "How it was measured" omitted `OMS_LOAD_RUN_LABEL` and `OMS_LOAD_TIMEOUT_SECONDS=900`.**
   - **Fixed.**
7. **Note: the D7 cross-check removal is inside `40f1007`, not a later working-tree change.**
   - **Accepted.** The measured build already had D7, so there is no impact.
8. **Process: verification.md was still the template.**
   - **Resolved** by this document.

All fixes are to knowledge-base text. No code changed after the verify run.

## Automated Evidence

`evidence/last-run.json`:
- **Run.** 2026-12-08T14:26:59Z, result `pass`, fingerprint `f1c66834f88eb0e0`.
  - This re-run follows the reviewer's knowledge-base text fixes.
  - No code changed, so Gradle's `check` was up to date (4 s and 3 s).
  - The full test run is the one before it: 2026-12-08T14:20:54Z, fingerprint `75fc3f659056b2e3`,
    with the timings below. Its log is not kept in git.
- **Modules.** oms-core, oms-exchange-simulator, oms-knowledge-base.
- **Policy check.** PASS, with no errors or warnings, scope "changes since main (merge-base
  40f10079)".
- **oms-core.** `./gradlew check` exited 0 in 822 s (`evidence/oms-core-1.log`), integration tests
  included.
- **oms-exchange-simulator.** `./gradlew check` exited 0 in 5 s
  (`evidence/oms-exchange-simulator-1.log`).
- **Knowledge base.** After the review fixes, `node tools/okf-check/okf-check.mjs
  oms-knowledge-base` still exits 0.

Measured runs (raw reports on disk, not committed; JSON copies committed with the page):
- **500 orders.** `load-baseline-20261208-131144` (warm-up), `-131220`, `-131244` and `-131307`;
  summary `baseline-summary-500-20261208-131339`.
- **5000 orders.** `load-baseline-20261208-131549` (warm-up), `-131818`, `-131953` and `-132124`;
  summary `baseline-summary-5000-20261208-132313`.

## Follow-ups

- **SPEC-0116 — Profile the order create path** (spike, at the proposal stage, not approved).
  - **Why.** OMS processing per create rose from about 1.4 ms to 85–105 ms at the median since
    2026-11-08.
  - **Plan.** Break the create time down by Tempo span at concurrency 8 and 1, and time the submit
    phase apart from the poll phase, before tuning anything.

## Verdict

Verdict: GOAL MET
