# Design — SPEC-0151: Give simulator accepts a stable command id

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All paths below are under `oms-exchange-simulator/src/main/java/org/example/simulator/`.

- **`engine/ExchangeEngine.java`** decides what the venue answers. It derives the `commandId` of a
  reject, cancel, replace and cancel reject with
  `commandId(orderId, kind, trigger)` = `<orderId>-<kind>-<eventId>` (line 299), which is `null`
  when the trigger has no event id.
  - The accept is sent without an id: `sink.accept(order.cause, order.orderId)` (line 191).
  - The fill is sent without an id: `sink.fill(order.cause, order.orderId, order.instrument,
    execId, qty, price, cum, leaves)` (line 247). Its `execId` comes from `ExecIds.of`, a
    deterministic ULID of 26 characters that contains nothing of the order id (SPEC-0087).
- **`engine/CommandSink.java`** is the interface between the engine and Kafka. `reject`, `cancel`,
  `replace` and `cancelReject` take a `commandId`; `accept` and `fill` do not.
- **`kafka/CommandGateway.java`** implements it. For an accept and a fill it calls
  `headers.build(cause, null)`.
- **`kafka/CommandHeaders.java`** builds the command header and assigns a random UUID when the
  `commandId` is `null`.
- **When a second accept happens.** The engine remembers the orders it has seen
  (`orders.get(orderId)`), so a redelivered message is ignored while the engine remembers the
  order (`ExchangeEngineTest#redeliveredUnack_andOmsOwnUpdates_sendNothing`). After a restart, or
  once the order has left the bounded memory, the first `UNACK` message of an order is a new order
  again and is accepted again.
- **Order ids** are ULIDs of 26 characters (`OrderIds.next()`, SPEC-0087). The command API limits
  `commandId` to 64 characters.
- **oms-core already handles the repeat.** A lifecycle command whose `commandId` the order has
  applied is refused as a duplicate (`DeduplicateCommandTask`) and acknowledged on Kafka
  (`CommandListener.handle`: a repeat is not thrown as `VenueFactRefusedException`).

Closest example: the lifecycle answers in the same class, and their test
`ExchangeEngineTest#commandIdsAreDeterministicPerAnswer`. Read:
`oms-knowledge-base/architecture/context/exchange-simulator.md` (triggers and command ids) and
`capabilities/exchange-simulation.md`.

## Approach

The accept and the fill get their id the way the other answers do: the engine derives it and the
sink carries it.

1. **`CommandSink`**: `accept` and `fill` gain a last parameter `String commandId`.
   ```java
   void accept(Cause cause, String orderId, String commandId);
   void fill(Cause cause, String orderId, Instrument instrument, String execId,
             BigDecimal lastQty, BigDecimal lastPx, BigDecimal cumQty, BigDecimal leavesQty,
             String commandId);
   ```
   The interface comment no longer says that only lifecycle answers carry a derived id.
2. **`ExchangeEngine`**:
   - the accept passes `commandId(order.orderId, "ACK", message)`, so its id is
     `<orderId>-ACK-<eventId>`;
   - the fill passes `fillCommandId(execId)`, a new private static method that returns
     `"FILL-" + execId`.
3. **`CommandGateway`**: `accept` and `fill` pass the id on, `headers.build(cause, commandId)`.
4. **`CommandHeaders`**: no code change. It keeps the random UUID for a `null` id, which is what an
   accept of a message without an event id still gets. Its class comment is corrected.
5. **Tests' `RecordingSink`** records the `commandId` of an accept and a fill.

Mapping of the proposal's What Changes: the accept's derived id → steps 1 to 3; the fill's derived
id → steps 1 to 3; the repeat acknowledged by oms-core → no change, see Test Strategy AC-7; the
random id without an event id → step 4.

Lengths: an accept id is 26 + 5 + at most 19 digits = 50 characters for today's order ids, and 60
for an order id of 36 characters. A fill id is 5 + 26 = 31 characters whatever the order id.

## Contract Changes

None — `CommandHeader.commandId` exists in `CommandHeader.avsc` and keeps its type. Only the value
the simulator writes changes.

## Data & Persistence

None — the simulator has no database. In oms-core the ids land in the existing columns
`order_events.command_id` and `command_log.command_id`.

## Events & Messaging

- **Topic:** the commands topic, unchanged. Record key, schema and subject are unchanged.
- **What changes:** the header's `commandId` of the simulator's `OrderAcceptCmd` and
  `ExecutionCreateCmd`.
- **Consumer idempotency:** this is the point of the ticket. oms-core deduplicates a lifecycle
  command on `(order_id, command_id)` and a fill on `(order_id, exec_id)`. With a derived id, a
  second accept for the same order event is a duplicate, not a new command the order's state
  refuses.
- **Uniqueness:** `commandId` is unique per order in oms-core. `<orderId>-ACK-<eventId>` differs
  from every other answer by its kind. `FILL-<execId>` is unique per order because the `execId`
  is, and cannot collide with the other forms, which start with the order id.
- **Ordering:** unchanged.

## Domain, State & Orchestration

None — no state transition, validation rule or error response changes. The simulator still
answers a replayed new order; the answer is now recognisable as a repeat.

## Alternatives & Decisions

- **D1 — The fill's id is `FILL-<execId>`, without the order id.** Alternative:
  `<orderId>-FILL-<execId>`, in the form of the other answers. Rejected: with an order id of 36
  characters it is 68 characters, over the limit of 64 that AC-4 checks. The `execId` is already
  derived from the order id and the fill number, and unique per order.
- **D2 — The engine derives the ids; the sink carries them.** Alternative: let `CommandGateway`
  build the fill's id from the `execId` it already has. Rejected: every other answer's id is
  decided in the engine and asserted in the engine's tests with `RecordingSink`. One place keeps
  the rule readable.
- **D3 — No change to when the simulator answers.** Alternative: keep answered orders across
  restarts, so that a replayed order is not answered at all. Rejected: it needs persistent state
  in a simulator, and the proposal puts it out of scope.
- **D4 — oms-core is not changed and not added to the ticket's modules.** Its behaviour for a
  repeated accept is covered by existing tests (Test Strategy, AC-7). Alternative: add an
  integration test there. Rejected: it would add a 16-minute verify run to prove what two unit
  tests already assert.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A fill whose `commandId` repeats but whose `execId` differs would be refused as a duplicate command | Cannot happen: the id is a function of the `execId` alone |
| An existing test expects accepts and fills to have no id | `ExchangeEngineTest#commandIdsAreDeterministicPerAnswer` lists the non-null ids and is updated to include the accepts and fills |
| Orders accepted before the change have accepts with random ids in oms-core; a replay after the change sends a derived id that oms-core has not seen | Such an order is refused by its state and dead-lettered once, as today. It affects only orders open across the deployment, in a development stack |
| A message without an event id | Unchanged: the id is `null` in the engine and a random UUID in the header (AC-5) |

## Test Strategy

All new tests are unit tests in oms-exchange-simulator. They are written first, against the
changed `CommandSink` signature.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `ExchangeEngineTest#acceptCarriesAnIdDerivedFromTheOrderEvent` (new) | A new market order with event id 1 handled by two engines yields two accepts with the `commandId` `O1-ACK-1` |
| AC-2 | unit | `ExchangeEngineTest#acceptIdsDifferPerOrderAndPerEvent` (new) | Accepts for `O1` event 1, `O2` event 1 and `O1` event 4 (a fresh engine) carry three different ids |
| AC-3 | unit | `ExchangeEngineTest#fillCarriesAnIdDerivedFromItsExecId` (new); `ExchangeEngineTest#threeSlices_sendsThreeFillsWithDistinctExecIds` (extended) | A fill's `commandId` is `FILL-` plus its `execId`; the same order replayed on a fresh engine repeats the same ids; three fills of one order carry three different ids |
| AC-4 | unit | `ExchangeEngineTest#derivedIdsFitTheCommandIdLimit` (new) | For an order id of 36 characters and event id `Long.MAX_VALUE`, the accept's id and a fill's id are at most 64 characters |
| AC-5 | unit | `ExchangeEngineTest#acceptWithoutAnEventIdHasNoDerivedId` (new); `CommandHeadersTest#answerWithoutItsOwnId_getsAFreshUuidAndTheCause` (existing) | The engine passes `null` for a message without an event id, and the header then carries a random UUID |
| AC-6 | unit | `ExchangeEngineTest#commandIdsAreDeterministicPerAnswer` (extended) | After `engine.shutdown()` a new engine with a new sink gives the same accept id for the same message; the expected id list includes the accepts |
| AC-7 | unit, existing, in oms-core | `OrderLifecycleCommandProcessorTest#accept_repeatedCommandId_refusedAsDuplicate`; `CommandListenerTest#repeatOfAKeptTypeIsAcknowledged` | A second accept with an applied `commandId` is refused as a duplicate without writes, and a repeat of a kept venue fact is acknowledged, not dead-lettered. Not changed by this ticket; the verify stage runs both classes with the single-test command and cites the result |
| AC-1, AC-3 (wire) | unit | `CommandGatewayTest#acceptAndFillCarryTheGivenCommandId` (new) | The `OrderAcceptCmd` and `ExecutionCreateCmd` records sent to Kafka have the given id in their header |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract file is added or moved |
| P-02 | Specification before code, generated models only | comply | The generated `CommandHeader`, `OrderAcceptCmd` and `ExecutionCreateCmd` are used as they are |
| P-03 | Never edit generated code | comply | No file under `build/generated` is touched |
| P-04 | Contracts evolve compatibly | n/a | No schema changes; only a field's value |
| P-05 | Every state change is recorded in the event log | n/a | The simulator changes no order state; oms-core's event log is unchanged |
| P-06 | Kafka only through the transactional outbox | n/a | The rule is for oms-core's command path. The simulator sends through its `CommandGateway`, unchanged |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database change |
| P-08 | Concurrency and idempotency are explicit | comply | The ticket makes the accept and the fill idempotent by a derived `commandId`; uniqueness per order is argued under Events & Messaging |
| P-09 | Commands and queries stay separate | n/a | No API changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changes |
| P-11 | Layering and conventions | comply | The id is derived in the engine and carried by the sink, as for the other answers (D2) |
| P-12 | Jackson 3 only | n/a | No JSON code |
| P-13 | Errors and validation follow the framework specs | n/a | No error or validation changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above; the new tests are written before the engine change |
| P-15 | Observability | comply | The existing log lines and counters of the accept and the fill are kept; no new metric is needed |
| P-16 | Security | n/a | No authentication, authorization or secret involved |
| P-17 | Simplicity and dependencies | comply | Two parameters and one small method; no new dependency (D3 rejects persistent state) |
| P-18 | Modules build standalone | comply | Only oms-exchange-simulator changes; its `./gradlew check` is the verify command |
| P-19 | Documentation follows behaviour | comply | The two knowledge-base pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/context/exchange-simulator.md` — the paragraph on derived
  command ids names the accept (`<orderId>-ACK-<eventId>`) and the fill (`FILL-<execId>`), and
  says what a replay after a restart now does.
- `oms-knowledge-base/capabilities/exchange-simulation.md` — the sentence on derived ids covers
  every answer.
- `oms-knowledge-base/log.md` — one entry for the change.
