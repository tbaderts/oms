---
aliases: [oms-concepts/mission-control]
type: Component
title: "Mission Control"
description: "The test bench for the running stack: load runs that create orders over REST at a set rate, follow them on Kafka and chart their latency, an AI agent that investigates a run, and a scenario suite that also injects faults."
tags: [mission-control, load-test, latency, kafka, testing, scenarios, fault-injection, ai]
status: stable
version: "1.0"
updated: "2027-01-02T11:31:28Z"
component: "mission-control"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T10:00:00Z" }
sources:
  - resource: "repo:mission-control/src/server/index.ts"
  - resource: "repo:mission-control/src/server/oms/ClientCredentialsTokens.ts"
  - resource: "repo:mission-control/src/server/kafka/EventConsumer.ts"
  - resource: "repo:mission-control/src/server/run/LiveStats.ts"
  - resource: "repo:mission-control/src/server/run/RunEngine.ts"
  - resource: "repo:mission-control/src/server/run/StackFigures.ts"
  - resource: "repo:mission-control/scripts/target-run.mjs"
  - resource: "repo:mission-control/test/server/api.test.ts"
  - resource: "repo:mission-control/test/stack/support/ScenarioRun.ts"
  - resource: "repo:mission-control/test/stack/support/StackFaults.ts"
  - resource: "repo:mission-control/test/stack/support/StackVerification.ts"
  - resource: "repo:mission-control/src/ui/index.css"
relations:
  dependsOn: [/architecture/context/oms-core.md, /architecture/context/exchange-simulator.md]
---
# Mission Control

## 1. Purpose

Mission Control (`mission-control/`) drives a load run through oms-core and reports what the
order flow did.

**Why it follows Kafka.** In this OMS a REST create only starts the work. The order reaches the
venue, is acknowledged and is filled through the outbox, Kafka and the
[exchange simulator](../architecture/context/exchange-simulator.md). Timing the HTTP response therefore says little, so
Mission Control follows every order on Kafka until it is terminal.

**It also holds the scenario suite** (§8), which sends single orders through the running stack, injects faults and checks
what follows. It needs no Mission Control server.

**What it is.** A local Node server (port 8099, loopback only) and a browser UI. Illustrations of its parts, of an order in a
load run and of the scenario suite are in `mission-control/README.md`.

**How it relates to the JUnit load suite.** The suite (`LoadSuiteRunnerTest`, see
[Exchange Simulator](../architecture/context/exchange-simulator.md)) is the fixed-shape baseline. Mission Control is the tool for:
- configurable runs;
- live charts;
- digging into a run.

## 2. A Run

```mermaid
sequenceDiagram
    participant MC as Mission Control
    participant OMS as oms-core
    participant K as Kafka
    participant SIM as exchange simulator
    MC->>MC: preflight (allowlist, oms-core, Kafka, Schema Registry)
    MC->>K: subscribe oms_orders + oms_order_executions (new group, from the current end)
    loop at the configured rate
        MC->>OMS: POST /api/command/execute (OrderCreateCmd)
        OMS-->>MC: 201 {id}
    end
    OMS->>K: OrderMessage UNACK
    K->>SIM: order
    SIM->>K: accept, fills
    OMS->>K: OrderMessage LIVE, OrderExecution, OrderMessage FILLED
    K-->>MC: decoded → per-order timeline and figures
```

| Phase | Meaning |
|---|---|
| `PREFLIGHT` | The host of every target must be in `MC_ALLOWED_HOSTS` (default `localhost`, `127.0.0.1`), and the health of every target, Kafka and the Schema Registry must answer. A failure refuses the run before any order is sent |
| `RUNNING` | The consumer group has joined; orders are being sent |
| `DRAINING` | Everything is sent; waits until every created order is terminal (FILLED, CXL, REJ, CLOSED, EXP) or the completion timeout (default 30 s) passes |
| `COMPLETED` / `STOPPED` | Saved to `data/<runId>/` (`run.json`, `samples.ndjson`) |
| `FAILED` | An error ended the run, for example because its result could not be saved. The report gives the reason |

Only one run is active at a time. A finished run is saved at once and stays the active one for up to
45 s more, until its stack figures are read (§4).

**A failed run** frees the slot for the next one. Its report is kept in memory only, without the
orders' samples, and it cannot be investigated. The last 10 are listed until Mission Control restarts.

**Rate and duration.** At most 200 orders/s and 600 s.

**Order template.** The symbol, side, type, quantity, price and time in force of every order in
the run.

**Targets and accounts (SPEC-0144).** Both are optional lists. Orders go to the `targets` (at most 4
oms-core instances) in turn, instead of to the one URL. The `accounts` are used in turn, instead of the
template's account, and each account reaches every target. The report counts the orders per target and per
account.

## 3. Load Generation

The generator is **open loop**:
- order *i* is due at `start + i × 1000/rate`;
- a 5 ms tick sends every due order without waiting for earlier responses, so a slow oms-core
  never delays the next send (no coordinated omission).

Each order carries:
- `sessionId` `mc-<runId>`;
- `clOrdId` `<runId>-<seq>`.

That pair is unique in the OMS ([FR-004](../capabilities/functional-requirements/FR-004-reject-duplicate-client-order-id.md)).

**Generator-limited runs.** A run is flagged **generator-limited** when it achieved less than 95 %
of the target rate, or when the p99 lateness of its sends (sent − due) exceeded 50 ms. Its figures
then describe Mission Control rather than OMS.

## 4. Tracking and Latency Figures

Mission Control consumes `oms_orders` (`OrderMessage`) and `oms_order_executions`
(`OrderExecution`). It decodes them by their writer schema, read from the Schema Registry, and
never registers a schema. A record that cannot be decoded is counted in the report.

**Where reading starts.** Mission Control reads the end offset of every partition before its consumer
group joins, and starts there. Every record published after the start is therefore seen, and none from
before. If the offsets cannot be read, the run is refused.

**Correlation.** Messages are matched to orders by `sessionId` and `clOrdId`, which both messages
carry. They are not matched by the 201's `orderId`, because the outbox can publish UNACK before
the HTTP response is handled. Other sessions' messages are ignored.

**Deduplication.** Redeliveries are dropped by:
- `(orderId, version)` for orders;
- `(orderId, execId, orderVersion)` for executions.

Kafka delivers at least once ([Kafka Topics](../domain/interfaces/message-api.md)).

**Figures.** All are in ms, on Mission Control's clock, from the order's due time. Each is set on
its first occurrence:

| Figure | Until |
|---|---|
| Time to OMS ack (`toOmsAck`) | the REST create answers 201 |
| Time to market (`toMarket`) | the first `OrderMessage` with state UNACK is seen (the order was released towards the venue) |
| Time to order live / market ack (`toLive`) | the `OrderMessage` with state LIVE is seen; the venue's accept moves the order to LIVE |
| Time to first fill (`toFirstFill`) | the first `OrderExecution` is seen |
| Time to filled (`toFilled`) | the `OrderMessage` with state FILLED is seen |

**OMS checkpoint deltas.** These come from the SLA fields on `OrderMessage` (µs → ms); see
[Order SLA Monitoring](../capabilities/order-sla-monitoring.md):
- `omsAck` = `ackTime − orderReceivedTime`
- `omsToMarket` = `marketSendTime − orderReceivedTime`
- `marketRoundTrip` = `marketAckTime − marketSendTime`

**Stack figures (SPEC-0144).** After a run, Mission Control reads from Mimir what the stack did while the
orders were being sent: executions applied, outbox publishes and dwell by topic, database commits, the
account limit lock and the largest lag of the command topic. It waits for three metric export intervals
first (`MC_FIGURES_SETTLE_MS`). **A figure without data shows "no data"; it is not 0.** The metrics
arrive every 15 s and a rate needs two values, so a run that sends for less than 15 s has no rates or
percentiles, and one of less than 30 s may have none. The largest lag is read at every full 15 s of clock
time, so a run that sends for less than 15 s may have none either.

**Percentiles** in the report of a finished run are exact (nearest-rank over all samples). While a run is
live, and in the report of a run that failed before its end, those over the whole run are approximate, up to 2 % high: they come from running
counters, so that the live view does not slow down the sending. The live view lists at most 100 create
errors and 100 rejected orders, and always gives their full number.

**Histograms** use log-spaced buckets from 1 ms to 60 s, for display only.

**Outcomes outside the figures.** A run reports:
- **create errors:** the HTTP status or timeout, and the body;
- **venue rejects:** the `rejectReason`;
- **incomplete orders:** the last state seen.

None of them contributes to a figure it never reached.

## 5. AI Investigation

Each run has an **Investigate** panel. The agent uses the Vercel AI SDK:
- a `streamText` tool loop, capped at 1–20 steps (default 8);
- a provider set by `MC_AI_PROVIDER` (`anthropic`, `openai`, `local`, or `none` to turn it off);
- a key read only from `ANTHROPIC_API_KEY` or `OPENAI_API_KEY`; `local` needs `MC_AI_BASE_URL` instead.

Without it, the panel says so and everything else works.

| Tool | Reads |
|---|---|
| `runSummary` | the run's configuration, counts, errors and percentiles |
| `slowestOrders` | the slowest orders by one figure, with timelines and deltas |
| `orderEvents` | an order's history from `GET /api/query/orders/{orderId}/events` |
| `queryMetrics` | a PromQL range query against Mimir, limited to the run window ± 1 min |
| `queryLogs` | a LogQL range query against Loki, over the same window |

All the tools are read-only. Tool calls and the answer stream into the UI.

## 6. Running It

```bash
./gradlew bootJarAll            # from the repository root: the images copy the jars
docker compose up -d --build    # oms-core, simulator, broker, registry
cd mission-control && npm install && npm run dev   # UI http://localhost:5181, API http://127.0.0.1:8099
npm run e2e -- --rate 20 --duration 60             # scripted end-to-end check
```

The environment variables (`MC_*`) are listed in `mission-control/README.md`.

oms-core's API needs a bearer token (SPEC-0097). Mission Control gets one from the compose stack's
Keycloak with the client-credentials grant, as the client `oms-dev-tools`, and sends it on order
creates and on the investigation's query calls; health checks need none. A 401 fetches a new token
and repeats the call once. `OMS_TOKEN_URI`, `OMS_DEV_TOOLS_CLIENT_ID` and
`OMS_DEV_TOOLS_CLIENT_SECRET` override the dev defaults.

**Run on an otherwise idle stack.** Anything else on the stack shows up in the numbers.

**Fill model.** The compose stack fills in the simulator's `random` model (SPEC-0124): several
executions per order with gaps of 50–500 ms. *Time to filled* therefore includes those gaps. For
latency figures comparable with earlier runs, start the stack with `SIMULATOR_FILL_MODEL=fixed`.

## 7. Stepped Runs and the Write-Cost Profile

These scripts in `mission-control/scripts/` run load in steps and measure what a write costs. The measurement itself is
still open (SPEC-0144).

| Script | What it does |
|---|---|
| `target-run.mjs presets/target-shape.json` | One run per rate (50, 100, 150, 200 orders/s) over two instances and 50 accounts, with one table row per step. Stops after the first step that is not sustained |
| `write-cost-profile.mjs` | What serializing the order costs a fill, from a flight recording of oms-core |
| `write-cost-db.mjs` | What the update of every column, the indexes and the key trigger of `order_events` and sending statements one by one cost a fill. It compares under `pgbench`, on copies in a schema that it drops. To capture a real fill it sends five orders through a running Mission Control and makes PostgreSQL log every statement for some seconds; `--log` uses a saved log instead |

**A step is sustained** when the generator kept the rate, every order was created and filled, and at least 95 %
of the expected executions were applied per second.

The preset needs the compose profile `two-instances` and `SIMULATOR_FILL_MODEL=fixed SIMULATOR_FILL_SLICES=5`
([Local Docker Stack](../infrastructure/local-docker-stack.md#two-instances-and-jvm-options)). `--help` prints each
script's usage, including the JVM options for the recording.

## 8. Scenario Suite

`npm run test:stack` runs the scenarios in `mission-control/test/stack`. Each sends one or a few orders and names the states
they must reach. The suite is there because a change can pass every test of its own service and still break what passes
between two of them.

- **It uses the real services.** Commands go to oms-core over REST, the exchange simulator is the venue, and the answers are read
  from Kafka with the same client and reader as a load run.
- **It can steer the venue.** An [instruction](../architecture/context/exchange-simulator.md#45-instructions-for-one-order)
  says how the venue answers one order, so that a partly filled or an unanswered order is no matter of luck.
- **It checks more than each scenario asks for.** After each one, the messages on Kafka have no gap, and the query API and the
  event log agree with the last message.

[Testing](../delivery/testing.md#scenario-suite-on-the-running-stack) has the rules: what it needs, when and how to add a
scenario, and how to read a failure.

### Faults

Some scenarios break something on purpose, to prove that no order is lost or counted twice:

- **The venue answers wrongly:** it repeats, loses, reorders, exceeds, busts or corrects an answer.
- **The broker is down** for about 15 s, while single orders and a small load run go on.
- **An order is locked** in the database.

The suite ends every fault itself, also after a failure or an interruption.
[What the scenarios prove](../delivery/testing.md#faults) for each fault.

### Stack Verification

`npm run verify:stack` builds the services from the checkout, starts what the scenarios need, runs them and stops what it
started. `spec verify` runs it, as the module `stack`, for every ticket that changes the order flow or Mission Control:
[In spec verify](../delivery/testing.md#in-spec-verify).

## 9. Look of the UI

The UI follows the [design system](../ui/design-system.md#other-apps) of oms-ui: the same colours, font, type sizes and
corners, the same header and tab bar. `mission-control/src/ui/index.css` repeats the tokens as the theme of Tailwind and
removes Tailwind's own, so a class cannot bring in another colour.

The logo is a console screen that shows the rising steps of the OMSLab flask. The name is drawn as outlines in the letters of
the OMSLab logo. These files repeat the drawing, and a test in `tools/docs-check` compares them, so change them together:

| File in `mission-control/` | Use |
|---|---|
| `src/ui/components/MissionControlLogo.tsx` | The header of the UI |
| `docs/images/banner.svg` | The banner of the README |
| `docs/images/logo-dark.svg`, `logo-light.svg` | The logo for dark and for light backgrounds |
| `public/favicon.svg` | The browser tab. A simplified mark, with heavier lines and two steps, stays readable at 16 pixels |

## 10. Limitations

- **Create-only load runs.** A load run generates no cancels and replaces; it only observes what
  the simulator does (accept, fill, reject, IOC cancel). The scenario suite covers them, one order at a time.
- **A broker outage does not end a run.** Mission Control reads on when the broker is back, and the run completes if the orders
  do within the completion timeout. The latencies then include the outage.
- **At most 200 orders/s.** The generator flags runs it could not keep up with, but does not
  correct for its own limits beyond that.
- **The figures include Kafka delivery to Mission Control and decoding.** Mission Control and OMS
  should run on the same host so both clocks agree. Only the checkpoint deltas are pure OMS time.
- **Mission Control's own metrics are not exported to Grafana.**

## 11. Related Documents

- [Testing](../delivery/testing.md#scenario-suite-on-the-running-stack): the rules of the scenario suite.
- [Exchange Simulator](../architecture/context/exchange-simulator.md): the venue in every run.
- [Performance Measurements](../architecture/performance-measurements.md#load-suite): the JUnit load suite and the measured baselines.
- [Order SLA Monitoring](../capabilities/order-sla-monitoring.md): the OMS-side checkpoints.
- [Kafka Topics](../domain/interfaces/message-api.md): the topics Mission Control reads.
- `mission-control/README.md`: setup and configuration.
