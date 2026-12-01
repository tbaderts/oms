# Proposal — SPEC-0030: Implement execution bust and correction

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A venue sometimes breaks a trade it reported (a bust) or corrects its quantity or price, and an
operator sometimes has to cancel an execution by hand (a whack).

Today the OMS cannot process any of these.
- `ExecutionBustCmd` and `ExecutionWhackCmd` exist as Avro schemas but have no handler: REST answers
  501, and on Kafka an unknown command goes to the dead-letter topic. There is no correction command
  at all.
- Busts must therefore be fixed by hand in the database (technical debt TD-5, review finding 14).
- The order then shows quantities and an average price that include a trade that no longer exists,
  and booking cannot cancel or amend what it booked.

SPEC-0044 built the recording side: the `EXEC_BUST`, `EXEC_CORRECT` and `EXEC_WHACK` events with
`exec_id`, the execution status (APPLIED, BUSTED, CORRECTED), `FILLED → LIVE` in the state machine, and
`OrderEventAppender.appendExecutionLifecycleEvent`. What is missing is the processing:
- the commands;
- the quantity and state change on the order;
- what consumers receive. The booking paper's change E5 asks for an execution with ExecType `H` or
  `G` and a reference to the original `execId`.
- the ripple to the client order, now that order trees exist (SPEC-0022).

References: [Execution Reporting](../../../oms-knowledge-base/domain/concepts/execution-reporting.md)
§5–§7, [Booking Integration](../../../oms-knowledge-base/domain/concepts/booking-integration.md) §4.4
and E5, [Execution](../../../oms-knowledge-base/domain/model/execution.md).

## What Changes

- **Bust** (`ExecutionBustCmd`, from the venue) and **whack** (`ExecutionWhackCmd`, from an operator)
  take one execution off an order. It no longer counts, and the order's `cumQty`, `leavesQty`,
  `avgPx` and state are recomputed from the executions still applied. A FILLED order with quantity
  reopened goes back to LIVE.
- **Correction** (new `ExecutionCorrectCmd`) replaces one execution with a correcting execution that
  has its own `execId`, a new `lastQty` and `lastPx`, and refers to the original through `execRefId`
  (FIX ExecRefID 19). The original becomes CORRECTED, and the order is recomputed as for a bust.
- **What consumers see** (booking paper E5):
  - a bust or whack publishes an execution record with ExecType `H` that names the original in
    `execRefId`;
  - a correction publishes the correcting execution with ExecType `G` and `execRefId`;
  - both go on `oms_executions` and `oms_order_executions`, keyed by the tree's root like the fill,
    with the order after the change on `oms_orders`.
- **Order trees:** a bust, whack or correction of a market order's execution ripples to its client
  order in the same transaction: `cumQty`, `avgPx`, `leavesQty`, `placeQty` and the state. It is
  recorded as a client event caused by the market order's event.
- **Both paths:** the three commands are accepted over REST (`POST /api/commands`, cmd API) and over
  Kafka. Refused commands change nothing and are recorded in the command log.
- **Contracts, all additive:**
  - an optional `orderId` on `ExecutionBustCmd` and `ExecutionWhackCmd`;
  - a new `ExecutionCorrectCmd`;
  - an optional `execRefId` on `Execution` and `OrderExecution`;
  - the three commands in the OpenAPI command API;
  - any new event types in the query API.

## Scope

### In scope

- Processing of bust, whack and correction for an execution of a standalone order, a market order
  or, through the ripple, a client order's tree (two levels).
- Validation and refusals; idempotency; concurrency under the root lock.
- Published records (E5); replay.
- Documentation of the as-built behaviour.

### Out of scope

- **Approval workflows and permissions.** No desk approval of a bust or whack, and no auto-bust
  thresholds (Execution Reporting §5.2, §6.2). Commands apply when they arrive.
- **Venue changes.** The exchange simulator does not send busts or corrections.
- **Corrections of fields other than `lastQty` and `lastPx`.** No account or counterparty
  corrections.
- **Executions on a client order directly.** A client order has none; its quantities follow its
  market orders.
- **Booking itself** (the booking adapter), and UI changes to show busted rows.
- **Busts of executions on orders whose events were archived** (SPEC-0052 retention).

## Acceptance Criteria

Unless stated, S is a standalone LIMIT order for 1000 at 175, LIVE, with fill E1 (300 at 170) and
fill E2 (200 at 172): `cumQty` 500, `leavesQty` 500, `avgPx` 170.8.

- **AC-1** — Given S, when `ExecutionBustCmd(orderId S, executionId E1)` is processed, then:
  - S has `cumQty` 200, `leavesQty` 800, `avgPx` 172 and state LIVE;
  - E1 is BUSTED with `busted_at_version` equal to the new event's version;
  - S's log has an `EXEC_BUST` event with `exec_id` E1;
  - `oms_executions` and `oms_order_executions` each receive a record with ExecType `H`, `execId`
    E1, `execRefId` E1, `lastQty` 300 and the order's new `cumQty` 200;
  - `oms_orders` receives S.
- **AC-2** — Given an order for 500 FILLED by one fill F1 (500), when F1 is busted, then the order is
  LIVE with `cumQty` 0, `leavesQty` 500 and no `avgPx`.
- **AC-3** — Given an order cancelled (CXL) after a fill of 100, when that fill is busted, then
  `cumQty` is 0, `leavesQty` stays 0 and the state stays CXL.
- **AC-4** — Given S, when `ExecutionWhackCmd(orderId S, executionId E2)` is processed, then the
  quantities change as for a bust of E2 (`cumQty` 300, `avgPx` 170), E2 is BUSTED, the event is
  `EXEC_WHACK`, and the published records have ExecType `H` and `execRefId` E2.
- **AC-5** — Given S, when `ExecutionCorrectCmd(orderId S, execRefId E1, execId E1-C, lastQty 250,
  lastPx 171)` is processed, then:
  - E1 is CORRECTED;
  - a new execution E1-C (250 at 171, `execRefId` E1) is APPLIED;
  - S has `cumQty` 450, `leavesQty` 550 and `avgPx` (250 × 171 + 200 × 172) / 450;
  - S's log has an `EXEC_CORRECT` event naming E1;
  - both execution topics receive E1-C with ExecType `G` and `execRefId` E1.
  - **A correction that brings `leavesQty` to 0** makes a LIVE order FILLED.
  - **A correction that lowers a FILLED order's quantity** makes it LIVE.
- **AC-6** — Given S, when any of the following is processed, then it is refused with a reason, and
  nothing changes: S's `txNr`, its executions, `order_events` and the outbox. REST answers 400 with
  a problem detail; Kafka acknowledges without retry; the command log records REFUSED.
  - a bust, whack or correction naming an unknown order, an unknown execution, or no `orderId`;
  - a second bust of E1, a whack of a busted execution, or a bust or correction of a corrected one;
  - a correction whose `lastQty` or `lastPx` is not positive;
  - a correction whose `execId` already exists on S;
  - a correction that would take `cumQty` above `orderQty`.
- **AC-7** — Given a bust of E1 already applied with command id K, when a command with id K is
  delivered again (REST or Kafka), then it is refused as a duplicate: REST 409
  `urn:oms:error:duplicate-command`, and Kafka acknowledges it. S has exactly one `EXEC_BUST`.
- **AC-8** — Given a client order C (1000) with market orders M1 (400, FILLED by F1 400 at 170) and
  M2 (300, LIVE, F2 100 at 172), so that C has `cumQty` 500 and `placeQty` 700:
  - **when F1 is busted:**
    - M1 is LIVE with `leavesQty` 400;
    - C has `cumQty` 100, `leavesQty` 900, `avgPx` 172 and `placeQty` 700;
    - C records an event caused by M1's `EXEC_BUST`;
  - **when C was FILLED** before the bust, C goes back to LIVE;
  - **when M2 was cancelled** after F2 and F2 is then busted: M2 stays CXL with `leavesQty` 0, and C's
    `cumQty` and `placeQty` both fall by 100;
  - **when F2 is corrected** to 150 at 171: C's `cumQty` rises by 50 and its `avgPx` is recomputed
    over the tree's applied executions.
- **AC-9** — Given S, when a bust of E1 and a new fill E3 (100) on S are processed concurrently (5
  rounds), then both apply, S's `cumQty` is 300, versions are contiguous, and no command fails with
  a concurrency error.
- **AC-10** — Given the flows above, when each order is replayed from its event log, then the
  result equals its stored row (state, quantities, `avgPx`, `txNr`), and
  `OrderReplayService.executionsAt` before and after the bust shows E1 APPLIED, then not.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-knowledge-base (verified with their consumers: oms-streaming-service, oms-exchange-simulator, oms-price-service) |
| Contracts (OpenAPI / Avro) | Additive. Avro: optional `orderId` on `ExecutionBustCmd` and `ExecutionWhackCmd`, new `ExecutionCorrectCmd`, optional `execRefId` on `Execution` and `OrderExecution`. OpenAPI cmd API: the three commands (minor version). Query API: any new event types for the client ripple, and `execRefId` and `status` on the execution DTO where missing (minor version) |
| Data (tables, migrations) | `executions.exec_ref_id` exists (SPEC-0044); no new column expected |
| Events / Kafka topics | `EXEC_BUST`, `EXEC_CORRECT`, `EXEC_WHACK` are written for the first time; new client ripple events. ExecType `H` and `G` records on `oms_executions` and `oms_order_executions` |
| Consumers (oms-ui, oms-mcp-server, downstream) | oms-streaming-service forwards `oms_executions` records to the blotter, which shows them like fills (no UI change here). Booking (planned) gets what §4.4 needs. The simulator is unaffected |
| Knowledge base | Execution Processing capability, UC-006, FR-015, FR-016, Execution, Execution Reporting (status note), Order Event, interface pages, Order Capture (tree), technical-debt register (TD-5) |

## Open Questions

- [resolved] How does a command name the execution, given that `execId` is unique per order only? →
  assumption: by `orderId` plus `execId`. The existing `executionId` field carries the venue's
  `execId`, and an optional `orderId` is added (additive). A command without it is refused.
- [resolved] What `execId` does a bust record carry, given that the command brings no new id? →
  assumption: the original's `execId`, with ExecType `H` and `execRefId` = the original. A consumer
  tells it from the fill by ExecType. A correction brings its own new `execId`, as FIX does.
- [resolved] How does a bust on an order that is already finished (CXL, EXP, REJ, CLOSED) behave? →
  assumption: quantities change and the state stays, with `leavesQty` 0, as SPEC-0022 D10/D13 do for
  a late fill. Only FILLED reopens to LIVE.
- [resolved] What happens to the client's `placeQty` when a market order's fill is busted? →
  assumption: `placeQty` counts each market order's filled plus open quantity.
  - An open or FILLED market order reopens the busted quantity, so `placeQty` is unchanged.
  - A finished market order (CXL, EXP, REJ, CLOSED) does not reopen, so `placeQty` falls by the busted
    quantity, which becomes unplaced on the client again (AC-8).
- [resolved] Does a whack differ from a bust? → assumption: only in origin and event type
  (`EXEC_WHACK`, from an operator). The effect and the published ExecType `H` are the same, as
  SPEC-0044 recorded. Desk approval is out of scope.
- [resolved] Can a correction raise the quantity? → assumption: yes, up to `orderQty`; beyond it, it
  is refused as an overfill (AC-6).
- [resolved] What if a bust reopens a market order whose client has a pending cancel or replace
  (SPEC-0023)? → assumption: the reopened market order counts as open again, so the resolution
  rules apply unchanged. The design states the exact behaviour.
