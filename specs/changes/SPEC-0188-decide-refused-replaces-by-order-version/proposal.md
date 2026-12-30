# Proposal — SPEC-0188: Decide refused replaces by order version

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

When a client order is replaced, its open market orders are asked first. Once none of them is pending,
`PendingRequestResolver` decides the client's request: it is refused if a market order that is still open refused
it *since the request*. "Since" is tested by comparing `order_events.id`
(`OrderRepository.existsOpenChildRefusedReplaceSince`).

Those ids are drawn in blocks of 50 per instance, so they do not follow commit order once two oms-core instances
run. Example: instance B stores the client's request as event 51, and instance A stores the venue's refusal as
event 10. The query finds no refusal above 51, so the client order takes the new price while its market order keeps
the old one.

One instance is not affected, so nothing fails today. NFR-011 promises safe operation with several instances, and
no two-instance test covers a replace. If we do nothing, the fault appears with the second instance, as a wrong
price without an error. It is finding 1 of the
[architecture review](../../docs/oms-core-architecture-review-2026-12-30.md). The code was read; the fault was not
reproduced.

## What Changes

- A client order's replace is decided by the versions of the client order's own events, not by event ids. The
  outcome is the same whichever instances handle the request and the venue's answer.
- The unused query `existsByRootOrderIdAndEventAndIdGreaterThan` is removed.
- The build fails if an oms-core query compares or orders by the id of an order event.
- With one instance, behaviour does not change.

## Scope

### In scope

- The decision on a client order's pending replace.
- A test in which the refusal has a lower event id than the request.
- The build check on order event ids.

### Out of scope

- How event ids are numbered, and any renaming (SPEC-0190).
- Which refusals count: only one by a market order that is still open does, as today (SPEC-0023 D12).
- The replace faults TD-25, TD-38 and TD-39.

## Acceptance Criteria

- **AC-1** — Given two oms-core instances on one database and a client order with one open market order, when the
  replace request is stored with a higher event id than the market order's later refusal, then the client order
  keeps its price, its cancel state is `REJ`, and its last event is `REPLACE_REJ`.
- **AC-2** — Given the same setup, when the venue confirms the replace instead, then the client order takes the new
  price and its last event is `REPLACE`.
- **AC-3** — Given a client order with two open market orders, when one refuses the replace and the other then
  confirms it, then the client order keeps its price and its last event is `REPLACE_REJ`.
- **AC-4** — Given a market order that refused the replace and was then filled in full while another market order was
  still pending, when that other one confirms, then the client order takes the new price.
- **AC-5** — Given a client order whose earlier replace was refused, when a second replace is confirmed by every open
  market order, then the client order takes the second price; the earlier refusal does not count.
- **AC-6** — Given the oms-core sources, when `./gradlew test` runs, then it fails if a repository query compares or
  orders by the id of `OrderEvent`, and it passes on the code of this ticket.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None in shape |
| Consumers (oms-ui, downstream) | None |
| Knowledge base | `domain/concepts/order-tree.md` (how a pending replace is decided), `capabilities/non-functional-requirements/NFR-011` (its evidence) |

## Open Questions

- [resolved] Wait for SPEC-0190, whose numbering also removes the cause? → No. This fix is small, and a decision by
  version stays correct however ids are numbered.
