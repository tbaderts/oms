<p align="center">
  <img src="docs/images/banner.svg" alt="Mission Control: load runs, live latency and scenario tests for OMSLab" width="100%">
</p>

<p align="center">
  <a href="#run-it">Run it</a> ·
  <a href="#load-runs">Load runs</a> ·
  <a href="#scenario-suite">Scenario suite</a> ·
  <a href="#fault-injection">Fault injection</a> ·
  <a href="#stack-verification">Stack verification</a> ·
  <a href="#ai-investigation">AI investigation</a> ·
  <a href="#configuration">Configuration</a>
</p>

# Mission Control

**The test bench for the running OMS.** It sends orders through the real services and follows each one on Kafka until
nothing more happens to it.

| | |
|---|---|
| HTTP port | `8099`, on this computer only |
| Stack | Node 22, TypeScript, Hono, React, Vitest |
| Talks to | oms-core (REST), Keycloak, Kafka and the Schema Registry, Mimir and Loki, an AI provider; the scenario suite also oms-exchange-simulator and oms-price-service |
| Concepts | [Mission Control](../oms-knowledge-base/tools/mission-control.md) in the knowledge base |

## Purpose

In this OMS a REST create only starts the work. The order reaches the venue, is acknowledged and is filled through the
outbox, Kafka and the exchange simulator. Unit tests see one part of that, and the HTTP response says little about the rest.
Mission Control looks at the whole path, in three ways:

| You want to know | Use |
|---|---|
| How fast is it, and where does the time go? | a [load run](#load-runs), then the [AI investigation](#ai-investigation) |
| Does an order still go the right way through all services? | the [scenario suite](#scenario-suite) |
| What happens when something breaks? | the [faults](#fault-injection) of the suite |

## Architecture

![Mission Control: the browser UI and scripts call the local server, whose load run sends orders through the oms-core client and follows them with the Kafka reader; the AI investigation reads Mimir and Loki; the scenario suite uses the same client and reader without the server and instructs the exchange simulator](docs/images/mission-control-architecture.svg)

- **The server** runs the load runs, keeps their results in `data/` and serves the UI.
- **The scenario suite** needs no server. It is a set of Vitest files that use the same oms-core client and Kafka reader.

## Load runs

A run creates orders through oms-core's REST command API at a fixed rate. It follows each order on Kafka (`oms_orders`,
`oms_order_executions`) until it is filled, rejected or cancelled, and reports how long each step took. Every time counts
from the moment the order was due to be sent, so a slow OMS cannot hide behind a late send.

![The life of one order in a load run: due, created, seen as UNACK, LIVE, partly filled and FILLED, with a bar for each of the five latency figures and for the three OMS checkpoint deltas](docs/images/load-run-timeline.svg)

| Figure | Until |
|---|---|
| Time to OMS ack | the REST create answers 201 |
| Time to market | the first `OrderMessage` (UNACK) is seen |
| Time to order live (market ack) | the `OrderMessage` with state LIVE is seen |
| Time to first fill | the first `OrderExecution` is seen |
| Time to filled | the `OrderMessage` with state FILLED is seen |

Next to these it records the OMS's own checkpoint deltas from the `OrderMessage` SLA fields.

To start a run:
1. Open the UI ([Run it](#run-it)).
2. Set the rate (≤ 200 orders/s), the duration (≤ 600 s) and the order template.
3. Optionally list several oms-core targets and accounts; orders go to them in turn (SPEC-0144).
4. Press **Start run**.

The run is checked before any order is sent: the target host must be allowlisted, and oms-core,
Kafka and the Schema Registry must answer. Finished runs are kept in `data/` and listed under
**Runs**. A run that ends on an error is listed as `FAILED` with the reason, until the server restarts.

**Run against an otherwise idle stack.** Everything else on the stack shows up in the numbers.
[Reading the numbers](#reading-the-numbers) says what else to keep in mind.

**From the command line,** with the server running:

```bash
npm run e2e -- --rate 20 --duration 60 --out run.json
```

It exits 0 only if every order was filled, every figure has one sample per order, nothing failed
or stayed open, and the generator kept the rate.

The stepped load run and the write-cost scripts (SPEC-0144): `node scripts/target-run.mjs --help`,
`node scripts/write-cost-profile.mjs --help`, `node scripts/write-cost-db.mjs --help`.

## Scenario suite

Each scenario sends one or a few orders through the running stack and checks what follows: a fill, a cancel, a replace, a
reject, a bust, a refused duplicate. Nothing is mocked.

![The scenario suite: verify:stack builds, starts, waits, runs and stops; a scenario sends commands to oms-core, instructs the venue and checks Kafka, the query API and the event log; faults are caused at the venue, at the broker and in the database](docs/images/scenario-suite.svg)

```bash
npm run test:stack                 # all scenarios; exits non-zero when one fails
npm run test:stack -- -t cancelled # those whose name contains the text
```

A scenario reads like the story it checks. They are in `test/stack/*.scenario.ts`:

```ts
scenario('a resting limit order is cancelled', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });
  await order.reaches({ state: 'LIVE' });
  await order.send({ type: 'OrderCancelRequestCmd' });
  await order.reaches({ state: 'CXL' });
});
```

- **Instructions to the venue.** The simulated venue normally decides by itself how it answers. A scenario can tell it what to
  do with one order: reject it with a given reason, fill a part, cancel the rest, or answer late.
- **Checks after every scenario.** The versions on Kafka have no gap, the query API and the event log agree with the last
  message, and no dead letter is left that the scenario did not expect.
- **Nobody else should use the stack meanwhile,** and no load run may be active.

How to add a scenario and how to read a failure:
[Testing](../oms-knowledge-base/delivery/testing.md#scenario-suite-on-the-running-stack).

## Fault injection

The suite also breaks things on purpose, and checks that no order is lost or counted twice.

| Where | Fault | Caused by |
|---|---|---|
| Venue | `REPEAT_ANSWERS`: every answer comes twice | `fault` in the instruction for an order |
| Venue | `LOSE_ACCEPT`, `LOSE_FILL`: it accepts or fills the order and does not say so | the same |
| Venue | `FILL_BEFORE_ACCEPT`: the answers come in the wrong order | the same |
| Venue | `OVERFILL`: it reports more than the order's quantity | the same |
| Venue | `BUST_FILL`, `CORRECT_FILL`: it takes a fill back or changes its quantity | the same |
| Broker | Kafka is down for about 15 s | `s.faults.brokerDown` |
| Database | An order is locked | `s.faults.orderLocked` |

`LOSE_ACCEPT` is there for a scenario to use, but none does yet; the simulator's own tests cover it.

Every fault ends with the suite, also after a failure, Ctrl-C or `kill`. If the broker stays down, for example because the
computer was switched off: `docker compose start broker`.

What the scenarios prove for each: [Faults](../oms-knowledge-base/delivery/testing.md#faults). What the venue does exactly:
[Instructions for one order](../oms-knowledge-base/architecture/context/exchange-simulator.md#45-instructions-for-one-order).

## Stack verification

```bash
npm run verify:stack
```

It builds the jars and images of the services from this checkout, starts what the scenarios need, waits until all are ready,
runs the scenarios and stops the services it started. It needs Docker and takes about 4 minutes when nothing has to be
compiled. `spec verify` runs it for every ticket that changes the order flow or Mission Control.

It sends no command when a service does not become ready, or when one runs with other settings than the compose file gives. What to do
then: [In spec verify](../oms-knowledge-base/delivery/testing.md#in-spec-verify).

## AI investigation

Set a provider key, then ask questions on a run's page. The agent has these tools, all read-only:
- the run summary;
- the slowest orders;
- an order's event history from oms-core's query API;
- Mimir (PromQL) and Loki (LogQL) queries limited to the run's window.

It stops after 8 steps and says so; ask a narrower question then. Each question starts from nothing.

```bash
export ANTHROPIC_API_KEY=…            # or MC_AI_PROVIDER=openai + OPENAI_API_KEY
```

## Run it

Prerequisites:
- Node 22+;
- the root compose stack with oms-core, the exchange simulator, the broker and the Schema Registry
  (`./gradlew bootJarAll && docker compose up -d --build` from the repository root).

```bash
npm install
npm run dev        # server on http://127.0.0.1:8099, UI on http://localhost:5181
```

Production-like:

```bash
npm run build && npm start      # UI and API on http://127.0.0.1:8099
```

## Configuration

All settings are environment variables.

| Variable | Default |
|---|---|
| `MC_PORT` | `8099` |
| `MC_ALLOWED_HOSTS` | `localhost,127.0.0.1` (hosts a run may target) |
| `MC_OMS_URL` / `MC_SIMULATOR_URL` / `MC_PRICE_SERVICE_URL` | `http://localhost:8090` / `:8094` / `:8098` (only `npm run test:stack`; a load run names its targets itself) |
| `MC_KAFKA_BROKERS` | `localhost:9092` |
| `MC_SCHEMA_REGISTRY_URL` | `http://localhost:8081` |
| `MC_ORDER_TOPIC` / `MC_ORDER_EXECUTION_TOPIC` | `oms_orders` / `oms_order_executions` |
| `MC_DEAD_LETTER_TOPIC` | `commands.oms-core.DLT` (only `npm run test:stack`) |
| `MC_MIMIR_URL` | `http://localhost:9009/prometheus` |
| `MC_LOKI_URL` | `http://localhost:3100` |
| `MC_DATA_DIR` | `./data` |
| `MC_FIGURES_SETTLE_MS` | `45000` (wait before the stack figures are read from Mimir) |
| `MC_DB_NAME` / `MC_COMMAND_GROUP` | `postgres` / `orders-group` (the database and consumer group of the stack figures) |
| `MC_AI_PROVIDER` | `anthropic` (`openai`, `local`, `none`) |
| `MC_AI_MODEL` | provider default |
| `MC_AI_BASE_URL` | OpenAI-compatible endpoint for `local` |
| `MC_AI_MAX_TOKENS` | `4096` (the longest answer per step) |
| `OMS_TOKEN_URI` | `http://localhost:8180/realms/oms/protocol/openid-connect/token` (oms-core's API needs a bearer token, SPEC-0097) |
| `OMS_DEV_TOOLS_CLIENT_ID` / `OMS_DEV_TOOLS_CLIENT_SECRET` | `oms-dev-tools` / `dev-tools-secret` (the compose stack's dev client) |
| `OMS_VENUE_DEV_CLIENT_ID` / `OMS_VENUE_DEV_SECRET` | `oms-venue-dev` / `dev-venue-secret` (for commands sent as the venue; no load run sends any) |
| `OMS_OPS_DEV_CLIENT_ID` / `OMS_OPS_DEV_SECRET` | `oms-ops-dev` / `dev-ops-secret` (for commands sent as an operator; only the scenarios send any) |
| `ANTHROPIC_API_KEY` / `OPENAI_API_KEY` | (unset: AI investigation is off, everything else works) |

The server listens on 127.0.0.1 only. It accepts POSTs only with `Content-Type: application/json` and, when the request has an `Origin`, only from its own UI (port 8099 or the dev server on 5181), so a web page open in your browser cannot start a run. API clients such as `npm run e2e` send no Origin.

## Checks

```bash
npm run typecheck
npm test                # unit, server, component and repository tests; no stack needed
npm run test:stack      # scenarios against the live stack
npm run verify:stack    # the same, with building, starting and stopping the services
```

**The look of the UI** is that of oms-ui. `src/ui/index.css` repeats its design tokens, and `test/repo/theme.test.ts` fails
when a value differs, when another colour is used or when a class has no effect. The logo is drawn in
`src/ui/components/MissionControlLogo.tsx` and repeated in `docs/images/` and `public/favicon.svg`; a test in
`tools/docs-check` compares them.

## Code layers

A file in `src/` imports only from its own folder and from lower layers. `test/repo/layers.test.ts` checks it.

| Layer | Folder | Holds |
|---|---|---|
| 5 | `server/index.ts` | puts the server together |
| 4 | `server/api/`, `server/ai/` | HTTP routes; the AI investigation. Neither imports the other |
| 3 | `server/run/` | the load run: generator, order tracking, statistics, storage |
| 2 | `server/kafka/`, `server/oms/` | reading Kafka; the client for oms-core |
| 1 | `server/*.ts` | configuration, clock, log, Problem+JSON |
| 0 | `shared/` | types shared with the UI |

`ui/` imports only from `ui/` and `shared/`.

## Reading the numbers

**Generator-limited runs.** A run is flagged generator-limited when it achieved under 95 % of the
target rate, or when the p99 lateness of its sends exceeded 50 ms. Its figures then describe
Mission Control, not OMS.

**Sources of error.** Percentiles of a finished run are exact, computed over all samples; those of the
live view are up to 2 % high. The figures include
Kafka delivery to Mission Control and the time to decode each record.
