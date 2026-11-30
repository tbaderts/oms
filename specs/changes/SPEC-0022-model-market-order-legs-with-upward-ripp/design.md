# Design — SPEC-0022: Model market order legs with upward rippling

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**How an order is written today** (oms-core, `org.example.oms.service`):

- **Create.** `OrderCreateCommandProcessor` runs `OrderCreationPipeline`: `CheckExpectedVersionTask`,
  `ValidateOrderTask`, `AssignOrderIdTask`, `SetOrderStateTask` (NEW → UNACK, `cumQty` 0,
  `leavesQty` = `orderQty`, SLA stamps), `PersistOrderTask`, `PublishOrderEventTask`.
  - `OrderMapper.toOrder` ignores `leg` and `placeQty`.
  - A root keeps `rootOrderId` null. `OrderMessageMapper.rootOrderIdOf` falls back to the order's own
    id, for the Kafka key.
- **Lifecycle.** `OrderLifecycleCommandProcessor` runs `OrderLifecyclePipeline`: `LoadOrderTask`
  (50, `findLockedByOrderId`), `DeduplicateCommandTask`, `CheckExpectedVersionTask`,
  `ValidateLifecycleActionTask`, `ApplyLifecycleActionTask` (300), `SaveOrderTask`,
  `PublishOrderEventTask` (500).
  - Actions are in `LifecycleAction`: ACCEPT, REJECT, CANCEL, CANCEL_REQUEST, CANCEL_REJECT, EXPIRE,
    CLOSE.
- **Fills.** `ExecutionCommandProcessor` locks the order (`findLockedByOrderId`; its comment
  anticipates "the root order is locked first (SPEC-0022)"), then runs `ExecutionProcessingPipeline`:
  - `DeduplicateCommandTask`, `CheckExpectedVersionTask`, `ValidateExecutionTask` (order must be
    LIVE);
  - `CalculateOrderQuantitiesTask` (`cumQty`, `leavesQty`, and `avgPx` from
    `ExecutionRepository.sumNotionalByOrderId`);
  - `DetermineOrderStateTask`, `PersistExecutionTask`, `UpdateOrderTask`, `PublishExecutionEventTask`,
    `ProjectTask`.
- **End of day and GTD expiry** (`EndOfDayService`, `OrderExpiryService`) dispatch `OrderExpireCmd`
  and `OrderCloseCmd` per order through `CommandDispatcher`, so they run the lifecycle pipeline.
- **Busts and corrections.** `ExecutionBustCmd`, `ExecutionWhackCmd` and `ExecutionCorrectCmd` have
  no processor (TD-5, SPEC-0030). Only the appender's `appendExecutionLifecycleEvent` exists.
- **The appender.** `OrderEventAppender.appendOrderEvent` takes the next version from `txNr`, diffs
  against `LoadedOrders.before`, writes the event, and stages a pointer outbox row keyed by
  `partitionKey(order)` = root id.
  - `order_events` is unique on `(order_id, version)` and `(order_id, command_id)` (through
    `order_event_keys`, SPEC-0052).
  - A second event in one transaction is already supported (`LoadedOrders.remember`).
- **Dispatch.** `CommandDispatcher.route` dispatches by command type, and the command log records
  APPLIED, REFUSED or FAILED.
  - On REST (`CommandController`): Applied is 201 or 200, Refused is 400, a duplicate is 409 (via
    `DuplicateCommandException`), Unsupported is 501.
  - On Kafka, `CommandListener.toCommand` maps each Avro record to the OpenAPI command model.
- **State machines.** `OrderStateMachines.forOrder(order)` returns one product configuration
  (`OrderStateMachineConfig.createProduct`): NEW→UNACK; UNACK→LIVE/REJ/EXP;
  LIVE→FILLED/CXL/REJ/EXP/CLOSED; FILLED→LIVE/CLOSED; CXL, REJ, EXP→CLOSED.
- **The entity.** `orders` already has `leg` (enum `Leg {CLI, MKT}`), `parent_order_id`,
  `root_order_id` and `place_qty`. `OrderRepository` has `findByRootOrderId` and
  `findByParentOrderId` (lists, SPEC-0018).
- **The exchange simulator.** `ExchangeEngine.handle` starts working an order at its first sight in
  UNACK, whatever its leg.

**Knowledge-base specs read:**
- architecture review 2026-10-30 §6;
- `domain/concepts/order-quantity-calculations.md` §4 and §7;
- `framework/state-machine.md`, `task-orchestrator.md` and `exception-handling.md`;
- `domain/model/order-event.md`.

**Closest examples followed:**
- the lifecycle pipeline, for the place pipeline;
- `CheckExpectedVersionTask` and `DeduplicateCommandTask`, for shared tasks;
- `ExecutionInstrumentMigrationIntegrationTest`, for the backfill test.

## Approach

```mermaid
sequenceDiagram
  participant D as CommandDispatcher
  participant L as TreeLock
  participant P as Pipeline (child)
  participant R as RippleToParentTask
  participant A as OrderEventAppender
  D->>L: lock(orderId): root row FOR UPDATE, then member
  L-->>P: member (and root)
  P->>A: child event (version v)
  P->>R: child before/after, event, execution
  R->>R: parent effect (ParentEffects)
  R->>A: parent event, causedBy = (child, v)
  Note over D,A: one transaction: both rows, both events, both outbox rows
```

### 1. Legs and roots on create

- **Contract.** The command `Order` gains an optional `leg` (`Leg` enum `CLI` | `MKT`).
  `OrderMapper.toOrder` maps it, with no `ignore` for `leg` any more.
- **`AssignOrderIdTask`** sets `leg` to `MKT` when absent, and `rootOrderId` to the order's own
  `orderId` when the command gave none. A create that names a parent keeps today's data-only
  behaviour (projection tests use it).
- **`ValidateOrderTask` refuses a create whose `parentOrderId` names a `CLI` order** ("place market
  orders for a client order with OrderPlaceCmd"), so the over-placement check can't be bypassed.
- **`SetOrderStateTask` branches on `leg`.**
  - **`MKT`:** unchanged (NEW → UNACK, released stamp).
  - **`CLI`:** NEW → LIVE, `placeQty` 0, `cumQty` 0, `leavesQty` = `orderQty`, received and
    acknowledged stamps only (`stampReleased` is MKT-only by its own doc).
  - The target state comes from the leg's state machine.
- **`OrderStateMachines.forOrder(order)`** returns the new `OrderStateMachineConfig.createClient()`
  for `leg == CLI`, and the product configuration otherwise. The client configuration:
  NEW→LIVE; LIVE→FILLED/CXL/EXP/CLOSED; FILLED→LIVE/CLOSED (kept for SPEC-0030's busts);
  CXL→CLOSED; EXP→CLOSED. No REJ (out of scope) and no UNACK.

### 2. Root-first lock: `org.example.oms.service.tree.TreeLock` (new, `@Component`)

`Locked lock(String orderId)` returns `record Locked(Order member, Order root)`. It is empty when the
order doesn't exist.
1. `OrderRepository.findRootOrderIdByOrderId(orderId)`: a new projection query, `select coalesce(o.rootOrderId, o.orderId)`, without a lock. A member's root never changes once
   created, so reading it unlocked is safe.
2. `findLockedByOrderId(root)`.
3. If the member is not the root, `findLockedByOrderId(member)`.

Both orders are `LoadedOrders.remember`ed. Every transaction takes the root's row lock before any
member's, so no two can wait on each other in reverse order.

**Callers**, replacing their `findLockedByOrderId`:
- `LoadOrderTask` (lifecycle), which also puts the original member (before any change) in the
  context under `LoadOrderTask.ORIGINAL`;
- `ExecutionCommandProcessor.loadOrder`;
- the new `PlaceOrderTask`.

A standalone order is its own root: one lock, exactly as today.

### 3. `OrderPlaceCmd`: `org.example.oms.service.place.OrderPlaceCommandProcessor` (new)

`@Transactional`, `@Observed(name = "oms.order-place-processor.process")`. It runs
`OrderPlacementPipeline` with an `OrderTaskContext` and these tasks:

| Order | Task | Does |
|---|---|---|
| 50 | `PlaceOrderTask` (new) | `TreeLock.lock(cmd.orderId)` → the client order, which is its own root. Unknown → `markValidationFailed("Order not found: …")` and `context.put(NOT_FOUND, true)` |
| 60 | `CheckExpectedVersionTask` (reused) | on the client |
| 100 | `ValidatePlacementTask` (new) | The client must be `CLI` and LIVE. `orderQty` must be > 0, with scale ≤ 8. `orderQty` must be ≤ `client.orderQty − client.placeQty − 0`, else "placement of X exceeds the unplaced quantity U". `price` must be present if the resulting `ordType` is LIMIT |
| 200 | `BuildMarketOrderTask` (new) | Builds the child M from C (below), with `orderId` from `AssignOrderIdTask`'s generator |
| 300 | `SetOrderStateTask` (reused, on M) | NEW → UNACK |
| 400 | `PersistOrderTask` (reused, on M) | saves M |
| 500 | `PublishOrderEventTask` (reused, on M) | M's `NEW_ORDER`. Its `root_order_id` is C |
| 600 | `RecordPlacementTask` (new) | C's `placeQty += M.orderQty`, saves C, and appends C's `PLACE` with cause `(M, M's version)` |

**The child M.**
- **Copied from C:** `leg` `MKT`, `parentOrderId` C, `rootOrderId` C's root, `side`, `symbol`,
  `securityId`, `securityIdSource`, `securityExchange`, `account`, `sessionId`, `settlCurrency`,
  `handlInst`, `priceType`, `positionEffect` and `execInst`.
- **From the command, else from C:** `ordType`, `price`, `timeInForce`, `exDestination`,
  `expireTime`.
- **`orderQty`** from the command.
- **`clOrdId`** is `C.clOrdId + "-" + n`, where n = `count(children of C) + 1`. It is computed under
  the root lock, so it is unique per session, and `uq_orders_session_cl_ord_id` is the safety net.

**The context.** The pipeline's context order is M from task 200 on. C is held under the context
key `CLIENT`. The processor rolls back on failure as the others do.

**`CommandDispatcher.route`** gains an `OrderPlaceCmd` branch:
- **Applied:** `Applied(orderId = C, resultId = M, eventVersion = C's PLACE version, created = true)`,
  so REST answers 201 with `id` M. The command log has the client's id and version, the order the
  command addresses.
- **Refused:** as for the other processors. `Refused` gains `notFound` (true only from the place
  pipeline's NOT_FOUND), and `CommandController` maps it to **404**.

`orderIdOf` learns `OrderPlaceCmd`, and `CommandListener.toCommand` maps the Avro record.

**Duplicates.** The second delivery with the same command id creates a new M, but C's `PLACE` event
hits `uq_order_events_order_id_command_id` on C. `appendOrderEvent` throws
`DuplicateCommandException`, the whole transaction rolls back, and the dispatcher reports it as
today: 409 on REST, REFUSED (duplicate) on Kafka. M is never committed.

### 4. Upward ripple: `RippleToParentTask` and `ParentEffects` (new, `org.example.oms.service.tree`)

**`ParentEffects`** is a pure function, so it is unit-tested alone:
`Optional<ParentEffect> of(Event childEvent, Order childBefore, Order childAfter, Execution fill)`,
with `record ParentEffect(Event parentEvent, BigDecimal placeQtyDelta, BigDecimal lastQty)`.

| Child event | Parent effect | Parent event |
|---|---|---|
| `PARTIAL_FILL`, `FILL` | `cumQty += fill.lastQty` | `PARTIAL_FILL`, or `FILL` when the parent's new `leavesQty` is 0 |
| `REJ` | `placeQty −= childBefore.leavesQty` (= `orderQty` for an unfilled order, as the paper's "orderQty when rejected") | `CHILD_REJ` |
| `CXL` | `placeQty −= childBefore.leavesQty` | `CHILD_CXL` |
| `EXP` | `placeQty −= childBefore.leavesQty` | `CHILD_EXP` |
| `ACK`, `CXL_REQUEST`, `CXL_REJ`, `CLOSE`, `NEW_ORDER` | none | none |

**`RippleToParentTask`** is a `ConditionalTask` that runs when `order.leg == MKT && parentOrderId !=
null` and the parent's leg is `CLI`. It is order 1000, one instance in both pipelines: last in `OrderLifecyclePipeline`, after
`PublishOrderEventTask` (500), and last in `ExecutionProcessingPipeline`, after `ProjectTask` (700).
1. Takes the parent from the `TreeLock` result: at depth 2 it is the root, already locked and
   remembered.
2. Applies the effect:
   - **On a fill:** `cumQty`; `leavesQty = orderQty − cumQty`; and
     `avgPx = ExecutionRepository.sumNotionalByRootOrderId(root) / cumQty`, a new query over
     APPLIED executions with that `root_order_id`, flushed first so the fill just persisted counts.
   - **`placeQty`:** never below 0. An inconsistency fails the task.
   - **State:** the parent goes LIVE→FILLED via the client state machine only when it is LIVE and
     `leavesQty` reaches 0. A parent in any other state keeps its state; the quantities still
     change, and the event records it.
3. Saves the parent.
4. Appends the parent's event with `appendOrderEvent(parent, event, command, Cause.of(child,
   childVersion))`, using the child's version from the context's `eventVersion`.

The parent update is its own task, so manual allocation can replace it later.

**Executions stay on the child.** `appendExecutionEvent` and `ProjectTask` act on the child only, so
only the child produces executions and `OrderExecution`.

**`avgPx` on orders (added when the design was reopened during implementation).** Until now an order
had no average price of its own: only each execution carries the order's `avgPx` as of that fill.
The client order has no executions, so its fill-weighted price must live on the order.
- `orders` gains `avg_px NUMERIC(18,8)`, and `Order` gains `avgPx`.
- **Every fill sets it on the order it fills.** `UpdateOrderTask` writes the
  `calculatedAvgPx` that `CalculateOrderQuantitiesTask` already computes (sum of the order's APPLIED
  notional / `cumQty`). A market order therefore carries its own `avgPx` too.
- **The ripple sets the client's.** `RippleToParentTask` writes the tree's sum of APPLIED notional
  divided by the client's `cumQty`.
- **Exposed additively** as `OrderDto.avgPx` (query API) and `OrderMessage.avgPx` (Avro, default
  null).
- **Backfill.** Changelog 023 sets `avg_px` on existing orders from their APPLIED executions (sum of
  `last_qty × last_px` / sum of `last_qty`), and leaves null where there are none.

### 5. What a client order refuses

- **`ValidateLifecycleActionTask`.** When `order.leg == CLI`, ACCEPT, REJECT, CANCEL and
  CANCEL_REJECT are refused ("… addresses a market order; <orderId> is a client order").
  EXPIRE and CLOSE are allowed, for end of day.
- **CANCEL_REQUEST on a `CLI` order:**
  - If `OrderRepository.existsOpenChild(orderId)` (children with state NEW, UNACK or LIVE, under the
    root lock) → refused: "client order has market orders with open quantity; cancel them first
    (fan-out is SPEC-0023)".
  - Otherwise the context's action becomes `LifecycleAction.CANCEL_CLIENT`, a new constant
    `(State.CXL, CancelState.CXL, Event.CXL, closesOpenQuantity = true, ReasonEffect.CLEAR)`. The
    client is CXL with `leavesQty` 0 in this transaction, and no PCXL is ever left on a client
    order.
- **`ValidateExecutionTask`** refuses a fill on a `CLI` order ("fills apply to market orders").

### 6. Event log columns

`OrderEvent` gains `rootOrderId` (`root_order_id`), `causedByOrderId` and `causedByVersion`.
- **The appender** sets `rootOrderId = partitionKey(order)` on every event. The new overload
  `appendOrderEvent(Order, Event, Command, Cause)` sets the other two; `record Cause(String orderId,
  long version)` lives in `org.example.oms.service`.
- **`OrderEventDtoMapper`** maps the three new fields to `OrderEventDto`.

### 7. Messages

- **`OrderMessageMapper`** sets `leg` (`order.getLeg().name()`) and `placeQty` on `OrderMessage`.
- **`OrderExecutionMessageMapper`** already sets `leg`. It is now non-null.

### 8. Exchange simulator

`ExchangeEngine.handle` returns at once, before any bookkeeping, when `!"MKT".equals(message.getLeg())`,
and logs at DEBUG. A `CLI` order, or a message from a producer that predates `leg`, never becomes a
`SimOrder`, so no ack, fill or cancel reject is ever sent for it.

### What-Changes → where

| Proposal bullet | Where |
|---|---|
| Legs on create | contract `leg`; `OrderMapper`; `AssignOrderIdTask`; `ValidateOrderTask`; `SetOrderStateTask`; `OrderStateMachines`, `OrderStateMachineConfig.createClient` |
| Backfill | changelog 023 |
| `OrderPlaceCmd` | contracts; `OrderPlaceCommandProcessor` and its tasks; `CommandDispatcher`, `CommandController` (404), `CommandListener` |
| Upward ripple | `ParentEffects`, `RippleToParentTask` in both pipelines; `ExecutionRepository.sumNotionalByRootOrderId`; new `Event` values; `orders.avg_px` set by `UpdateOrderTask` and the ripple (D11) |
| Root-first lock | `TreeLock` in `LoadOrderTask`, `ExecutionCommandProcessor`, `PlaceOrderTask` |
| Refusals on `CLI` | `ValidateLifecycleActionTask`, `ValidateExecutionTask`, `LifecycleAction.CANCEL_CLIENT`, `OrderRepository.existsOpenChild` |
| Event log columns | changelog 023; `OrderEvent`; appender; `OrderEventDtoMapper`; query contract |
| Messages | `OrderMessage.avsc`, `Order.avsc`; `OrderMessageMapper` |
| Simulator | `ExchangeEngine.handle` |
| Documentation | Knowledge Base Updates |

## Contract Changes

All additive (P-04). Generated classes that change:
- cmd: `Order` (`leg`), the new `OrderPlaceCmd` and `Leg`;
- query: `OrderEventDto` and `OrderEventType`;
- Avro: `Order`, `OrderMessage` and the new `OrderPlaceCmd`.

Versions:
- `oms-cmd-api.yml` `info.version` minor +1;
- `oms-query-api.yml` 2.8.0 → 2.9.0.

**`oms-cmd-api.yml`:**

```yaml
# discriminator mapping
          OrderPlaceCmd: '#/components/schemas/OrderPlaceCmd'
# components.schemas
    OrderPlaceCmd:
      description: >-
        Places a market order (leg MKT) for part of a client order (leg CLI): a child with the client's
        side, instrument, account and session, sent to the venue. Refused when orderQty exceeds the
        client's unplaced quantity (orderQty - placeQty), when it is not positive, or when the target is
        not a LIVE client order (SPEC-0022). The result's id is the new market order's orderId.
      allOf:
        - $ref: '#/components/schemas/Command'
        - type: object
          required: [orderId, orderQty]
          properties:
            orderId:
              type: string
              minLength: 1
              description: The client order (leg CLI) to place from
            orderQty:
              type: number
              x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)"
            ordType:   { $ref: '#/components/schemas/OrdType' }
            price:
              type: number
              x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)"
            timeInForce: { $ref: '#/components/schemas/TimeInForce' }
            exDestination: { type: string }
    Leg:
      type: string
      description: CLI for a client order the desk works; MKT for an order sent to a venue (default)
      enum: [CLI, MKT]
# Order.properties
        leg:
          $ref: '#/components/schemas/Leg'
# /execute responses
        '404':
          description: The order the command addresses does not exist (OrderPlaceCmd)
```

(`OrdType` and `TimeInForce` are referenced where they already live: `schema.yml`, or the cmd file,
whichever defines them today.)

**`oms-query-api.yml`:**

```yaml
    OrderEventType:
      enum: [NEW_ORDER, ACK, PARTIAL_FILL, FILL, CXL, REJ, CXL_REQUEST, CXL_REJ, EXP, CLOSE,
             EXEC_BUST, EXEC_CORRECT, EXEC_WHACK, PLACE, CHILD_REJ, CHILD_CXL, CHILD_EXP]
    OrderEventDto.properties:
        rootOrderId:
          type: string
          description: The root of the order's tree; null on events recorded before SPEC-0022 (the order's own id)
        causedByOrderId:
          type: string
          description: On an event a child order's event caused, that child's orderId (SPEC-0022)
        causedByVersion:
          type: integer
          format: int64
          description: The version of that child's event
```

**Avro:**

```json
// OrderPlaceCmd.avsc (new), namespace org.example.common.model.msg
{"type": "record", "name": "OrderPlaceCmd", "doc": "Places a market order for part of a client order (SPEC-0022).",
 "fields": [
  {"name": "header", "type": "org.example.common.model.msg.CommandHeader"},
  {"name": "orderId", "type": "string", "doc": "The client order (leg CLI)."},
  {"name": "orderQty", "type": {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}},
  {"name": "ordType", "type": ["null", "org.example.common.model.msg.OrdType"], "default": null},
  {"name": "price", "type": ["null", {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}], "default": null},
  {"name": "timeInForce", "type": ["null", "org.example.common.model.msg.TimeInForce"], "default": null},
  {"name": "exDestination", "type": ["null", "string"], "default": null}]}
// Order.avsc and OrderMessage.avsc, appended last
  {"name": "leg", "type": ["null", "string"], "default": null, "doc": "CLI or MKT (SPEC-0022)."}
// OrderMessage.avsc, appended last
  {"name": "placeQty", "type": ["null", {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}], "default": null,
   "doc": "Quantity placed in the market through child orders; client orders only (SPEC-0022)."}
  {"name": "avgPx", "type": ["null", {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}], "default": null,
   "doc": "Fill-weighted average price of the order's fills; a client order's, of its market orders' fills (SPEC-0022)."}
```

`oms-query-api.yml` `OrderDto` also gains (added when the design was reopened):

```yaml
        avgPx:
          type: number
          description: >-
            Fill-weighted average price of the order's applied fills; for a client order, of its
            market orders' fills (SPEC-0022). Null before the first fill. At most 10 integer digits
            and 8 decimal places
          x-field-extra-annotation: "@jakarta.validation.constraints.Digits(integer = 10, fraction = 8)"
```

`leg` is a string, as `OrderExecution.leg` already is: one representation across records. The
commands topic's subject strategy registers `OrderPlaceCmd` as a new record type (SPEC-0025's one
record per type).

## Data & Persistence

New changelog **`oms-core/src/main/resources/db/changelog/023-order-trees.yaml`**, included last.
No context, so it runs on the primary and on the replica. 001–022 are untouched (P-07).

```yaml
databaseChangeLog:
  - changeSet:
      id: 023-tag-before-order-trees
      author: oms
      changes:
        - tagDatabase: { tag: before-023-order-trees }
  - changeSet:
      id: 023-order-events-tree-columns
      author: oms
      changes:
        - addColumn:
            tableName: order_events          # partitioned: the columns reach every partition
            columns:
              - column: { name: root_order_id, type: varchar(255) }
              - column: { name: caused_by_order_id, type: varchar(255) }
              - column: { name: caused_by_version, type: bigint }
        - createIndex:
            tableName: order_events
            indexName: idx_order_events_root_order_id
            columns: [ { column: { name: root_order_id } }, { column: { name: id } } ]
      rollback:
        - dropIndex: { tableName: order_events, indexName: idx_order_events_root_order_id }
        - dropColumn: { tableName: order_events, columnName: caused_by_version }
        - dropColumn: { tableName: order_events, columnName: caused_by_order_id }
        - dropColumn: { tableName: order_events, columnName: root_order_id }
  - changeSet:
      id: 023-orders-backfill-leg-and-root
      author: oms
      context: primary     # the replica receives these updates by replication
      changes:
        - sql:
            sql: >
              UPDATE orders SET leg = 'MKT' WHERE leg IS NULL;
              UPDATE orders SET root_order_id = order_id WHERE root_order_id IS NULL
      rollback: []          # additive information only; nothing to undo
```

- **`orders.avg_px` (added when the design was reopened).** Changelog 023, which has not been
  released or applied outside throwaway test databases, gains:
  - a changeset `023-orders-avg-px` (no context): `addColumn orders avg_px NUMERIC(18,8)`, with a
    rollback that drops it;
  - in the primary-only backfill, `UPDATE orders o SET avg_px = s.notional / s.qty FROM (SELECT
    order_id, sum(last_qty * last_px) AS notional, sum(last_qty) AS qty FROM executions WHERE
    status = 'APPLIED' GROUP BY order_id) s WHERE s.order_id = o.order_id AND s.qty > 0`.

  `Order.avgPx` maps it, so `ddl-auto: validate` passes.
- **`order_events` keeps its constraints.** The new columns are nullable, and existing rows keep
  null (proposal, resolved). `OrderEvent` maps the three; `ddl-auto: validate` passes.
- **`orders` needs no schema change.** The columns exist; the backfill fills them.
  `leg`/`root_order_id` replicate as updates, and `orders` has a primary key for replica identity.
- **Index.** `(root_order_id, id)` serves the tree-history query of AC-11.
- **Replica ordering.** As SPEC-0052 recorded, the primary's oms-core migrates the primary before
  `ReplicaSchema` migrates the replica. Rows carrying the new `order_events` columns reach the
  replica only after it has them, at most seconds at start-up. The apply worker retries until then.
  Nothing is lost.
- **New queries** (`OrderRepository`, `ExecutionRepository`):
  - `findRootOrderIdByOrderId`;
  - `existsOpenChild(parentOrderId)`: state in (NEW, UNACK, LIVE);
  - `countByParentOrderId`;
  - `sumNotionalByRootOrderId`: APPLIED executions only.
- **P-08.**
  - The client's `txNr` versioning stays.
  - The root lock serialises a tree.
  - `uq_order_events_order_id_command_id` on the client catches a duplicate placement.
  - `uq_orders_session_cl_ord_id` catches a `clOrdId` clash.

## Events & Messaging

- **`order_events`, one row per affected order per command:**
  - **Placement.** M `NEW_ORDER`, then C `PLACE` (`caused_by` M).
  - **A child's fill, reject, cancel or expiry.** The child's event as today, then the client's
    `PARTIAL_FILL`, `FILL`, `CHILD_REJ`, `CHILD_CXL` or `CHILD_EXP`, `caused_by` the child's
    event.
  - **Both events carry the command** (`transaction`, `command_id`). The client's and the child's
    `(order_id, command_id)` keys differ, so neither collides.
- **`Event` gains `PLACE`, `CHILD_REJ`, `CHILD_CXL` and `CHILD_EXP`.** `OrderFlowMetrics` counts
  them, as it counts every event.
- **The outbox stages one `oms_orders` row per affected order,** keyed by `rootOrderId` (unchanged
  key function). Both orders of a tree land on one partition in commit order: child, then client.
  Executions and `OrderExecution` come from the child only.
- **Consumer idempotency is unchanged.** The streaming service deduplicates on `eventId`
  (`version`) per order.
- **The simulator** ignores every message whose `leg` isn't `MKT`.

## Domain, State & Orchestration

**State machines (P-10).**
- `OrderStateMachines` gains a second configuration, chosen by leg (§1). New transition: NEW → LIVE
  for `CLI` only.
- The product configuration is unchanged; `MKT` orders use it.
- Every state change still goes through the pipelines:
  - placement through `SetOrderStateTask` on the child;
  - ripple state changes through `RippleToParentTask` with the client machine;
  - the client cancel through `ApplyLifecycleActionTask` (`CANCEL_CLIENT`).

**Pipelines.**
- `OrderPlacementPipeline` (new, §3);
- `RippleToParentTask` added last to `OrderLifecyclePipeline` and `ExecutionProcessingPipeline`
  (1000);
- the `CLI` branches in the validation tasks (§5).

**Validation and errors (P-13).** Refusals are `markValidationFailed` with a reason, rendered:
- **REST:** 400 `CommandResult` (FAILED, message); 404 for an unknown place target; 409 Problem+JSON
  for a duplicate;
- **Kafka:** REFUSED in the command log.

Each message:
- **Over-placement:** "placement of {qty} exceeds the unplaced quantity {unplaced} of client order
  {id}".
- **Non-positive quantity:** "orderQty must be positive".
- **Wrong leg:** "{id} is a market order; OrderPlaceCmd places from a client order".
- **Not LIVE:** "client order {id} is {state}; only a LIVE client order can be placed from".
- **Venue command on `CLI`:** "{action} addresses a market order; {id} is a client order".
- **Cancel with an open child:** "client order {id} has market orders with open quantity".
- **Fill on `CLI`:** "fills apply to market orders; {id} is a client order".

## Alternatives & Decisions

- **D1 — Default leg on create: `MKT` standalone** (proposal, resolved and approved). Rejected:
  `CLI` by default, which would cut oms-ui order entry, the load suite and mission control off from
  the venue.
- **D2 — The ripple is a pipeline task, not an event listener.** It runs in the child's
  transaction, after the child's event, so the parent's event can name the child's version.
  - Rejected: a JPA `@PostUpdate` or Spring `ApplicationEvent`. Hidden ordering, and no access to
    the command or the version.
  - Rejected: a Kafka consumer of the child's events. Asynchronous, and the review requires the
    tree never to be half-updated.
- **D3 — The root id is read unlocked, then the root is locked.** `rootOrderId` is immutable after
  create, so reading it without a lock is safe.
  - Rejected: locking the member first and the root second. Two commands on two children would each
    hold a child and wait for the root: still serial, but the member-first order invites deadlock
    with the root-first callers.
- **D4 — The client's `avgPx` is summed over all the tree's APPLIED executions by
  `root_order_id`,** as fills already do for the order itself.
  - Rejected: a running average, which drifts and can't absorb SPEC-0030's busts.
  - At depth 2, the root's executions are exactly the client's children's. A deeper tree would sum
    by `parent` instead (out of scope).
- **D5 — The duplicate placement is caught by the client's `(order_id, command_id)` key**, with no
  new dedup table. A redelivered command rolls back before commit.
- **D6 — The child's `clOrdId` is `<client clOrdId>-<n>`.** Readable, unique under the root lock,
  and the existing unique key is the backstop. Rejected: a UUID, which tells a trader nothing.
- **D7 — Refused-not-found becomes 404 only for `OrderPlaceCmd`** (AC-5). The lifecycle commands
  keep 400 for an unknown order: changing an existing status is a behaviour change outside this
  ticket. Recorded as a follow-up to align all of them.
- **D8 — A cancel request on a `CLI` order without open children cancels at once** through a new
  `LifecycleAction.CANCEL_CLIENT`. No PCXL on a client order until SPEC-0023 can resolve it.
- **D9 — Busts and corrections don't ripple here.** No processor exists for them (TD-5); SPEC-0030
  adds the processor and uses `ParentEffects` for its ripple. This narrows the proposal's in-scope
  mention of busts, which assumed a handler; nothing here can be exercised without one.
- **D10 — Ripple onto a parent outside LIVE** updates the quantities and records the event, but
  leaves the state as it is. Example: a late fill after the client expired. The event log then
  shows the fill, and no illegal transition is attempted.
- **D11 — Changed during implementation: orders store `avgPx`.** The design assumed an order
  already carried an average price; only executions do. AC-6 asks for the client's `avgPx`, and the
  client has no executions, so it is stored on the order (§4) and exposed additively.
  - Every order gets it, market orders included, so the field means the same thing on every order.
  - Rejected: computing it on read in `OrderDto` from the tree's executions. A query per order in
    search, a different code path from the published message, and nothing for the streaming
    service.
- **D12 — Changed during implementation: the original is a detached copy.**
  - **The problem.** `LoadOrderTask` and `ExecutionCommandProcessor` first put the order as loaded
    under `TreeLock.ORIGINAL`, which is the JPA-managed instance. Saving the change merges into that
    same instance, so the ripple read the market order's open quantity *after* the cancel (0) and
    returned nothing. `OrderTreeRippleIntegrationTest` caught it.
  - **The fix.** They store `order.toBuilder().build()`, a detached copy of the state before the
    command.
- **Changed after the independent review (D13–D17):**
  - **D13 — A finished client order keeps nothing open.** The ripple recomputes the client's
    `leavesQty` only while it is LIVE or FILLED. On a CXL, EXP or CLOSED client it stays 0; its
    `placeQty` and `cumQty` still record what the market orders did.
    - End of day expires the client before its children (lower id). Their later expiry or fills
      must not reopen it, which AC-8 and P-05 require.
    - Proven through `EndOfDayService.run`, not only by expiring the child directly.
  - **D14 — Placement refusals answer Problem+JSON (AC-4).** The approved AC says "400 Problem+JSON
    naming the unplaced quantity". So `CommandController` turns a refused `OrderPlaceCmd` into a
    `CommandRefusedException`, rendered by `GlobalExceptionHandler`:
    - `urn:oms:error:placement-refused` with 400, the reason as `detail`;
    - `urn:oms:error:not-found` with 404.

    The other commands keep their `CommandResult` refusals, unchanged. The cmd API documents both
    statuses as problem details for `OrderPlaceCmd`. This replaces the P-13 row's "400
    `CommandResult`" for placements.
  - **D15 — Duplicate placements are detected first.** `DeduplicateCommandTask` (order 75) runs on the
    client order in the placement pipeline, as in the lifecycle and fill pipelines. A redelivery is
    answered as a duplicate (409) even when the first placement used up the unplaced quantity. The
    `(order_id, command_id)` key stays the backstop.
  - **D16 — The child's `clOrdId` never collides.** `<client clOrdId>-<n>` takes the next n that the
    session doesn't already hold (`existsBySessionIdAndClOrdId`). Another order in the session can
    otherwise hold the suffix, and every later placement would fail.
  - **D17 — A MARKET override drops the price.** A market order placed with `ordType` MARKET carries
    no limit price.
- **Changed during verification (the full oms-core suite):**
  - **D18 — The projection rebuild skips a client order's fill events.** `ProjectionRebuilder`
    treated every `FILL`/`PARTIAL_FILL` event without `exec_id` as corrupt. A client order's fill
    events record its market orders' fills, so it now skips events with `caused_by_order_id`. The
    market order's own fill event projects the fill. Asserted in
    `OrderTreeRippleIntegrationTest#fillsRippleToClientWithWeightedAvgPx`.
  - **D19 — Leg and root defaults are set in `SetOrderStateTask`, not `AssignOrderIdTask`.** The
    latter is skipped for an order that arrives with its id, as the replay harness sends them, so
    replayed creates lost their leg and root (`ReplayHarnessIntegrationTest`).
  - **`PipelineTracingIntegrationTest`** lists `RippleToParentTask` among the fill pipeline's task
    spans: it runs, and skips itself, on every fill.
- **Dependencies and build (P-17):** none new. One changelog, one Avro file, contract additions.

## Risks & Mitigations

- **Lock contention on busy trees.** All writes to a tree serialise on the root. That is intended:
  it is what makes the ripple consistent. Different trees stay parallel. The SPEC-0024 load suite
  uses standalone orders (one lock each), so baseline throughput is unaffected.
- **Hidden callers of `findLockedByOrderId`.** A grep in the plan's task confirms that only
  `LoadOrderTask` and `ExecutionCommandProcessor` lock orders. The test for AC-10 would fail if a
  path skipped the root lock and raced.
- **Existing tests that create orders with `parentOrderId`/`rootOrderId`** (projection tests,
  `createLiveOrder(root, …)`). Those orders are `MKT` with a `MKT` parent, so the ripple, which
  requires a `CLI` parent, doesn't fire, and the tests keep their meaning. Verify runs the full
  suite.
- **`rootOrderId` now non-null on roots.** `/search?rootOrderId=R` now also returns R itself, and
  `getOrderTree` already de-duplicates the root (SPEC-0021). Searches for a root's descendants by
  that filter now include the root, which is more correct. Noted in the query-engine page.
- **Replica sees the new columns late** (Data, above): seconds at start-up, retried, nothing lost.
- **Simulator and an older oms-core.** An old producer sends no `leg`, so a new simulator ignores
  its orders. Both ship together in compose; documented.

## Test Strategy

Integration tests extend `AbstractFillFlowIntegrationTest` (Postgres and Kafka, with the
fill/create helpers), adding helpers `createClientOrder(qty)` and `place(clientId, qty)` through
`CommandDispatcher`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ClientOrderIntegrationTest#createsLiveClientOrderThatStaysInTheOms` | `leg` CLI, LIVE, `rootOrderId` = own id, `placeQty` 0, `leavesQty` = `orderQty`. `NEW_ORDER` with `root_order_id`. Consumed `oms_orders` record has `leg` CLI |
| AC-1, AC-12 | unit (simulator) | `ExchangeEngineLegTest#ignoresClientAndLeglessOrders`, `#worksMarketOrdersAsBefore` | No sink call for a CLI or leg-less UNACK message. A MKT one gets ack and fill |
| AC-2 | integration | `ClientOrderIntegrationTest#defaultCreateIsStandaloneMarketOrder` | `leg` MKT, `rootOrderId` = own id, UNACK; the accept and fill path unchanged |
| AC-2 | integration | `OrderTreeMigrationIntegrationTest#backfillsLegAndRoot` | `updateToTag before-023`, insert legacy rows (null `leg`, null root), update: `leg` MKT, root = own id; a row with a root keeps it. Pattern of `ExecutionInstrumentMigrationIntegrationTest` |
| AC-2 | regression | full oms-core suite in `spec verify` | existing order-flow tests unchanged |
| AC-3 | integration | `OrderPlaceIntegrationTest#placesMarketOrderAndRaisesPlaceQty` | M's fields as listed, UNACK. C `placeQty` 400. C `PLACE` caused_by (M, 1). Both published keyed by C (consumer reads key). REST 201 with `id` M |
| AC-3 | unit | `BuildMarketOrderTaskTest#copiesClientFieldsAndAppliesOverrides` | copied fields, overrides, `clOrdId` suffix |
| AC-4 | integration | `OrderPlaceIntegrationTest#refusesOverPlacement`, `#refusesNonPositiveQuantity` | 400 with "unplaced quantity 200"; command log REFUSED via Kafka; no new order; C version unchanged |
| AC-5 | integration | `OrderPlaceIntegrationTest#refusesUnknownMarketAndFinishedTargets`, `#duplicatePlacementCreatesOneChild` | unknown 404; MKT target 400; FILLED, CXL, EXP, CLOSED client 400. Same command id twice → second 409 (REST) or REFUSED duplicate (Kafka); one child; `placeQty` once |
| AC-6 | integration | `OrderTreeRippleIntegrationTest#fillsRippleToClientWithWeightedAvgPx` | the AC's numbers. No execution row for C. `OrderExecution` records only for M1 and M2, with `rootOrderId` C, `leg` MKT. C FILLED, last event `FILL` |
| AC-6, 7, 8 | unit | `ParentEffectsTest` | every row of the effects table, including "no effect" events |
| AC-7 | integration | `OrderTreeRippleIntegrationTest#venueRejectReturnsPlacedQuantity` | M1 REJ; C `placeQty` 600, LIVE, `CHILD_REJ` caused_by M1's REJ |
| AC-8 | integration | `OrderTreeRippleIntegrationTest#cancelReturnsOpenQuantity`, `#expiryReturnsOpenQuantity` | `placeQty` −300, `CHILD_CXL`, `cumQty` unchanged. End-of-day expiry of a LIVE child gives `CHILD_EXP` |
| AC-9 | integration | `ClientOrderIntegrationTest#refusesVenueCommandsOnClientOrder`, `#cancelRequestCancelsClientWithoutOpenChildren`, `#cancelRequestRefusedWithOpenChild` | each venue command refused, C unchanged. CXL with `leavesQty` 0, no PCXL. Refused with an open child, nothing changed |
| AC-10 | integration | `OrderTreeConcurrencyIntegrationTest#concurrentPlacementsCannotOverPlace`, `#concurrentChildFillsSumOnClient` | two threads, latch-started: one placed, one refused, `placeQty` 1000. Two children filled at once: `cumQty` sum, C versions 1..n contiguous, no FAILED in the command log |
| AC-10 | unit | `OrderStateMachinesTest#clientAndMarketConfigurations` | CLI NEW→LIVE valid, NEW→UNACK invalid; MKT unchanged |
| AC-11 | integration | `OrderTreeRippleIntegrationTest#treeHistoryIsOneQueryWithCauses` | `/events` for C and M1: `rootOrderId` C; caused_by fields. `OrderReplayService` snapshot equals stored at each version of C. SQL by `root_order_id` returns all rows in id order |
| AC-12 | unit (simulator) | `ExchangeEngineLegTest` (above) | as above |

Regression:
- `LiquibaseMigrationIntegrationTest` (023 applies);
- the archive suite (new columns replicate);
- `OrderEventQueryIntegrationTest` (its contracted property list gains the three fields);
- the streaming service and price service builds (Avro).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | `OrderPlaceCmd.avsc`, Avro and OpenAPI edits in oms-contracts only |
| P-02 | Specification before code, generated models only | comply | Contract tasks first. `OrderPlaceCmd`, `Leg` and the DTO fields are generated; nothing hand-written |
| P-03 | Never edit generated code | comply | Regenerate only |
| P-04 | Contracts evolve compatibly | comply | Every change is additive: new command, optional fields with Avro defaults null, enum values added to a response, a new 404 for the new command only. No removal or rename |
| P-05 | Every state change is recorded in the event log | comply | Every client change (placement, ripple, client cancel) appends its own `order_events` row through `OrderEventAppender` in the same transaction, with snapshot and cause. Replay checked (AC-11) |
| P-06 | Kafka only through the transactional outbox | comply | Both orders publish through the appender's outbox rows; the simulator's commands go through Kafka as today; no `KafkaTemplate` added |
| P-07 | Schema changes through new Liquibase changesets | comply | New `023-order-trees.yaml`, nothing earlier edited; entities match (`OrderEvent` gains three mapped columns) |
| P-08 | Concurrency and idempotency are explicit | comply | Root-first lock serialises a tree. `txNr` stays as the net. Duplicate placement caught by the client's `(order_id, command_id)` key. `clOrdId` unique key. AC-10 tests races |
| P-09 | Commands and queries stay separate | comply | New command through the command API and processors; the query API only gains read fields |
| P-10 | State transitions go through the state machine and task pipeline | comply | Client configuration in `OrderStateMachineConfig`, chosen in `OrderStateMachines`; every state change in a pipeline task (§1, §4, §5) |
| P-11 | Layering and conventions | comply | Processor → tasks → repositories; new package `service.tree` and `service.place`; MapStruct mappers extended; patterns of the lifecycle pipeline |
| P-12 | Jackson 3 only | comply | No new data binding outside generated models |
| P-13 | Errors and validation follow the framework specs | comply | Refusals via `markValidationFailed`; REST 400, 404 (new command), 409 Problem+JSON for duplicates; messages listed above |
| P-14 | Test first, every AC is proven by an automated test | comply | Test Strategy maps every AC; tasks write tests before code |
| P-15 | Observability | comply | `@Observed` on the new processor (span and timer, like the others); pipeline and task observations come from the orchestrator; new events counted in `oms_order_events{event}`; refusals logged with the order id |
| P-16 | Security | comply | Input validated at the boundary (quantities, leg, target); no secrets |
| P-17 | Simplicity and dependencies | comply | No new library; no saga runtime; ripple is one task |
| P-18 | Modules build standalone | comply | `spec verify` runs oms-contracts, oms-core, the simulator, streaming service and price service |
| P-19 | Documentation follows behaviour | comply | KB pages below |

## Knowledge Base Updates

- `domain/concepts/order-grouping.md` and `capabilities/order-grouping.md`: what is built:
  - legs, placement and the upward ripple, and the effects table;
  - the root lock;
  - what SPEC-0023 adds.
- `domain/concepts/order-quantity-calculations.md`: implementation status. `placeQty`, client
  `cumQty`, `leavesQty` and `avgPx` are built for STP; manual allocation is not.
- `framework/state-machine.md`: the two leg configurations.
- `domain/model/order.md`: `leg`, `rootOrderId` and `placeQty` populated; the backfill.
- `domain/model/order-event.md`: the three columns, the four events, and "null means own id" for
  older rows.
- `domain/interfaces/command-api.md`: `OrderPlaceCmd`, `leg`, the 404.
- `domain/interfaces/message-api.md`: `leg`/`placeQty` on `OrderMessage`; the commands topic carries
  `OrderPlaceCmd`.
- `domain/interfaces/query-api.md`: the `OrderEventDto` fields, and the search note on
  `rootOrderId`.
- `architecture/context/exchange-simulator.md`: it works `MKT` orders only.
- `architecture/concepts/target-architecture.md` §10: the trees phase-1 row.
