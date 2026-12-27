# Design — SPEC-0139: Measure SLA timers after commit and outbox dwell

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`OrderSlaRecorder`** (`service/sla`) stamps the SLA timestamps on an order and records four
  timers. Each timer is tagged `leg` and `exDestination`, the raw string.
  - `stampReceived` stamps `orderReceivedTime` and records nothing.
  - `stampAcknowledged` stamps `ackTime` and records `oms.order.time_to_ack`, from received to now.
  - `stampReleased` stamps `marketSendTime` and records `oms.order.oms_processing_time`, from
    received to now.
  - `stampMarketAck` stamps `marketAckTime` and records `oms.order.market_round_trip`, from
    `marketSendTime`, and `oms.order.time_to_market`, from received.
- **Callers.**
  - `SetOrderStateTask` (create pipeline) calls `stampReceived` and `stampAcknowledged`, and, for a
    non-client order (leg not CLI), `stampReleased`. This happens before `PersistOrderTask`, which
    `saveAndFlush`es the order and turns the `(session_id, cl_ord_id)` violation into a refusal.
    The dispatcher's transaction (SPEC-0137) then rolls back, but the timers are already recorded.
  - `ApplyLifecycleActionTask` calls `stampMarketAck` on the venue's accept, inside that command's
    transaction.
- **`OutboxRelay`** (`service`, only with `kafka.enabled`) drains in the claiming transaction.
  - `drainBatch` resolves each row's record (`OutboxPayloads.resolve`; an order row's record is the
    Avro `OrderMessage`). It sends per aggregate in order.
  - `send` adds an acknowledged row to `Outcomes.acknowledged`. `apply` deletes the acknowledged
    rows and charges failures.
  - The relay's gauges `oms.outbox.pending`, `stuck` and `oldest.age` are untouched (out of scope).
  - `OutboxMessage.createdAt` is set when the row is staged, in the command's transaction.
- **`OrderFlowMetrics`** (`service/metrics`) registers one gauge `oms.orders.by_state{state}` per
  `State` value (8). Each gauge calls `OrderRepository.countByState(state)` on every read, and the
  OTLP export reads every 15 s (`management.otlp.metrics.export.step: 15s`).
- **`VenueResolver`** (`service/calendar`) resolves an order's venue: `exDestination`, else
  `securityExchange`, else the default venue. It already maps a non-MIC value to `OTHER` for its own
  counter.
- **`Leadership`** (`service/leadership`) answers `holds(Role)` for `OUTBOX_RELAY` and `SCHEDULER`
  (SPEC-0048). It is a plain `@Component`, present in every profile.
- **Grafana.**
  - The OMS Overview panels read `oms_order_*_bucket` (lines 835, 1404–1434) and
    `max by (state) (oms_orders_by_state)` (line 1207).
  - The alert `oms-sla-latency` (`oms-rules.yml:232`) fires on p99 `time_to_ack` above 1 s or p99
    `oms_processing_time` above 250 ms. Its rule tests are in `src/test/resources/alerting/rule-tests.yml`.
  - No query uses the `exDestination` tag.

## Approach

### 1. SLA timers after commit (`OrderSlaRecorder`)

A small helper, the same as `OrderFlowMetrics.afterCommit`, records when the surrounding
transaction commits. With no transaction synchronization active, for example in unit tests or
callers outside a transaction, it records at once.

- `stampAcknowledged` still stamps `ackTime` with the clock. It no longer records; it registers an
  after-commit action.
  - The action records `time_to_ack` from `orderReceivedTime` to `clock.instant()` *at commit*.
  - The value therefore includes the insert, the event append and the commit (AC-1).
  - A rollback runs no `afterCommit`, so a refused or failed create records nothing (AC-2).
- `stampReleased` still stamps `marketSendTime` and **records nothing** (D1).
- `stampMarketAck` still stamps `marketAckTime`. Its two timers are recorded after commit, with
  the same values as today: `marketSendTime` or received, to the observed ack time.
- **New** `recordPublished(OrderMessage message, Instant acknowledgedAt)` records
  `oms_processing_time` from `orderReceivedTime` to `acknowledgedAt`. Only `OutboxRelay` calls it
  (section 2).
- **Tags.** `record` takes the tag values rather than an `Order`: `leg` (`UNSET` when null) and
  `venue` from `VenueResolver.metricTag(exDestination, securityExchange)` (section 3). The
  `exDestination` tag is gone.

### 2. Dwell and processing time in the relay (`OutboxRelay`)

- `Outcomes.acknowledged` becomes `Map<OutboxMessage, Instant>`. `send` puts the row with
  `clock.instant()` when the broker acknowledges it. `Clock` is injected; the bean exists in
  `OmsConfig`.
- Before `apply`, `drainBatch` takes one copy of the acknowledged rows. `apply` deletes exactly
  those rows, and `recordPublished(copy)` registers one after-commit action for the claiming
  transaction (or records at once without one). A send callback that completes after a drain
  timeout, once the copy is taken, is neither deleted nor recorded in this drain: the row is sent
  again and recorded once with its delete (review finding 1). For each row in the copy:
  - `oms.outbox.dwell{topic}` (a `Timer`, histogram on, unit ms like the SLA timers) records
    `createdAt` → acknowledged instant (AC-4).
  - If the row's resolved record is an `OrderMessage` with `eventId == 1` and `leg` not `CLI`,
    `OrderSlaRecorder.recordPublished(message, acknowledgedAt)` records `oms_processing_time` (AC-3).
    That row publishes the order's creation. Its `orderReceivedTime` is in the message; a message
    without it records nothing, as `record` does today.
- Failed, transient-failed and unfinished rows are not in the map and record nothing.
- A rollback of the claiming transaction (the delete did not commit) records nothing. The row is
  sent again and recorded then, so a row is recorded once per committed delete (D3).

### 3. Bounded venue tag (`VenueResolver.metricTag`)

```java
/** The SLA metrics' venue tag (SPEC-0139): a configured MIC, OTHER for any other named venue, or the default venue. */
public String metricTag(String exDestination, String securityExchange) {
    String venue = named(exDestination, securityExchange);
    if (venue == null) {
        return calendars.defaultVenue().mic();
    }
    return calendars.venue(venue).map(TradingCalendar::mic).orElse(OTHER);
}
```

The tag's values are the configured venues plus `OTHER` (AC-5). Unlike the unknown-venue counter,
an unknown MIC-shaped value is also `OTHER`: any client string must not grow the series.

### 4. Orders by state: one grouped query, cached, leader only (`OrderFlowMetrics`)

- New repository method:
  ```java
  @Query("select o.state as state, count(o) as orders from Order o group by o.state")
  List<StateCount> countGroupedByState();   // interface StateCount { State getState(); long getOrders(); }
  ```
- `OrderFlowMetrics` gets a private `OrdersByState` snapshot holder. Each of the 8 gauges reads
  `snapshot().get(state)`. `snapshot()` is `synchronized`:
  - When the cached snapshot has expired, it first asks `Leadership.heldAtLastCheck(Role.SCHEDULER)`.
    That is a new method on `Leadership`: it reads a `volatile` copy of the roles the last
    `holds()` call left held. It takes no lock, takes no role and does no I/O. Calling `holds()`
    from a gauge would check the session on every read and could take the SCHEDULER lock on an
    instance that would otherwise not lead (review finding 2). The scheduled jobs that use SCHEDULER
    (expiry poll every minute, the event-log reconciler, retention, partition maintenance) keep that
    view current. The gauge therefore follows leadership with the lag of the next scheduled check.
  - When this instance does not hold `Role.SCHEDULER`, it drops its cached counts and their age,
    and the gauge reads `NaN`. Micrometer's OTLP and Prometheus registries export a `NaN` gauge; PromQL's
    `max by (state)` ignores `NaN` while another instance reports a number (D5).
  - Otherwise it returns the cached map if it is younger than `refresh`. If it is older, it runs
    `countGroupedByState()` once and fills the missing states with 0 (AC-6, AC-7).
  - If the query throws, the snapshot is empty (`NaN`) and the failure is logged at WARN, at most
    once per refresh. A gauge never throws into the exporter.
- The leader check, like the query, runs at most once per `refresh`, so a gauge read costs at most
  one cheap volatile read between refreshes.
- `refresh` is `oms.metrics.orders-by-state.refresh`, by default `${management.otlp.metrics.export.step:15s}`.
- The integration tests set it to `1s` in the shared test properties, so a test that changes orders
  sees new counts within a second. Caching stays active.
- Constructor: `(MeterRegistry, OrderRepository, Leadership, Clock, @Value Duration refresh)`.
  `countByState` stays; other code uses it.

### 5. Dashboards and alert

OMS Overview (`oms-core/grafana/dashboards/oms-overview.json`):
- The SLA latency panels' descriptions state the definitions:
  - `time_to_ack`: received → commit.
  - `oms_processing_time`: received → broker ack of the creation.
  - `market_round_trip`: `marketSendTime` → venue ack; it includes commit and outbox dwell.
- A new panel "Outbox dwell p99 by topic" in the pipeline/outbox area:
  `histogram_quantile(0.99, sum by (le, topic) (rate(oms_outbox_dwell_bucket{service_name="oms-core"}[$__rate_interval])))`.
- The orders-by-state panel keeps `max by (state)`; its description says that the leader reports.

`oms-rules.yml`, `oms-sla-latency`:
- The expressions and thresholds are unchanged.
- The description states that processing time now runs to publication, so a relay that falls
  behind raises it.

`rule-tests.yml`: a new case, "processing time of about 500 ms alone fires", with `time_to_ack`
low. It shows that a slow publication alone raises the alert.

### Sequence (market create)

```mermaid
sequenceDiagram
  participant D as Dispatcher txn
  participant S as SetOrderStateTask
  participant P as PersistOrderTask
  participant R as OutboxRelay (claim txn)
  S->>S: stamp received, ackTime, marketSendTime (no recording)
  S-->>D: register afterCommit(time_to_ack)
  P->>P: insert, event, outbox row (created_at)
  D->>D: commit → record time_to_ack = received → now
  R->>R: send row, broker ack at t
  R-->>R: afterCommit: dwell = created_at → t; processing = received → t (eventId 1, not CLI)
```

## Contract Changes

None to OpenAPI or Avro. The order's persisted SLA timestamps keep their meaning.

The metric contract changes (P-15):

| Metric | Before | After |
|---|---|---|
| `oms.order.time_to_ack` | received → in-pipeline stamp, always | received → commit, only committed creates |
| `oms.order.oms_processing_time` | received → in-pipeline stamp | received → broker ack of the creation row (market orders) |
| `oms.order.market_round_trip`, `time_to_market` | in the command's transaction | after its commit, same values |
| tags of the four | `leg`, `exDestination` (free) | `leg`, `venue` (configured MIC, `OTHER`, or default) |
| `oms.outbox.dwell` | — | new, `topic` tag |
| `oms.orders.by_state` | 8 queries per read, every instance | 1 grouped query per 15 s, scheduler leader only, `NaN` elsewhere |

## Data & Persistence

None. There is no schema change: one new read-only JPQL query, `countGroupedByState`, on `orders`,
served by the existing state index or a sequential scan of one grouped pass.

## Events & Messaging

None to events or topics. The relay measures the sends it already makes. Recording after the
claiming transaction commits means a row that is sent again after a rolled-back delete is recorded
once, when its delete commits (D3).

## Domain, State & Orchestration

None. No state, transition, task or validation changes. `SetOrderStateTask` and
`ApplyLifecycleActionTask` call the recorder as before; only when the recorder records changes.
Their comments that say the stamps measure latency are corrected (review finding 6).

## Alternatives & Decisions

- **D1 — `oms_processing_time` keeps its name and becomes received → published (proposal).**
  - It is recorded by the relay when the creation row is acknowledged.
  - `stampReleased` stamps only. Recording it at commit as well would duplicate `time_to_ack` for a
    market order.
  - Rejected: renaming it. A rename breaks the history and the alert.
- **D2 — Commit time is taken in `afterCommit`, not from `ackTime`.**
  - `ackTime` is stamped before the insert. Measuring to it would repeat R-14.
  - The persisted `ackTime` therefore stays earlier than the metric's end; the SLA page says so.
- **D3 — The relay records after its claiming transaction commits, from instants captured at the
  ack.**
  - Recording in the producer callback would count a row twice if its delete rolled back and it
    was resent.
  - The captured instant keeps the value at the ack, not at the later commit.
  - One copy of the acknowledged rows serves both the deletes and the recording, so a callback
    arriving between them cannot be recorded without its delete, or twice.
- **D4 — Creation row = `OrderMessage.eventId == 1`.** It is the order's first published change.
  `eventId` is always set by the producer (Avro doc) and starts at 1 per order. A placed child
  without `orderReceivedTime` records nothing, as today.
- **D5 — A non-leader reports `NaN`, not 0 and not an absent meter.**
  - Micrometer gauges cannot be unregistered and registered again cheaply per leadership change.
  - 0 would be wrong data that `max` could pick, which matters when the leader reports a true 0.
  - `NaN` is the conventional "no value" and `max` skips it.
  - Rejected: the replica (proposal), and reading on every instance with a cache (still N
    instances × 1 query).
  - Leadership is read from `Leadership.heldAtLastCheck`, not `holds()`: a metric must not take a
    role or do I/O. If no instance runs a SCHEDULER job, no instance holds the role and the gauge is
    `NaN` everywhere. The expiry poll (every minute, on unless `oms.end-of-day.enabled=false`) runs on
    every instance by default, so this does not happen in the default setup; the SLA page says so.
    The integration tests run no such job, so the test that reads the gauge calls `holds` itself,
    as the expiry poll would.
  - PromQL consumers must aggregate with `max`, not `sum` (`sum` with a `NaN` is `NaN`). The
    Grafana panels already do; the developer cockpit's Mimir tile in `cockpit.yaml` (outside this
    ticket's modules, a consumer of the metric) changes from `sum by (state)` to
    `max by (state) (oms_orders_by_state{service_name="oms-core"})` (review finding 3). Its scrape
    tile reads one instance; on a follower it shows no value, which is the meaning of `NaN`.
- **D6 — `metricTag` maps every unknown venue to `OTHER`.** It is stricter than the unknown-venue
  counter's MIC check, because SLA series are histograms (dozens of series per tag value).
- **D7 — No new dependency or build change.**

## Risks & Mitigations

- **A test or dashboard reads stale orders-by-state for up to the refresh interval.**
  - The integration tests set refresh to 1 s and await.
  - Operators see at most 15 s staleness, the export interval anyway.
- **Leadership flaps between instances.** For one export both may report, or neither (`NaN`). `max`
  handles both; the panel shows a gap at worst. A leader that lost its session keeps reporting until
  its next scheduled `holds()` (at most the expiry poll's minute); its counts are still true counts.
- **The query profile.** It has `Leadership` on the replica's connection, and advisory locks work
  on a hot standby. The `oms-query` instance would read its replica's counts under its own
  `service_name`. Dashboards filter `service_name="oms-core"`, so nothing changes for them.
- **`OrderMessage` without `eventId` or `orderReceivedTime`** (rows staged before SPEC-0027 or
  SPEC-0045) records no processing time. This is the same rule as today's missing start point.
- **Histogram series growth from `oms.outbox.dwell{topic}`.** Topics are configuration (5 or
  fewer), so it stays bounded.
- **SLA thresholds.** `oms_processing_time` now includes the relay's dwell. The relay drains on an
  after-commit nudge, so the dwell is normally a few ms; the provisional 250 ms p99 stays. The
  runbook says how to tell relay lag from create slowness: compare with `oms_outbox_dwell`.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + integration | `OrderSlaRecorderTest#timeToAckIsRecordedAtCommit` (transaction synchronization active, mutable clock: nothing before `afterCommit`; the value is received → commit after advancing the clock 200 ms); `SlaTimerIntegrationTest#timeToAckIncludesTheInsertAndCommit` | Integration: a test-owned `BEFORE INSERT` trigger on `orders` runs `pg_sleep(0.2)` for one clOrdId prefix. An accepted MARKET create raises `oms_order_time_to_ack_count` by exactly 1, and the max is ≥ 200 ms. The trigger is dropped in `@AfterEach` |
| AC-2 | unit + integration | `OrderSlaRecorderTest#rollbackRecordsNothing`; `SlaTimerIntegrationTest#rolledBackCreateRecordsNothing` | Integration: a resent clOrdId with a new commandId is refused as a duplicate at flush; the `time_to_ack` and `oms_processing_time` counts are unchanged |
| AC-3 | unit + integration | `OutboxRelayTest#processingTimeRunsToTheAckOfTheCreation`, `#clientOrderAndLaterEventsRecordNoProcessingTime`; `SlaTimerIntegrationTest#processingTimeRunsToPublication` | Integration: relay stopped, MARKET create accepted, 1 s wait, relay started and nudged. The processing count rises by 1 and its max is ≥ 1,000 ms. A client-order create adds no processing count |
| AC-4 | unit + integration | `OutboxRelayTest#dwellIsRecordedPerTopicFromCreatedAtToAck`, `#failedRowRecordsNoDwell`, `#rolledBackDrainRecordsNothing`, `#lateAckAfterTimeoutIsNeitherDeletedNorRecorded`; `SlaTimerIntegrationTest#dwellCoversTheTimeInTheOutbox` (awaits the dwell counts themselves) | Integration: with the relay stopped, a create and a fill stage rows on the orders and executions topics. After 1 s and a start, `oms_outbox_dwell_count{topic}` rises by the number of rows per topic, with max ≥ 1,000 ms |
| AC-5 | unit | `VenueResolverTest#metricTagIsAConfiguredVenueOtherOrTheDefault`; `OrderSlaRecorderTest#timersAreTaggedWithTheResolvedVenue` | `XNYS` → `XNYS`, `my-broker-123` and an unconfigured MIC → `OTHER`, unset → the default MIC. Recorded timers carry `venue`, and none has an `exDestination` tag |
| AC-6 | unit + integration | `OrderFlowMetricsTest#ordersByStateRunsOneGroupedQueryPerInterval`, `#missingStatesReadZero`; existing `OrderFlowMetricsIntegrationTest#ordersByStateMatchesTheOrdersTable` (awaits up to the 1 s refresh) | Reading all 8 gauges twice within the interval → `countGroupedByState` called once; after the interval → twice; a state absent from the result reads 0 |
| AC-7 | unit | `OrderFlowMetricsTest#nonLeaderRunsNoQueryAndReportsNoValue`, `#leaderReportsTheCounts`, `#gaugeNeverTakesLeadership`, `#lostLeadershipDropsTheCache`; `LeadershipTest#heldAtLastCheckFollowsHoldsWithoutTakingARole` | `heldAtLastCheck(SCHEDULER)` false → no repository call, gauge `NaN`; true → counts; `holds` is never called; after losing and regaining the role the next read queries again; `heldAtLastCheck` is false before any `holds`, true after a successful one, false after `release`, and opens no connection |
| AC-8 | integration | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` (new case "processing time of about 500 ms alone fires", existing SLA cases unchanged); `DashboardMetricCoverageTest#everyRegisteredMetricIsOnADashboard` (`oms_outbox_dwell` is on a panel); `AlertRulesProvisioningTest` | The SLA alert fires on high processing time alone and stays quiet below; the new metric is on a dashboard; the provisioning stays valid |

The existing tests that construct the classes change with them, keeping their assertions:
`OrderSlaRecorderTest`, `SetOrderStateTaskTest`, `ApplyLifecycleActionTaskTest`,
`OrderLifecycleCommandProcessorTest`, `OutboxRelayTest` and `OrderFlowMetricsTest`.
`SourceMetersTest` lists the meter names from source, so `oms.outbox.dwell` appears there.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract change |
| P-02 | Specification before code, generated models only | comply | Reads the generated `msg.OrderMessage`; no hand-written model |
| P-03 | Never edit generated code | comply | Nothing generated is touched |
| P-04 | Contracts evolve compatibly | n/a | No API or Avro change. The metric tag change is listed in Contract Changes; no consumer in the repository filters on `exDestination` |
| P-05 | Every state change is recorded in the event log | n/a | No state change |
| P-06 | Kafka only through the transactional outbox | comply | Nothing new is published; the relay only measures |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | After-commit recording (D2, D3), so rollbacks and resends do not count twice; the snapshot holder is `synchronized`; leader-only read (D5) |
| P-09 | Commands and queries stay separate | comply | The grouped count is a metrics read in `OrderRepository`, like `countByState` |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transitions |
| P-11 | Layering and conventions | comply | Recorder in `service.sla`, venue tag in `service.calendar`, gauge in `service.metrics`; the relay depends on the recorder as the tasks do |
| P-12 | Jackson 3 only | n/a | No JSON |
| P-13 | Errors and validation follow the framework specs | n/a | No error paths change; the gauge logs and reports `NaN` on a failed query |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy; `SlaTimerIntegrationTest` and the new unit tests are written first and fail on today's code (counted on rollback; value before the insert; no dwell meter; 8 queries) |
| P-15 | Observability | comply | Timer definitions documented; new `oms.outbox.dwell` on a dashboard; bounded `venue` tag; runbook of `oms-sla-latency` updated |
| P-16 | Security | n/a | No security-relevant change |
| P-17 | Simplicity and dependencies | comply | No dependency (D7); one helper reused, one repository query |
| P-18 | Modules build standalone | comply | oms-core only |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `capabilities/order-sla-monitoring.md`: what each timer measures now, the `venue` tag, outbox
  dwell, and `market_round_trip` including commit and dwell.
- `capabilities/functional-requirements/FR-030-measure-order-latency.md`: the definitions and the
  after-commit rule.
- `capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md`: the measured
  intervals.
- `infrastructure/observability.md`: `oms.outbox.dwell`; orders by state (one query, leader only,
  15 s); runbook of `oms-sla-latency` (compare with dwell to tell relay lag from create slowness).
- `oms-core/README.md`: only if it names the timers' definitions (checked at implementation).
- `log.md`: R-14, R-16 and R-17 closed (SPEC-0139).
