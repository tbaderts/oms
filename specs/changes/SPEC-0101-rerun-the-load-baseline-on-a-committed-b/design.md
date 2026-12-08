# Design — SPEC-0101: Rerun the load baseline on a committed build

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**The load suite today** (SPEC-0024, SPEC-0047, SPEC-0052) is test-scope code in
`oms-core/src/test/java/org/example/oms/load/`:

- `LoadSuiteRunnerTest#runsScriptedFlowAndWritesReport` is gated by `OMS_LOAD_SUITE=true` and runs
  against the root compose stack. It scrapes oms-core's `/actuator/prometheus` before and after
  (`PrometheusSnapshot`), submits `OMS_LOAD_ORDERS` MARKET BUY AAPL 100 orders for account
  `load-account`, venue `XSIM`, with `OMS_LOAD_CONCURRENCY` creates in flight. It polls
  `GET /api/query/orders/{id}` until each is terminal and reads the WAL position over JDBC. It
  writes a Markdown report through `LoadReportWriter` into `build/load-reports/load-baseline-<ts>.md`.
  Then `measureRetention` closes every order (`OrderCloseCmd`) and writes `retention-<ts>.txt`.
- `create()` throws on any answer other than `201`, so a refused create aborts the run with no
  report.
- `LoadReport` is a record: config, duration, commands applied, WAL bytes, SLA-timer percentiles
  and final states. There is no provenance, no per-hop figure and no verdict on validity.

**The asynchronous leg and what each hop already exposes** (read on the live code):

| Hop | Input backlog | Processed count | Where |
|---|---|---|---|
| Outbox relay (oms-core) | gauge `oms_outbox_pending` (rows), `oms_outbox_oldest_age_seconds` | timer `oms.outbox.publish{topic,oms.aggregate_type}`, one observation per row sent: its `_count` series | `OutboxRelay` constructor, `MessagePublisher.PUBLISH_OBSERVATION` |
| Exchange simulator | none exported: consumer group `exchange-simulator` on topic `oms_orders` | counters `simulator_orders_received_total`, `simulator_acks_total`, `simulator_executions_total` on `http://localhost:8094/actuator/prometheus` | `SimulatorMetrics`, simulator `application.yml` (`management…include: health,info,prometheus,metrics`) |
| Command consumer (oms-core) | none exported: consumer group `orders-group` on topic `commands` | counter `oms_commands_consumed_total{type,outcome}` | `CommandListener.COMMANDS_CONSUMED` |

So every hop already has a processed-count metric. The two consumer backlogs exist only in Kafka
(committed offset vs. log-end offset). The broker is reachable from the host on `localhost:9092`
(`PLAINTEXT_HOST` listener in `docker-compose.yml`). `kafka-clients` is already on oms-core's test
classpath through `spring-boot-starter-kafka`.

**Closest example.** The suite itself: this ticket extends `LoadSuiteRunnerTest`, `LoadReport`,
`LoadReportWriter` and `PrometheusSnapshot` in the way SPEC-0047 added WAL bytes. That was a
probe in the runner, a nullable field on the record, a report section and a unit test in
`LoadReportWriterTest`.

**Knowledge base read:** `architecture/assessments/load-baseline-2026-11-08.md` (the page this
supersedes, its comparison rules and variance note), `architecture/assessments/index.md`,
`architecture/context/exchange-simulator.md` §7–§8, `tools/mission-control.md` (relation to the
suite), `specs/policies/architecture-policies.md`, `specs/project.md`.

**Assumptions about earlier tickets.** This ticket runs last (batch brief). Its suite changes are
made against the code as it will be after those tickets:

- **A1 — SPEC-0097/0098 (tokens).** They update the suite so that it sends a bearer token. That
  means a token with `oms-client` (or the role that may send `OrderCreateCmd`/`OrderCloseCmd`) on
  `/api/command/execute` and `/api/query/**`, and an `oms-ops` token on oms-core's
  `/actuator/prometheus`. The tokens come from env vars or from the dev identity provider. The
  simulator's actuator (8094) stays open: 0098 covers both oms-core instances only. If the suite
  does not send tokens by then, this ticket adds test-scope env vars
  `OMS_LOAD_TOKEN` and `OMS_LOAD_OPS_TOKEN`, sent as `Authorization: Bearer …` on the respective
  calls, and nothing else. The proposal's rule applies: no security is weakened for the run.
- **A2 — SPEC-0105 (query entitlements).** The suite's user is entitled to read `load-account`'s
  orders. Otherwise the poll sees `403`/`404`, and the run times out and is invalid by AC-3.
- **A3 — SPEC-0102/0103 (reference data, limits).** AAPL/`US0378331005`, venue `XSIM` and
  account `load-account` are in the seed data. `load-account` has a limit row that admits the
  whole 5000-order burst: open exposure ≥ 5000 × 100 × the AAPL check price, roughly 85–100 M USD.
  The run does not change those rows. It records them on the page, read with `psql` from the
  limits table that 0103 names.
- **A4 — SPEC-0104 (calendar).** 0104 models only expire times, not trading-hours enforcement (its
  out-of-scope list). A MARKET DAY order filled at once with `SIMULATOR_FILL_DELAY=0ms` is never
  expired in a run, so no session override is needed. If 0104's design adds an override or a 24h
  test venue after all, the run uses it and the page records it.
- **A5 — SPEC-0106/0107/0108.** They keep the metric names and tags in the table above, since
  SPEC-0100's alerts also read them. If one is renamed, the suite reads the new name. AC-8 forbids
  renaming them here, not there.

## Approach

The suite gains four things, all in oms-core test scope:

1. A sampler of the three hops' backlogs during the run.
2. Before/after counter deltas for the three hops' processed counts.
3. Build provenance.
4. A validity verdict.

A small summary step turns the three measured runs of one order count into medians, spreads and a
limiting-hop verdict by a fixed rule. The operator then runs the procedure below on a committed
build, and the result is written up as the new assessment page. No production code changes; see
the AC-8 decision.

```mermaid
sequenceDiagram
    participant S as LoadSuiteRunnerTest
    participant H as HopSampler (every 500 ms)
    participant C as oms-core :8090
    participant X as simulator :8094
    participant K as Kafka AdminClient :9092
    S->>S: Provenance.capture() (git, docker)
    S->>H: start; waits for idle (all backlogs 0)
    S->>C: scrape before; S->>X: scrape before
    S->>C: N creates (8 in flight)
    loop until all terminal
      H->>C: scrape oms_outbox_pending, oldest_age
      H->>K: lag(exchange-simulator, oms_orders), lag(orders-group, commands)
      S->>C: GET /api/query/orders/{id}
    end
    S->>H: stop (final sample = end backlog)
    S->>C: scrape after; S->>X: scrape after
    S->>S: HopFigures ×3, LimitingHopRule, validity
    S->>S: LoadReportWriter: .md + .json
```

### Classes (all `oms-core/src/test/java/org/example/oms/load/`)

| Class | New / changed | Responsibility |
|---|---|---|
| `HopSampler` | new | Takes a `HopSample(Instant at, Long outboxPending, Double outboxOldestAgeSeconds, Long ordersLag, Long commandsLag)` on a single-thread `ScheduledExecutorService` every `OMS_LOAD_SAMPLE_MS` (default 500). Sources are injected as `Supplier`s, so it is unit-testable without a stack. `awaitIdle(Duration)` polls until all three backlogs are 0, with a 60 s default. `stop()` takes a last sample and returns the list. A source that fails gives `null` for that field, not an exception. |
| `KafkaLag` | new | Wraps a Kafka `Admin` (`kafka-clients`, already on the classpath). `lag(group, topic)` = Σ over the topic's partitions of (log-end offset from `listOffsets(OffsetSpec.latest())` − committed offset from `listConsumerGroupOffsets(group)`). A partition with no committed offset counts its whole log-end offset. `AutoCloseable`. |
| `HopFigures` | new record | `hop` (`OUTBOX_RELAY`, `EXCHANGE_SIMULATOR`, `COMMAND_CONSUMER`), `processed` (long), `ratePerSecond`, `peakBacklog`, `endBacklog`, `rateSource`, `backlogSource`. The sources are strings naming the metric or command, for AC-4. Factory `of(hop, processedDelta, duration, samples, backlogField, …)` computes the peak (max over samples) and the end (last sample). |
| `LimitingHopRule` | new | `Verdict decide(List<HopFigures> upstreamToDownstream)`. The rule is described below. Returns `Verdict(hop or null, String reasoning)`. |
| `Provenance` | new record + `capture()` | Runs `git` and `docker` through `ProcessBuilder` with a 10 s timeout each; any failure gives `null`, shown as `n/a` (see table below). |
| `LoadReport` | changed | New components: `String label`, `Provenance provenance`, `List<HopFigures> hops`, `LimitingHopRule.Verdict limitingHop`, `Map<String, Long> nonFilled` (state → count, refused creates as `REFUSED`), `Map<String, Long> nonFilledReasons` (`"<state>: <reason>"` → count), `List<String> invalidReasons`. New method `boolean valid()` = `invalidReasons.isEmpty()`. Existing components and methods keep their meaning. |
| `LoadReportWriter` | changed | Adds the sections Provenance, Validity, Asynchronous leg (per hop) and Limiting hop (this run) to the Markdown. `write` also writes `load-baseline-<ts>.json`, the `LoadReport` serialized with a Jackson 3 `JsonMapper` (P-12), next to the `.md`. |
| `PrometheusSnapshot` | changed | New `sumByPrefix(String namePrefix, String nameSuffix, Map<String,String> labels)`. The outbox timer's `_count` series is matched without hard-coding its base unit (`oms_outbox_publish_…_count`). Existing methods unchanged. |
| `LoadSuiteRunnerTest` | changed | Wires the above. It also scrapes `OMS_LOAD_SIMULATOR_URL` (default `http://localhost:8094`). `create()` records a non-201 answer as `REFUSED` with the problem `detail` (or `title`) as its reason instead of throwing. The poll keeps the terminal order's `rejectReason`/`text` as the reason for any state other than FILLED. `measureRetention` runs only when `OMS_LOAD_RETENTION` is not `false` (default `true`, today's behaviour). The existing assertions stay and run after the report is written. |
| `BaselineSummary` | new | Pure functions over a list of `LoadReport`s of one order count: the median and spread (max − min, and as % of the median) of throughput, commands applied, FILLED/submitted, p50/p95/p99 of `oms_order_oms_processing_time` and `oms_order_market_round_trip`, and per hop the rate, peak and end backlog. `LimitingHopRule` is applied to the median hop figures, and the per-run verdicts are listed. `compare(reference)` gives the AC-6 table: the 2026-11-08 reference is 79.25 commands/s and OMS-processing p99 24.12 ms (constants with a comment citing the page). It gives the change in %, and whether \|change\| exceeds the new runs' spread in %. It refuses (`IllegalArgumentException`) a report that is not `valid()`, or a set that is not exactly three runs of one order count. |
| `LoadBaselineSummaryRunnerTest` | new | Gated by `OMS_LOAD_SUMMARY` = comma-separated paths of the measured `.json` reports. It reads them, runs `BaselineSummary` and writes `build/load-reports/baseline-summary-<orders>-<ts>.md`, whose tables are copied onto the page. |

**Run label.** The new env var `OMS_LOAD_RUN_LABEL` (e.g. `500-warmup`, `500-run1`) is stored in
the report. A label ending in `warmup` is rendered as "warm-up (discarded)".

### Provenance (AC-1)

| Field | Source |
|---|---|
| `gitSha` | `git rev-parse HEAD` (40 chars) |
| `commitTime` | `git log -1 --format=%cI HEAD` |
| `treeClean` | `git status --porcelain` is empty (`build/` is gitignored, so reports do not dirty it) |
| `onOriginMain` | `git merge-base --is-ancestor HEAD origin/main` exits 0 (the operator runs `git fetch` first) |
| `omsCoreImage`, `simulatorImage` | `docker inspect --format "{{.Image}}" oms-core` / `oms-exchange-simulator`: the image id of the **running** container (a `sha256:` content digest of the image config; locally built images have no registry `RepoDigests`, so this id is the digest recorded) |
| `omsCoreImageCreated`, `simulatorImageCreated` | `docker image inspect --format "{{.Created}}" <id>` |
| `host` | `os.name`, `os.version`, `Runtime.availableProcessors()`, `docker version --format "{{.Server.Version}}"`; the CPU model and RAM are added on the page by hand |

`invalidReasons` gets an entry for each of these:

- the tree is not clean;
- `HEAD` is not on `origin/main`;
- either image was created before `commitTime`;
- not every order was terminal or not every order was FILLED (AC-3);
- the applied Kafka commands ≠ FILLED × (1 + fill slices), the existing consistency check;
- the stack was not idle at the start (`awaitIdle` timed out).

Missing provenance (`n/a`) is also invalid. Development dry runs are therefore reported as invalid,
which is correct: they are not baselines. They still pass the JUnit test as long as the existing
assertions hold.

### Per-hop figures (AC-4)

Order of the hops, upstream to downstream, with their counts and sources:

| Hop | Processed (Δ over the run) | Backlog (sampled) |
|---|---|---|
| `OUTBOX_RELAY` | Σ `oms_outbox_publish_*_count` over all topics (rows sent). The `topic="oms_orders"` share is shown beside it. | `oms_outbox_pending` (oms-core `/actuator/prometheus`) |
| `EXCHANGE_SIMULATOR` | `simulator_orders_received_total`; `simulator_acks_total` + `simulator_executions_total` are shown as its output | lag of group `exchange-simulator` on `oms_orders` (`KafkaLag`, AdminClient on `localhost:9092`) |
| `COMMAND_CONSUMER` | Σ `oms_commands_consumed_total` (all outcomes) | lag of group `orders-group` on `commands` (`KafkaLag`) |

Rate = processed Δ / run duration (first submit → last terminal, the same window as throughput).
Group ids, topics and the bootstrap are env-configurable, with the compose values as defaults:
`OMS_LOAD_KAFKA_BOOTSTRAP` (`localhost:9092`), `OMS_LOAD_SIM_GROUP` (`exchange-simulator`),
`OMS_LOAD_ORDERS_TOPIC` (`oms_orders`), `OMS_LOAD_CORE_GROUP` (`orders-group`),
`OMS_LOAD_COMMANDS_TOPIC` (`commands`). The report names each figure's source, e.g. "lag via
Kafka AdminClient, group exchange-simulator, topic oms_orders, sampled every 500 ms".
`oms_outbox_oldest_age_seconds` is reported too (peak and end) as supporting evidence; it is not
part of the rule.

### The limiting-hop rule (AC-5)

Under a burst, the three hops form a tandem queue. Work queues in front of the slowest hop. Every
hop downstream of it is starved, so its backlog stays near zero. A hop upstream of it drains
faster than the slowest hop, so any backlog it has shows only that the burst arrived faster still.
Hence:

> A hop's backlog is **significant** when its peak backlog ≥ max(10 messages, 5% of the messages
> it processed in the run). The **limiting hop** is the most downstream hop with a significant
> backlog: by construction, every hop after it has a peak backlog below the threshold, i.e. near
> zero. (A rate cross-check was dropped during implementation; see D7.)
>
> If no hop has a significant backlog, the verdict is "none: the asynchronous leg kept up and the
> limit is the submitting client". The page then says so (see Risks).

This is the proposal's example rule ("the most upstream hop whose input backlog grows while every
hop after it has a near-zero backlog"), made precise. The finding applies it to the **median**
per-hop figures of the three measured runs per order count, and lists each run's own verdict. If
the per-run verdicts disagree, the page says so and names the median verdict. If the verdicts for
500 and 5000 orders differ, the page states that the limiting hop differs between the two counts,
as AC-5 allows.

### Measurement procedure (written into the page's "How it was measured" and into §8)

Prerequisite (maintainer): the suite changes of this ticket are committed and pushed to `main`, so
the measured tree is clean and on `origin/main`. Agents do not commit (CLAUDE.md), so this is a
human step between implementation and measurement. The run happens on a quiet machine with no
other session building or running containers.

For each of 500 and 5000 orders:

1. `git fetch && git status` shows a clean tree at the pushed commit.
2. `docker compose down -v && docker compose build --no-cache oms-core exchange-simulator && docker compose up -d`.
   That is a fresh stack with fresh volumes, and images built after the commit. The compose
   defaults hold: `SIMULATOR_FILL_SLICES=1`, `SIMULATOR_FILL_DELAY=0ms`. Wait until
   `/actuator/health` of oms-core and the simulator is `UP`.
3. Set the env, with `OMS_LOAD_RETENTION=false` so no closes run between measured runs:
   `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=<n> OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false`,
   plus the tokens per A1.
4. Run with `OMS_LOAD_RUN_LABEL=<n>-warmup`, then `<n>-run1`, `<n>-run2`, `<n>-run3`:
   `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest'`.
   A run reported invalid is relabelled, e.g. `<n>-run2-invalid`. It is kept in
   `build/load-reports/` and listed on the page as replaced, and the run is repeated (AC-3).
   For 5000, if 600 s is not enough, `OMS_LOAD_TIMEOUT_SECONDS` is raised and the value recorded.
5. `OMS_LOAD_SUMMARY=<3 measured json paths> ./gradlew test --tests 'org.example.oms.load.LoadBaselineSummaryRunnerTest'`.
6. Record the limit row of `load-account` (A3) and the session setting (A4) with `psql`.

### Mapping the proposal's What-Changes bullets

| Proposal bullet | Where |
|---|---|
| New assessment page (sha, digests, 3 + warm-up runs, medians, per-hop, limiting hop) | `oms-knowledge-base/architecture/assessments/load-baseline-<run date>.md`, filled from the reports and the summary |
| Suite report records per-hop figures, git commit and clean tree | `HopSampler`, `KafkaLag`, `HopFigures`, `Provenance`, `LoadReport`, `LoadReportWriter` |
| Smallest observability addition where a hop has none | none needed: see decision D3 |
| KB points at the new baseline | assessments index, `exchange-simulator.md` §8, superseded note on the 2026-11-08 page |

### The assessment page

The page has frontmatter `type: Assessment`, `point_in_time: true`, `status: stable`, and these
sections:

- Run configuration: the AC-1 provenance table, host, shape, account/limit/session settings, tokens
  used (by role, never the token itself).
- Results per order count: the AC-2 table with one row per run. The warm-up row is marked
  "discarded". Rows for replaced invalid runs are struck through, with their reason (AC-3). Then a
  median row and a spread row.
- Final states: AC-3, by state with reason. 100% FILLED is expected.
- Asynchronous leg per hop: AC-4, per run and median, with sources.
- Finding: AC-5, with the rule quoted and the median numbers.
- Comparison with 2026-11-08: AC-6.
- Recommendation for a follow-up ticket, not created.
- How it was measured.

**Report links (AC-2 vs AC-7).** `build/load-reports/` is gitignored and outside the knowledge-base
bundle, so a Markdown link to it fails okf-check (`OKF-LINK`: "link leaves the bundle" / "broken
link"), which AC-7 forbids. Each measured run therefore:

- names its original path in a code span, e.g. `` `oms-core/build/load-reports/load-baseline-20261220-101500.md` ``;
- **links** to a committed copy of that run's `.json` report in
  `oms-knowledge-base/architecture/assessments/load-baseline-<run date>-reports/`.

okf-check parses only `.md` files, so the JSON copies are legal link targets. That folder holds the
8 run reports (warm-ups included), any replaced invalid runs, and the two summaries' `.json`
sources.

## Contract Changes

None. No OpenAPI or Avro file changes. The suite only calls the existing
`POST /api/command/execute`, `GET /api/query/orders/{id}` and the actuator endpoints.

## Data & Persistence

None. No entity, table or changelog changes. The suite reads with `pg_current_wal_lsn()`, as today,
and the operator reads the limits row with `psql`. Nothing is written to the database beyond the
orders the run creates.

## Events & Messaging

None. No event, outbox row or topic is added. The topics `oms_orders` and `commands` are only
**observed**: `KafkaLag` uses an Admin client and reads offsets only. It never joins either
consumer group, so it cannot cause a rebalance or move a committed offset.

## Domain, State & Orchestration

None. No state transition, task or validation rule changes. Refusals the run meets (validation,
limits) come from SPEC-0102/0103's rules unchanged. The suite now records them instead of aborting.

## Alternatives & Decisions

- **D1 — Consumer lag through a Kafka Admin client in the suite.** This is the main decision.
  - Chosen: `KafkaLag`, sampled by the suite itself every 500 ms. It uses `kafka-clients`, already
    on the test classpath, so there is no new dependency or build change. Its lag samples share one
    clock and window with the outbox gauge and the counter deltas.
  - Rejected: `kafka-consumer-groups --describe` via `docker exec broker` in a sampling loop. Each
    call spawns a JVM in the container: about 1–2 s per call, so at best one sample every couple of
    seconds on a 15 s run. It also takes CPU from the stack under test, and the output text has to
    be parsed.
  - Rejected: Micrometer's Kafka client metrics (`kafka_consumer_fetch_manager_records_lag_max`).
    Whether Spring Boot 4 binds them to the custom `kafkaListenerContainerFactory` consumers is
    not certain. They are max-over-window per client, not a backlog. Making them reliable would
    change production config in two services.
- **D2 — The rule in code, medians by a summary step.** `LimitingHopRule` and `BaselineSummary`
  are small, pure and unit-tested. The page's verdict, medians, spreads and percentages then come
  from code with tests, not hand arithmetic, and the reviewer can recompute them from the committed
  JSON. Rejected: computing the medians and the verdict by hand on the page. It is cheaper, but no
  AC on the page would then be backed by an automated test (P-14), and transcription errors could
  not be caught.
- **D3 — No production metric added (AC-8 not triggered).** Each hop already exposes a processed
  count: `oms.outbox.publish` timer count, `simulator.orders.received`, `oms.commands.consumed`.
  Their backlogs are the outbox gauge and the two Kafka lags, which D1 reads without any service
  change. The proposal allows an addition only "if a hop exposes no metric that shows its own rate
  or backlog", and none lacks one. Rejected: a timer around the simulator's order handling. It
  would show service time, but the rule needs backlog and rate, so it adds a production change
  without changing the finding.
  - Fallback, the only one allowed: if at implementation the simulator's `/actuator/prometheus` does
    not serve `simulator_orders_received_total`, the plan adds a task. The fix is the smallest
    additive change in `oms-exchange-simulator` (a counter or the endpoint exposure), with a
    `SimulatorMetricsTest`, AC-8's check, and this design amended.
- **D4 — Provenance captured by the suite, not typed by hand.** The suite runs `git` and `docker`
  through `ProcessBuilder`. A run on a dirty tree or a stale image then marks itself invalid.
  Rejected: an operator checklist only. The 2026-11-08 baseline shows that is how an uncommitted
  build got measured.
- **D5 — JSON sidecar next to the Markdown report.** `BaselineSummary` reads structured data, and
  the page can link committed copies (see Report links). Rejected: parsing the Markdown report back,
  which is fragile and couples the summary to formatting.
- **D6 — A fresh stack per order count, with `down -v`.** Each order count starts from empty
  volumes, so the 5000-order runs do not inherit the 500-order runs' history. Within one count the
  warm-up and the three runs share the stack, as the proposal's "warm up, then three" requires.
  Rejected: a fresh stack per run. It makes every run a cold start, which is the noise the warm-up
  exists to remove.
- **D7 — No rate cross-check on the limiting hop.** Changed during implementation: requester
  decision 2026-12-08; it compared rates over the same window, so it could never fail. The rule
  first compared the limiting hop's rate with the end-to-end completion rate (orders FILLED /
  duration × messages per order at that hop), within 20%, as a reported, non-decisive check. Both
  rates are a count over the same run duration, and in a valid run the hop's count equals FILLED ×
  its messages per order, so the two were always about 0% apart. `LimitingHopRule.decide` now takes
  only the hops, and the reports no longer print the check. The verdict itself is unchanged.
- **D8 — "No asynchronous hop" is an accepted AC-5 outcome.** Requester decision 2026-12-08: the
  measured runs gave the verdict "none" at both order counts, with every hop's median peak backlog
  below its threshold. AC-5's outcome is "no asynchronous hop is the limit; the synchronous create
  path limits". The Risks row on this case asked the implementer to stop and report before verify;
  that was done, and the requester accepted the outcome rather than amending the run shape. The
  follow-up ticket SPEC-0116 ("Profile the order create path") was filed at the proposal stage at
  the requester's request. That overrides the proposal's "no ticket" assumption for this case.
- **Build changes:** none. No dependency, Gradle, compose or CI change. `specs/config.json` is
  unchanged, since the modules are already listed in the ticket.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Earlier tickets did not keep the suite runnable (token, entitlement, limit row, session), see A1–A4 | The idle check and the first warm-up show it at once (refused creates now appear in the report with their reason). Test-scope token env vars are the allowed fix (A1). Any other gap (seed or limit row) belongs to that ticket: stop and report it to the requester, do not add data here. |
| No hop has a significant backlog: the limit is the client (8 creates in flight), so AC-5 cannot name one of the three hops | The rule reports "none". The page then states it honestly with the numbers, and the implementer stops and reports to the requester before verify. Raising concurrency is a shape change the proposal puts out of scope. The 2026-11-08 round trip (median 9 s, while OMS processing is 24 ms p99) makes this unlikely. |
| Committed offsets trail processing by up to one poll batch, so the lag overstates the backlog by ≤ `max.poll.records` | The threshold is ≥ 5% of the run's messages and ≥ 10, well above one batch at 500/5000 orders. The report states the method, so the reader knows the precision. |
| The outbox gauge `oms_outbox_pending` is a `count(*)` per scrape, adding load | It is one scrape per 500 ms. The gauge is evaluated today on every OTLP push anyway. `OMS_LOAD_SAMPLE_MS` can be raised. |
| The sampler and the extra scrapes perturb the measurement | It is one lightweight thread. The comparison with 2026-11-08 (AC-6) states the sampling as a difference in method. |
| Runs during implementation (dry runs) mistaken for baseline runs | Provenance makes them invalid (dirty tree / not on origin/main), and the summary refuses invalid reports. |
| Host differs from 2026-11-08 | The page records the host. If it differs, AC-6's table is labelled "different host, indicative only" (proposal). |
| A 5000-order run exceeds 600 s | The timeout is raised via `OMS_LOAD_TIMEOUT_SECONDS` and the value recorded (proposal). |

## Test Strategy

The page's numbers come from gated runs on a live stack, which is not CI. Every computation that
turns raw readings into a page figure is unit-tested in oms-core `test` (no Docker). The page itself
is checked by okf-check and by the verify stage's review against the committed JSON reports.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + page review | `ProvenanceTest#parsesGitAndDockerOutput`, `ProvenanceTest#missingToolGivesNullNotException`, `LoadReportWriterTest#writesProvenanceSection`, `LoadReportTest#invalidWhenTreeDirtyNotOnOriginMainOrImageOlderThanCommit` | The 40-char sha, clean flag, origin/main flag and image ids with creation times are parsed and rendered. A dirty tree, a commit not on origin/main, or an image created before the commit each make the run invalid. On the page: the sha resolves with `git merge-base --is-ancestor <sha> origin/main`, and the image `Created` > commit time. |
| AC-2 | unit + page review | `BaselineSummaryTest#mediansOfThreeRuns`, `BaselineSummaryTest#rejectsOtherThanThreeRunsOrMixedOrderCounts`, `LoadReportWriterTest#writesJsonSidecarWithSameFigures`, `LoadReportWriterTest#marksWarmupDiscarded` | The medians of throughput, commands applied, FILLED/submitted and p50/p95/p99 of both timers. Exactly 3 measured runs of one count. The `.json` round-trips the report. The warm-up label renders "discarded". The page lists warm-up + 3 runs per count, each linking its committed JSON copy. |
| AC-3 | unit | `LoadReportTest#invalidUnlessEveryOrderFilled`, `LoadReportWriterTest#writesNonFilledByStateWithReason`, `BaselineSummaryTest#refusesInvalidReport`, `LoadSuiteRunnerTest` (gated) refused create recorded, not thrown | A run with any non-FILLED or non-terminal order is invalid. Non-FILLED orders and refused creates are counted by state with reason. The summary refuses an invalid run, so it can only be replaced, not counted. |
| AC-4 | unit | `HopSamplerTest#peakAndEndBacklogFromSamples`, `HopSamplerTest#failingSourceGivesNullSample`, `HopSamplerTest#awaitIdleTimesOut`, `KafkaLagTest#sumsLogEndMinusCommittedPerPartition`, `PrometheusSnapshotTest#sumsByPrefixAndSuffix`, `LoadReportWriterTest#writesPerHopSectionWithSources` | Per hop: rate = Δ/duration, peak = max sample, end = last sample. Lag = Σ(end − committed), with an uncommitted partition counting fully. The outbox timer count is matched regardless of unit. Each hop row names its metric/command source. (`KafkaLag` is tested with a Mockito-mocked `Admin`.) |
| AC-5 | unit | `LimitingHopRuleTest#namesMostDownstreamSignificantBacklog` (one case per hop), `LimitingHopRuleTest#upstreamBacklogDoesNotWinWhenDownstreamAlsoSignificant`, `LimitingHopRuleTest#noneWhenNoHopSignificant`, `LimitingHopRuleTest#thresholdIsMaxOfTenAndFivePercent`, `BaselineSummaryTest#verdictFromMediansAndPerRunVerdictsListed` | The rule names exactly one hop or "none". It uses the stated threshold and is applied to the medians. The summary lists the per-run verdicts. The page quotes the rule and median numbers. |
| AC-6 | unit | `BaselineSummaryTest#comparesWithReferenceInPercent`, `BaselineSummaryTest#flagsChangeExceedingSpread` | Throughput and OMS-processing p99 against 79.25 / 24.12, with Δ%, and whether \|Δ%\| > the spread % of the three runs. |
| AC-7 | doc check | `node tools/okf-check/okf-check.mjs oms-knowledge-base` (exit 0) + review | The index links the page. §8 names it the current baseline. The 2026-11-08 page says it is superseded and links the new page. No link leaves the bundle. |
| AC-8 | build | `cd oms-core && ./gradlew check` (test code changed); `cd oms-exchange-simulator && ./gradlew check` + `SimulatorMetricsTest` only if D3's fallback is taken | No production metric is added (D3), so the "new metric on `/actuator/prometheus`" clause is not triggered. The verify stage confirms with `git diff --stat` that no `src/main` file changed in oms-core or oms-exchange-simulator. With the fallback, the new metric is scraped from `:8094/actuator/prometheus` and existing names and tags are unchanged. |

Existing tests `LoadReportWriterTest#writesThroughputAndLatencyPercentilesToFile`,
`#writesWalBytesPerOrder` and `PrometheusSnapshotTest` keep passing, adapted to the new
`LoadReport` constructor (new components passed as empty or `null`).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched. |
| P-02 | Specification before code, generated models only | n/a | No API or message change. The suite posts the existing command JSON, as today. |
| P-03 | Never edit generated code | n/a | Nothing generated is touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change. |
| P-05 | Every state change is recorded in the event log | n/a | No state-change code. The run's orders go through the normal command path. |
| P-06 | Kafka only through the transactional outbox | comply | The suite never produces to Kafka. `KafkaLag` is a read-only Admin client in test scope. It does not join consumer groups. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | n/a | No command, entity or consumer change. The Admin client does not commit offsets. |
| P-09 | Commands and queries stay separate | comply | The suite writes only via `/api/command/execute` and reads only via `/api/query/**`, actuator and JDBC reads, as today. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition or task change. |
| P-11 | Layering and conventions | comply | New classes sit beside the existing suite in `org.example.oms.load` and follow its style: records, static helpers, env-configured, gated runner. |
| P-12 | Jackson 3 only | comply | The JSON sidecar and summary use `tools.jackson.databind.json.JsonMapper`, as the suite already does. |
| P-13 | Errors and validation follow the framework specs | n/a | No API error path changes. The suite reads the Problem+JSON `detail`/`title` of refused creates. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every computation behind AC-1..AC-6 gets unit tests first (Test Strategy). AC-7 by okf-check, AC-8 by `./gradlew check`. The measured figures are reproducible from the committed JSON. |
| P-15 | Observability | comply | No production change is needed: every hop's rate and backlog is read from existing metrics and Kafka offsets (D3). Test-scope progress output follows the suite's existing console reporting. R08 covers `src/main` only. |
| P-16 | Security | comply | Tokens come only from env vars (A1) and are never written to reports or the page; the page names the roles used. No endpoint is opened or weakened for the run. |
| P-17 | Simplicity and dependencies | comply | No new dependency (`kafka-clients` is already on the classpath), no build, compose or CI change, and no production change (D3). Additions are limited to what AC-1..AC-6 need. |
| P-18 | Modules build standalone | comply | Only oms-core test sources change. `cd oms-core && ./gradlew check` must pass. oms-exchange-simulator is unchanged unless D3's fallback applies, and then its `check` too. |
| P-19 | Documentation follows behaviour | comply | The suite's new env vars, report sections and procedure are documented in `exchange-simulator.md` §8, together with the new page and the superseded note (below). |

## Knowledge Base Updates

- **New** `oms-knowledge-base/architecture/assessments/load-baseline-<run date>.md` (`type:
  Assessment`, `point_in_time: true`). It holds the run configuration and provenance, the results
  per order count with warm-up, three runs, medians and spreads, the final states, the per-hop
  figures, the finding with its rule, the comparison with 2026-11-08, the recommendation and the
  procedure.
- **New** folder `oms-knowledge-base/architecture/assessments/load-baseline-<run date>-reports/`,
  holding the committed `.json` copies of every run's report and of the two summaries. These are
  the link targets for AC-2.
- `architecture/assessments/index.md`: list the new page, with its description.
- `architecture/context/exchange-simulator.md` §8:
  - name the new page as the current baseline;
  - describe the per-hop sampling, provenance, validity and JSON sidecar;
  - add the new env vars (`OMS_LOAD_RUN_LABEL`, `OMS_LOAD_SIMULATOR_URL`, `OMS_LOAD_SAMPLE_MS`,
    `OMS_LOAD_RETENTION`, `OMS_LOAD_KAFKA_BOOTSTRAP`, `OMS_LOAD_SIM_GROUP`, `OMS_LOAD_ORDERS_TOPIC`,
    `OMS_LOAD_CORE_GROUP`, `OMS_LOAD_COMMANDS_TOPIC`, `OMS_LOAD_SUMMARY`, and `OMS_LOAD_TOKEN` /
    `OMS_LOAD_OPS_TOKEN` if A1's fallback is used);
  - describe the baseline procedure;
  - keep the 2026-11-08 page as the historical reference.
- `architecture/assessments/load-baseline-2026-11-08.md`: the Provenance paragraph and the closing
  line say it is superseded by the new page (linked). Its `status` becomes `deprecated` if okf
  conventions require that for a superseded point-in-time page; otherwise it stays `stable` with
  the note.
- `tools/mission-control.md`: no change. It refers to §8, which stays the suite's home.
