# Design — SPEC-0200: Add a control API to the exchange simulator

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`ExchangeEngine`** (`oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/`) does everything on one thread. The
  first UNACK message of an order with `leg` MKT calls `newOrder`: `OrderEvaluator` decides, then the engine sends the
  accept or reject, and `FillPlanner` gives the executions, which `executePlan` trades. State is a map of `SimOrder` by
  `orderId`, capped at `max-tracked-orders`.
- **The order message** carries `sessionId` and `clOrdId` (`OrderMessage.avsc`); the engine reads neither today.
- **The simulator has a web server** for the actuator, but no controller. Closest example for an API of its own:
  oms-price-service with `oms-marketdata-api.yml`, the Gradle task `openApiGenerateMarketData`, `MarketDataController` and
  `PriceExceptionHandler`.
- **oms-core** takes `OrderCancelCmd` for a LIVE order without a request, and refuses a cancel request for a market order in
  UNACK. Only the cancel of its client order puts PCXL on a market order that is still UNACK.
- **Scenario suite:** `mission-control/test/stack`. `ScenarioRun.tryCreate` chooses `sessionId` and `clOrdId`, so it can send an
  instruction just before the create. `checkStack` in `preflight.ts` is the first check, also used by `verify:stack`.
- **Read:** `architecture/context/exchange-simulator.md`, `architecture/patterns/contract-first-codegen.md`, `framework/exception-handling.md`,
  `domain/concepts/order-lifecycle.md`, `delivery/testing.md`.

## Approach

```mermaid
sequenceDiagram
    participant T as scenario
    participant API as VenueInstructionController
    participant E as ExchangeEngine (one thread)
    participant OMS as oms-core
    T->>API: POST /api/simulator/instructions
    API->>E: instruct(instruction)
    E-->>API: stored, or order already received
    API-->>T: 204 or 409
    T->>OMS: OrderCreateCmd
    OMS->>E: OrderMessage UNACK (Kafka)
    E->>E: take the instruction, wait for its delay
    E->>OMS: accept / reject / fill / cancel
```

**oms-contracts.** New `oms-simulator-api.yml`; the models go to `org.omslab.common.model.simulator` through a new task
`openApiGenerateSimulatorModels`, a sibling of the market data one.

**oms-exchange-simulator**

- `api/VenueInstructionController implements VenueInstructionsApi` (generated), `@ConditionalOnProperty("simulator.control-api.enabled")`.
  Without the property there is no handler, so Spring answers 404. It checks the rules between fields (D5) and calls the engine.
- `api/VenueInstructionExceptionHandler`: Problem+JSON, as `PriceExceptionHandler`.
- `engine/PendingInstructions`: the unused instructions by (`sessionId`, `clOrdId`) in a `LinkedHashMap`, at most 1,000, the
  oldest dropped first. Engine thread only.
- `ExchangeEngine`:
  - `boolean instruct(VenueInstruction)` and `List<VenueInstruction> pendingInstructions()` run on the engine thread and wait for
    the result. So an instruction and an order message have a definite order. `instruct` returns false when a tracked
    order has the same `sessionId` and `clOrdId`. It walks through the tracked orders for that: at most 100,000, and only
    when somebody sends an instruction.
  - `newOrder` takes the instruction out of the store, counts and logs it. With a delay it marks the order as `waiting` and
    schedules the answer; otherwise it answers at once.
  - `answer(order, message, instruction)` is the rest of today's `newOrder` with three additions:
    1. An accepted evaluation becomes a reject when the instruction has a `rejectReason`.
    2. With `fillQty`, the plan is one execution of the smaller of `fillQty` and the order quantity at the
       reference price, or none for 0.
    3. After that plan, an open rest is cancelled when `cancelRest` is set or the order is immediate-or-cancel.
  - While an order is `waiting`, `handle` keeps only its latest message. A final state of the OMS marks the order
    done, and the scheduled answer then does nothing. After the answer, the kept message goes through `handle`, so a cancel
    request that came in during the delay is answered after the accept and the instructed fill.
- `SimOrder`: `sessionId`, `clOrdId`, `waiting`, `held`.
- `SimulatorMetrics`: counter `simulator.instructions.used`.
- `application.yml`: `simulator.control-api.enabled: ${SIMULATOR_CONTROL_API_ENABLED:false}`. `docker-compose.yml` sets the variable to
  `"true"`, as a fixed value.

**mission-control (tests only)**

- `s.create(fields, instruction?)` and `s.tryCreate(fields, instruction?)` send the instruction first. A refusal by the simulator
  fails the scenario before the create.
- `support/VenueControl.ts`: `instruct()` and the check for the preflight.
- `preflight.ts`: after the health of the simulator, `GET /api/simulator/instructions` must answer 200. On 404 the problem is
  `exchange-simulator: its control API is off; start it with SIMULATOR_CONTROL_API_ENABLED=true`.
- `venue.scenario.ts` with the four scenarios.

## Contract Changes

New file `oms-contracts/src/main/openapi/oms-simulator-api.yml`. Additive: no existing file changes.

```yaml
openapi: 3.0.3
info: { title: OMS Exchange Simulator Control API, version: 1.0.0 }
paths:
  /api/simulator/instructions:
    post:
      operationId: addInstruction
      tags: [VenueInstructions]
      requestBody:
        required: true
        content: { application/json: { schema: { $ref: '#/components/schemas/VenueInstruction' } } }
      responses:
        '204': { description: Kept for the order. Replaces an unused instruction for the same order }
        '400': { description: "Problem+JSON, urn:oms:error:validation-failed or bad-request" }
        '409': { description: "The venue has already received the order. Problem+JSON, urn:oms:error:order-already-received" }
        '500': { description: "No answer from the engine within 10 s; not kept. Problem+JSON, urn:oms:error:internal" }
    get:
      operationId: getInstructions
      tags: [VenueInstructions]
      responses:
        '200':
          description: The instructions no order has used yet, oldest first
          content: { application/json: { schema: { type: array, items: { $ref: '#/components/schemas/VenueInstruction' } } } }
components:
  schemas:
    VenueInstruction:
      type: object
      required: [sessionId, clOrdId]
      properties:
        sessionId: { type: string, minLength: 1, maxLength: 255 }
        clOrdId:   { type: string, minLength: 1, maxLength: 255 }
        rejectReason: { type: string, minLength: 1, maxLength: 255, pattern: '^\P{Cc}+$' }
        fillQty:    { type: number, minimum: 0, maximum: 99999999999999 }
        cancelRest: { type: boolean }
        delayMs:    { type: integer, format: int64, minimum: 0, maximum: 60000 }
```

Every path answers 404 when the API is off; the file says so, with a description for each field. New generated classes:
`VenueInstruction` in oms-contracts, `VenueInstructionsApi` in the simulator. Avro: none.

## Data & Persistence

None — instructions live in the simulator's memory and are lost on a restart, like its orders.

## Events & Messaging

- No new topic or message. The answers are today's commands with today's `commandId` scheme (`<orderId>-REJ-<version>`, `-ACK-`, `-CXL-`,
  `FILL-<execId>`), so oms-core recognises a repeat.
- **Redelivery:** the second message of a known order does nothing, as today, also while the order waits. The
  instruction was removed when the first one arrived.
- **Restart during a delay:** the message counts as consumed, so the order stays UNACK until the OMS expires it. This is the
  existing limit of a simulator with in-memory state; the page says so.

## Domain, State & Orchestration

No change in oms-core. What the venue sends for an accepted order that can trade, quantity 300:

| Instruction | Commands |
|---|---|
| `rejectReason` | reject with that reason |
| `fillQty` 100 | accept, fill 100; 200 stay open |
| `fillQty` 0 | accept; 300 stay open |
| `fillQty` 100, `cancelRest` | accept, fill 100, cancel |
| `fillQty` 500 | accept, fill 300 |
| `delayMs` only | nothing for the delay, then as without an instruction |

- **The venue's rules come first.** An order the evaluator rejects is rejected with the venue's reason. A limit order that
  cannot trade gets no fill; `cancelRest` then cancels all of it.
- **The price is looked up after the delay,** when the order is answered.

| Error | Status, type |
|---|---|
| A field outside the contract | 400 `validation-failed` with `errors` by field |
| Body not readable | 400 `bad-request` |
| No action, `rejectReason` with `fillQty` or `cancelRest`, `cancelRest` without `fillQty`, `fillQty` with more than 8 decimals | 400 `bad-request` with the rule as `detail` |
| The venue has received the order | 409 `order-already-received` |
| The engine does not answer within 10 s | 500 `internal`; the instruction is not kept |
| API off | 404 |

## Alternatives & Decisions

- **D1: An instruction in advance, by `sessionId` and `clOrdId`** — rejected: an action on a working order by `orderId` ("fill 100
  now"). The venue has answered before a caller knows the id, so every scenario would have to win a race. Also rejected: magic
  values in the order, such as a symbol or text that the venue reacts to. They would put test behaviour into order data and could
  not describe combinations.
- **D2: The generated `VenueInstruction` is also the engine's type** — the engine already works with the generated `OrderMessage`. A
  record of its own would repeat six fields and need a mapper.
- **D3: Off by default, through `@ConditionalOnProperty`** — rejected: a Spring profile, which would be the first in this
  service; and a login, which the simulator has for nothing else. Compose uses a fixed value, so that a `.env` cannot turn the
  API off and break the scenarios.
- **D4: The late instruction is refused with 409** — rejected: accepting it silently. The scenario would then fail later with an
  unclear message.
- **D5: Rules between fields are checked in the controller** — OpenAPI 3.0 `oneOf` could express some of them, but the generator
  turns it into an interface with several classes.
- **D6: `GET` of the unused instructions** — the preflight needs a call without side effects to see that the API is on. It also shows
  whether an order took its instruction. Rejected: a probe with an invalid `POST`.
- **D7: Dependencies and build (P-17)** — the simulator gets the plugin `org.openapi.generator` 7.24.0 and
  `spring-boot-starter-validation`, both as in oms-price-service. Without the starter, the limits in the contract are not
  enforced. Nothing is new to the repository.
- **D8: The delay covers the whole answer, not single fills** — as scoped in the proposal. Limit 60 s: longer than the 30 s a scenario
  waits at most, and short enough that a forgotten one ends by itself.
- **D9: The scenario for the delay ends by expiring the waiting order** — waiting for a late answer would add seconds to each run and
  depend on timing. That the answer comes after the delay, and never for a finished order, is proven in `ExchangeEngineInstructionTest`.
- **D10: No `default` in the contract** — changed during implementation, because the generated builder ignores defaults.
  The descriptions say what a field that is left out means, and the code treats null like that.
- **D11: The metric is on the dashboard OMS Overview** — added after the acceptance review. oms-core's `DashboardMetricCoverageTest` fails on a
  metric that no dashboard queries. It joins the other counters in the panel of the simulator's activity.

## Risks & Mitigations

- **A change in `newOrder` alters normal orders.** Without an instruction the same code runs in the same order; the existing engine
  tests stay unchanged and must pass.
- **The engine thread dies or blocks.** A delay is scheduled, never slept. The store holds at most 1,000 entries. A request waits at most 10 s for
  the engine, as `flush` does, and then answers 500.
- **A very large number in `fillQty`.** The limits are checked before the engine sees it; more than 8 decimals are refused, so no
  rounding happens.
- **Anyone on the network can steer the venue of a local stack.** Port 8094 is published by Compose, as all ports are. Only the
  simulated venue is affected. A web page cannot post JSON to it, because the API sends no CORS headers.
- **Log injection.** `rejectReason` reaches a log line; the pattern refuses control characters. `clOrdId` is not logged.
- **An old container without the setting.** `verify:stack` builds the image and starts it with the current Compose file. `test:stack` by
  hand names the setting.
- **Run time of `stack`.** Four scenarios without fixed waits; expected below 15 s more.

## Test Strategy

Simulator classes are in `oms-exchange-simulator/src/test/java/org/omslab/simulator`. "stack" means a scenario of `mission-control/test/stack/venue.scenario.ts`,
run by `npm run verify:stack` and by the module `stack` in `spec verify`.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | stack; unit | `the venue rejects an order with the instructed reason`; `ExchangeEngineInstructionTest#rejectsWithTheInstructedReason` | REJ, `rejectReason`, `cumQty` 0; only a reject is sent |
| AC-2 | stack; unit | `a partly filled order is cancelled on request`; `#fillsOnlyTheInstructedQuantity`, `#fillQtyZeroLeavesTheOrderOpen`, `#moreThanTheOrderFillsItCompletely` | LIVE with 100/200, one execution, then CXL with 100 |
| AC-3 | stack; unit | `the venue cancels the rest of a partly filled order`; `#cancelsTheRest`, `#immediateOrCancelKeepsNothingOpen` | CXL with 100/0, no PCXL message |
| AC-4 | stack; unit | `a late answer holds up no other order`; `#answersOnlyAfterTheDelay`, `#otherOrdersDoNotWait`, `#aFinishedOrderIsNeverAnswered`, `#aCancelRequestDuringTheDelayIsAnsweredAfterTheAccept` | The delayed order is UNACK while another fills, then expires; order and time of the answers |
| AC-5 | unit; integration | `#anotherOrderOrSessionIsUnaffected`, `#aRedeliveredOrderIsNotAnsweredAgain`; `VenueInstructionIntegrationTest#theInstructedOrderOnly` | Commands per order, also over Kafka |
| AC-6 | web-mvc; unit | `VenueInstructionControllerTest` (one parameterized case per rule, 409); `#refusesAnInstructionForAReceivedOrder` | Status, content type, problem type; the order is unaffected |
| AC-7 | integration; unit and CLI (Vitest) | `SimulatorMetricsIntegrationTest#controlApiIsOffByDefault`; `stackPreflight.test.ts`, `stackSuite.test.ts` | 404; exit code 1, service and setting named, no command sent |
| AC-8 | integration; unit | `VenueInstructionIntegrationTest#theInstructedOrderOnly`; `ExchangeEngineInstructionTest#countsAndLogsAUsedInstruction` | The counter on `/actuator/metrics` rises by 1; MDC `orderId` on the log line |

Also: `VenueInstructionContractTest` in oms-contracts (the limits are in the generated model), and `stackScenario.test.ts` (the instruction is sent before the
create with the same ids; a refused one fails the scenario).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | `oms-simulator-api.yml` is in oms-contracts only |
| P-02 | Specification before code, generated models only | comply | Contract task first; model and interface are generated |
| P-03 | Never edit generated code | comply | Only generator tasks are added |
| P-04 | Contracts evolve compatibly | comply | A new file; nothing existing changes |
| P-05 | Every state change is recorded in the event log | n/a | No change in oms-core; the venue sends existing commands |
| P-06 | Kafka only through the transactional outbox | n/a | The rule is about oms-core; the simulator keeps its `CommandGateway` |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | comply | All on the engine thread; an instruction is used once; stable command ids |
| P-09 | Commands and queries stay separate | n/a | oms-core's APIs are unchanged |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state is changed outside oms-core |
| P-11 | Layering and conventions | comply | Thin controller, engine, Lombok; no mapper needed (D2) |
| P-12 | Jackson 3 only | comply | Spring's own mapper; no direct use |
| P-13 | Errors and validation follow the framework specs | comply | Problem+JSON with `urn:oms:error:*` |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy |
| P-15 | Observability | comply | Counter `simulator.instructions.used`; log line with `orderId` in the MDC |
| P-16 | Security | comply | Off by default, input limits, no secrets |
| P-17 | Simplicity and dependencies | comply | D7: two additions, both already used in oms-price-service |
| P-18 | Modules build standalone | comply | `spec verify` runs the contract's consumers |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `architecture/context/exchange-simulator.md`: a section on the control API (fields, effects, errors, limits), the setting, the metric, the
  restart limit; `updated` and sources.
- `capabilities/exchange-simulation.md`, new `functional-requirements/FR-103-instruct-the-venue.md`, and that folder's `index.md`.
- `architecture/context/oms-contracts.md` and `architecture/patterns/contract-first-codegen.md`: the new file, package and generator task;
  "the simulator generates nothing" is no longer true.
- `framework/exception-handling.md`: the new problem type, next to those of the other services.
- `delivery/testing.md`: the instruction argument, the new scenarios, about twelve orders per run.
- `delivery/software-factory.md`: the control API is built; fault injection is not.
- `log.md`: an entry.
- Outside the knowledge base: `oms-exchange-simulator/README.md` ("HTTP API: none"), `oms-contracts/README.md`.
