---
type: Assessment
title: "Technical Debt Register"
description: "Known shortcuts, gaps and open review findings of the OMS, each with its impact, where it is, and the planned fix or ticket; kept current by the tickets that add or remove debt."
tags: [technical-debt, architecture, review, backlog]
status: draft
updated: "2026-12-14T13:00:00Z"
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-contracts/build.gradle"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/OrderQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/security/AccountEntitlementSpecifications.java"
---
# Technical Debt Register

What the OMS knowingly owes. Each item says what is wrong, why it matters and what would fix it.
A ticket that adds a shortcut adds a row; a ticket that removes one deletes its row and says so in
its log. Items found by a capability review are also listed under that capability's *Known gaps*.

Severity: **H** risks wrong behaviour or data, **M** costs effort or performance, **L** is untidy.

## Open (verified against the code on 2026-11-14)

| # | Sev | Debt | Where | Impact | Fix |
|---|---|---|---|---|---|
| TD-6 | M | The Order Lifecycle specification disagrees with the state machine (NEW → REJ, NEW → CXL, UNACK → FILLED) | [Order Lifecycle](../../domain/concepts/order-lifecycle.md), `OrderStateMachineConfig` | Readers and agents can build on transitions the code refuses | Decide which is right; rewrite the specification or change the machine |
| TD-10 | L | `leg` is not populated, so client and market orders are not separated in the SLA metrics. (The alerting half is done: SPEC-0100 provisions Grafana alert rules for SLA latency, outbox, dead letters, replica lag and leadership; the SLA limits stay provisional until NFR-006 has targets.) | [Order SLA Monitoring](../../capabilities/order-sla-monitoring.md) | Client and market latency cannot be told apart | Populate `leg` with order trees |
| TD-15 | H | The Kafka `commands` topic is unauthenticated and not role-checked: any producer that reaches the broker can send venue or operations commands (accept, fill, bust, close), and its `producer` header can be spoofed. REST commands are role-checked since SPEC-0098 | `CommandListener`, the broker's listeners in `docker-compose.yml` | Review finding S-3 stays open on the Kafka path: a client system with broker access could forge fills | Kafka authentication (SASL) and topic ACLs, then a role per producer; a ticket outside SPEC-0097..0111 |
| TD-18 | M | oms-core's tradable instruments are a one-time snapshot of the price service's US listing (changelog 029, 2026-12-14; SPEC-0123), not synchronised with its daily-refreshed `InstrumentCatalog`. Instruments listed later are searchable but not tradable; delisted ones stay active | [Reference Data](../../domain/model/reference-data.md), `029-instrument-listing.yaml`, `InstrumentCatalog` | Traders see newly listed symbols marked *Not tradable*; orders for delisted symbols pass `instrument-known` and fail at the venue | A scheduled or event-driven sync (e.g. a reference-data topic from the price service) that adds and deactivates rows; until then, refresh with a new changeset |
| TD-16 | L | Watch item (SPEC-0105): a restricted reader's order search filters `account IN (…)` under the default `id DESC` sort with a limit. `orders` has `idx_orders_account_state` (SPEC-0103), but no `(account, id)` index serving that sort | `AccountEntitlementSpecifications`, `orders` | A reader entitled to a small share of a large book may page slowly | If restricted searches get slow, add an `(account, id)` index in a new changelog, on the primary and the archive replica |

## Findings of the November review, not re-verified here

From the [event sourcing and CQRS review](../assessments/event-sourcing-cqrs-review-2026-11-07.md)
(section on findings). They may have been addressed by later tickets; check the code before acting:

- **F-7** (M) publication latency floor from the relay's poll interval.
- **F-14** (L) projection outbox payloads encoded and decoded with possibly different schemas
  across a deployment.
- **F-15** (M) projection rebuild loads everything into memory and locks the table.
- **F-19** (L) no aggregate-level test fixture.

## Resolved since the reviews

TD-7, `order_events`, `executions` and `outbox` growing without bound, was resolved by SPEC-0052:
the event log is partitioned and closed orders are archived to the replica; see
[Retention and Archive](../concepts/retention-and-archive.md).

TD-8, the streaming service's RSocket routes tested only by calling controller methods, is resolved:
`EntitledStreamIntegrationTest` and `RSocketAuthenticationIntegrationTest` drive the routes over a
real RSocket requester (SPEC-0097, SPEC-0105), and `TradeBlotterControllerRoutesTest` pins the route
set.

TD-11, the knowledge index built only at startup, left this register with the knowledge server: it
lives in the knowledge-server repository now (SPEC-0080), and its debt is tracked there.

The streaming service's own code analysis of February 2026 (`oms-streaming-service/ANALYSIS.md`,
deleted in SPEC-0117) was re-checked against the code: the double snapshot subscription, the
unbounded caches, the reflection-based filter, Kafka auto-commit, the missing authentication and
CORS findings are all gone (SPEC-0018, SPEC-0071, SPEC-0097, SPEC-0105, SPEC-0114).

Review finding O-1, operational conditions (stuck outbox, dead letters, replica lag, relay
leadership, SLA breaches) seen only by looking at dashboards, was closed by SPEC-0100: Grafana alert
rules provisioned from the repository notify the `oms-webhook` contact point; see
[Observability](../../infrastructure/observability.md#alerts). The alerting half of TD-10 went with it.

Review finding S-4, any authenticated reader could see every account's orders and fills, was closed
by SPEC-0105: the query API and the streaming service return only the accounts in the token's
`oms_accounts` claim (`*` for all); see [Query Engine](../../framework/query-engine.md#entitlements).

TD-9, no trading calendar and one end of day for the whole OMS (review finding C-6), left this
register in SPEC-0104: DAY and session-bound orders expire at the end of their venue's next trading
session from per-venue calendars (`oms.trading-calendar.*`, shipped `trading-calendar.yml`), and end
of day runs per venue, only on its trading days. Remaining gaps, listed under the capability's *Known
gaps* ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)): no trading-hours
enforcement, and the calendar comes from hand-maintained configuration, not an external source.

TD-4, order validation as a hard-coded task tested for one rule only (review finding C-2), left this
register in SPEC-0102: the order rules are a declared list (`OrderRules`) evaluated by
`ValidateOrderTask`, every rule id has a pass and a refuse case in `OrderRulesTest` with a guard that
fails when a rule has none, and the missing rules (positive price and stop price, a price on
STOP_LIMIT, known and active instrument and account) were added. FR-002 is implemented.

TD-1, Jackson 2 (`com.fasterxml.jackson.databind`) in `JsonHelper` against policy P-12, left this
register in SPEC-0109: `JsonHelper` now uses Jackson 3 (`tools.jackson.databind`), so no Jackson 2
data-binding import is left in oms-core.

TD-2, an unused vector-database container in compose (left over from before the knowledge server
moved to an embedded Lucene index), was removed in SPEC-0061.

TD-12, the knowledge server without an actuator, left this register in SPEC-0080: the server moved
to its own repository (knowledge-server, `kb-server`, which has a `/api/kb/health` endpoint), and
its share of TD-1 (Jackson 2 in `EmbeddingService`, `OrderQueryClient`) went with it.

TD-3, the hand-written REST read API (`/api/orders`, `OrderController`) outside the contracts, was
resolved in SPEC-0021: one order and the order tree became the contracted `getOrder` and
`getOrderTree` of the query API, with integration tests, and `/api/orders/**` was removed.
Executions had already moved to the contracted execution search in SPEC-0070.


Going by the tickets that closed them: F-1 execution lifecycle in the log (SPEC-0044); F-2 refused
commands leave a trace and F-13 duplicate command ids (SPEC-0046); F-3, F-4 fill write set and
sequences (SPEC-0047); F-5, F-6, F-8, F-16 several instances, relay leader, listener concurrency,
scheduler leader (SPEC-0048); F-10, F-12 event metadata, change diffs, reconciliation (SPEC-0049);
F-11 `CancelState` in a state machine (`CancelStateMachineConfig`, SPEC-0044).

TD-14, the knowledge base checks missing from `spec verify`, was resolved by SPEC-0121. The
`oms-knowledge-base` module now runs `okf-check`, its tests, `check-kb-refs`, docs-check and the
docs-check tests, so a ticket whose modules include `oms-knowledge-base` cannot pass verify with it broken.
`tools/docs-check/test/kb-gate.test.mjs` keeps the list in place.

TD-17, the leftovers of the August 2026 architecture review, was resolved by SPEC-0120:
- every `spring` generator task targets Spring Boot 4 (`useSpringBoot4`). The generated sources are
  identical to the Boot 3 ones apart from the `@Generated` line;
- the sample `oms-core/src/main/resources/test.txt` and the streaming service's `static/test.html`
  are deleted;
- oms-core and oms-ui use `layout.buildDirectory`.

oms-contracts' `verifyBuildHygiene`, part of `./gradlew check`, fails if any of these comes back.

TD-5, `ExecutionBustCmd` and `ExecutionWhackCmd` without a handler (busts fixed by hand in the
database), was resolved in SPEC-0030: busts, whacks and the new `ExecutionCorrectCmd` are processed
by `ExecutionLifecycleCommandProcessor`, ripple to client orders, and publish ExecType H or G records
with `execRefId`.
