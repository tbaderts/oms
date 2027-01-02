# Design — SPEC-0202: Add fault injection to the scenario suite

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Venue.** `ExchangeEngine.answer` (`oms-exchange-simulator/src/main/java/org/omslab/simulator/engine/`) sends the accept, then the planned
  fills, then a cancel of the rest, through `CommandSink` (Kafka: `CommandGateway`). `VenueInstructionController` checks an
  instruction; the contract is `oms-simulator-api.yml`. This change extends SPEC-0200 and follows it.
- **oms-core, unchanged by this ticket.**
  - Every answer has a stable `commandId`; a repeat is acknowledged as a duplicate.
  - `ExecutionCreateCmd` and the other venue facts are `KEPT`: a refused one goes to `commands.oms-core.DLT` at once, and a row in
    `held_command_keys` holds the order tree. Later commands of the tree are dead-lettered too, or answered 409 `key-held`.
  - `ExecutionBustCmd` and `ExecutionCorrectCmd` are accepted from Kafka too, and are `FINAL`.
  - `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive` needs the role `ops`.
  - Lock timeout 3 s. REST then answers 409 `concurrent-modification`, `retryable: true`; the Kafka listener retries without end.
  - The outbox relay keeps its rows while the broker is away, without a time limit.
- **Suite.** `mission-control/test/stack`: `ScenarioRun`, `OrderRecords`, `VenueControl`, and `StackVerification` for `verify:stack`.
  `verifyStack.ts` knows the options that address the right Compose project, also from a worktree.
- **Mission Control's reader.** `KafkaEventSource` keeps its own positions and seeks at every group join. kafkajs restarts a
  consumer that lost its broker, which joins again. Nobody has tried that against a broker that was really gone.
- **Read:** `architecture/context/exchange-simulator.md`, `architecture/patterns/kafka-messaging.md`, `architecture/patterns/transaction-handling.md`,
  `architecture/concepts/idempotence.md`, `domain/concepts/execution-reporting.md`, `infrastructure/observability.md` (held order tree), `delivery/testing.md`.

## Approach

```mermaid
flowchart LR
    S[scenario] -->|instruction with fault| V[exchange simulator]
    S -->|stop / start, through a guard process| B[(broker container)]
    S -->|psql session holding a row lock| P[(postgres container)]
    S -->|commands, redrive| O[oms-core]
    V <-->|Kafka| O
    O --> P
    B -. oms_orders, executions, dead letters .-> S
```

### Venue (oms-contracts, oms-exchange-simulator)

One new field `fault` names one fault; `correctedQty` belongs to one of them. What the venue does for an order of 300 that can trade:

| `fault` | Commands sent | What the venue believes |
|---|---|---|
| `REPEAT_ANSWERS` | each command of the answer twice, the second directly after the first, with the same `commandId` and `execId` | as without the fault |
| `LOSE_ACCEPT` | the accept is left out; fills follow as usual | accepted |
| `LOSE_FILL` | accept | filled 300 |
| `FILL_BEFORE_ACCEPT` | fill 300, accept | filled 300 |
| `OVERFILL` | accept, fill 600 (twice the order) | done |
| `BUST_FILL` | accept, fill 300, `ExecutionBustCmd` | done; a later cancel request is refused |
| `CORRECT_FILL`, `correctedQty` 200 | accept, fill 300, `ExecutionCorrectCmd` with 200 at the same price | done, as above |

- The four faults `LOSE_FILL`, `FILL_BEFORE_ACCEPT`, `BUST_FILL` and `CORRECT_FILL` need exactly one fill. With them the order fills in one
  execution: of `fillQty`, or of the whole order when that is left out. `OVERFILL` also sends one.
- **The venue's rules come first,** as in SPEC-0200: an order that is rejected, or a limit order that cannot trade, gets the normal
  answer. A fault that needs a fill then has no effect.
- `delayMs` goes with every fault.
- In the engine: `answer` reads the fault once. `sendAnswer` wraps the existing `send` and runs the action twice for `REPEAT_ANSWERS`. `SimOrder`
  keeps the fault, because fills can be scheduled. `CommandSink` gets `bust(cause, orderId, execId, commandId)` and
  `correct(cause, orderId, execRefId, execId, lastQty, lastPx, commandId)`; `CommandGateway` and `RecordingSink` implement them.
- The correcting `execId` is `ExecIds.of(orderId, transactTime, fills + 1)`. Command ids: `BUST-<execId>` and `CORRECT-<execId>`.
- Metrics: one counter `simulator.faults{fault}`, raised when an order takes an instruction with a fault, with the log line that
  SPEC-0200 writes. It joins the simulator panel of the dashboard OMS Overview (D8). The existing counters count what was sent, so a lost fill
  is not in `simulator.executions` and a repeated one is in it twice.

### Stack faults (mission-control, tests only)

`test/stack/support/StackFaults.ts`:

- **`brokerDown(body)`** stops the container `broker`, runs the body, starts it again and waits until `checkKafka` is satisfied, at most
  60 s.
  - **The guard.** Before the stop, it starts a small detached Node process, `brokerGuard.mjs`, which waits for the end of its standard input
    and then runs `docker compose start broker`. The suite closes that input to end the fault. If the suite fails, is interrupted or is
    killed, the system closes it. So there is one way to end the fault, and it works in every case.
  - A marker file `test-results/broker-down` exists from before the stop until the guard has finished. `StackVerification.restore` waits for it
    to go, at most 60 s, so that `verify:stack` does not stop the broker while the guard is about to start it.
- **`orderLocked(orderId, body)`** opens `docker compose exec -T postgres psql`, sends `begin` and `select … from orders where order_id = … for update`, and goes on
  when the row was returned. It ends the session with `rollback`. If the suite dies, `psql` reads the end of its input and PostgreSQL rolls back; the
  session also sets `idle_in_transaction_session_timeout` to 60 s.
  - `waiters()` counts the sessions in `pg_stat_activity` that wait for a lock, through a second short `psql`. A scenario waits for that instead of a fixed time.
- **`releaseHold(orderId)`** deletes the rows of the order's tree in `held_command_keys`, as step 3 of the runbook says.
- **Whose stack.** Before the first fault, `docker compose port broker 9092` and `docker compose port oms-core 8090` must give the ports that the suite's settings
  `MC_KAFKA_BROKERS` and `MC_OMS_URL` name, on `localhost` or `127.0.0.1`. Otherwise the scenario fails with that reason. For the lock, the
  order's row must also be in that database.
- The Compose options move from `verifyStack.ts` to `support/compose.ts`, which both use.

**Dead letters.** The suite reads `commands.oms-core.DLT` as well. `KafkaOptions.topics` becomes a list of topic names, and the three callers pass
theirs. `OrderRecords` keeps a dead letter under its record key, which is the `orderId`. `order.deadLetters(n)` waits for `n` of them and
marks them as expected. `checkConsistency` fails for every scenario, old ones too, when an order has a dead letter that
was not expected. `order.redrive(deadLetter)` calls the new `OmsClient.redrive(topic, partition, offset)` in the role `ops`.

**Limits.** `reaches(expected, limitMs?)` takes a longer limit for the recovery after the outage: 120 s.

### Scenarios

| File | Scenario | Steps |
|---|---|---|
| `venueFaults.scenario.ts` | `answers that arrive twice count once` | `REPEAT_ANSWERS`, FILLED, one execution per `execId` with sum 300 |
| | `a lost fill leaves the order open and the venue refuses the cancel` | `LOSE_FILL`, LIVE, cancel request, `rejectReason` "Too late to cancel", LIVE with 0 |
| | `a fill before its accept is redriven` | `FILL_BEFORE_ACCEPT`, 2 dead letters, UNACK; redrive fill, then a third dead letter; redrive accept, LIVE; redrive the third, FILLED |
| | `a fill larger than the order is kept for an operator` | `OVERFILL`, 1 dead letter, LIVE with 0; cancel request answers 409 `key-held`; release, expire, EXP |
| | `the venue busts its fill` | `BUST_FILL`, FILLED, LIVE with 0 and 300 open |
| | `the venue corrects its fill` | `CORRECT_FILL`, FILLED, LIVE with 200 and 100 open |
| `lock.scenario.ts` | `a locked order refuses a request and keeps the venue's answer` | `delayMs` 4000, UNACK; lock; cancel request answers 409 `concurrent-modification` with `retryable`; wait until the venue's answer waits for the lock; release; FILLED, no dead letter |
| `broker.scenario.ts` | `orders survive a broker outage` | broker down for 15 s: create answers 201, UNACK over the query API, and nothing on Kafka; broker back: FILLED. A run of Mission Control goes on meanwhile (D5) |

The runbook's order of redrives is in `infrastructure/observability.md`: the fill, which is refused again and lines up behind the accept; the accept; the
fill's new dead letter.

### Mission Control

`RunEngine` and `KafkaEventSource` stay as they are unless the tests show a fault. If they do, the fix stays inside those two classes.

## Contract Changes

`oms-contracts/src/main/openapi/oms-simulator-api.yml`, version 1.1.0. Additive: two optional fields.

```yaml
        fault:
          type: string
          enum: [REPEAT_ANSWERS, LOSE_ACCEPT, LOSE_FILL, FILL_BEFORE_ACCEPT, OVERFILL, BUST_FILL, CORRECT_FILL]
          description: What goes wrong with the venue's answer to the new order (one sentence per value)
        correctedQty:
          type: number
          minimum: 0
          exclusiveMinimum: true
          maximum: 9999999999
          description: The quantity that the fill is corrected to. Only with CORRECT_FILL, and needed there. At most 8 decimals
```

Generated: `VenueInstruction.fault` (`FaultEnum`) and `correctedQty`. Avro: none.

## Data & Persistence

None — no schema change. `releaseHold` deletes rows of the scenario's own order in the local database. Each suite run leaves about ten
more finished orders, and those of the small run.

## Events & Messaging

- No new topic. The simulator now also sends `ExecutionBustCmd` and `ExecutionCorrectCmd` on `commands`, keyed by `orderId` like all its answers.
- **Order.** The commands of one order share a key and go through one idempotent producer, so the order in the table above is the order of
  arrival.
- **Redelivery.** As in SPEC-0200, a second message of a known order does nothing. The ids of bust and correction come from the order, so they
  are stable as well.
- Each suite run leaves about four records on `commands.oms-core.DLT` of the local broker.

## Domain, State & Orchestration

No change in oms-core. Errors of the control API, all 400 `bad-request` with the rule as `detail`, next to those of SPEC-0200:

| Instruction | Why |
|---|---|
| `fault` with `rejectReason`, except `REPEAT_ANSWERS` | there is no accept or fill |
| `LOSE_FILL`, `FILL_BEFORE_ACCEPT`, `BUST_FILL` or `CORRECT_FILL` with `fillQty` 0 | there is no fill |
| `OVERFILL` with `fillQty` | the quantity follows from the order |
| `cancelRest` with a fault other than `REPEAT_ANSWERS` | the venue would cancel an order on which both sides already disagree |
| `CORRECT_FILL` without `correctedQty`, or `correctedQty` without it | |
| `correctedQty` with more than 8 decimals | |

An unknown `fault` is an unreadable body: 400 `bad-request`. A `fault` alone is a complete instruction.

## Alternatives & Decisions

- **D1: One `fault` per instruction, an enum** — rejected: a flag per fault. Flags allow 128 combinations, most of them contradictions that
  need a rule each. Two faults on one order can come later with a new value.
- **D2: The broker is stopped, not paused** — rejected: `docker compose pause`. A stopped broker refuses connections and comes back with a new
  process, as in a real failure; its data stays in the container. If a service does not recover from that without a restart, that is a finding: I
  block the ticket and report it.
- **D3: A guard process ends the broker outage** — rejected: a `finally` block or signal handler in the suite. Vitest runs scenarios in a worker that
  can be killed without running either.
- **D4: Docker Compose and `psql` in the container** — rejected: a PostgreSQL client library for mission-control, and a proxy such as Toxiproxy between the
  services. Both are new dependencies, and the proxy would change the normal stack.
- **D5: The run of AC-8 goes on inside the broker scenario** — the real `RunEngine` with the real reader, 1 order a second for 20 s. That is no load. The
  proposal names a test with an interrupted connection; here a real broker is interrupted. `RunEngine.test.ts` adds the same against `FakeBroker`, so that
  `npm test` also covers it. One outage serves AC-6 and AC-8 and saves a minute.
- **D6: Every scenario fails on an unexpected dead letter** — stricter than the ACs ask. A dead letter in a normal scenario is a lost answer of the venue,
  and today nobody would see it.
- **D7: `OmsClient.redrive` is in Mission Control's server code**, although only the suite calls it — the client owns the tokens and the connection. Rejected: a second
  HTTP client in the suite.
- **D8: `oms-core` joins the modules** for the dashboard JSON, as in SPEC-0200 (D11 there): `DashboardMetricCoverageTest` demands a panel for each metric. No
  Java code of oms-core changes.
- **D9: Dependencies and build (P-17)** — none.
- **D10: The scenarios run with `NODE_ENV=production`** — changed during implementation: with Vitest's own value `test`, kafkajs retries with settings of
  its own tests (from 50 ms instead of 300 ms), so the outage would not prove what Mission Control does (AC-8). The setting is in `vitest.stack.config.ts`.

- **D11: The clean-up of a scenario gives up a hold** — changed after the reviews: an order that a dead letter still holds refuses the expire, so the suite
  would leave it held for good. It deletes the hold, expires the order and prints a warning (D6 stays: the scenario itself fails on an unexpected dead letter).
- **D12: The start times of AC-6** — those of all running containers but the broker and `kafka-exporter`, which Compose restarts while there is no broker.

## Risks & Mitigations

- **A service does not recover from the outage,** for example the Schema Registry. Nobody has tried it here. The plan's first task tries it by hand with
  the running stack, before any code is written.
- **The stack stays broken after a failure.** The guard, the marker, `psql`'s end of input, and the 60 s timeout cover it. `stackFaults.test.ts` kills the process
  in the middle of a fault.
- **The outage disturbs another scenario.** The files run one after the other in one worker, and the scenario ends only when its order has gone through
  the whole flow.
- **Another ticket uses the stack at the same time.** `verify:stack` holds the turn. With `npm run test:stack` by hand nothing does, as today; the page warns.
- **A fault is used on a shared stack.** Only Compose containers of this checkout are touched, after the port check.
- **Dead letters of an earlier run.** The reader starts at the end of the topic and looks only at keys of its own orders.
- **Run time.** Expected 2 to 3 minutes more: 15 s outage and up to a minute of recovery, 20 s run, about 10 s lock.
- **SPEC-0201 is being implemented in the same checkout** and changes `docker-compose.yml`. Implementation starts after it is committed. Its
  binding to `127.0.0.1` fits the port check.

## Test Strategy

Simulator classes are in `oms-exchange-simulator/src/test/java/org/omslab/simulator`, Vitest files in `mission-control/test/server`. "stack" means a scenario of the
table above, run by `npm run verify:stack` and by the module `stack` in `spec verify`.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | stack; unit | `answers that arrive twice count once`; `ExchangeEngineFaultTest#repeatsEachAnswerWithTheSameIds` | FILLED 300, each `execId` once in `/executions/search`, no dead letter |
| AC-2 | stack; unit | `a lost fill leaves the order open and the venue refuses the cancel`; `#losesTheFill`, `#losesTheAccept` | LIVE, `cumQty` 0, reason; no accept sent |
| AC-3 | stack; unit | `a fill before its accept is redriven`; `#sendsTheFillBeforeTheAccept` | 2 dead letters, UNACK with 0; FILLED and one execution after the redrives |
| AC-4 | stack; unit | `a fill larger than the order is kept for an operator`; `#reportsMoreThanTheOrder` | Dead letter, `cumQty` 0, 409 `key-held`, EXP after the release |
| AC-5 | stack; unit; integration | `the venue busts its fill`, `the venue corrects its fill`; `#bustsItsFill`, `#correctsItsFill`; `VenueInstructionIntegrationTest#aBustAndACorrectionNameTheFill` | States and quantities; the Avro commands on the topic |
| AC-6 | stack | `orders survive a broker outage` | 201, UNACK, FILLED, all versions read, and the container of every service has the same start time as before |
| AC-7 | stack | `a locked order refuses a request and keeps the venue's answer` | 409, `retryable`, one fill set of 300, no dead letter |
| AC-8 | stack; unit | `orders survive a broker outage`; `RunEngine.test.ts` `a run survives a lost broker connection` | COMPLETED, `incomplete` empty |
| AC-9 | CLI (Vitest) | `stackFaults.test.ts`, with a stand-in for `docker`: body throws, SIGINT, SIGKILL, other ports; `stackVerification.test.ts` `waits for the guard` | `start broker` is called once; `psql` gets the end of its input; no `stop` on a foreign stack |
| AC-10 | web-mvc | `VenueInstructionControllerTest` (one parameterized case per rule) | 400, problem type and detail; `GET` shows nothing kept |

Also: `VenueInstructionContractTest` (the limits of `correctedQty`), `stackRecords.test.ts` and `stackScenario.test.ts` (an unexpected dead letter fails a scenario),
`OmsClient.test.ts` (redrive), and `VenueInstructionIntegrationTest` (the counter).
In the implementation I also interrupt the real suite once during each stack fault and record the result.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Only `oms-simulator-api.yml` there changes |
| P-02 | Specification before code, generated models only | comply | The contract is the first code task |
| P-03 | Never edit generated code | comply | Generated by the existing task |
| P-04 | Contracts evolve compatibly | comply | Two optional fields |
| P-05 | Every state change is recorded in the event log | n/a | No change in oms-core; the scenarios check the log |
| P-06 | Kafka only through the transactional outbox | n/a | The rule is about oms-core; the simulator keeps its `CommandGateway` |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | Engine thread only; stable ids for bust and correction; the scenarios prove repeats and locks |
| P-09 | Commands and queries stay separate | n/a | oms-core's APIs are unchanged |
| P-10 | State transitions go through the state machine and task pipeline | comply | States change only through commands. The suite's SQL locks a row and deletes a hold; it changes no order |
| P-11 | Layering and conventions | comply | Same classes as SPEC-0200 |
| P-12 | Jackson 3 only | comply | No direct use |
| P-13 | Errors and validation follow the framework specs | comply | Problem+JSON from the existing handler |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy |
| P-15 | Observability | comply | Counter with the fault as tag, on the dashboard; the log line names the fault |
| P-16 | Security | comply | API off by default; the order id is passed to `psql` as a variable, not put into the SQL; no secrets, the container's own user is used |
| P-17 | Simplicity and dependencies | comply | No dependency (D4, D9) |
| P-18 | Modules build standalone | comply | `spec verify` runs the contract's consumers |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `architecture/context/exchange-simulator.md`: the faults in section 4.5, the metric, "Not covered: busts and corrections".
- `capabilities/functional-requirements/FR-103-instruct-the-venue.md` and `capabilities/exchange-simulation.md`: the faults.
- `domain/concepts/execution-reporting.md`: the simulator sends a bust or correction only when told to.
- `delivery/testing.md`: the new scenarios, faults of the stack and how they end, dead letters, run time, orders left behind, the warning about other users.
- `delivery/software-factory.md`: fault injection is built.
- `tools/mission-control.md`: a run goes on after a broker outage.
- `infrastructure/observability.md`: only if it lists the simulator's metrics.
- `log.md`: an entry.
- Outside the knowledge base: `mission-control/README.md` and `oms-exchange-simulator/README.md` where they describe the suite or the API.
