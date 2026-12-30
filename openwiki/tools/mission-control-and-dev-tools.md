---
type: tooling
title: Mission Control and Developer Tools
description: The developer tooling in the repository. Mission Control runs paced load against oms-core, measures latency end to end through Kafka, and offers an optional AI investigation of runs. Also covered are REST request templates, the RSocket client, the Stooq end-of-day converter, the knowledge-base and documentation checkers, and the retrieval and agent evaluation datasets.
tags: [tooling, mission-control, load-testing, latency, rest-client, knowledge-base, developer-experience]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-ea70eb6c045047448e446296
    resource: repo://.gitignore
  - id: openwiki-source-f5a489e5822d87c0b8fc66ef
    resource: repo://.mcp.json
  - id: openwiki-source-eb3821bb9aee7834a67f9434
    resource: repo://.vscode/mcp.json
  - id: openwiki-source-a2371d6362e5db4bc834ad03
    resource: repo://CLAUDE.md
  - id: openwiki-source-8e5859bf1a9d05a09518f40e
    resource: repo://cockpit.yaml
  - id: openwiki-source-c36bee3e3e66299770e4f287
    resource: repo://mission-control/README.md
  - id: openwiki-source-0f34fcbc136099cc5c9cef77
    resource: repo://mission-control/src/server/ai/tools.ts
  - id: openwiki-source-2f9630bab913c33dd4bda7fb
    resource: repo://mission-control/src/server/config.ts
  - id: openwiki-source-cbbdd9f1785883d8bc3987fb
    resource: repo://mission-control/src/server/run/Preflight.ts
  - id: openwiki-source-dcda5797226f42c5cbbfa963
    resource: repo://mission-control/src/server/run/RunEngine.ts
  - id: openwiki-source-ea6e583be17eee9cea92c949
    resource: repo://mission-control/src/server/run/StackFigures.ts
  - id: openwiki-source-41648b19a75724bf2893eecc
    resource: repo://oms-streaming-service/README.md
  - id: openwiki-source-b15618877503b8f612b512d3
    resource: repo://oms-streaming-service/src/main/resources/application.yml
  - id: openwiki-source-72d047d4229f23aab421e233
    resource: repo://tools/agent-evals/oms-kb-agent-evals.yaml
  - id: openwiki-source-57f16db50ceb4d2ba72b670f
    resource: repo://tools/api-templates/orders.http
  - id: openwiki-source-7a126aa336103978b8c1a94d
    resource: repo://tools/ci-status/ci-status.mjs
  - id: openwiki-source-eaad4b29aea0e9d9e3b451e4
    resource: repo://tools/docs-check/docs-check.mjs
  - id: openwiki-source-9e939ffb8b3c78885a07c8e1
    resource: repo://tools/docs-check/wiki-publish.mjs
  - id: openwiki-source-95fcd1e18fd8e34c4d9c086b
    resource: repo://tools/okf-check/README.md
  - id: openwiki-source-7c4a6d8e0f34d3747178cb50
    resource: repo://tools/retrieval-evals/oms-golden-queries.yaml
  - id: openwiki-source-e2e1748690417b5e95dfb7cc
    resource: repo://tools/spec-hooks/check-hooks.test.mjs
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# Mission Control and Developer Tools

## Mission Control (`mission-control/`)

Mission Control (SPEC-0055) is a Node 22 + TypeScript app with a Vite/React UI and a Node server. It
runs a **paced load** against oms-core and reports how long each step of an order took.

### How a run works

1. **Preflight** (`run/Preflight`). The host of every target must be in `MC_ALLOWED_HOSTS`, and every
   target, Kafka and the Schema Registry must answer. Nothing is sent otherwise.
2. **Load generator** (`run/LoadGenerator`). Creates orders through oms-core's REST command API at a
   fixed rate, up to 200 orders/s for up to 600 s, from an order template. A run can list several
   oms-core targets and accounts, which take the orders in turn (SPEC-0144). Requests carry a
   service-account token of the client `oms-dev-tools`, because oms-core's API needs one (SPEC-0097).
3. **Tracking** (`kafka/EventConsumer`, `run/OrderTracker`). Follows each order on `oms_orders` and
   `oms_order_executions` until it is filled, rejected or cancelled.
4. **Statistics** (`run/RunStats`). Exact percentiles over all samples, measured from the moment the
   order was **due** to be sent:

   | Figure | Until |
   |---|---|
   | Time to OMS ack | the REST create answers 201 |
   | Time to market | the first `OrderMessage` (UNACK) is seen |
   | Time to order live | the `OrderMessage` with state LIVE is seen |
   | Time to first fill | the first `OrderExecution` is seen |
   | Time to filled | the `OrderMessage` with state FILLED is seen |

   It also records oms-core's own SLA checkpoint deltas carried on `OrderMessage`. See
   [Observability](../operations/observability.md).
5. **Stack figures** (`run/StackFigures`, SPEC-0144). After the run, it reads figures for the send
   window from Mimir: the relay's publish rate, database commits, the wait for the account's limit
   row, outbox dwell time, executions applied, and the largest lag of the command topic. A figure
   without data is empty, never 0.
6. **Storage.** Finished runs are kept in `MC_DATA_DIR` (`./data`) and listed under *Runs*.

A run that reaches under 95 % of the target rate, or whose p99 send lateness exceeds 50 ms, is
flagged **generator-limited**. Its figures then describe Mission Control, not the OMS. The figures
also include Kafka delivery to Mission Control and record decoding. Run against an otherwise idle
stack.

### AI investigation

This is optional. With `ANTHROPIC_API_KEY` set (or `MC_AI_PROVIDER=openai|local` and the matching
settings), a run's page answers questions. The agent's tools are:

- the run summary and the slowest orders;
- an order's event history from oms-core's query API;
- Mimir (PromQL) and Loki (LogQL) queries limited to the run's window.

It is capped at 20 steps. Without a key, everything else still works.

### Running and security

```bash
cd mission-control
npm install
npm run dev               # API on http://127.0.0.1:8099, UI on http://localhost:5181
npm run build && npm start   # UI and API on http://127.0.0.1:8099
npm run typecheck && npm test
npm run e2e -- --rate 20 --duration 60 --out run.json   # against the live stack
```

`e2e` exits 0 only if every order filled with one sample per figure and the generator kept the rate.
`scripts/target-run.mjs` runs one run per rate and stops after the first rate that is not sustained.
`scripts/write-cost-profile.mjs` and `scripts/write-cost-db.mjs` measure write cost.

The server binds to **127.0.0.1** only. It accepts POSTs only with `Content-Type: application/json`,
and only from its own UI origin when an `Origin` header is present, so a web page in your browser
cannot start a run.

The default port is **8099** (`MC_PORT`), because the knowledge server's `kb-explorer` UI uses 8097
(SPEC-0118). Mission Control runs on the host and is not part of the compose stack.

Configuration: `MC_PORT`, `MC_ALLOWED_HOSTS`, `MC_KAFKA_BROKERS`, `MC_SCHEMA_REGISTRY_URL`,
`MC_ORDER_TOPIC`, `MC_ORDER_EXECUTION_TOPIC`, `MC_MIMIR_URL`, `MC_LOKI_URL`, `MC_DATA_DIR`,
`MC_FIGURES_SETTLE_MS`, `MC_DB_NAME`, `MC_COMMAND_GROUP` and `MC_AI_*`, validated in
`src/server/config.ts`. The token settings are `OMS_TOKEN_URI`, `OMS_DEV_TOOLS_CLIENT_ID` and
`OMS_DEV_TOOLS_CLIENT_SECRET`.

To compare latency between runs, start the stack with `SIMULATOR_FILL_MODEL=fixed`. The compose
default is `random`. See the [Exchange Simulator](../services/exchange-simulator.md). For a scripted run inside the JUnit suite,
see the load suite in [Testing Strategy](../testing/testing-strategy.md).

## REST request templates

- `oms-core/rest.http`: runnable examples for every oms-core endpoint (VS Code REST Client or the
  IntelliJ HTTP client).
- `tools/api-templates/orders.http` and `lifecycle.http`: command templates for new orders and
  lifecycle commands. They use `{{$guid}}` for a fresh `clOrdId`, `{{$datetime iso8601}}`, and file
  variables (`@baseUrl = http://localhost:8090`, `@sessionId`, `@account`). Symbols and prices match
  the simulator's reference prices, so LIMIT orders are accepted.

oms-core needs a bearer token. In the templates, send the request named `token` first: it signs in at
the development identity provider as `oms-dev-tools`, and the other requests use its access token. A
token lasts 5 minutes.

## RSocket debugging

[`rsc`](https://github.com/making/rsc) is a command-line RSocket client. Use it to subscribe to the
streaming service by hand. Git ignores `tools/*.jar`, so download version 0.9.1 to
`tools/rsc-0.9.1.jar` first. The script `oms-core/scripts/auth-smoke-test.ps1` looks for it there too. Every stream needs a
bearer token (SPEC-0105):

```bash
TOKEN=$(curl -s -u oms-dev-tools:dev-tools-secret -d grant_type=client_credentials \
  http://localhost:8180/realms/oms/protocol/openid-connect/token | jq -r .access_token)

java -jar tools/rsc-0.9.1.jar --stream --authBearer "$TOKEN" --route orders.stream \
  --dataMimeType application/json \
  --data '{"filters":[{"field":"symbol","operator":"EQ","value":"INTC"}],"includeSnapshot":true}' \
  ws://localhost:7000/trade-blotter/stream
```

The data above is the sample `StreamFilter` in `tools/filter-intc.json`.
`oms-streaming-service/README.md` has more examples. See
[Streaming Service](../services/streaming-service.md).

## Stooq end-of-day converter

`tools/stooq-eod/stooq_eod.py` (Python 3.10+, standard library only, tested by
`test_stooq_eod.py`) turns Stooq daily downloads into the price service's end-of-day CSV
(`symbol,date,close,previousClose,currency`) for `<data-dir>/eod/`. Stooq is behind a browser check,
so you download by hand. The tool never contacts Stooq. See [Price Service](../services/price-service.md).

## Developer cockpit and knowledge server

Both live in their own repositories, cloned next to this one; this repository only configures them.

- **`cockpit.yaml`** (SPEC-0076) is the developer cockpit's project file
  ([developer-cockpit](https://github.com/tbaderts/developer-cockpit)). Everything OMS-specific the
  cockpit shows comes from it: the knowledge-base root and its checker script, the spec CLI
  (`specs/tools/spec.mjs`), the contract paths, the code-generation commands, and more. The cockpit
  re-reads the file when it changes. `knowledgeBase.additionalRoots: [openwiki]` shows this generated
  wiki as its own section of the cockpit's folder tree, after the knowledge base.
- **The knowledge server** ([knowledge-server](https://github.com/tbaderts/knowledge-server),
  `kb-server` and `kb-explorer`, SPEC-0080) serves two repositories: `oms-knowledge-base` and
  `openwiki`. Its MCP endpoint `http://localhost:8091/mcp` is registered as `knowledge` in
  `.mcp.json` and `.vscode/mcp.json`, and the cockpit's KB chat (`knowledgeBase.serverUrl`) uses the
  same endpoint, falling back to local search without it. See
  `oms-knowledge-base/tools/knowledge-server.md`.
- **`tools/spec-hooks/check-hooks.test.mjs`** (SPEC-0081, `node --test`) checks that the spec
  workflow's Claude Code hooks are registered in `.claude/settings.json` and behave as intended. Their
  deny rules live in `specs/config.json`. See
  [Spec-Driven Development Workflow](../workflows/spec-driven-development.md).

## Knowledge-base checker

`tools/okf-check` (Node 22.18+) validates `oms-knowledge-base/` as an Open Knowledge Format bundle
against the project conventions in `oms-knowledge-base/okf-conventions.md`:

```bash
npm --prefix tools/okf-check install       # first time
node tools/okf-check/okf-check.mjs oms-knowledge-base [--json] [--fix-indexes [--dry-run]]
```

Exit codes: 0 means conformant, 1 means errors (warnings never fail), 2 means a usage error.
`check-kb-refs.mjs` checks references into the knowledge base.

## Documentation checker

`tools/docs-check` (SPEC-0117) checks the READMEs and other documentation that people read: required
sections, relative links, embedded SVGs, documented ports against the configured ones, retired terms,
and knowledge-base coverage of every module. Run `npm ci --prefix tools/docs-check` once, then
`node tools/docs-check/docs-check.mjs`.

`wiki-publish.mjs`, in the same folder, turns this wiki into flat GitHub wiki pages (SPEC-0152). The
workflow `openwiki-wiki-publish.yml` runs it when `openwiki/` changes on `main`.

## CI status

`tools/ci-status/ci-status.mjs` (SPEC-0187) says whether GitHub's CI passed, using the GitHub CLI
(`gh`, signed in). It has two commands:

- `push [<commit>]` waits for the push runs of a commit (default `HEAD`) and prints one line per run.
  Exit `0` passed, `1` a run failed, `2` unknown (no answer, no run, not finished, or cancelled).
  After a push to `main`, run it in the background and start the next ticket only after it exits 0;
  see the [Git workflow in CLAUDE.md](../../CLAUDE.md).
- `nightly [--hook]` reports the newest completed nightly build. As the SessionStart hook it is
  silent on success and always exits 0; otherwise it prints the run and exits `1` when the nightly
  failed.

Options: `--start-limit`, `--time-limit`, `--interval` (seconds) for the `push` wait.

## Retrieval and agent evaluations

`tools/retrieval-evals/oms-golden-queries.yaml` is the golden query set for the knowledge server's
retrieval evaluation (moved here by SPEC-0080). It holds queries with expected documents, and
baseline floors **recall@5 ≥ 0.90** and **MRR ≥ 0.80**. It runs from a `knowledge-server` checkout
next to this repository with `./gradlew test --tests '*RetrievalEvalTest'`, pointing
`-Pkb.eval.repository` and `-Pkb.eval.golden` here.

`tools/agent-evals/oms-kb-agent-evals.yaml` holds questions with expected documents and facts. The
harness, also in the `knowledge-server` checkout, lets an agent answer them with the knowledge
server's tools and scores the answers. See
[Spec-Driven Development Workflow](../workflows/spec-driven-development.md) for how the knowledge
base is used.
