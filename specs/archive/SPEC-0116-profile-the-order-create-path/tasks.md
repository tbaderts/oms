# Tasks — SPEC-0116: Profile the order create path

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

- [x] **T-1** Write `PreTradeLimitServiceTest#openExposureRecordsLockAndSumObservations` failing, then add the `ObservationRegistry` constructor dependency and wrap the lock read (with its refresh) and the exposure sum in `openExposure` with the observations `oms.limits.account-lock` / `limits account-lock` and `oms.limits.open-exposure` / `limits open-exposure`; an exception in the sum is recorded and rethrown; adapt the existing test construction (AC-4)
  - files: oms-core/src/main/java/org/example/oms/service/limits/PreTradeLimitService.java, oms-core/src/test/java/org/example/oms/service/limits/PreTradeLimitServiceTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.limits.*'` passes (new and existing cases)
- [x] **T-2** Save the pilot trace as a test resource and write `SpanTreeTest` (`parsesTempoOtlpJson`, `findsCreateEntrySpanAndSkipsOtherCommands`) failing, then add `SpanTree` (OTLP-JSON parsing in both spellings, span nodes, create entry-span selection) (AC-2)
  - files: oms-core/src/test/resources/profile/create-trace.json, oms-core/src/test/java/org/example/oms/profile/SpanTree.java, oms-core/src/test/java/org/example/oms/profile/SpanTreeTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.profile.SpanTreeTest'` passes
- [x] **T-3** Write `CreatePathProfileTest` (`medianAndP99PerSpanPathNearestRank`, `selfTimeUsesUnionOfOverlappingChildren`, `selfTimesSumToEntryDuration`, `refusesFewerThan100Traces`) failing, then add `CreatePathProfile` per-path statistics, self time and unattributed time (AC-2)
  - files: oms-core/src/test/java/org/example/oms/profile/CreatePathProfile.java, oms-core/src/test/java/org/example/oms/profile/CreatePathProfileTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.profile.CreatePathProfileTest'` passes
- [x] **T-4** Add failing `CreatePathProfileTest` cases (`namesShortestPrefixReachingHalfTheMedian`, `fallsBackToMeansWhenMediansFallShort`, `growthWhenRatioAtLeastTwoAndDeltaAtLeastOneMs`), then add the AC-3 verdict and `compare(c1, c8)` (AC-3)
  - files: oms-core/src/test/java/org/example/oms/profile/CreatePathProfile.java, oms-core/src/test/java/org/example/oms/profile/CreatePathProfileTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.profile.CreatePathProfileTest'` passes
- [x] **T-5** Write `TempoClientTest#splitsWindowWhenSearchHitsLimit` (and a case for the auth header and the trace fetch) against a JDK `HttpServer` stub, failing, then add `TempoClient` (search with TraceQL, start, end, limit; window split; de-duplication; `/api/v2/traces/{id}`; `OMS_PROFILE_TEMPO_URL`, `OMS_PROFILE_TEMPO_AUTH`) (AC-2)
  - files: oms-core/src/test/java/org/example/oms/profile/TempoClient.java, oms-core/src/test/java/org/example/oms/profile/TempoClientTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.profile.TempoClientTest'` passes
- [x] **T-6** Write `ProfileReportWriterTest` (`writesProvenanceQueryAndWindow`, `writesPerSpanTableAndUnattributed`, plus a JSON round trip) failing, then add `ProfileReportWriter` (Markdown and Jackson 3 JSON; profile and comparison reports) (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/profile/ProfileReportWriter.java, oms-core/src/test/java/org/example/oms/profile/ProfileReportWriterTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.profile.ProfileReportWriterTest'` passes, and `grep -rn "com.fasterxml.jackson.databind" oms-core/src/test/java/org/example/oms/profile/` finds nothing
- [x] **T-7** Add the gated runners `CreatePathProfileRunnerTest` (`OMS_PROFILE_LOAD_REPORT`) and `CreatePathComparisonRunnerTest` (`OMS_PROFILE_COMPARE`) (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/example/oms/profile/CreatePathProfileRunnerTest.java, oms-core/src/test/java/org/example/oms/profile/CreatePathComparisonRunnerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.profile.*'` passes with both runners skipped (no env set)
- [x] **T-8** Name the two new spans and timers in `infrastructure/observability.md` beside the pipeline and task spans (AC-4)
  - files: oms-knowledge-base/infrastructure/observability.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and the page names `oms.limits.account-lock` and `oms.limits.open-exposure`
- [x] **T-9** Unit-test build of the whole module, and confirm no existing metric or span name changed (AC-4)
  - files: none
  - verify: `cd oms-core && ./gradlew test` passes, and `git diff -- oms-core/src/main` touches only `PreTradeLimitService.java`, with additions only
- [x] **T-10** STOP: the requester reviews, commits and pushes T-1..T-9 to `main`. Agents do not commit; block the ticket and wait. Never measure an uncommitted tree (AC-1)
  - files: none
  - verify: after the requester confirms, `git fetch`, then `git status --porcelain` is empty and `git merge-base --is-ancestor HEAD origin/main` exits 0
- [x] **T-11** Measured runs on a quiet machine with a fresh stack, following the design procedure: `down -v`, `build --no-cache oms-core`, `up -d`, health and Tempo ready; warm-up `profile-warmup` (c=8, 500), then `profile-c8` (c=8, 500) and `profile-c1` (c=1, 200); wait 30 s (AC-1, AC-2, AC-4)
  - files: none (oms-core/build/load-reports/)
  - verify: three load reports exist, and `profile-c8` and `profile-c1` are valid (clean tree, on origin/main, images after the commit, 100% FILLED); one Tempo trace shows `limits account-lock` and `limits open-exposure` under `task ValidateOrderTask`
- [x] **T-12** Profile both runs and compare: `CreatePathProfileRunnerTest` for the c8 and c1 reports, then `CreatePathComparisonRunnerTest` (AC-1, AC-2, AC-3)
  - files: none (oms-core/build/profile-reports/)
  - verify: both profile reports cover at least 100 create traces, and the comparison report names the ≥ 50% spans with grows/flat
- [x] **T-13** Write `architecture/assessments/create-path-profile-<run date>.md` and its reports folder (the profile and comparison JSON), list it in the assessments index, and link it from the Recommendation of `load-baseline-2026-12-08.md` (AC-1, AC-2, AC-3, AC-5)
  - files: oms-knowledge-base/architecture/assessments/create-path-profile-<run date>.md, oms-knowledge-base/architecture/assessments/create-path-profile-<run date>-reports/, oms-knowledge-base/architecture/assessments/index.md, oms-knowledge-base/architecture/assessments/load-baseline-2026-12-08.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0; every page figure matches the committed JSON; the page sha passes `git merge-base --is-ancestor <sha> origin/main`
- [x] **T-14** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0116` exits 0

## Notes

- `OMS_LOAD_CONCURRENCY` support already exists in `LoadSuiteRunnerTest` (SPEC-0024), so no task
  changes the suite (design D3).
- T-10 is a human step. T-11 and T-12 need a quiet machine: no other session building or running
  containers, and no CI run in progress on this host.
- **T-1, as built.** `PreTradeLimitService` has two constructors instead of Lombok's: the
  `@Autowired` one takes the `ObservationRegistry`, and the former five-argument one stays and passes
  `ObservationRegistry.NOOP`. So `OrderRulesTest` and `PreTradeLimitRulesTest` stay as they are.
  Also added `PreTradeLimitServiceTest#openExposureSumFailureIsRecordedAndRethrown`.
- **T-6, as built.** The report records are their own files: `ProfileReport.java` and
  `ComparisonReport.java`, next to `ProfileReportWriter`. Also added
  `ProfileReportWriterTest#writesComparisonWithGrowth`.
- **T-5, as built.** Also added `TempoClientTest#refusesWhenOneSecondStillHitsTheLimit` and
  `#readsUrlAndAuthFromTheEnvironment`.
- **T-9, as built.** `git diff -- oms-core/src/main` touches only `PreTradeLimitService.java`: 47
  lines added, 5 removed. The 5 removed lines are:
  - `@RequiredArgsConstructor` and its import, replaced by the two constructors;
  - the three existing calls, now inside the observations: `findLockedByAccount`, `refresh` and
    `sumOpenExposure`.

  No metric or span name was removed or renamed. `cd oms-core && ./gradlew test`: 1112 tests,
  0 failures, 0 errors, 4 skipped. The skipped ones are the gated runners, both profile runners
  among them.
- **Pipeline dry run, 2026-12-09 (not evidence).**
  - What ran: `CreatePathProfileRunnerTest` on the running stack's Tempo, read-only, with SPEC-0101's
    `load-baseline-20261208-132124.json` (5000-run3) and the output in the session scratchpad.
  - It found and profiled 5000 create traces. The window split worked. The verdict named
    `task ValidateOrderTask` self time: median 83.79 ms of 98.63 ms, 85.0%. That run is from before
    the new spans existed.
  - The older 500-order runs had no traces left in Tempo. The runner refused them, as designed.
  - This only shows that the chain works. The measured runs are T-11 and T-12.
- **T-10.** The requester commits and pushes T-1..T-9: the SPEC-0116 files listed above, plus
  `oms-knowledge-base/infrastructure/observability.md`.
- **T-11, exact commands (as first planned; superseded, see "T-11, result").** Run from the repository root in Git Bash, on a quiet machine, after T-10.
  ```bash
  git fetch && git status --porcelain && git merge-base --is-ancestor HEAD origin/main && echo on-main
  docker compose down -v && docker compose build --no-cache oms-core && docker compose up -d
  # wait until both answer: oms-core UP, Tempo "ready"
  curl -s localhost:8090/actuator/health; curl -s localhost:3200/ready
  cd oms-core
  OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-warmup ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun
  OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-c8 ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun
  OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=200 OMS_LOAD_CONCURRENCY=1 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-c1 ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun
  ```
  Each run writes `build/load-reports/load-baseline-<UTC yyyyMMdd-HHmmss>.json`. Check that each
  report's Validity section says "Valid baseline run: …" and lists no reason against it. Then open one c8 trace in Tempo: `limits account-lock` and
  `limits open-exposure` must appear under `task ValidateOrderTask`.
- **T-12, exact commands.** Wait 30 s after the last run, then, from `oms-core`:
  ```bash
  OMS_PROFILE_LOAD_REPORT=build/load-reports/<profile-c8 .json> ./gradlew test --tests 'org.example.oms.profile.CreatePathProfileRunnerTest' --rerun
  OMS_PROFILE_LOAD_REPORT=build/load-reports/<profile-c1 .json> ./gradlew test --tests 'org.example.oms.profile.CreatePathProfileRunnerTest' --rerun
  OMS_PROFILE_COMPARE=build/profile-reports/create-path-profile-profile-c1-<ts>.json,build/profile-reports/create-path-profile-profile-c8-<ts>.json ./gradlew test --tests 'org.example.oms.profile.CreatePathComparisonRunnerTest' --rerun
  ```
  - Reports land in `build/profile-reports/`.
  - Set `OMS_PROFILE_TEMPO_URL` and `OMS_PROFILE_TEMPO_AUTH` only when `:3200` is not reachable.
  - A profile runner fails, writing nothing, with fewer than 100 create traces.
  - The comparison runner fails if the c1 profile is not given first.
- **T-11, result.** Measured by the requester at `ad2308a` (clean, on origin/main) on a fresh stack,
  2026-12-09.
  - Load reports, all with empty `invalidReasons`:
    - `load-baseline-20261209-144342.json`: `profile-warmup`, 500 orders, c=8;
    - `load-baseline-20261209-144409.json`: `profile-c8`, 500 orders, c=8, 11.25 s, 133.39 commands/s;
    - `load-baseline-20261209-144429.json`: `profile-c1`, 200 orders, c=1, 13.38 s.
  - Every profiled trace has `limits account-lock` and `limits open-exposure` under
    `task ValidateOrderTask`.
  - Two procedure problems, both recorded on the page:
    1. The planned command rebuilt only oms-core, and the suite marked the runs invalid, because
       the simulator image predated the commit. Both images were rebuilt.
    2. Both Dockerfiles COPY a prebuilt `build/libs/*-SNAPSHOT.jar`, and `docker compose build`
       does not run Gradle. The first runs that looked valid therefore ran 2026-12-06 jars without
       the new spans, and the provenance check passed them: it compares image time with commit
       time. They were discarded. The valid runs above followed `./gradlew bootJar` in
       `oms-core` and `oms-exchange-simulator`.
  - The procedure that worked:
    `./gradlew bootJar` in both modules, then `down -v`, then `build --no-cache` of oms-core and
    the exchange simulator, then `up -d`.
- **T-12, result**, after the review fixes below. The profiles and the comparison were regenerated
  read-only from the same Tempo traces once the in-run filter was in.
  - Profiles: `create-path-profile-profile-c8-20261209-144409.json` and
    `create-path-profile-profile-c1-20261209-144429.json`.
    - c8: 511 traces found, 11 dropped, 500 creates profiled.
    - c1: 200 found, 200 profiled.
  - Comparison: `create-path-comparison-20261209-150840.json`. It replaces the first pass,
    `…-144546`, which was made over 511 traces.
  - c8: the median create is 137.26 ms. AC-3 names only `limits account-lock`, with a median self
    time of 107.35 ms (78.2%).
  - c1: the median create is 58.92 ms. AC-3 names the self time of `secured request`, 48.75 ms
    (82.7%). Of that, 42.57 ms falls before the processor and 5.92 ms after it.
  - Growth of `limits account-lock`: from 0.74 to 107.35 ms, ratio 145.63, **grows**.
  - The 11 extra traces of the first pass were the first 11 creates of `profile-c1`.
    - Why they got in: the c8 search window's +10 s slack ended at 14:44:30.3Z, and `profile-c1`
      started at 14:44:29.3Z.
    - Checked against the trace start times in Tempo before the fix.
    - The filter now drops them.
- **T-13, result.**
  - Written:
    - `architecture/assessments/create-path-profile-2026-12-09.md`;
    - `create-path-profile-2026-12-09-reports/`: the three load reports, the two regenerated
      profiles and the regenerated comparison, with no local paths.
  - The assessments index has an entry for the page.
  - The Recommendation of `load-baseline-2026-12-08.md` gets:
    - the link to the new page;
    - a dated correction on the stale 2026-12-06 jars. Its numbers are not changed.
  - okf-check: 0 errors.
  - `git merge-base --is-ancestor ad2308a origin/main` exits 0.
- **Review fixes (2026-12-09)**, after the independent review found NOT MET:
  1. **The c1 time was placed wrongly.** The 48.75 ms of `secured request` self time is mostly
     *before* the processor, not after the pipeline.
     - The profiler now reports, per create, the gap before the processor and the gap after it:
       - `CreatePathProfile.ProcessorGaps`;
       - the "Around the processor" section of the report;
       - test `CreatePathProfileTest#reportsTheGapsBeforeAndAfterTheProcessor`;
       - test `ProfileReportWriterTest#writesTheGapsAroundTheProcessor`.
     - Results, median and p99:

       | | before the processor | after the processor |
       |---|---|---|
       | c1 | 42.57 / 47.95 ms | 5.92 / 15.31 ms |
       | c8 | 1.64 / 43.72 ms | 8.84 / 22.03 ms |

     - The page now places that time before `receivedTime`, during request intake and binding, and
       labels the cause unproven.
     - Recommendation 2 now targets the intake. The dispatch and commit span is kept only for the
       6–9 ms after the processor.
  2. **AC-2.** The page has the full per-path tables for c8 and c1: median and p99 of duration and
     self time, generated from the JSON. The reports are Markdown links.
  3. **In-run filter.** `CreatePathProfile.startingWithin`, used by `CreatePathProfileRunnerTest`.
     - It keeps the creates whose entry span starts within [startedAt, startedAt + duration]. The
       slack is for the search only.
     - `ProfileReport.outsideRun` counts the traces it drops.
     - Test: `CreatePathProfileTest#keepsOnlyCreatesStartingWithinTheRun`.
  4. **Refresh inside the lock observation.** `PreTradeLimitServiceTest#openExposureRecordsLockAndSumObservations`
     records `refresh` with `doAnswer`. It asserts the order: lock read, refresh, then the stop of
     the account-lock observation.
  5. **The design's procedure is stale.** Its measurement steps have no `bootJar` and no simulator
     rebuild. design.md is left unchanged; the requester records the deviation in verification.md.
     The procedure as actually run is below.
- **Measurement procedure as actually run** (2026-12-09, at `ad2308a`, clean and on origin/main):
  ```bash
  (cd oms-core && ./gradlew bootJar) && (cd oms-exchange-simulator && ./gradlew bootJar)
  docker compose down -v
  docker compose build --no-cache oms-core exchange-simulator   # both images, from the fresh jars
  docker compose up -d   # then wait: oms-core /actuator/health UP, curl localhost:3200/ready = ready
  cd oms-core
  OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-warmup ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun
  OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-c8 ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun
  OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=200 OMS_LOAD_CONCURRENCY=1 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-c1 ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun
  # wait 30 s, then profile each run and compare (the T-12 commands above)
  ```
  - The simulator's compose service is `exchange-simulator` (`docker-compose.yml`).
- **Follow-ups (on the page):**
  - shorten or remove the account-row lock hold (tuning ticket);
  - find the ~43 ms intake delay at c1: a span from `secured request` to the controller, or a check
    of the load client's HTTP settings;
  - a span around dispatch and commit, for the 6–9 ms after the processor;
  - provenance checks the jar's build-info git SHA, or the image build runs Gradle.
