# Design — SPEC-0030: Implement execution bust and correction

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**What SPEC-0044 built**, the recording side:
- `Event.EXEC_BUST`, `EXEC_CORRECT` and `EXEC_WHACK`, with `order_events.exec_id`.
- `ExecutionStatus` APPLIED / BUSTED / CORRECTED, with `ExecutionStatusMachineConfig`:
  APPLIED→BUSTED, APPLIED→CORRECTED, CORRECTED→BUSTED.
- `executions.busted_at_version` and `executions.exec_ref_id`; the latter is mapped as
  `Execution.execRefId` and never set.
- `FILLED → LIVE` in both order machines (`OrderStateMachineConfig.product()` and `client()`).
- `OrderEventAppender.appendExecutionLifecycleEvent(order, execId, event, command)`
  (`oms-core/.../service/OrderEventAppender.java:287`). It checks the status transition, appends
  the event, sets the status and `busted_at_version`, and stages an `OrderExecution` copy with
  ExecType H or G on `oms_order_executions` (`ExecutionLifecycleEffect`).

**Missing:**
- No processor. `CommandDispatcher` answers `Unsupported` (REST 501), and `CommandListener` has no
  mapping, so a Kafka message dead-letters.
- `ExecutionBustCmd` and `ExecutionWhackCmd` exist in Avro only (`executionId`), not in the
  OpenAPI command API. No correction command exists.

**How a fill works today, the closest example** (`service/execution/ExecutionCommandProcessor`):
- `TreeLock.lock` locks the root first. The pipeline then runs:

  | Order | Task |
  |---|---|
  | 75 | `DeduplicateCommandTask` |
  | | `CheckExpectedVersionTask` |
  | | `ValidateExecutionTask` |
  | 200 | `CalculateOrderQuantitiesTask`: `avgPx` from `ExecutionRepository.sumNotionalByOrderId`, APPLIED only |
  | 300 | `DetermineOrderStateTask` |
  | | `PersistExecutionTask` |
  | | `UpdateOrderTask` |
  | 500 | `PublishExecutionEventTask` → `appendExecutionEvent`, with a pointer outbox row on `oms_executions` |
  | | `ProjectTask` → `OrderExecutionProjection`: upserts `order_execution_projection` and stages the `OrderExecution` on `oms_order_executions` |
  | 1000 | `RippleToParentTask` |
- The ripple uses `ParentEffects`. A fill adds `lastQty` to the client's `cumQty`, and `avgPx`
  comes from `sumNotionalByRootOrderId`.
- `ProjectionRebuilder` rebuilds the projection from fill events only.

**The lifecycle pipeline** (`OrderLifecycleCommandProcessor`) is the model for a command that changes
an existing order without a new fill. Its refusals are results, rolled back, with the reason.

**Specs read:**
- [Execution Reporting](../../../oms-knowledge-base/domain/concepts/execution-reporting.md) §2.2,
  §5–§8;
- [Booking Integration](../../../oms-knowledge-base/domain/concepts/booking-integration.md) §4.4 and
  E5;
- [Execution](../../../oms-knowledge-base/domain/model/execution.md), [Order Quantity
  Calculations](../../../oms-knowledge-base/domain/concepts/order-quantity-calculations.md);
- SPEC-0022 design (D9, D10, D13) and SPEC-0023 design (D11, D12).

## Approach

A new processor, `ExecutionLifecycleCommandProcessor` (`service/execution`), handles
`ExecutionBustCmd`, `ExecutionWhackCmd` and `ExecutionCorrectCmd` with one pipeline. The fill pipeline
and the lifecycle pipeline are its siblings.

```mermaid
sequenceDiagram
  participant D as CommandDispatcher (REST / Kafka)
  participant P as ExecutionLifecycleCommandProcessor
  participant T as tasks (under the root lock)
  participant A as OrderEventAppender
  D->>P: bust / whack / correct
  P->>P: TreeLock.lock(orderId) (root first)
  P->>T: dedup → expected version → validate → apply (quantities, state, save)
  T->>A: appendExecutionLifecycleEvent (event, status, correcting execution, oms_executions)
  T->>T: ProjectTask (projection row + OrderExecution on oms_order_executions)
  T->>T: RippleToParentTask (client cumQty, avgPx, placeQty, state; CHILD_EXEC_*)
```

**What-Changes → where:**

| Proposal bullet | Where |
|---|---|
| Bust and whack | `ExecutionLifecycleAction.BUST` / `WHACK`; `ValidateExecutionLifecycleTask`; `ApplyExecutionLifecycleTask` |
| Correction | `ExecutionCorrectCmd`; `ExecutionLifecycleAction.CORRECT`; the correcting execution saved by the appender |
| What consumers see (E5) | `execRefId` on `Execution` and `OrderExecution`; bust: a full `Execution` payload with ExecType H on `oms_executions`; correction: a pointer to the correcting execution (stored ExecType G); `ProjectTask` for `oms_order_executions` |
| Order trees | `ParentEffects` rows for `EXEC_BUST`, `EXEC_WHACK`, `EXEC_CORRECT`; `RippleToParentTask` both directions; `CHILD_EXEC_BUST`, `CHILD_EXEC_CORRECT` |
| Both paths | OpenAPI command API; `CommandListener` mapping; `CommandDispatcher` route |
| Contracts | below |

### Pipeline (`ExecutionLifecyclePipeline`)

| Order | Task | Does |
|---|---|---|
| 75 | `DeduplicateCommandTask` (existing) | A command id the order already applied is refused as a duplicate (AC-7) |
| 80 | `CheckExpectedVersionTask` (existing) | As for every command |
| 100 | **`ValidateExecutionLifecycleTask`** (new) | Loads the execution by `(orderId, execId)`; checks the status transition and, for a correction, its values and the tree (below) |
| 200 | **`ApplyExecutionLifecycleTask`** (new) | Computes the order's new `cumQty`, `leavesQty`, `avgPx` and state; saves the order |
| 500 | **`RecordExecutionLifecycleTask`** (new) | `appendExecutionLifecycleEvent`; puts `eventVersion`, and the record execution for projection, in the context |
| 600 | `ProjectTask` (existing) | Upserts the projection row of the record execution; stages the `OrderExecution` |
| 1000 | `RippleToParentTask` (existing, extended) | Client order, through `ParentEffects` |

### Quantities on the order (`ApplyExecutionLifecycleTask`)

Let `x` be the execution taken off. For a correction, `c` is the correcting execution.

- `cumQty' = cumQty − x.lastQty (+ c.lastQty)`.
- **Open order** (LIVE or FILLED): `leavesQty' = orderQty − cumQty'`.
  **Finished order** (CXL, EXP, REJ, CLOSED): `leavesQty' = 0`, as SPEC-0022 D13 does.
- `avgPx' = (sumNotionalByOrderId − x.lastQty·x.lastPx (+ c.lastQty·c.lastPx)) / cumQty'`, at scale 8
  HALF_EVEN. When `cumQty'` is 0, `avgPx'` is null.
  - The sum still counts `x`, because its status changes later, in the appender.
- **State:**
  - FILLED with `leavesQty'` > 0 becomes LIVE;
  - LIVE with `leavesQty'` = 0 becomes FILLED (a correction up);
  - every other state stays.
  - A change is checked with `OrderStateMachines.forOrder(order).isValidTransition`; an invalid one
    fails the task.
- `transactTime` is set to now.

### Validation (`ValidateExecutionLifecycleTask`): refusals, nothing written

The task calls `context.markValidationFailed(reason)` and the pipeline stops; the processor rolls
back.

| Check | Reason |
|---|---|
| `orderId` missing (checked in the processor, before locking) | "orderId is required to name the execution" |
| Order unknown (processor) | "Order not found: X" |
| No execution `execId` on the order | "No execution E on order X" |
| Status transition not allowed (`ExecutionStatusMachineConfig`): bust or whack needs APPLIED, a correction needs APPLIED. CORRECTED→BUSTED is in the machine, but SPEC-0030 refuses a bust of a corrected execution: the correcting execution is the one to bust | "EXEC_BUST not allowed for execution E of order X in status BUSTED" |
| A correction's `lastQty` or `lastPx` not positive | "lastQty must be positive" / "lastPx must be positive" |
| A correction's `execId` blank, or already on the order | "Execution E1-C already exists on order X" |
| `cumQty'` > `orderQty` | "Correction would cause cumQty (…) to exceed orderQty (…)" |
| A market order under a client, where the client's `cumQty` or `placeQty` would exceed its `orderQty` after the ripple (correction up) | "Correction would overfill client order C" |

### Correcting execution

`c` is built from the command: `orderId`, `execId`, `lastQty`, `lastPx`, `transactTime` (now when
absent), `execType` "G", `execRefId` = `x.execId`.
- The instrument (`symbol`, `securityId`, `securityIdSource`), `lastMkt` and `lastCapacity` are copied
  from `x`.
- `cumQty`, `leavesQty` and `avgPx` are the order's after the change.
- It is saved with status APPLIED, `order_version` = the `EXEC_CORRECT` event's version, and
  `root_order_id` set (`Execution.recordApplied`).

### Ripple (`ParentEffects`, `RippleToParentTask`)

`ParentEffects.of(childEvent, before, after, lastQty)` gains a third kind, **`Kind.EXECUTION`**, for
`EXEC_BUST`, `EXEC_WHACK` and `EXEC_CORRECT`:
- `cumQtyDelta = after.cumQty − before.cumQty`;
- `placeQtyDelta = (after.cumQty + after.leavesQty) − (before.cumQty + before.leavesQty)`. A market
  order's placed footprint is its filled plus open quantity:
  - an open child reopens what is busted, so the delta is 0;
  - a finished child doesn't, so the delta equals `cumQtyDelta` (proposal assumption);
- parent event: `CHILD_EXEC_BUST` for bust and whack, `CHILD_EXEC_CORRECT` for a correction.

`RippleToParentTask`:
- The child's event comes from `context.getEvent()` when it is one of the three, instead of the
  FILL/PARTIAL_FILL derived from `context.getExecution()`.
- **`Kind.EXECUTION`:**
  - `avgPx` = `sumNotionalByRootOrderId / cumQty`, or null at 0. It runs after the appender, so the
    statuses are already updated.
  - **State:** a LIVE client at `leavesQty` 0 becomes FILLED; a FILLED client with `leavesQty` > 0
    becomes LIVE. Both are checked against the client machine.
  - **A finished client** (CXL, EXP, CLOSED) keeps its state and `leavesQty` 0, as today.
- After the client's event, `PendingRequestResolver` runs as for any child event (SPEC-0023 D11).

## Contract Changes

All additive (P-04). `oms-cmd-api.yml` goes from 3.6.0 to **3.7.0**, `oms-query-api.yml` from 2.10.0
to **2.11.0**.

**Avro, `ExecutionBustCmd.avsc` and `ExecutionWhackCmd.avsc`:** document `executionId`, and add at the
end:
```json
{ "name": "orderId", "type": ["null", "string"], "default": null,
  "doc": "The order the execution belongs to; execId is unique per order only. Required by oms-core (SPEC-0030)." }
```
`executionId`'s doc becomes "The venue's execId of the execution to bust (whack)".

**Avro, new `ExecutionCorrectCmd.avsc`:**
```json
{ "namespace": "org.example.common.model.msg", "type": "record", "name": "ExecutionCorrectCmd",
  "doc": "The venue corrected an execution (FIX ExecType G): a correcting execution replaces it (SPEC-0030).",
  "fields": [
    { "name": "header", "type": "org.example.common.model.msg.CommandHeader" },
    { "name": "orderId", "type": "string" },
    { "name": "execRefId", "type": "string", "doc": "The execId of the execution corrected (FIX ExecRefID 19)." },
    { "name": "execId", "type": "string", "doc": "The correcting execution's own execId." },
    { "name": "lastQty", "type": {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8} },
    { "name": "lastPx", "type": {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8} },
    { "name": "transactTime", "type": ["null", {"type": "long", "logicalType": "timestamp-millis"}], "default": null }
  ] }
```

**Avro, `Execution.avsc` and `OrderExecution.avsc`:** add at the end:
```json
{ "name": "execRefId", "type": ["null", "string"], "default": null,
  "doc": "FIX ExecRefID (19): on a bust (ExecType H) or correction (G), the execId it refers to (SPEC-0030)." }
```

**OpenAPI `oms-cmd-api.yml`:** the discriminator gains
`ExecutionBustCmd`, `ExecutionWhackCmd` and `ExecutionCorrectCmd`:
```yaml
    ExecutionBustCmd:
      allOf:
        - $ref: '#/components/schemas/Command'
        - type: object
          required: [orderId, executionId]
          properties:
            orderId: { type: string }
            executionId: { type: string, description: The venue's execId of the execution to bust }
    ExecutionWhackCmd:   # same shape, "to cancel manually"
    ExecutionCorrectCmd:
      allOf:
        - $ref: '#/components/schemas/Command'
        - type: object
          required: [orderId, execRefId, execId, lastQty, lastPx]
          properties:
            orderId: { type: string }
            execRefId: { type: string }
            execId: { type: string }
            lastQty: { type: number, x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)" }
            lastPx:  { type: number, x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)" }
            transactTime: { type: string, format: date-time, x-java-type: java.time.Instant }
```
`Execution` (cmd API) gains an optional `execRefId` too, so the mapper can carry it.

**OpenAPI `oms-query-api.yml`:**
- `OrderEventType` gains `CHILD_EXEC_BUST` and `CHILD_EXEC_CORRECT`, 25 values;
- `ExecutionDto` gains `execRefId` (string);
- the `causedByOrderId` description names the two events.

**Generated classes that change:**
- `msg.ExecutionBustCmd`, `msg.ExecutionWhackCmd` and `msg.Execution` (new field);
- `msg.OrderExecution` (new field);
- new `msg.ExecutionCorrectCmd`;
- `cmd.ExecutionBustCmd`, `cmd.ExecutionWhackCmd`, `cmd.ExecutionCorrectCmd` and `cmd.Execution`;
- `query.ExecutionDto` and `query.OrderEventType`.

**Contract tests:**
- `CommandSchemaTest`: 17 commands, `versionIs370`;
- `SchemaRegistrarTest`: 20 subjects;
- `OrderEventContractTest`: 25 kinds;
- a compatibility baseline for `ExecutionCorrectCmd`, generated as for SPEC-0023;
- the existing baselines of the changed records stay, and the compatibility check proves the
  additions.

## Data & Persistence

None — no new column:
- `executions.exec_ref_id`, `status`, `busted_at_version` and `order_version` exist (SPEC-0044);
- `order_events.exec_id` exists.

The correcting execution is a new `executions` row. It is unique on `(order_id, execid)`, which also
backs the "already exists" refusal against a race. `Order` keeps its `txNr`, and the event log's
unique `(order_id, version)` remains the optimistic lock.

## Events & Messaging

**`order_events` (P-05):**
- **The order:** one event per command, `EXEC_BUST`, `EXEC_WHACK` or `EXEC_CORRECT`, with `exec_id`
  = the execution taken off (`x`), `command_id`, and the snapshot after the change.
- **The client order** (tree): `CHILD_EXEC_BUST` or `CHILD_EXEC_CORRECT`, with `caused_by_order_id`
  and `caused_by_version` naming the market order's event, `exec_id` null, and the client's own
  `command_id` key. Possibly also a resolution event (SPEC-0023).

**Outbox (P-06), all in the command's transaction, keyed by the root order id:**

| Command | `oms_orders` | `oms_executions` | `oms_order_executions` |
|---|---|---|---|
| Bust or whack | the order (as for every event) | a **full payload** `Execution` (staged as `PROJECTION`): `execId` = `x.execId`, ExecType H, `execRefId` = `x.execId`, `lastQty`/`lastPx` of `x`, the order's `cumQty`/`leavesQty`/`avgPx` after, `orderVersion` = the event's | the projection's `OrderExecution` of the same record |
| Correction | the order | two records (D10): a **full payload** for `x` with ExecType G and `execRefId` = `x.execId` (the execution corrected), and a **pointer** to `c` (the stored row has ExecType G and `execRefId` = `x.execId`) | the projection's `OrderExecution` of `c` |

`appendExecutionLifecycleEvent` therefore no longer stages the `OrderExecution` itself: `ProjectTask`
does, as for fills, and also keeps `order_execution_projection` in step (D2). The `Execution` mappers
(`ExecutionMessageMapper`, `OrderExecutionMessageMapper`) map `execRefId` by name.

**Ordering and consumers:**
- The records follow the fill they reverse, on the same partition, at a higher `orderVersion`.
- **How a consumer reads a record on `oms_executions` (D10):** ExecType F (or none) is a fill. With
  ExecType H or G, a record whose `execRefId` equals its own `execId` is an execution taken off: H
  busted, G corrected. A record whose `execRefId` names another execution is a correcting execution,
  which counts like a fill.
- A consumer keyed on `(orderId, execId)` therefore sees a bust or correction as an update of the
  original's row (BUSTED or CORRECTED), and a correction also as a new row for the correcting
  execution (APPLIED). oms-streaming-service follows this rule (`ExecutionMessageMapper.statusOf`), so
  the live blotter agrees with the execution search.

**Projection rebuild:** `ProjectionRebuilder` also replays `EXEC_BUST` and `EXEC_WHACK` events (the
`x` copy with ExecType H and `execRefId`) and `EXEC_CORRECT` events. For a correction it uses the
execution whose `execRefId` = the event's `exec_id` and whose `order_version` = the event's version.
A rebuild then equals the live projection.

## Domain, State & Orchestration

**State machines:**
- No new order transitions: `FILLED → LIVE` and `LIVE → FILLED` exist in both machines.
- Executions use the existing `ExecutionStatusMachineConfig`.
- `Event` gains `CHILD_EXEC_BUST` and `CHILD_EXEC_CORRECT`.

**Pipeline:** described under Approach. **New classes**, all in `service/execution` unless noted:
- `ExecutionLifecycleCommandProcessor`, with `supports(Command)` and
  `process(Command, Instant receivedTime)` returning `ExecutionLifecycleResult` (`success`,
  `duplicate`, `orderId`, `execId`, `eventVersion`, `errorMessage`);
- `ExecutionLifecycleAction` (enum): BUST(`EXEC_BUST`), WHACK(`EXEC_WHACK`), CORRECT(`EXEC_CORRECT`);
- `ExecutionCorrection` (record: `execId`, `lastQty`, `lastPx`, `transactTime`), in the context under
  `KEY`;
- the tasks `ValidateExecutionLifecycleTask`, `ApplyExecutionLifecycleTask` and
  `RecordExecutionLifecycleTask`.

**Appender** (`OrderEventAppender.appendExecutionLifecycleEvent`) gains an overload with the
correcting execution:
- `appendExecutionLifecycleEvent(order, execId, event, command, Execution correcting)`. The four-arg
  form calls it with null.
- It appends the event and records the reversal on `x`.
- For a correction it saves `c` (`recordApplied(version, key)`) and stages the pointer, and stages the
  corrected execution `x` as a full payload with ExecType G and `execRefId` = itself (D10).
- For a bust or whack it stages the full `Execution` H record.
- It returns `LifecycleRecord(version, Execution record)`. `record` is the H copy or `c`, for
  `ProjectTask`.

**Dispatch:**
- `CommandDispatcher.dispatch` routes `ExecutionLifecycleCommandProcessor.supports(command)` before
  the lifecycle route:
  - applied → `Applied(orderId, resultId = c.execId or x.execId, eventVersion, message, created=false)`;
  - refused → `Refused`; an unknown order is a refusal like any other (400).
- `orderIdOf` handles the three.
- `CommandListener` maps the three Avro records to the `cmd` models. An Avro command without
  `orderId` maps to a cmd with null `orderId`, which is refused.

**Errors (P-13):**
- **Refusal (D9):** REST 400 as a problem detail, `urn:oms:error:execution-refused` with the reason
  in `detail`, as AC-6 requires and as `OrderPlaceCmd` does (`CommandRefusedException`). Unknown order:
  400 too (SPEC-0022 D7). A REST body missing a field the command API requires (`orderId`,
  `executionId`, …) is rejected by validation before dispatch, as for every command: a 400
  `validation-failed` problem detail, not in the command log. Over Kafka an absent `orderId` reaches
  the dispatcher and is refused and logged.
- **Duplicate:** 409 `urn:oms:error:duplicate-command`.
- **Concurrency:** a version race is rethrown as for fills (409, or a Kafka retry).
- **Kafka:** a refusal is acknowledged and recorded REFUSED in the command log.

## Alternatives & Decisions

- **D1 — A sibling processor, not a branch in the fill processor.** A bust has no new fill to
  calculate or persist, and the fill tasks assume `lastQty` adds. Rejected: lifecycle actions in
  `OrderLifecycleCommandProcessor`. Its rule table (target state, cancel state, `closesOpen`) does not
  express quantity reversal, and its `ApplyLifecycleActionTask` knows nothing about executions.
- **D2 — `oms_order_executions` and the projection row go through `ProjectTask`,** as for fills. The
  appender no longer stages the `OrderExecution` copy itself. Otherwise `order_execution_projection`
  would still show a busted fill as traded, and a rebuild would differ. SPEC-0044's appender test
  changes accordingly.
  - Rejected: the appender keeps staging and the projection is left stale.
- **D3 — A bust record reuses the original's `execId`** with ExecType H and `execRefId` = the original
  (proposal, approved). Rejected: inventing an id (`E1-BUST`) that no venue sent.
- **D4 — Bust on `oms_executions` as a full payload, correction as a pointer.** (A correction also
  publishes the corrected execution as a full payload, D10.) The stored row of `x`
  still carries the venue's ExecType F, so a pointer to it would publish F. The correcting execution
  is a stored row with ExecType G, so the existing pointer path publishes it unchanged. Rejected:
  storing ExecType H on `x`; SPEC-0044 keeps the row as the venue reported it.
- **D5 — The placed footprint is filled plus open** (proposal assumption, approved). It gives
  `placeQtyDelta` without a case per state.
- **D6 — Avg price from the stored sums,** not by adjusting the previous average. It is exact and
  matches the fill and ripple paths (SPEC-0041, SPEC-0022).
- **D7 — A corrected execution cannot be busted by SPEC-0030,** although the status machine allows
  CORRECTED→BUSTED. The venue busts the correcting execution, which is APPLIED. The machine keeps the
  transition for a future need.
- **D8 — No approval step.** Commands apply when they arrive (proposal, out of scope).
- **D9 — Refusals of the three commands are problem details** (review round 1). The design first kept
  the lifecycle commands' `CommandResult` body, which contradicted AC-6. Rejected: amending AC-6;
  a problem detail is what newer commands answer (SPEC-0022 D14).
- **D10 — A correction publishes the corrected execution too, on `oms_executions`.** Without it the
  live blotter keeps the corrected execution as applied, and the existing streaming mapper reads
  ExecType G as CORRECTED, so it labelled the correcting execution, which counts, as corrected. The
  rule is now uniform: `execRefId` = own `execId` marks the execution taken off (H busted, G
  corrected); `execRefId` = another execution marks the correcting one (applied). The streaming
  mapper applies it. `oms_order_executions` keeps one record per command, the correcting execution:
  booking replaces the booking named by `execRefId` (booking paper §4.4).
  - Rejected: mapping G to APPLIED in the stream only. The corrected execution would then never be
    marked live.
- **D11 — A bust that reopens a market order under a client with a pending cancel** (SPEC-0023). The
  reopened market order is open again but was never asked to cancel (it was filled when the cancel
  fanned out). When the last asked market order answers, the client resolves as CXL_REJ, with the
  reason "Market orders still open: a cancel was refused or a bust reopened one". The desk asks
  again, which fans out to the reopened order. Rejected: fanning the cancel out to it on the bust;
  a venue-driven bust should not issue requests to the venue.
- **Dependencies and build (P-17):** none. No new library, no build change, no migration.

## Risks & Mitigations

- **A reversal must never double-count.** Validation requires APPLIED, the appender checks the
  transition again, and `uq_order_events_order_id_command_id` and the command dedup stop a
  redelivery (AC-6, AC-7).
- **Concurrency with fills.** The root lock serialises a bust and a fill on one tree, so `avgPx` and
  `cumQty` are computed on committed rows (AC-9).
- **A bust that reopens a market order under a client whose cancel already resolved (SPEC-0023).**
  The client is CXL and keeps `leavesQty` 0. The reopened market order is LIVE and may still carry its
  own PCXL until the venue answers. This is the same situation as a late fill after the client
  finished (SPEC-0022 D10), and is accepted.
- **Consumers that key on `execId` only.** A bust record has the original's `execId`. The streaming
  service and blotter upsert by `(orderId, execId)` and show ExecType H; booking reads `execRefId`.
- **Metric cardinality.** Three new command types reach the `oms.command_type` tag; its bound in
  `PipelineTracingIntegrationTest` is checked and raised if needed, with the reason.

## Test Strategy

Integration tests extend `AbstractFillFlowIntegrationTest` (Kafka and Postgres via Testcontainers),
or `AbstractOrderTreeIntegrationTest` for trees.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ExecutionBustIntegrationTest#bustOfPartialFillRecomputesTheOrder` | S `cumQty` 200, `leavesQty` 800, `avgPx` 172, LIVE; E1 BUSTED with `busted_at_version`; `EXEC_BUST` with `exec_id` E1; H records on `oms_executions` and `oms_order_executions` with `execRefId` E1, `lastQty` 300, `cumQty` 200; S on `oms_orders` |
| AC-2 | integration | `ExecutionBustIntegrationTest#bustReopensAFilledOrder` | LIVE, `cumQty` 0, `leavesQty` 500, `avgPx` null |
| AC-3 | integration | `ExecutionBustIntegrationTest#bustOnACancelledOrderKeepsItCancelled` | `cumQty` 0, `leavesQty` 0, CXL |
| AC-4 | integration | `ExecutionBustIntegrationTest#whackActsAsABust` | quantities, E2 BUSTED, `EXEC_WHACK`, H records with `execRefId` E2 |
| AC-5 | integration | `ExecutionCorrectionIntegrationTest#correctionReplacesTheExecution`, `#correctionToFullFillsTheOrder`, `#correctionDownReopensAFilledOrder` | E1 CORRECTED; E1-C APPLIED with `execRefId`; quantities and `avgPx`; `EXEC_CORRECT` naming E1; G records with `execRefId`; FILLED and LIVE transitions |
| AC-6 | integration + unit | `ExecutionBustIntegrationTest#refusalsChangeNothing` (REST 400, problem detail `urn:oms:error:execution-refused`, `txNr`, executions, events and outbox unchanged); `ExecutionLifecycleKafkaIntegrationTest#refusedOnKafkaIsAcknowledgedAndLogged` (command log REFUSED, no DLT); `ValidateExecutionLifecycleTaskTest` (each reason) | every refusal in the table |
| AC-7 | integration | `ExecutionBustIntegrationTest#redeliveredCommandIsADuplicate` (REST 409); `ExecutionLifecycleKafkaIntegrationTest#redeliveredOnKafkaIsAcknowledged` | one `EXEC_BUST` |
| AC-8 | integration + unit | `ExecutionTreeRippleIntegrationTest#bustOfAFilledMarketOrderReopensItAndTheClient`, `#bustOnACancelledMarketOrderReturnsPlacedQuantity`, `#correctionRipplesCumQtyAndAvgPx`; `ParentEffectsTest` (new rows) | M1 LIVE 400; C `cumQty` 100, `leavesQty` 900, `avgPx` 172, `placeQty` 700, `CHILD_EXEC_BUST` caused by M1's event; FILLED C → LIVE; cancelled M2: `cumQty` and `placeQty` −100; correction +50 and `avgPx` |
| AC-9 | integration | `ExecutionLifecycleConcurrencyIntegrationTest#bustAndFillAtOnce` | 5 rounds: both applied, `cumQty` 300, contiguous versions, no FAILED in `command_log` |
| AC-10 | integration | `ExecutionBustIntegrationTest#replayAndExecutionsAt`, `ExecutionTreeRippleIntegrationTest#replayEqualsRows`; `ProjectionRebuildIntegrationTest#rebuildIncludesBustsAndCorrections` | replay equals rows; `executionsAt` before and after; rebuilt projection equals the live one |
| AC-5 (D10) | integration + unit | `ExecutionCorrectionIntegrationTest#correctionReplacesTheExecution` (the corrected execution's G record on `oms_executions` with `execRefId` = itself); oms-streaming-service `ExecutionMessageMapperTest#statusFollowsExecRefId` | the live status of fills, busts, corrected and correcting executions matches the stored one |
| AC-8 (D11) | integration | `ExecutionTreeRippleIntegrationTest#bustReopeningUnderPendingCancelResolvesAsRefused` | client PCXL, a filled market order busted and reopened: after the last asked market order's answer the client is LIVE with cancelState REJ and the D11 reason |
| all | unit / web-mvc | `CommandListenerTest` (three mappings), `CommandControllerWebMvcTest` (no longer 501), contract tests | wiring and contracts |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | New and changed Avro and OpenAPI only in oms-contracts |
| P-02 | Specification before code, generated models only | comply | Contracts first (first task); code uses generated `cmd`, `msg` and `query` models |
| P-03 | Never edit generated code | comply | Regenerated from the specs |
| P-04 | Contracts evolve compatibly | comply | Additive only: optional fields with null defaults at the end of records, new record, new schemas, minor versions 3.7.0 and 2.11.0; compatibility baselines |
| P-05 | Every state change is recorded in the event log | comply | One `EXEC_*` event per command on the order, `CHILD_EXEC_*` on the client; execution status changes ride on those events |
| P-06 | Kafka only through the transactional outbox | comply | All records staged by the appender or `ProjectTask` in the command's transaction |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change; the columns exist since SPEC-0044 |
| P-08 | Concurrency and idempotency are explicit | comply | Root lock; command dedup and unique `(order_id, command_id)`; status check twice; unique `(order_id, execid)` for the correcting execution |
| P-09 | Commands and queries stay separate | comply | Commands through the dispatcher; `execRefId` read through the query API's `ExecutionDto` |
| P-10 | State transitions go through the state machine and task pipeline | comply | Order transitions checked with `OrderStateMachines`, execution status with `ExecutionStatusMachineConfig`, all in pipeline tasks |
| P-11 | Layering and conventions | comply | Processor and tasks in `service/execution`, beside the fill pipeline; Lombok builders; MapStruct mappers |
| P-12 | Jackson 3 only | comply | No Jackson code added; generated models only |
| P-13 | Errors and validation follow the framework specs | comply | Refusals as pipeline results with reasons; REST answers a 400 problem detail (D9) or 409, Kafka acknowledges |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy maps every AC; each task writes its tests first |
| P-15 | Observability | comply | Pipeline and task spans and metrics come from the orchestrator; `oms_order_events{event}` counts the new events; logs with orderId and execId |
| P-16 | Security | comply | No new endpoint or secret; the commands use the existing command endpoint and topic |
| P-17 | Simplicity and dependencies | comply | No dependency; reuses dedup, version check, `ProjectTask`, ripple and appender |
| P-18 | Modules build standalone | comply | oms-contracts first, then consumers; each module's `check` |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `capabilities/execution-processing.md`: bust, whack and correction built; pipeline, refusals,
  published records.
- `capabilities/use-cases/UC-006-correct-execution.md`: built; correction flow.
- `capabilities/functional-requirements/FR-015-bust-executions.md`, `FR-016-whack-executions.md`:
  implemented, with sources and tests.
- `domain/model/execution.md`: `execRefId` set; "Still to build" removed.
- `domain/concepts/execution-reporting.md`: status note (as built, §5–§7).
- `domain/model/order-event.md`: the client events.
- `domain/interfaces/command-api.md`, `message-api.md`, `query-api.md`: the commands, `execRefId`,
  the event types.
- `capabilities/order-capture.md`: the ripple rows.
- `domain/concepts/booking-integration.md`: E5 and F5 answered.
- `architecture/technical-debt/technical-debt-register.md`: TD-5 resolved.
- `architecture/concepts/target-architecture.md`: the SPEC-0030 status row.
- `capabilities/real-time-streaming.md`: how the live execution status follows ExecType and `execRefId`
  (D10).
