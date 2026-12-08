# Tasks — SPEC-0101: Rerun the load baseline on a committed build

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Preflight: confirm the tickets this one builds on left the load suite runnable, before changing anything (AC-3)
  - files: none (read-only check)
  - verify: every item holds, otherwise STOP and report the gap to the requester (design Risks: no seed or limit data is added here). (a) SPEC-0107, 0106, 0108, 0109, 0111, 0102, 0103, 0104, 0097, 0098, 0105 and 0100 are done or archived (`node specs/tools/spec.mjs status <id>`). (b) `grep -n "DevTokenClient\|OMS_LOAD_OPS_TOKEN" oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java` shows the 0097 bearer token for creates and queries and the 0098 ops token for `OrderCloseCmd` and the `/actuator/prometheus` scrape; if either is missing, T-10 adds only the test-scope `OMS_LOAD_TOKEN`/`OMS_LOAD_OPS_TOKEN` fallback of design A1 (record it under Notes). (c) The 0102 seed changelogs in `oms-core/src/main/resources/db/changelog/` contain `load-account`, `AAPL` and `XSIM`, and the 0103 limits seed gives `load-account` high USD limits. (d) `docker-compose.yml` configures `XSIM` as the 24h every-day test venue (0104). (e) The 0105 test and ops clients carry `oms_accounts` `*`. (f) `SimulatorMetrics` still registers `simulator.orders.received` and the simulator exposes `prometheus` (D3); if not, add the D3 fallback task (with `SimulatorMetricsTest`) and stop to amend the design
- [x] **T-2** Write `ProvenanceTest` (`parsesGitAndDockerOutput`, `missingToolGivesNullNotException`) failing, then add the `Provenance` record and `capture()`: `git rev-parse HEAD`, `git log -1 --format=%cI HEAD`, `git status --porcelain`, `git merge-base --is-ancestor HEAD origin/main`, `docker inspect`/`docker image inspect` for oms-core and oms-exchange-simulator, and host facts, via `ProcessBuilder` with a 10 s timeout and parsing testable without the tools (AC-1)
  - files: oms-core/src/test/java/org/example/oms/load/Provenance.java, oms-core/src/test/java/org/example/oms/load/ProvenanceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.ProvenanceTest'` passes
- [x] **T-3** Write `KafkaLagTest#sumsLogEndMinusCommittedPerPartition` (Mockito-mocked `Admin`, including a partition with no committed offset counting fully) failing, then add `KafkaLag` (`lag(group, topic)`, read-only, `AutoCloseable`, never joins a group) (AC-4)
  - files: oms-core/src/test/java/org/example/oms/load/KafkaLag.java, oms-core/src/test/java/org/example/oms/load/KafkaLagTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.KafkaLagTest'` passes
- [x] **T-4** Add the failing `PrometheusSnapshotTest#sumsByPrefixAndSuffix` (the outbox timer's `_count` matched regardless of base unit, filtered by labels), then add `PrometheusSnapshot.sumByPrefix(prefix, suffix, labels)`; existing methods unchanged (AC-4)
  - files: oms-core/src/test/java/org/example/oms/load/PrometheusSnapshot.java, oms-core/src/test/java/org/example/oms/load/PrometheusSnapshotTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.PrometheusSnapshotTest'` passes, old and new cases
- [x] **T-5** Write `HopSamplerTest` (`peakAndEndBacklogFromSamples`, `failingSourceGivesNullSample`, `awaitIdleTimesOut`) failing, then add `HopSampler` (`HopSample`, `Supplier` sources, `OMS_LOAD_SAMPLE_MS` default 500, `awaitIdle` default 60 s, `stop()` with a last sample) and the `HopFigures` record with its `of(...)` factory (rate = Δ / duration, peak = max sample, end = last sample, rate and backlog source strings) (AC-4)
  - files: oms-core/src/test/java/org/example/oms/load/HopSampler.java, oms-core/src/test/java/org/example/oms/load/HopFigures.java, oms-core/src/test/java/org/example/oms/load/HopSamplerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.HopSamplerTest'` passes
- [x] **T-6** Write `LimitingHopRuleTest` (`namesMostDownstreamSignificantBacklog` with one case per hop, `upstreamBacklogDoesNotWinWhenDownstreamAlsoSignificant`, `noneWhenNoHopSignificant`, `thresholdIsMaxOfTenAndFivePercent`) failing, then add `LimitingHopRule.decide` returning `Verdict(hop or null, reasoning)`, with the design's threshold stated in the reasoning; the 20% rate cross-check was dropped (design D7) (AC-5)
  - files: oms-core/src/test/java/org/example/oms/load/LimitingHopRule.java, oms-core/src/test/java/org/example/oms/load/LimitingHopRuleTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LimitingHopRuleTest'` passes
- [x] **T-7** Write `LoadReportTest` (`invalidWhenTreeDirtyNotOnOriginMainOrImageOlderThanCommit`, `invalidUnlessEveryOrderFilled`, plus cases for missing provenance, applied-commands mismatch and not idle at start) failing, then extend the `LoadReport` record with `label`, `provenance`, `hops`, `limitingHop`, `nonFilled`, `nonFilledReasons`, `invalidReasons` and `valid()`, with a static helper deriving `invalidReasons`; adapt existing callers and tests to the new constructor (AC-1, AC-3)
  - files: oms-core/src/test/java/org/example/oms/load/LoadReport.java, oms-core/src/test/java/org/example/oms/load/LoadReportTest.java, oms-core/src/test/java/org/example/oms/load/LoadReportWriterTest.java, oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadReportTest' --tests 'org.example.oms.load.LoadReportWriterTest'` passes, including the existing `writesThroughputAndLatencyPercentilesToFile` and `writesWalBytesPerOrder`
- [x] **T-8** Add failing `LoadReportWriterTest` cases (`writesProvenanceSection`, `writesNonFilledByStateWithReason`, `writesPerHopSectionWithSources`, `marksWarmupDiscarded`, `writesJsonSidecarWithSameFigures`), then add the Provenance, Validity, Asynchronous leg and Limiting hop sections and the `load-baseline-<ts>.json` sidecar written with a Jackson 3 `JsonMapper` (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/load/LoadReportWriter.java, oms-core/src/test/java/org/example/oms/load/LoadReportWriterTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadReportWriterTest'` passes, and `grep -rn "com.fasterxml.jackson.databind" oms-core/src/test/java/org/example/oms/load/` finds nothing
- [x] **T-9** Write `BaselineSummaryTest` (`mediansOfThreeRuns`, `rejectsOtherThanThreeRunsOrMixedOrderCounts`, `refusesInvalidReport`, `verdictFromMediansAndPerRunVerdictsListed`, `comparesWithReferenceInPercent`, `flagsChangeExceedingSpread`) failing, then add `BaselineSummary`: medians and spreads, per-hop medians, the median verdict and per-run verdicts, and `compare` against the 2026-11-08 constants 79.25 commands/s and 24.12 ms (with a comment citing that page) (AC-2, AC-3, AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/load/BaselineSummary.java, oms-core/src/test/java/org/example/oms/load/BaselineSummaryTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.BaselineSummaryTest'` passes
- [x] **T-10** Wire `LoadSuiteRunnerTest`: `Provenance.capture()`; `HopSampler` with `awaitIdle` before the first submit; the simulator scrape (`OMS_LOAD_SIMULATOR_URL`, default `http://localhost:8094`); `KafkaLag` for both groups (`OMS_LOAD_KAFKA_BOOTSTRAP`, `OMS_LOAD_SIM_GROUP`, `OMS_LOAD_ORDERS_TOPIC`, `OMS_LOAD_CORE_GROUP`, `OMS_LOAD_COMMANDS_TOPIC`, compose defaults); the three `HopFigures` and the per-run verdict; `OMS_LOAD_RUN_LABEL`; a non-201 create recorded as `REFUSED` with its Problem `detail`/`title` instead of thrown; the terminal order's reject reason kept for non-FILLED states; `OMS_LOAD_RETENTION` (default `true`) gating `measureRetention`. Existing assertions run after the report is written. Keep the 0097/0098 token handling, `load-account` and `XSIM` unchanged (A1 fallback only if T-1 found it missing); tokens are never written to a report (AC-1, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.*'` passes without `OMS_LOAD_SUITE` set (gated runner compiles and is skipped; all unit tests green)
- [x] **T-11** Write `LoadBaselineSummaryRunnerTest`, gated by `OMS_LOAD_SUMMARY` (comma-separated `.json` paths): it reads the reports, runs `BaselineSummary` and writes `build/load-reports/baseline-summary-<orders>-<ts>.md` and a `.json` beside it (AC-2, AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/load/LoadBaselineSummaryRunnerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadBaselineSummaryRunnerTest'` passes without `OMS_LOAD_SUMMARY` set (skipped); its logic is covered by `BaselineSummaryTest`
- [x] **T-12** Development dry run on the root compose stack, only when no other session is building or running containers: `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=20 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=dry-run` with the 0097/0098 tokens, `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest'` (AC-3, AC-4)
  - files: none (output in oms-core/build/load-reports/, not committed)
  - verify: the run completes and writes `.md` and `.json` reports with Provenance, Validity, Asynchronous leg (three hops, each with a rate, backlog and named source) and Limiting hop sections; 20/20 orders FILLED, none `REFUSED`; the run is invalid only for dirty-tree / not-on-origin/main reasons. Any refusal (auth, limits, validation, session) means STOP and report to the requester
- [x] **T-13** Confirm the module builds and no production code changed (AC-8)
  - files: none
  - verify: `cd oms-core && ./gradlew check` passes and `git diff --stat -- oms-core/src/main oms-exchange-simulator/src/main` is empty (D3: no metric added). If the D3 fallback task was added, also `cd oms-exchange-simulator && ./gradlew check` passes and `simulator_orders_received_total` is served on `:8094/actuator/prometheus` with no existing name or tag changed
- [x] **T-14** Document the suite changes in `architecture/context/exchange-simulator.md` §8: per-hop sampling, provenance, validity verdict, JSON sidecar, the summary runner, the new env vars (`OMS_LOAD_RUN_LABEL`, `OMS_LOAD_SIMULATOR_URL`, `OMS_LOAD_SAMPLE_MS`, `OMS_LOAD_RETENTION`, `OMS_LOAD_KAFKA_BOOTSTRAP`, `OMS_LOAD_SIM_GROUP`, `OMS_LOAD_ORDERS_TOPIC`, `OMS_LOAD_CORE_GROUP`, `OMS_LOAD_COMMANDS_TOPIC`, `OMS_LOAD_SUMMARY`, and the token variables) and the baseline procedure; the current-baseline link follows in T-20 (AC-7)
  - files: oms-knowledge-base/architecture/context/exchange-simulator.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-15** STOP and ask the requester to review, commit and push the suite changes (T-2..T-14) to `main`. Agents do not commit (CLAUDE.md): block the ticket through `node specs/tools/spec.mjs` and wait for the requester. Never start the measured runs on an uncommitted tree (AC-1)
  - files: none
  - verify: after the requester confirms, `git fetch` then `git status --porcelain` is empty and `git merge-base --is-ancestor HEAD origin/main` exits 0
- [x] **T-16** Measured runs at 500 orders on a quiet machine: `docker compose down -v`, `docker compose build --no-cache oms-core exchange-simulator`, `docker compose up -d`, wait until oms-core and simulator `/actuator/health` are `UP`; then with `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false` and the tokens, run labels `500-warmup`, `500-run1`, `500-run2`, `500-run3` (account `load-account`, venue `XSIM`). Relabel any invalid run `500-runN-invalid`, keep it, and repeat it (AC-1, AC-2, AC-3, AC-4)
  - files: none (oms-core/build/load-reports/)
  - verify: four reports exist; the three measured `.json` reports are valid (100% FILLED, clean tree, on origin/main, images created after the commit); `OMS_LOAD_SUMMARY=<3 json paths> ./gradlew test --tests 'org.example.oms.load.LoadBaselineSummaryRunnerTest'` writes `baseline-summary-500-<ts>.md` without refusing
- [x] **T-17** Measured runs at 5000 orders: the T-16 procedure on a fresh stack (`down -v`), labels `5000-warmup`, `5000-run1..3`; raise `OMS_LOAD_TIMEOUT_SECONDS` if 600 s is not enough and record the value (AC-1, AC-2, AC-3, AC-4)
  - files: none (oms-core/build/load-reports/)
  - verify: as T-16 for 5000 orders; `baseline-summary-5000-<ts>.md` is written without refusing
- [x] **T-18** Record the run settings for the page: `load-account`'s limit row from the 0103 limits table (`psql`), the `XSIM` 24h session configuration from `docker-compose.yml` (0104), the token roles used (never the tokens), and the host CPU model and RAM (AC-1, AC-3)
  - files: none (notes for T-19)
  - verify: limit values, session setting, roles and host are captured verbatim for the page
- [x] **T-19** Write `oms-knowledge-base/architecture/assessments/load-baseline-<run date>.md` (`type: Assessment`, `point_in_time: true`, `status: stable`): run configuration and provenance, results per count (warm-up discarded, three runs, medians, spreads, replaced runs struck through with reason), final states, per-hop figures with sources, the finding with the quoted rule and median numbers, the comparison with 2026-11-08 (labelled "different host, indicative only" if the host differs), the recommendation (no ticket created) and how it was measured. Copy every run's `.json` and both summaries into `load-baseline-<run date>-reports/`, link them, and name each original `build/load-reports/` path in a code span (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6)
  - files: oms-knowledge-base/architecture/assessments/load-baseline-<run date>.md, oms-knowledge-base/architecture/assessments/load-baseline-<run date>-reports/
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0; every page figure matches the committed JSON and summaries; `git merge-base --is-ancestor <sha> origin/main` exits 0 for the page's sha
- [x] **T-20** Point the knowledge base at the new baseline: list it in `architecture/assessments/index.md`, name it the current baseline in `exchange-simulator.md` §8, and add the superseded note linking the new page to the Provenance paragraph and closing line of `load-baseline-2026-11-08.md` (status `deprecated` only if okf conventions require it) (AC-7)
  - files: oms-knowledge-base/architecture/assessments/index.md, oms-knowledge-base/architecture/context/exchange-simulator.md, oms-knowledge-base/architecture/assessments/load-baseline-2026-11-08.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and a grep for the new page's file name finds it in all three files
- [x] **T-21** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0101` exits 0

## Notes

- Runs last and alone, after the other review tickets in the batch order are done and committed.
  SPEC-0099 is unapproved and may not be done; the measurement does not depend on it, and the page
  records its state.
- Batch decisions honoured: the suite keeps `load-account` on venue `XSIM`. SPEC-0104 configures
  `XSIM` as a 24h every-day test venue in compose; that replaces design A4's "no override needed",
  and the design already says the run then uses and records it (T-18). The suite carries an ops
  token (0098 `OMS_LOAD_OPS_TOKEN`) because it sends `OrderCloseCmd` and scrapes
  `/actuator/prometheus`. The simulator needs no role.
- T-15 is a human step: the requester commits and pushes. The page and report copies (T-19, T-20)
  are committed by the requester later; that commit does not affect AC-1, which names the measured
  commit.
- T-12, T-16 and T-17 need a quiet machine (no other session building or running containers).
- T-1 preflight (2026-12-08): (a) all listed tickets, and SPEC-0099, are `done`. (b) The suite
  already sends the 0097 `oms-client` token through `DevTokenClient` (`oms-dev-tools`), and the 0098
  ops token (`oms-ops-dev`, or `OMS_LOAD_OPS_TOKEN`) for `OrderCloseCmd` and the prometheus scrape,
  so A1's fallback is not needed. (c) `data/027-accounts.csv` seeds `load-account` and
  `data/027-instruments.csv` seeds `AAPL`. SPEC-0102 has no venue table, so `XSIM` exists only in
  the compose trading-calendar config, not in a changelog. `028-seed-account-limits` gives every
  account max qty 10,000,000, max notional 1,000,000,000 and max open exposure 10,000,000,000,000
  USD. (d) Compose sets `XSIM` as the 24h every-day venue through `SPRING_APPLICATION_JSON`. (e) The
  dev-tools, venue and ops clients carry a hard-coded `oms_accounts` `["*"]` claim. (f)
  `SimulatorMetrics` registers `simulator.orders.received`, `.acks` and `.executions`, and the
  simulator exposes `prometheus`, so D3 holds.
- T-12 dry run (2026-12-08, report `oms-core/build/load-reports/load-baseline-20261208-113453.md`,
  not committed): 20/20 FILLED, none refused; Provenance, Validity, Asynchronous leg (three hops, each
  with rate, backlog and named source) and Limiting hop sections written, with the `.json` sidecar.
  Invalid for a dirty tree and for both images being older than the commit: the dry run used the
  already-running stack, whose images predate 7b71ce3. That is expected for a dry run and is what the
  measured procedure's `build --no-cache` removes; "not on origin/main" did not apply (HEAD is pushed).
- Rate cross-check dropped (2026-12-08, requester decision, design D7): `LimitingHopRule.decide`
  takes only the hops; `LimitingHopRuleTest#reasoningStatesRuleAndThresholdsWithoutRateCrossCheck`
  asserts the reasoning no longer mentions it. T-6 stays ticked: its tests were re-run green.
- T-15 (2026-12-08): the requester committed and pushed the suite changes as `40f1007`
  ("test(oms-core): per-hop load evidence and provenance for the baseline rerun (SPEC-0101)").
  After `git fetch`, `git status --porcelain` was empty and HEAD was an ancestor of origin/main. T-15
  to T-18 were ticked only after the measured runs, because any change to the tree, even an
  untracked file, would have made the runs invalid.
- T-16 (500 orders, fresh stack, images created 13:09:58Z and 13:10:05Z): `500-warmup` `load-baseline-20261208-131144`,
  `500-run1` `-131220`, `500-run2` `-131244`, `500-run3` `-131307`, all valid. Summary
  `baseline-summary-500-20261208-131339`. No run was replaced.
- T-17 (5000 orders, fresh stack, images created 13:14Z): `5000-warmup` `-131549`, `5000-run1`
  `-131818`, `5000-run2` `-131953`, `5000-run3` `-132124`, all valid. Summary
  `baseline-summary-5000-20261208-132313`. `OMS_LOAD_TIMEOUT_SECONDS=900` was set as a ceiling in
  advance; no run came near it (the longest measured run took 83.84 s, the warm-up 136.43 s).
- T-18: `load-account` limits row: max_order_qty 10,000,000, max_order_notional 1,000,000,000, and
  max_open_exposure 10,000,000,000,000 USD. XSIM is configured by `SPRING_APPLICATION_JSON` in
  docker-compose.yml: zone America/New_York, end of day 17:00, no non-trading days. The simulator ran
  with `SIMULATOR_FILL_SLICES=1` and `SIMULATOR_FILL_DELAY=0ms`. Tokens: client `oms-dev-tools`
  (role oms-client) for creates and queries, and client `oms-ops-dev` (role oms-ops) for the
  prometheus scrape. Host: AMD Ryzen 7 6800H with Radeon Graphics, 31.2 GB RAM, Windows 11 Home,
  and Docker Desktop with 16 CPUs and 15.2 GiB. That is the same host class as 2026-11-08.
- Both order counts' verdict is "none": no hop's peak backlog reached its threshold. Design Risks
  say the implementer reports this to the requester before verify. The page states it with the
  numbers (T-19).
- T-19/T-20 (2026-12-08): the page is `load-baseline-2026-12-08.md`, and the reports folder holds the
  8 run JSONs and the 2 summary JSONs (52 KB). The summaries' `.md` files are not copied, because
  okf-check would parse them as bundle pages. Every median, spread and comparison figure was read
  from the summary JSON and Markdown. okf-check exits 0, and the page's sha is on origin/main.
- T-21 is held: both verdicts are "none", and AC-5 asks for exactly one named hop, or a statement
  that the hop differs between the two counts. Design Risks say to stop and report to the requester
  before verify. The requester decides whether "none" settles AC-5 or the proposal is amended.
- T-21 hold resolved (requester decision 2026-12-08, design D8): AC-5's outcome is "no asynchronous
  hop is the limit; the synchronous create path limits". The follow-up SPEC-0116 ("Profile the order
  create path") is filed at the proposal stage. The requester's session runs `spec verify` itself.
