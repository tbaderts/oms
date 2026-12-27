# Design — SPEC-0116: Profile the order create path

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**What the create path traces today.** Compose runs every Spring service with
`OTLP_EXPORT_ENABLED=true` and `TRACING_SAMPLING_PROBABILITY=1.0` (`docker-compose.yml`, the shared
telemetry block). oms-core's own default is 0.1 (`oms-core/src/main/resources/application.yml`,
`management.tracing.sampling.probability`). So every create is traced in the compose stack. Alloy
forwards the traces to Tempo, whose HTTP API is on `localhost:3200`.

**A pilot trace** from the SPEC-0101 5000-order runs (Tempo `/api/v2/traces/3bfb51b324258db4ca240faf5af9d`)
shows the tree of one create, with durations in ms:

```
http post /api/command/execute                         88.65   (SERVER, the entry span)
  security filterchain before                           0.60
    authenticate bearertoken                            0.29
    authorize request                                   0.03
  secured request                                      87.81
    OrderCreateCommandProcessor#process                80.49
      pipeline OrderCreationPipeline                   80.32
        task CheckExpectedVersionTask                   0.02
        task ValidateOrderTask                         75.79
          http get   (CLIENT, price service)            1.12
            http get /api/market-data/quotes/{symbol}   0.40   (oms-price-service)
        task AssignOrderIdTask … SetOrderStateTask      0.20
        task PersistOrderTask                           1.79
        task PublishOrderEventTask                      2.45
  security filterchain after                            0.09
```

So most of the time is the **self time of `task ValidateOrderTask`**: time inside the task that no
child span covers, here about 74.7 ms of 75.8 ms. That is one trace and a hypothesis, not the
finding. The candidates inside it are:
- `PreTradeLimitService.openExposure(account)`
  (`oms-core/src/main/java/org/example/oms/service/limits/PreTradeLimitService.java`). It takes
  `SELECT … FOR UPDATE` on the account's `account_limit` row, held until the transaction commits,
  and then runs `OrderRepository.sumOpenExposure`. All load-suite orders use one account,
  `load-account`, so concurrent creates queue on that lock.
- The validation rules themselves (`OrderRules`) and their other reads: reference data and
  `limitsFor`.

None of them has a span. The `secured request` span minus the processor span (about 7 ms) covers
the controller, `CommandDispatcher.dispatch` (its `@Transactional` commit, which releases the lock)
and the command log. That time has no span either.

**What `oms_order_oms_processing_time` measures.** It runs from `receivedTime`, taken in
`CommandController.executeCommand`, to `OrderSlaRecorder.stampReleased` in `SetOrderStateTask`. It
therefore covers validation but not persist, publish or commit.

**Closest example.** SPEC-0101, the load suite with a separate gated summary runner over its JSON
reports (`oms-core/src/test/java/org/example/oms/load/`). It shows the pure-function analysis with
unit tests, the gated runner, the provenance capture and the JSON sidecar. For spans, the closest
example is the programmatic `Observation` in `TaskOrchestrator` (SPEC-0082).

**Knowledge base read:**
- `architecture/assessments/load-baseline-2026-12-08.md`, the finding this ticket follows up;
- `architecture/context/exchange-simulator.md` §8;
- `infrastructure/observability.md`, on the traces, Tempo and the span names;
- `specs/policies/architecture-policies.md` and `specs/project.md`.

## Approach

Measure, then explain. No behaviour changes.

1. **Two additive observations** close the one gap the pilot trace shows (decision D2), inside
   `PreTradeLimitService.openExposure`:
   - `oms.limits.account-lock` around `accountLimitRepository.findLockedByAccount` plus the
     `refresh`. Its duration is the wait for the row lock plus the read.
   - `oms.limits.open-exposure` around `orderRepository.sumOpenExposure`.

   They become the spans `limits account-lock` and `limits open-exposure` under
   `task ValidateOrderTask`, and Micrometer timers with the same names. Nothing else in production
   code changes.
2. **Drive the load with the existing suite.** `LoadSuiteRunnerTest` runs unchanged, with the
   SPEC-0101 shape: MARKET BUY AAPL 100, `load-account`, `XSIM`, 1 fill slice, and
   `OMS_LOAD_RETENTION=false`. The concurrency comes from its existing `OMS_LOAD_CONCURRENCY`
   setting (D3). Each run's `.json` report gives the time window and the provenance.
3. **Pull the traces from Tempo** (D1). A gated runner reads one run's `.json` report and searches
   Tempo for that run's create traces. It fetches each trace, builds the span tree, and writes a
   profile report, `.md` and `.json`, into `build/profile-reports/`.
4. **The assessment page** is written from two profile reports: concurrency 8 and concurrency 1.

```mermaid
sequenceDiagram
    participant L as LoadSuiteRunnerTest (c=1 or 8)
    participant C as oms-core :8090
    participant T as Tempo :3200
    participant P as CreatePathProfileRunnerTest
    L->>C: N creates, polls to terminal
    C-->>T: spans over OTLP via Alloy (sampling 1.0)
    L->>L: load-baseline-<ts>.json (window, provenance)
    P->>T: GET /api/search?q=<TraceQL>&start&end&limit
    P->>T: GET /api/v2/traces/{id}, for each trace
    P->>P: SpanTree, CreatePathProfile (per-span stats, unattributed, verdict)
    P->>P: create-path-profile-<label>-<ts>.md + .json
```

### Classes (test scope `oms-core/src/test/java/org/example/oms/profile/`, unless noted)

| Class | New / changed | Responsibility |
|---|---|---|
| `PreTradeLimitService` (main, `service/limits`) | changed | Takes an `ObservationRegistry` through the constructor (Lombok `@RequiredArgsConstructor`, one new final field). `openExposure` wraps the lock read and the sum in `Observation.createNotStarted("oms.limits.account-lock" / "oms.limits.open-exposure", registry).contextualName("limits account-lock" / "limits open-exposure").observe(...)`, so the span names are fixed, as `TaskOrchestrator` sets `pipeline <name>`. No account id is tagged (high cardinality). The return value and exceptions are unchanged. |
| `SpanTree` | new | Parses Tempo's OTLP-JSON trace (`/api/v2/traces/{id}`: `trace.resourceSpans[].scopeSpans[].spans[]`, also accepting the `batches` / `instrumentationLibrarySpans` spelling). Builds nodes `{spanId, parentSpanId, name, service, kind, startNanos, endNanos, children}` and finds the entry span. It is the oms-core SERVER span named `http post /api/command/execute` that has a descendant named `pipeline OrderCreationPipeline`. |
| `CreatePathProfile` | new | Pure functions over a list of `SpanTree`s (D4, D5): per span path, the median and p99 of duration and of self time, with the number of traces it appears in; the entry span's duration and its unattributed time; the AC-3 verdict; and `compare(c1, c8)` for growth. |
| `TempoClient` | new | `search(traceQl, Instant start, Instant end, int limit)` gives a list of trace ids; `trace(id)` gives the JSON. It uses `java.net.http`, the base URL from `OMS_PROFILE_TEMPO_URL` (default `http://localhost:3200`), and an optional `OMS_PROFILE_TEMPO_AUTH` header value for the Grafana proxy (D1). If a search returns exactly `limit` ids, it splits the window in half and searches each half until every window returns fewer than `limit`. Ids are de-duplicated. |
| `ProfileReportWriter` | new | Writes `create-path-profile-<label>-<ts>.md` and `.json` (Jackson 3 `JsonMapper`): the provenance of the load run, the TraceQL query and the window, the trace count, the per-span table, the unattributed row and the verdict. |
| `CreatePathProfileRunnerTest` | new, gated | Runs with `OMS_PROFILE_LOAD_REPORT=<path of the load run's .json>`. It reads the run's `startedAt`, `duration`, `concurrency`, `label` and `provenance` with `LoadReportWriter.read`. It searches Tempo over `[startedAt − 2 s, startedAt + duration + 10 s]` (Alloy batching), fetches each trace and keeps the creates. It fails if fewer than 100 are found (AC-2), then writes the report. |
| `CreatePathComparisonRunnerTest` | new, gated | Runs with `OMS_PROFILE_COMPARE=<c1 profile .json>,<c8 profile .json>`. It writes `create-path-comparison-<ts>.md` and `.json`, with growth per span from concurrency 1 to 8 (AC-3). |

### Unattributed time and self time (D4)

For a span S whose direct children are C1..Cn:
- **Child cover:** the length of the union of the children's intervals `[start, end]`, each clipped
  to S's interval. A union, so that overlapping children, such as the concurrent spans of an async
  call, are counted once.
- **Self time:** S's duration minus that cover.
- **Unattributed (AC-2):** the entry span's self time. It is the time at the top of the create that
  no child span covers.

Self times are computed down the whole tree, so the self times of all of a create's spans add up to
its entry span's duration exactly. That makes "share of the create" meaningful.

### Aggregation and statistics

- **Span path.** Spans are keyed by path, the names from the entry span down, joined by ` > `. For
  example: `http post /api/command/execute > secured request > OrderCreateCommandProcessor#process > pipeline OrderCreationPipeline > task ValidateOrderTask`.
  Several spans with the same path in one trace are summed for that trace.
- **Trace count.** Each path reports in how many traces it appears. Its statistics are over the
  traces where it appears.
- **Percentiles.** Median and p99 use the nearest-rank method on the per-trace values (the
  `ceil(q × n)`-th smallest). It is reproducible and needs no interpolation. Values are reported in
  ms with 2 decimals.
- **Other services.** Spans of other services, such as `oms-price-service`, stay in the tree under
  their oms-core client span. Their path includes the service.

### AC-3 verdict

Over the concurrency-8 profile:
- **Ranking.** Paths are ranked by median self time, descending, and the entry span's own self time
  (unattributed) competes as a path.
- **Dominant spans.** The verdict names the shortest prefix of that ranking whose summed median
  self times reach at least 50% of the median entry-span duration.
- **Medians are not additive.** If summing every path still falls short of 50%, the verdict says so
  and falls back to mean self times, which are additive. It names the fallback.

The comparison runner then gives, for each named path, the median self time at concurrency 1 and 8,
their ratio and their difference. It says **grows** when the ratio is at least 2 and the difference
at least 1 ms, otherwise **flat**. Growth means contention between concurrent creates; flat means
per-create work.

### Measurement procedure (written into the page's "How it was measured")

Prerequisite: the observation change and the profile classes are committed and pushed to `main`,
so the tree is clean and on `origin/main`. Agents do not commit, so this is a stop in the plan. The
machine must be quiet (D6).

1. `git fetch`, then `git status` shows a clean tree on `origin/main`.
2. `docker compose down -v && docker compose build --no-cache oms-core && docker compose up -d`. Wait
   until oms-core's `/actuator/health` is `UP`, and until `curl localhost:3200/ready` answers
   `ready`.
3. Warm up with `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=profile-warmup`.
   The run is discarded.
4. At concurrency 8: the same settings, with `OMS_LOAD_ORDERS=500` and
   `OMS_LOAD_RUN_LABEL=profile-c8`.
5. At concurrency 1: `OMS_LOAD_CONCURRENCY=1`, `OMS_LOAD_ORDERS=200` and
   `OMS_LOAD_RUN_LABEL=profile-c1`. That gives 200 traces, over AC-2's 100, in a shorter run.
6. Wait 30 s for Alloy and Tempo to flush. Then run
   `OMS_PROFILE_LOAD_REPORT=<c8 .json> ./gradlew test --tests 'org.example.oms.profile.CreatePathProfileRunnerTest' --rerun`,
   and the same for c1.
7. `OMS_PROFILE_COMPARE=<c1 profile .json>,<c8 profile .json> ./gradlew test --tests 'org.example.oms.profile.CreatePathComparisonRunnerTest' --rerun`.

Each load run's own validity verdict (SPEC-0101) must be valid: clean tree, images after the commit,
100% FILLED. A run that is invalid is rerun, as in SPEC-0101.

### Mapping the proposal's What-Changes bullets

| Proposal bullet | Where |
|---|---|
| Assessment page breaking down where one create spends its time, from Tempo spans | `oms-knowledge-base/architecture/assessments/create-path-profile-<run date>.md`, written from the profile and comparison reports |
| Smallest additive span or timer where a step has no span | `oms.limits.account-lock` and `oms.limits.open-exposure` in `PreTradeLimitService` (D2) |
| No breaking change, no API, Avro or table change | Only the two observations change main code; everything else is test scope |

## Contract Changes

None. No OpenAPI or Avro change. The runners only read Tempo's HTTP API and the load suite's
existing calls.

## Data & Persistence

None. No entity, table or changelog. The observations wrap the existing queries and do not change
them, their order or their locking.

## Events & Messaging

None. No event, outbox row or topic.

## Domain, State & Orchestration

None. No state transition, task, validation rule or error response changes.
`PreTradeLimitService.openExposure` keeps its signature, return value and exceptions. An exception
inside the observed block is recorded on the observation and rethrown unchanged.

## Alternatives & Decisions

- **D1 — Pull the traces with the Tempo HTTP API, directly on `:3200`.**
  - Chosen: `GET /api/search?q=<TraceQL>&start=<s>&end=<s>&limit=<n>` for ids, then
    `GET /api/v2/traces/{id}` for each trace. Both work without auth on the compose stack, as
    checked on 2026-12-09.
  - The TraceQL query is
    `{ resource.service.name = "oms-core" && name = "http post /api/command/execute" } >> { name = "pipeline OrderCreationPipeline" }`.
    The `>>` (descendant) operator excludes the stack's other commands, such as closes and venue
    commands. `SpanTree` checks the same condition again, so the analysis does not depend on query
    semantics.
  - Grafana's datasource proxy works too: base URL
    `http://localhost:3000/api/datasources/proxy/uid/oms-tempo`, with
    `OMS_PROFILE_TEMPO_AUTH="Basic <admin:password base64>"` from the environment. The same client
    takes it, for a stack where `:3200` is not published.
  - Rejected: the Grafana MCP. It may be down, its `search_tempo_traces` returns nothing (CLAUDE.md),
    and a profile must be reproducible from a shell.
  - Rejected: reading `oms_pipeline_*` and `oms_task_*` timer percentiles from Mimir. They are
    pre-aggregated per pipeline or task, so they can compute neither self time nor the time no span
    covers, which AC-2 needs.
- **D2 — Add two observations in `openExposure`, and nothing else.**
  - The pilot trace puts about 98% of `task ValidateOrderTask` in its self time. The price service
    call already has a client span.
  - The only steps in that task that can wait on another create are the `FOR UPDATE` lock and the
    exposure sum. Without spans for them, AC-3 could only name `task ValidateOrderTask`, which does
    not say what to tune.
  - Two observations separate the lock wait from the sum. The rest of the rules' work stays as the
    task's self time.
  - Rejected: a span per validation rule. It is more code, and the rules other than the lock and
    sum are pure in-memory checks plus cached reads.
  - Rejected: JDBC-level tracing (datasource-micrometer). It is a new dependency for every query,
    against P-17.
  - Not added: a span for `CommandDispatcher.dispatch` and its commit. If the entry span's
    unattributed time is large, the page reports it as unattributed and names what it covers
    (controller, dispatch, commit, command log), as the proposal allows. Any further span is left to
    the tuning ticket.
- **D3 — Reuse the load suite for the load, unchanged.** `OMS_LOAD_CONCURRENCY=8` and `=1` drive the
  two profiles. Its `.json` report gives the window and the provenance for AC-1.
  - Rejected: a separate driver. It would duplicate the suite's create body, tokens and validity
    checks.
- **D4 — Self time from the union of child intervals.** It is exact and additive, so the share of
  a create is well defined, and it handles overlapping children.
  - Rejected: duration minus the plain sum of children. It goes negative when children overlap.
- **D5 — Nearest-rank percentiles over per-trace values.** Reproducible from the committed JSON.
  - Rejected: histogram-bucket interpolation, as in `PrometheusSnapshot`. Spans give exact values,
    so there are no buckets.
- **D6 — Quiet machine, and a fresh stack for the measured runs.** As in SPEC-0101: no other session
  building or running containers, and `down -v` before the warm-up.
  - Profiles at concurrency 1 and 8 come from the same stack, warm-up first, so the two are
    comparable.
  - The Tempo search window is taken from each run's own report, so traces from other runs on the
    stack are excluded. The `>>` query also excludes other traffic.
- **Build changes:** none. `kafka-clients`, Jackson 3 and `java.net.http` are already available. No
  dependency is added; the observation test uses `ObservationRegistry.create()` with a recording
  handler instead of `micrometer-observation-test`.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Tempo search caps the result count, so traces are missing | `TempoClient` splits the window while a search returns exactly `limit`. The runner states the found count and refuses fewer than 100 (AC-2). |
| Alloy or Tempo has not flushed all spans when the runner reads them | Wait 30 s after the load run (procedure step 6). A trace without its entry span or pipeline span is skipped and counted as "incomplete" in the report. |
| Sampling below 1.0 on a host-native run | The procedure uses the compose stack (sampling 1.0). The runner reports found / orders; under 90% is stated on the page. |
| The observations change the timing they measure | Two `Observation` start/stop pairs per create, microseconds against tens of ms. The page states it. |
| The lock wait is dominated by the single test account, so it is not representative of many accounts | Out of scope to change the shape. The page states that every order uses `load-account`, and the concurrency-1 profile separates contention from per-create work (AC-3). |
| Medians of self time do not add up to 50% | Fall back to means (additive) and say so (AC-3 verdict). |
| The measured build is uncommitted | Provenance from the load report. An invalid run is rerun, and the plan stops for the commit before measuring. |

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + page review | `ProfileReportWriterTest#writesProvenanceQueryAndWindow` | The profile report carries the load run's provenance (40-char sha, clean, on origin/main), the exact TraceQL query, the window and the Tempo base URL. On the page: the sha is checked with `git merge-base --is-ancestor <sha> origin/main`. |
| AC-2 | unit | `SpanTreeTest#parsesTempoOtlpJson`, `SpanTreeTest#findsCreateEntrySpanAndSkipsOtherCommands`, `CreatePathProfileTest#medianAndP99PerSpanPathNearestRank`, `CreatePathProfileTest#selfTimeUsesUnionOfOverlappingChildren`, `CreatePathProfileTest#selfTimesSumToEntryDuration`, `CreatePathProfileTest#refusesFewerThan100Traces`, `TempoClientTest#splitsWindowWhenSearchHitsLimit`, `ProfileReportWriterTest#writesPerSpanTableAndUnattributed` | Parsing of a recorded fixture trace (the pilot trace, saved as a test resource), entry-span selection, per-path median and p99, unattributed equal to entry minus the union of its children, additivity, the 100-trace floor, and search paging (the HTTP layer is stubbed with a JDK `HttpServer`). |
| AC-3 | unit | `CreatePathProfileTest#namesShortestPrefixReachingHalfTheMedian`, `CreatePathProfileTest#fallsBackToMeansWhenMediansFallShort`, `CreatePathProfileTest#growthWhenRatioAtLeastTwoAndDeltaAtLeastOneMs` | The ≥ 50% rule, its fallback, and the grows/flat rule between concurrency 1 and 8. |
| AC-4 | unit + build + dry run | `PreTradeLimitServiceTest#openExposureRecordsLockAndSumObservations` (new case in the existing class), `PreTradeLimitServiceTest` (existing cases), `cd oms-core && ./gradlew check` | Both observations are started and stopped with the names `oms.limits.account-lock` and `oms.limits.open-exposure`, around the right calls and in order. An exception in the sum is recorded and rethrown. Existing tests are unchanged. In the dry run, the spans `limits account-lock` and `limits open-exposure` appear under `task ValidateOrderTask` in a Tempo trace, and `git diff` shows no existing metric or span name changed. |
| AC-5 | doc check | `node tools/okf-check/okf-check.mjs oms-knowledge-base` (exit 0) + review | The index lists the new page, and `load-baseline-2026-12-08.md` links to it from its Recommendation. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched. |
| P-02 | Specification before code, generated models only | n/a | No API or message change. |
| P-03 | Never edit generated code | n/a | Nothing generated touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change. |
| P-05 | Every state change is recorded in the event log | n/a | No state-change code; the observations wrap reads. |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka code; the profile runners read Tempo only. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | comply | The lock, its order (lock, then refresh, then sum) and its scope (until commit) are unchanged. The observations only time them. |
| P-09 | Commands and queries stay separate | comply | The load is the existing suite (command API and query API). The profile runners read Tempo, not oms-core. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition or task change. |
| P-11 | Layering and conventions | comply | The observation lives in the service that owns the lock (`service/limits`), as `TaskOrchestrator` does with programmatic observations. Test classes sit in `org.example.oms.profile`, beside `load`. |
| P-12 | Jackson 3 only | comply | The trace JSON and the reports use `tools.jackson.databind.json.JsonMapper`. |
| P-13 | Errors and validation follow the framework specs | n/a | No error path changes; exceptions propagate unchanged. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Unit tests first for every computation behind AC-1..AC-3 and for the observations (AC-4). AC-5 by okf-check. The page's numbers come from the committed report JSON. |
| P-15 | Observability | comply | Two new Micrometer observations (span and timer) on the create flow's lock and exposure read, named in the `oms.` namespace like the existing ones. No logging change. |
| P-16 | Security | comply | The Tempo auth header for the Grafana proxy comes only from an env var and is never written to a report. Tokens for the load run are handled by the suite as before. |
| P-17 | Simplicity and dependencies | comply | Two observations and test-scope analysis. No new dependency (D2, Build changes). No tuning. |
| P-18 | Modules build standalone | comply | Only oms-core changes, and `cd oms-core && ./gradlew check` must pass. |
| P-19 | Documentation follows behaviour | comply | The new spans are named in `infrastructure/observability.md`, and the new page and the link from the 2026-12-08 baseline are added (below). |

## Knowledge Base Updates

- **New** `oms-knowledge-base/architecture/assessments/create-path-profile-<run date>.md`
  (`type: Assessment`, `point_in_time: true`). It holds the run configuration and provenance, the
  TraceQL query, the per-span tables at concurrency 8 and 1, the unattributed time, the finding
  with its rule (AC-3), the comparison, a recommendation (no ticket created) and how it was
  measured.
- **New** folder `create-path-profile-<run date>-reports/` with the two profile `.json` files and
  the comparison `.json`, as the page's link targets (okf-check parses only `.md`).
- `architecture/assessments/index.md`: list the new page.
- `architecture/assessments/load-baseline-2026-12-08.md`: its Recommendation links the new page.
- `infrastructure/observability.md`: name the two new spans and timers, `oms.limits.account-lock`
  and `oms.limits.open-exposure`, beside the pipeline and task spans.
