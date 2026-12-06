---
type: Capability
title: "Order SLA Monitoring"
description: "Timestamping order checkpoints and exposing latency metrics for service-level monitoring."
tags: [sla, latency, metrics]
status: draft
updated: "2026-12-06T16:00:00Z"
maturity: "implemented"
commands: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T16:40:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/sla/OrderSlaRecorder.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/metrics/OrderFlowMetrics.java"
  - resource: "repo:oms-core/grafana/dashboards/oms-overview.json"
  - resource: "repo:oms-core/grafana/dashboards/oms-services.json"
  - resource: "repo:oms-core/grafana/provisioning/alerting/oms-rules.yml"
---
# Order SLA Monitoring

## Summary

The OMS measures how long it takes to acknowledge and route each order, split into its own processing and the broker round trip.

## Actors

Operations (Prometheus / Grafana).

## Behaviour

Checkpoints follow the FIX TrdRegTimestamps model (770=2 TimeIn, 770=3 TimeOut, 770=4 BrokerReceipt).

## Metrics and dashboards

oms-core pushes its metrics over OTLP to Mimir (SPEC-0033). Names in Mimir drop the dots, with no
`_total` suffix; timers and distributions arrive as `_bucket`/`_count`/`_sum`/`_max`, timers in
milliseconds.

| Meter | In Mimir | What it shows |
|---|---|---|
| `oms.order.time_to_ack`, `oms_processing_time`, `market_round_trip`, `time_to_market` | `oms_order_<name>_bucket` | SLA latencies (above) |
| `oms.order.events{event}` | `oms_order_events` | Order events appended to `order_events`, one per event type (`NEW_ORDER`, `ACK`, `PARTIAL_FILL`, `FILL`, `CXL_REQUEST`, `CXL`, `CXL_REJ`, `REJ`, `EXP`, `CLOSE`), counted after the transaction commits; a refused or rolled-back command counts nothing (SPEC-0038) |
| `oms.orders.by_state{state}` | `oms_orders_by_state` | Orders currently in each state, read from `orders` when collected (SPEC-0038) |
| `oms.executions.quantity{side}` | `oms_executions_quantity_count` / `_sum` | Fills and filled quantity by side, after commit; a duplicate fill records nothing (SPEC-0038) |
| `oms.commands.consumed{type,outcome}` | `oms_commands_consumed` | Kafka commands applied, refused or failed |
| `oms.outbox.pending`, `stuck`, `oldest.age` | `oms_outbox_*` | Outbox backlog |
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
**250 ms**. These limits are **provisional** defaults until NFR-006 has agreed targets; change them
in the rules file. The outbox signals alert too: `oms-outbox-stuck` (any parked row for 1 min) and
`oms-outbox-backlog-age` (oldest pending row older than 60 s for 2 min), both `critical`.

## Use cases

- [UC-013 Monitor order latency and processing](use-cases/UC-013-monitor-latency.md)

## Requirements

- [FR-030 Measure order latency at SLA checkpoints](functional-requirements/FR-030-measure-order-latency.md)
- [NFR-006 Order latency measurement](non-functional-requirements/NFR-006-order-latency-measurement.md)

## Interfaces and domain

[Order](../domain/model/order.md) (checkpoint fields).

## Known gaps

- No agreed latency targets: the SLA alert's limits are provisional (see Alerts).
- `leg` is not populated yet, so client and market orders are not separated in practice.

## Verification

`OrderSlaRecorderTest`, `OrderLifecycleCommandProcessorTest` (accept cases), `OrderFlowMetricsTest`,
`OrderFlowMetricsIntegrationTest`, `EndOfDayMetricsTest`, `GrafanaDashboardsTest`, the alert-rule
tests `AlertRulesProvisioningTest` and `AlertRuleEvaluationTest` (SPEC-0100), and the S38 and S100
checks of `oms-core/scripts/lgtm-smoke-test.ps1` (every dashboard query returns data; the alert
rules are loaded and Normal). Conventions: [Testing Patterns](../delivery/testing.md).
