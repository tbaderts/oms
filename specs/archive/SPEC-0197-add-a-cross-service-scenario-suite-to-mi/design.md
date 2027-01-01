# Design — SPEC-0197: Add a cross-service scenario suite to mission-control

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

SPEC-0196 left Mission Control with the parts this suite needs, all under `mission-control/src/server/`:

| Part | What the suite uses it for |
|---|---|
| `kafka/EventConsumer.ts` | `KafkaEventSource` delivers every record of `oms_orders` and `oms_order_executions` published after its start, with all fields. `checkKafka` tests the brokers |
| `oms/OmsClient.ts` | `send(command, role)` sends any command as client, venue or operator and never throws; `orderEvents` reads the event log |
| `oms/ClientCredentialsTokens.ts` | `roleTokens(env)`: the development client of each role |
| `run/Preflight.ts` | `checkRegistry` |
| `api/routes.ts` | `GET /mc/health` answers `{status, activeRun}` |

Tests run in Vitest. `vitest.config.ts` lists the folders `test/ui`, `test/server` and `test/repo`; a file elsewhere is
not picked up by `npm test`.

How the venue behaves decides what a scenario can expect (`OrderEvaluator`, `LimitPriceRules`, `ExchangeEngine`):
- it fills a market order in 1 to 6 executions, 50 to 500 ms apart (`SIMULATOR_FILL_MODEL=random`, the compose default);
- a limit order rests when it is priced on the passive side of the reference price, and is rejected when it is priced
  more than 3 to 10 % through it: `Price … outside collar …`;
- an IOC order that cannot trade is accepted, then cancelled;
- it answers a cancel and a replace request, and ignores the LIVE message that follows a bust.

The reference price is the price service's quote. It can be a live price, so a scenario may not assume a value.

A bust needs the role `oms-ops`. `OrderExpireCmd`, also `oms-ops`, ends a LIVE or UNACK order. Quantities and prices are
Avro decimals with scale 8, which the reader delivers as `Buffer`.

Closest examples: the preflight of a load run (`run/Preflight.ts`), and `oms-ui/frontend/e2e/order-fill.spec.ts`, which
also drives the running stack with a test runner. Pages read: Command API, Query API, Message API, Order Lifecycle,
Exchange Simulator, Pre-trade limits, Testing, Software Factory, Mission Control, Developer Cockpit.

## Approach

Scenarios are Vitest tests in a folder and a configuration of their own. No scenario engine is written.

```mermaid
flowchart LR
    CMD["npm run test:stack"] --> PRE["global setup:<br/>checkStack"]
    PRE -- "a problem: exit 1,<br/>nothing sent" --> X[("end")]
    PRE -- ready --> S["*.scenario.ts, one after the other"]
    S -- commands --> OMS[oms-core]
    OMS --> K[(Kafka)] --> REC[OrderRecords] --> S
    S -- "consistency check" --> Q[query API]
```

### Files

```
mission-control/
  vitest.stack.config.ts             the suite's configuration
  src/server/oms/OmsClient.ts        + query(path)
  test/stack/
    fills.scenario.ts                market fill, IOC that cannot trade, bust
    requests.scenario.ts             cancel, replace
    refusals.scenario.ts             venue reject, repeated client order id
    support/stackConfig.ts           addresses, from the environment
    support/preflight.ts             checkStack: the list of problems
    support/globalSetup.ts           runs checkStack, throws when there is a problem
    support/decimals.ts              Avro decimal → number
    support/OrderRecords.ts          what Kafka said about the run's orders; waiting
    support/ScenarioRun.ts              create, send, reaches, consistency, clean-up, failure text
    support/scenario.ts              the `scenario(name, body)` a scenario file calls
  test/fixtures/stack/               a scenario that fails on purpose, and its configuration
  test/server/stack*.test.ts         tests of the parts above, without a stack
```

`src/` gains only `OmsClient.query(path)`, a `GET /api/query…` that returns `{status, body}`. `orderEvents` uses it.
The rest is test code and lives under `test/`, so the server's build does not contain it.

### Configuration of the suite

`vitest.stack.config.ts`:
- `include: ['test/stack/**/*.scenario.ts']`, `globalSetup: test/stack/support/globalSetup.ts`;
- `isolate: false` and `fileParallelism: false`: one worker runs the files in turn, so one Kafka reader and one HTTP
  client serve the suite. The scenarios get them from a fixture with `scope: 'worker'`;
- `testTimeout: 600_000`, above the sum of a scenario's own limits, so that its text and clean-up always come first;
- `retry: 0`. A retry would hide an intermittent fault between services;
- reporters `default` and `json`; the report goes to `test-results/stack-report.json`, which `.gitignore` gets.

`package.json`: `"test:stack": "vitest run --config vitest.stack.config.ts"`. One scenario:
`npm run test:stack -- -t cancel`.

### Before the first command (AC-3, AC-4)

`checkStack` runs all checks at the same time, each with a limit of 10 s, and returns every problem, not only the first.

| Service | Check |
|---|---|
| oms-core | its host is in `MC_ALLOWED_HOSTS`; `/actuator/health` answers 2xx |
| exchange-simulator | `/actuator/health` answers 2xx |
| price-service | `/api/market-data/quotes/AAPL` answers a positive `last` |
| keycloak | a token for the client and for the operator |
| broker | `checkKafka` |
| schema-registry | `checkRegistry` |
| Mission Control | `/mc/health`: connection refused means it is not running, which is fine. An `activeRun` is a problem and is named. Any other answer, or none in time, is a problem too, because a run could be active |

A problem ends the suite with exit 1 and a text such as:

```
The stack is not ready, no command was sent:
- exchange-simulator: http://localhost:8094/actuator/health is unreachable
```

These are the services the suite needs, with PostgreSQL behind oms-core. The observability stack, oms-ui, oms-query and
the streaming service can stay off.

### A scenario

```ts
scenario('a resting limit order is replaced', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });
  await order.reaches({ state: 'LIVE' });
  await order.send({ type: 'OrderReplaceRequestCmd', orderQty: 200, price: s.otherRestingPrice });
  await order.reaches({ state: 'LIVE', orderQty: 200, price: s.otherRestingPrice, leavesQty: 200 });
});
```

- **`create`** sends an `OrderCreateCmd` for AAPL and account `ACC-SMOKE`, side BUY, with session `stack-<run id>` and a
  new `clOrdId`. It expects 201. The run id is random, so runs do not meet each other's orders.
- **`send`** adds `orderId` and a new `commandId`, and expects 200. The role is the third argument, `client` by default.
- **`tryCreate`** returns the answer whatever its status, for a create that must be refused.
- **`reaches(expected)`** waits for a message of the order that has all the expected values. It looks only at messages
  after the one it found last, so a state that passes quickly is not missed and an old one is not taken twice. The limit
  is 30 s: a fill plan takes at most 2.5 s, and a price lookup of the venue at most 5 s.
- **`executions`** lists the order's records of `oms_order_executions`, without repeats.
- **Prices** come from the quote read at the start: `restingPrice` is 50 % of it, `otherRestingPrice` 60 %,
  `priceOutsideCollar` 150 %, all rounded to cents. A quote that moves during the run changes nothing.

After the body, `scenario` runs two steps:

1. **The consistency check (AC-7)**, for every order the scenario created:
   - the query API's version of the order arrives on Kafka within the limit;
   - the versions on Kafka are 1 to that version without a gap, and arrived in that order;
   - `GET /api/query/orders/{id}` has the version, state, `orderQty`, `price`, `cumQty` and `leavesQty` of the last message;
   - the event log has the same versions, and its last event the same state;
   - the last message is the one `reaches` found last: nothing happened after the end state.
2. **The clean-up**, also after a failure: an order still UNACK or LIVE is ended with `OrderExpireCmd` as operator. A
   clean-up that fails prints a warning and does not change the scenario's result.

### The scenarios (AC-5, AC-6)

| Scenario | Commands | Expected end |
|---|---|---|
| Market order fills | create MARKET 300 | FILLED, cumQty 300, leavesQty 0; `lastQty` of the executions adds up to 300 |
| IOC cannot trade | create LIMIT IOC at `restingPrice` | CXL, cumQty 0, leavesQty 0; no execution |
| Bust reopens | create MARKET 300; after FILLED, `ExecutionBustCmd` for one execution as operator | LIVE, cumQty 300 − its `lastQty`, leavesQty its `lastQty`; an execution record with `execType` H names it |
| Cancel | create LIMIT at `restingPrice`; after LIVE, `OrderCancelRequestCmd` | CXL, cancelState CXL, leavesQty 0 |
| Replace | as in the example above | LIVE, 200 at the new price |
| Venue rejects | create LIMIT at `priceOutsideCollar` | REJ, leavesQty 0, `rejectReason` contains `outside collar` |
| Repeated client order id | create; send the same `sessionId` and `clOrdId` again | 400; see below |

**Proof that the second order never appears.** Waiting for nothing proves little. The scenario checks the query API
first: the search for the session and client order id finds one order. It then creates a further order and waits until
that one is on Kafka. oms-core publishes in the order of its
outbox, so a message of the refused order would have been sent before. The search is the main proof: Kafka keeps the order
only within a partition, and `oms_orders` can have several. No message with the
repeated pair may name another order id.

### A failure (AC-2)

`scenario` turns every error of the body or the consistency check into one text, with the original error as its cause:

```
Scenario "a resting limit order is replaced": expected state LIVE, orderQty 200, price 102 within 30 s
seen last: state LIVE, orderQty 100, price 85
order ORD-… (clOrdId stack-…-3)
  v1 UNACK  qty 100 @ 85  cum 0  leaves 100
  v2 LIVE   qty 100 @ 85  cum 0  leaves 100
  v3 LIVE   PMOD  qty 100 @ 85  cum 0  leaves 100
```

The text shows only the fields of `expected` in "seen last". Executions follow the versions. An order without a message
says so. The JSON report has the same text, and for each scenario its orders' ids in `meta.orders`.

### Where each point of the proposal happens

| What Changes | Where |
|---|---|
| `npm run test:stack` | `package.json`, `vitest.stack.config.ts` |
| A scenario states what must follow | `support/ScenarioRun.ts`, `support/scenario.ts` |
| The first scenarios | the three `*.scenario.ts` files |
| A failure names everything | `support/ScenarioRun.ts` |
| Two changed decisions | `delivery/software-factory.md` |

## Contract Changes

None — the suite uses the published command API, query API and event topics as they are.

`OmsClient.query` is internal to Mission Control:

```ts
/** GET /api/query{path} as the client role. Throws when no HTTP answer comes. */
query(path: string): Promise<{ status: number; body: unknown }>;
```

New environment variables of the suite, all optional:

| Variable | Default |
|---|---|
| `MC_OMS_URL` | `http://localhost:8090` |
| `MC_SIMULATOR_URL` | `http://localhost:8094` |
| `MC_PRICE_SERVICE_URL` | `http://localhost:8098` |

Kafka, registry, topics, port and allowed hosts come from `loadConfig`, the token addresses from `roleTokens`.

## Data & Persistence

None — no schema or stored format changes. Each run leaves about eight finished orders of account `ACC-SMOKE` in the
development database. They hold no open exposure, because the clean-up ends the working ones.

## Events & Messaging

None changed. The suite reads `oms_orders` and `oms_order_executions` with a consumer group of its own,
`mission-control-stack-<run id>`, and commits no offsets.

- **Selection.** `OrderRecords` keeps records whose `sessionId` is the run's and ignores all others.
- **Repeats.** Kafka may deliver a record twice. A repeated `(orderId, version)` of an order and a repeated
  `(orderId, execId, orderVersion)` of an execution are dropped, as the Message API asks of a consumer.
- **Order.** Records of one order share a partition, so their versions must arrive ascending. The two topics have no
  order between them, so a check of executions waits until their quantities are complete or the limit passes.
- **Undecodable records.** If the reader counts one during a scenario, the scenario's failure text says so.

## Domain, State & Orchestration

None changed. The suite only observes transitions that `OrderStateMachineConfig` allows: UNACK → LIVE → FILLED, CXL or
EXP, UNACK → REJ, and FILLED → LIVE after a bust.

## Alternatives & Decisions

- **D1 — Scenarios are Vitest tests.** Rejected: scenarios as YAML or JSON with an engine that runs them. It would need
  its own filters, reports, expressions and editor support, and a bust needs a value from an earlier step. This confirms
  the assumption in the proposal.
- **D2 — A separate Vitest configuration, not a third project in `vitest.config.ts`.** `npm test` runs every project, so
  a project would need an exclusion that someone can forget. With its own file, forgetting is not possible.
- **D3 — The suite's code is in `test/stack`, not in `src/`.** Rejected: `src/server/scenario/`. Nothing in the server
  uses it. If scenarios come to the UI later, the move is a rename.
- **D4 — One order at a time, one Kafka reader.** Rejected: parallel files. Each would join a consumer group of its own,
  which takes seconds, and failures would be harder to read. Seven scenarios need well under a minute.
- **D5 — Prices relative to the quote.** Rejected: fixed prices such as 170.00, which fail on a stack with a market data
  key.
- **D6 — The query API is read from oms-core, not from oms-query.** The replica lags, and the suite would need one more
  service. The read-only service has tests of its own.
- **D7 — The clean-up expires orders, it does not cancel them.** After a bust the venue has nothing open and refuses a
  cancel. `OrderExpireCmd` works for every working order and needs no answer from the venue.
- **D8 — No retry and no automatic start of the stack.** The suite reports what it finds; starting services stays with
  the maintainer.
- **D9 — Changed during implementation: a check may take 10 s, not 5 s, and the two tokens are fetched one after the
  other.** With the whole stack in 4.7 GB of memory, Keycloak needed 2 to 4 s for one token and more than 5 s for two at
  once, so a healthy stack was refused. The suite still ends within the 15 s of AC-3.
- **D10 — Added at the code review: a create without an answer is looked up.** oms-core may have created the order after
  the client gave up. The suite waits for it on Kafka by its client order id, ends it, and warns when it finds none.
- **D11 — Changed at the acceptance review: `checkKafka` keeps its limit when a broker accepts the connection and stays
  silent.** It waited for kafkajs to disconnect, 30 s. Mission Control's own preflight uses the same function.
- **D12 — Changed at the verification: `stackSuite.test.ts` runs in the part of `npm test` without parallel files.** It
  starts child processes and has a time limit, so it would disturb other tests and be disturbed by them.
- **No new dependency.** Vitest, kafkajs and undici are there. The Avro decimal takes a few lines.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A slow laptop makes a scenario miss its limit | The limit is about ten times the expected duration. The failure text shows how far the order came |
| A load run starts while the suite runs | Not prevented; the guide says so. Both use sessions of their own, so results stay correct but slower |
| The suite sends orders to a shared stack | Only hosts in `MC_ALLOWED_HOSTS`, by default this machine |
| The simulator was started with another fill model or starts without its consumer | The scenarios accept 1 to n fills. A venue that does not answer is an unmet expectation, shown as UNACK |
| oms-core restarts during a run | The scenario fails with the HTTP error; nothing is retried |
| The suite is not in `spec verify`, so it can rot | `npm run typecheck` covers it on every build. The `stack` verify module is the next ticket |
| A held or refused create, for example at a price outage | The failure text has oms-core's answer |

## Test Strategy

Tests are Vitest. "Stub" means local HTTP servers (`test/support/stubHttp.ts`) and `InMemoryEventSource`; no Docker.
"Live" means the scenarios themselves on the compose stack. They are run twice in a row at the verify stage, and
their output is recorded in `verification.md`.

| AC | Level | Test file: test | What it asserts |
|---|---|---|---|
| AC-1 | live | `npm run test:stack`, twice in a row | Every scenario passes both times; exit 0 |
| AC-2 | stub, child process | `test/server/stackSuite.test.ts`: `an unmet expectation fails the command and prints the order's history` | Runs `test/fixtures/stack`; exit code not 0; the output has scenario, expected and seen values, order id and every version |
| AC-2 | stub | `test/server/stackScenario.test.ts`: `reaches`, failure text and clean-up cases | A passed state is found; an old one is not taken twice; the text for an order without messages; clean-up after a failure; a failed clean-up only warns |
| AC-3 | stub, child process | `test/server/stackSuite.test.ts`: `a service that does not answer ends the suite before any command` | Exit code not 0 within 15 s; the service is named; the oms-core stub received no command |
| AC-3 | stub | `test/server/stackPreflight.test.ts`: one case per service, and a host that is not allowed | Each problem names its service; several are listed together; a hanging service is given up after its limit |
| AC-4 | stub, child process | `test/server/stackSuite.test.ts`: `an active load run ends the suite before any command` | Exit code not 0; the run id is named; no command |
| AC-4 | stub | `test/server/stackPreflight.test.ts`: Mission Control not running, idle, busy, unclear | Only not running and idle pass |
| AC-5 | live | `test/stack/fills.scenario.ts`, `requests.scenario.ts`, `refusals.scenario.ts` | The table under "The scenarios" |
| AC-6 | live | `test/stack/refusals.scenario.ts`: `a repeated client order id is refused` | 400; one order in the search; one order id on Kafka after a later order arrived |
| AC-7 | live | every scenario, through the consistency check | No gap; query API and event log agree with the last message |
| AC-7 | stub | `test/server/stackScenario.test.ts`: consistency cases | A gap, a wrong order, a differing quantity or state, a message after the end state each fail with a text that names it |
| AC-8 | repository | `test/repo/stackSuite.test.ts`: `npm test starts no scenario` | `vitest list --filesOnly` with the default configuration has no file under `test/stack`; with the suite's it has every `*.scenario.ts`. `npm test` itself passes in `spec verify` without the stack |

`OmsClient.query` gets a case in `test/server/OmsClient.test.ts`, the decimal conversion (negative, zero, null, eight
decimals, against records encoded with the contract's schema) in `test/server/stackRecords.test.ts`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract is added or copied; tests read the Avro files from `oms-contracts` |
| P-02 | Specification before code, generated models only | n/a | No API or message changes; Mission Control has no generated models |
| P-03 | Never edit generated code | n/a | No generated code is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | comply | No state change is added; the suite checks that the event log and Kafka have the same versions |
| P-06 | Kafka only through the transactional outbox | comply | The suite only reads Kafka; it sends commands over REST |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database change |
| P-08 | Concurrency and idempotency are explicit | comply | A new `commandId` per command; repeated records are dropped by version |
| P-09 | Commands and queries stay separate | comply | Commands go to the command API, checks to the query API |
| P-10 | State transitions go through the state machine and task pipeline | comply | Orders change only through commands, clean-up included; nothing writes to the database |
| P-11 | Layering and conventions | comply | `OmsClient.query` stays in its layer; the test code imports `src`, never the reverse |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No API of ours changes; the suite prints Problem+JSON answers as they are |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; AC-1, AC-5 and AC-6 are automated but need the running stack |
| P-15 | Observability | n/a | No new flow in a service; a failure prints the order id for the logs and traces |
| P-16 | Security | comply | Only allowed hosts; the development clients' secrets come from `roleTokens`; no token or secret is printed |
| P-17 | Simplicity and dependencies | comply | No new dependency, no engine; one method added to `src` |
| P-18 | Modules build standalone | comply | `npm test` and `npm run typecheck` of Mission Control need no stack |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `delivery/testing.md` — a row in "Which test to write" with the rule: write a scenario when a change alters what passes
  between two services (a command, an event, a step of the order's life at the venue), not for a rule inside one. A new
  section with the command, the services needed, how to add a scenario and how to read a failure.
- `delivery/software-factory.md` — the suite is built; API testing is built in Mission Control while the API Explorer
  stays in the cockpit; stage 1 started with SPEC-0144, SPEC-0158 and SPEC-0159 open, with date and reason.
- `tools/mission-control.md` — its second purpose, with a link to the testing page; the limitation "create-only
  scenarios" is limited to load runs.
- `tools/developer-cockpit.md` — the API Explorer is the manual console; automated checks are scenarios.
- `log.md` — an entry for the suite.

`mission-control/README.md` gets the command and the three variables.
