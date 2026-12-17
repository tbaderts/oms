# Proposal — SPEC-0139: Measure SLA timers after commit and outbox dwell

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The latency KPIs do not measure what their names and the documentation say. This ticket fixes
findings R-14, R-16 and R-17 of the
[architecture review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).

- **R-14: the SLA timers stop before the order is persisted.**
  - `SetOrderStateTask` calls `OrderSlaRecorder.stampAcknowledged` and `stampReleased` one after the
    other, before `PersistOrderTask`. So `oms.order.time_to_ack` and `oms.order.oms_processing_time`
    leave out the insert, the event append and the commit.
  - For a market order the two timers measure the same interval, microseconds apart.
  - A create that fails afterwards, a duplicate `clOrdId` refused at flush for instance, is still
    recorded.
  - `oms_processing_time` is documented as "ingress until we released the order downstream"
    ([SLA monitoring](../../../oms-knowledge-base/capabilities/order-sla-monitoring.md)). But the
    order is released when the outbox relay's send is acknowledged, and no timer covers the time a
    row waits in the outbox. `oms.outbox.oldest.age` is a gauge of the oldest row only.
  - When the relay falls behind, which is the first ceiling expected at target load, the SLA timers
    and the SLA alert (`oms-sla-latency`) stay flat.
- **R-16: the SLA histograms are tagged with `exDestination`.** That is a free string from the
  client, so every distinct value creates new series. `VenueResolver` already guards its own
  counter against this.
- **R-17: orders-by-state runs eight counts on every export of every instance.**
  - `OrderFlowMetrics` registers one gauge per state, and each gauge runs `countByState`.
  - That is eight queries every 15 s on every instance. The CLOSED count scans 30 days of closed
    orders.

If nothing is done, the SLA numbers stay flat exactly when the system is in trouble.

## What Changes

- **`oms.order.time_to_ack` is recorded after the create commits.** It measures from the order's
  received time to the commit. A create that rolls back (refused, duplicate, failed) records nothing.
- **`oms.order.oms_processing_time` measures received to published.**
  - It runs from the order's received time to the broker's acknowledgement of the outbox row that
    publishes the order's creation to the orders topic.
  - It is recorded by the outbox relay, for market orders, as today.
  - It keeps its name: the new definition is what the name and the documentation already say.
- **`oms.order.market_round_trip` and `oms.order.time_to_market` are recorded after the
  transaction that stamps the market acknowledgement commits.** Their values are unchanged.
- **New histogram `oms.outbox.dwell{topic}`.** It runs from an outbox row's `created_at` to the
  broker's acknowledgement of its send, for every topic.
- **The four SLA histograms carry a `venue` tag instead of `exDestination`.**
  - The value is the venue the order resolves to: its MIC when that venue has a trading calendar,
    `OTHER` when it names a venue without one.
  - An order that names no venue gets the default venue.
  - The tag `exDestination` is removed (**BREAKING** for a query that filters on it; none in this
    repository does).
- **`oms.orders.by_state{state}` reads all states in one grouped query.**
  - The result is cached for the metrics export interval (15 s).
  - Only the instance that holds the scheduler leadership runs the query; the other instances
    report no value.
- **Dashboards and the SLA alert follow the new definitions.**
  - The OMS Overview SLA panels say what each timer measures.
  - A panel shows outbox dwell p99 per topic.
  - The alert `oms-sla-latency` keeps its expressions and provisional thresholds. Its description
    and runbook state the new definition: a relay falling behind now raises it.

## Scope

### In scope

- `OrderSlaRecorder` and its callers in oms-core; recording after commit; the relay's recording of
  processing time and dwell.
- The `venue` tag on the four SLA histograms.
- The orders-by-state gauge: one grouped query, cache, leader only.
- The OMS Overview dashboard, the SLA alert's description and runbook, and the knowledge-base pages
  on SLA monitoring, FR-030, NFR-006 and observability.

### Out of scope

- **The persisted SLA timestamps.**
  - `ackTime` and `marketSendTime` on the order stay as stamped today, in the create's transaction.
    They are part of the order model, the Avro message and the snapshot.
  - Only the metrics change.
  - `market_round_trip` keeps measuring from `marketSendTime`.
- **New SLA thresholds.** NFR-006 has no agreed targets; the alert's thresholds stay provisional.
- **The REST response time** after commit. HTTP server metrics already cover it.
- **Moving the orders-by-state query to the replica.** The leader-only read meets the goal's "one
  instance or the replica" without a dependency on the replica's lag.
- **Other gauges that query the database** (outbox pending and oldest age). They were not part of
  R-17.

## Acceptance Criteria

- **AC-1** — Given a MARKET create over REST that is accepted, when its transaction commits, then
  `oms_order_time_to_ack_count` rises by exactly 1. Its recorded value is at least the time from the
  received time to the moment `PersistOrderTask` ran: an integration test delays the insert by
  200 ms and the recorded value is ≥ 200 ms.
- **AC-2** — Given a create that gets as far as setting its state and is then refused or fails before
  commit (a resent `clOrdId` rejected as a duplicate at flush), when it rolls back, then
  `oms_order_time_to_ack_count` and `oms_order_oms_processing_time_count` do not change.
- **AC-3** — Given a market order created while the outbox relay is held for 1 s, when the relay
  then publishes the order's creation and the broker acknowledges it, then
  `oms_order_oms_processing_time_count` rises by 1 with a value ≥ 1,000 ms. A client order (one
  that is not released downstream) records no processing time.
- **AC-4** — Given outbox rows on the orders and executions topics, when the relay is held for 1 s
  and then publishes them, then `oms_outbox_dwell_count{topic}` rises by the number of rows on each
  topic, and the recorded values are ≥ 1,000 ms. A row that fails or is dead-lettered records no
  dwell.
- **AC-5** — Given orders with `exDestination` set to a configured MIC (`XNYS`), to an unknown value
  (`my-broker-123`) and unset, when their SLA timers are recorded, then the `venue` tag is `XNYS`,
  `OTHER` and the default venue's MIC respectively. No SLA series carries an `exDestination` tag.
- **AC-6** — Given orders in several states, when `oms_orders_by_state` is read for all eight states
  twice within 15 s, then exactly one grouped query has run, and each state reads its count (0 for a
  state with no orders). After the interval, the next read runs the query again.
- **AC-7** — Given an instance that does not hold the scheduler leadership, when the gauge is read,
  then no query runs and the instance reports no value for `oms_orders_by_state`. The instance that
  holds it reports the counts.
- **AC-8** — Given the alert rule tests and the dashboards, when the rule-evaluation and
  dashboard-coverage tests run, then:
  - `oms-sla-latency` fires on a p99 processing time above its threshold and stays quiet below it;
  - `oms_outbox_dwell` is on a dashboard;
  - every dashboard query that uses the SLA histograms is valid against the new tags.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None. The order's persisted SLA timestamps are unchanged |
| Data (tables, migrations) | None |
| Events / Kafka topics | None. The relay measures its sends; what it sends is unchanged |
| Consumers (oms-ui, downstream) | Grafana dashboards and the alert, updated here. Mission control's AI tool lists `oms_orders_by_state` and `oms_order_time_to_market_bucket` by name; both keep their names. A query on the `exDestination` tag would break; none exists in this repository |
| Knowledge base | `capabilities/order-sla-monitoring.md`, `FR-030-measure-order-latency.md`, `NFR-006-order-latency-measurement.md`, `infrastructure/observability.md` (metrics, runbook of `oms-sla-latency`), `oms-core/README.md` if it names the timers, `log.md` (R-14, R-16, R-17 closed) |

## Open Questions

- [resolved] Redefine `oms_processing_time` or rename it? → Redefine it as received to published,
  keeping the name. The name and the documentation already say "until we released the order
  downstream". A rename would break the dashboards' history and the alert for no gain.
- [resolved] Should `time_to_ack` stop at the commit or at the REST response? → assumption: the
  commit. That is when the OMS has taken responsibility, and it is the same for REST and Kafka. The
  response time is in the HTTP server metrics.
- [resolved] Which instance reads orders by state? → assumption: the holder of the scheduler
  leadership (SPEC-0048), not the replica. The leader already exists, and reading the replica would
  make the gauge lag with replication.
- [resolved] What does a non-leader report for orders by state? → assumption: no value. The
  dashboards take `max by (state)` across instances, so the leader's value is what they show. The
  design picks how "no value" is exported.
- [resolved] Should the market-ack timers also wait for commit? → yes. The same flaw applies, and the
  same mechanism fixes it. Their values do not change.
- [deferred] Should `marketSendTime` on the order be stamped at publication instead of in the create
  transaction? → It is persisted data in the order model, the Avro message and the snapshots, so
  changing its meaning is a contract question. Until then `market_round_trip` measures from that
  stamp, which includes the commit and the outbox dwell; the SLA page will say so.
- [resolved] New alert for outbox dwell? → no. `oms-sla-latency` now covers dwell through processing
  time. The outbox already has its stuck and backlog-age alerts.
