---
type: Capability
title: "Order SLA Monitoring"
description: "Timestamping order checkpoints and exposing latency metrics for service-level monitoring."
tags: [sla, latency, metrics]
status: draft
updated: "2026-12-28T19:30:00Z"
maturity: "implemented"
commands: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T16:40:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/sla/OrderSlaRecorder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/metrics/OrderFlowMetrics.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/calendar/VenueResolver.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/SlaTimerIntegrationTest.java"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-services.json"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
---
# Order SLA Monitoring

## Summary

The OMS measures how long it takes to acknowledge and route each order, split into its own processing and the broker round trip.

## Actors

Operations (Grafana on Mimir).

## Behaviour

Checkpoints follow the FIX TrdRegTimestamps model (770=2 TimeIn, 770=3 TimeOut, 770=4 BrokerReceipt).
The order stores four of them: `orderReceivedTime` (the REST controller or the Kafka listener),
`ackTime` and `marketSendTime` (stamped in the create's pipeline, before the insert) and
`marketAckTime` (the venue's accept).

What each timer measures (SPEC-0139). A timer is recorded only once the transaction that stamped it
commits, so a create or an ack that rolls back (refused, duplicate, failed) records nothing.

| Timer | From | To | Recorded by |
|---|---|---|---|
| `oms.order.time_to_ack` | `orderReceivedTime` | the create's commit, measured then: it includes the insert, the event append and the commit | the create's commit |
| `oms.order.oms_processing_time` | `orderReceivedTime` | the broker's acknowledgement of the outbox row that publishes the order's creation (`eventId` 1); it includes the time in the outbox. Market orders only: a client order (leg CLI) is never released | the outbox relay, once its drain commits |
| `oms.order.market_round_trip` | `marketSendTime` | the venue's accept. `marketSendTime` is stamped in the create, so this includes the commit and the time in the outbox | the accept's commit |
| `oms.order.time_to_market` | `orderReceivedTime` | the venue's accept | the accept's commit |

The persisted `ackTime` and `marketSendTime` are earlier than the ends of the first two timers.
The four timers are tagged `leg` and `venue`: the order's venue (`exDestination`, else
`securityExchange`) when it has a trading calendar, `OTHER` for any other named venue, the default
venue when none is named. A free `exDestination` never becomes a tag value.
`leg` is `CLI` for a client order and `MKT` for a market order, which an order created without a leg becomes
(SPEC-0022). A client order is never sent to a venue, so it has `time_to_ack` only.

## Metrics and dashboards

oms-core pushes its metrics over OTLP to Mimir (SPEC-0033). Names in Mimir drop the dots, with no
`_total` suffix; timers and distributions arrive as `_bucket`/`_count`/`_sum`/`_max`, timers in
milliseconds.

| Meter | In Mimir | What it shows |
|---|---|---|
| `oms.order.time_to_ack`, `oms_processing_time`, `market_round_trip`, `time_to_market` | `oms_order_<name>_bucket` | SLA latencies (above) |
| `oms.order.events{event}` | `oms_order_events` | Order events appended to `order_events`, one per event type (`NEW_ORDER`, `ACK`, `PARTIAL_FILL`, `FILL`, `CXL_REQUEST`, `CXL`, `CXL_REJ`, `REJ`, `EXP`, `CLOSE`), counted after the transaction commits; a refused or rolled-back command counts nothing (SPEC-0038) |
| `oms.orders.by_state{state}` | `oms_orders_by_state` | Orders currently in each state (SPEC-0038): one grouped count of `orders`, at most every 15 s (`oms.metrics.orders-by-state.refresh`), by the instance that held the scheduler leadership at its last scheduled check (the gauge itself never takes the role or checks the session); the others report no value (`NaN`). Aggregate it with `max by (state)`, never `sum`, which a `NaN` turns into `NaN`. If no instance runs a scheduler job (expiry poll, reconciler, retention, partition maintenance all disabled), no instance holds the role and the metric has no value (SPEC-0139) |
| `oms.executions.quantity{side}` | `oms_executions_quantity_count` / `_sum` | Fills and filled quantity by side, after commit; a duplicate fill records nothing (SPEC-0038) |
| `oms.commands.consumed{type,outcome}` | `oms_commands_consumed` | Kafka commands applied, refused or failed |
| `oms.outbox.pending`, `stuck`, `oldest.age` | `oms_outbox_*` | Outbox backlog |
| `oms.outbox.dwell{topic}` | `oms_outbox_dwell_bucket` | Each published row's time from its creation to the broker's acknowledgement, per topic, after the relay's drain commits (SPEC-0139) |
| `oms.end-of-day.orders{step,venue}`, `failures{step,venue}` | `oms_end_of_day_*` | End-of-day expiries and closes, per venue (SPEC-0104); present at 0 from startup for every configured venue |
| `oms.trading-calendar.unknown-venue{venue}` | `oms_trading_calendar_unknown_venue` | Orders naming a venue without a trading calendar, which fell back to the default venue (SPEC-0104) |
| `oms.trading-calendar.coverage.days{venue}` | `oms_trading_calendar_coverage_days` | Days of holiday data left in a venue's calendar (SPEC-0104) |

Every series carries `service_name`. The order-flow series exist at 0 from startup.

Grafana provisions two dashboards from `oms-core/grafana/dashboards` into the **OMS** folder
(read-only in the UI; change the JSON in the repository):
- **OMS Overview** (`oms-overview`): order events, orders by state, fills and filled quantity,
  commands consumed, SLA p99, outbox, end of day, oms-core warnings and errors;
- **OMS Services** (`oms-services`), per `service_name`: HTTP rate, errors and p95, JVM memory,
  CPU, threads, Kafka records and lag, warnings and errors, recent traces.

## Alerts

Grafana alerts on these signals through rules provisioned from
`oms-core/grafana/provisioning/alerting/oms-rules.yml` (SPEC-0100; rule table and runbooks in
[Observability](../infrastructure/observability.md#alerts)). The SLA rule `oms-sla-latency`
(`warning`) fires when, over the last 5 minutes and with at least one order in that window, p99
`oms_order_time_to_ack` is above **1 s** or p99 `oms_order_oms_processing_time` is above
**250 ms**. Since processing time runs to publication, an outbox that falls behind raises it too. These limits are **provisional** defaults until NFR-006 has agreed targets; change them
in the rules file. The outbox signals alert too: `oms-outbox-stuck` (any parked row for 1 min) and
`oms-outbox-backlog-age` (oldest pending row older than 60 s for 2 min), both `critical`, and
`oms-outbox-backlog-size` (more than 1,000 pending rows for 5 min, provisional), a `warning`.

## Use cases

- [UC-013 Monitor order latency and processing](use-cases/UC-013-monitor-latency.md)

## Requirements

- [FR-030 Measure order latency at SLA checkpoints](functional-requirements/FR-030-measure-order-latency.md)
- [NFR-006 Order latency measurement](non-functional-requirements/NFR-006-order-latency-measurement.md)

## Interfaces and domain

[Order](../domain/model/order.md) (checkpoint fields).

## Known gaps

- No agreed latency targets: the SLA alert's limits are provisional (see Alerts).

## Verification

`OrderSlaRecorderTest`, `OrderLifecycleCommandProcessorTest` (accept cases), `OrderFlowMetricsTest`,
`SlaTimerIntegrationTest` and `OutboxRelayTest` (SPEC-0139: after commit, to publication, dwell),
`VenueResolverTest` (the venue tag),
`OrderFlowMetricsIntegrationTest`, `EndOfDayMetricsTest`, `GrafanaDashboardsTest`, the alert-rule
tests `AlertRulesProvisioningTest` and `AlertRuleEvaluationTest` (SPEC-0100), and the S38 and S100
checks of `oms-core/scripts/lgtm-smoke-test.ps1` (every dashboard query returns data; the alert
rules are loaded and Normal). Conventions: [Testing Patterns](../delivery/testing.md).
