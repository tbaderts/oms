# OMS Project - Claude Code Instructions

## Project Overview

OMS (Order Management System) is a Java-based financial application for managing orders, executions, quotes, and related financial operations. The system is built on modern architectural patterns including Event Sourcing, CQRS, and microservices architecture.

## Architecture

This is a multi-module project consisting of:

- **oms-contracts** - Shared OpenAPI specs, Avro schemas, and the models generated from them
- **oms-kafka-errors** - The Kafka error policy (classify, retry, dead-letter), a plain library shared
  by every Kafka service (package `org.example.kafka.errors`)
- **oms-core** - Main Java/Spring Boot application for order management
- **oms-streaming-service** - Kafka → RSocket streaming of orders and fills to the blotter
- **oms-exchange-simulator** - A simulated venue that accepts, fills and expires market orders
- **oms-price-service** - Prices and reference data from a market data provider, with a static fallback
- **oms-ui** - React-based frontend application
- **mission-control** - Load runs against the OMS with latency charts and AI-assisted investigation
- **oms-knowledge-base** - Project documentation and specifications

The knowledge server that serves `oms-knowledge-base` to AI assistants (MCP) and its web UI live in
their own repository, [knowledge-server](https://github.com/tbaderts/knowledge-server)
(`kb-server`, `kb-explorer`); see [MCP Server Integration](#mcp-server-integration).

The Gradle build is a **composite**: each module is an independent build, and the service modules
include `oms-contracts` (and the Kafka services `oms-kafka-errors`) so they still build standalone.
Never copy the error-policy classes into a service: `./gradlew check` in oms-kafka-errors fails if
one reappears.

## Technology Stack

### Backend (oms-core, oms-streaming-service)
- **Java 25** (using Java toolchain)
- **Spring Boot 4.1.0**
- **Spring Cloud 2025.0.3**
- **Jackson 3** (`tools.jackson.databind`, not `com.fasterxml.jackson`)
- **Spring Kafka** - Event streaming
- **Spring Data JPA** - Data persistence
- **PostgreSQL** - Database
- **Liquibase** - Schema migrations (`ddl-auto: validate`)
- **Apache Avro** - Schema serialization
- **OpenAPI/Swagger** - API documentation
- **Lombok** - Boilerplate reduction
- **MapStruct** - Bean mapping
- **Gradle** - Build tool

### Monitoring & Observability
- **Micrometer** - Metrics, pushed over OTLP to Mimir; `/actuator/metrics` shows the current values
- **OpenTelemetry (OTLP)** - Distributed tracing, sent to the Alloy agent
- **Grafana LGTM stack** - Grafana dashboards, Loki logs, Tempo traces, Mimir metrics, with
  Grafana Alloy as the single telemetry agent

### Frontend (oms-ui)
- **React** - UI framework
- **Node.js** - Runtime
- **Tailwind CSS** - Styling

## Team Manifesto & Core Values

The team follows these principles (from `oms-knowledge-base/delivery/manifesto.md`):

1. **Truthfulness and Transparency** - Honest opinions, open discussion of challenges
2. **Ownership and Accountability** - Take responsibility for work quality
3. **Continuous Learning and Improvement** - Embrace feedback, experiment, grow
4. **Collaboration and Teamwork** - Leverage diverse perspectives
5. **Simplicity and Clarity** - Clear, maintainable code and communication
6. **Data-Driven Decision-Making** - Base decisions on evidence

## Development Principles

### 1. Specification-Driven Development
- Development is driven by clear specifications (OpenAPI, Avro schemas)
- Write specifications BEFORE code
- Use specifications to generate code, tests, and documentation
- All code must adhere to specifications

### 2. Event Sourcing & CQRS
- Every state change is appended to `order_events` with a per-order `version`, alongside the
  resulting state and a snapshot of the order — see `OrderEventAppender` and `OrderReplayService`
- Commands and queries have separate APIs and models, but currently share the `orders` table; there
  is no separate materialized read store
- Events reach Kafka through a transactional outbox drained by `OutboxRelay`, never by publishing
  directly from the command path

### 3. Test-Driven Development (TDD)
- Write tests before code
- Include unit tests, integration tests, and end-to-end tests
- Use BDD frameworks for acceptance criteria

### 4. Microservices Architecture
- Small, independent, loosely coupled services
- Use APIs for inter-service communication
- Deploy and scale services independently

### 5. Embrace Generative AI
- Use AI for code generation, test generation, documentation
- Critically evaluate AI output for quality standards
- Leverage the MCP server for spec-driven development

## Spec-Driven Workflow

Non-trivial changes go through spec tickets in `specs/` (process: `specs/README.md`):
proposal → design → plan → implement → verify, each with a gate run by `node specs/tools/spec.mjs`.
Use the `spec-*` skills (`/spec-new`, `/spec-run`, …). Architecture rules that designs and
verifications are judged against are in `specs/policies/architecture-policies.md`. Never run
`spec approve`, `spec request-changes` or `spec withdraw`; they are for humans.

## Code Generation

The project uses code generation extensively:

**All contracts live in `oms-contracts/` and nowhere else.** A service module must never have its
own `src/main/openapi/` or `src/main/avro/` — `./gradlew check` in oms-contracts fails the build if
one reappears.

### Contract sources

- OpenAPI: `oms-contracts/src/main/openapi/{oms-cmd-api,oms-query-api,schema}.yml`
- Avro: `oms-contracts/src/main/avro/*.avsc`

### Generated models (published by oms-contracts, consumed as a jar)

- `org.example.common.model.cmd` — command API models
- `org.example.common.model.query` — query API models
- `org.example.common.model.msg` — Avro classes

```bash
cd oms-contracts && ./gradlew build   # regenerate everything, all consumers pick it up
```

### API interfaces

A module generates only the server interfaces it implements, into `build/generated/`:

```bash
cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery   # ExecuteApi, SearchApi, OrdersApi,
                                                                  # ExecutionsApi, AdminApi, RedriveApi
cd oms-price-service && ./gradlew openApiGenerateMarketData        # MarketDataApi (oms-ui does the same)
```

oms-streaming-service and oms-exchange-simulator consume the models and generate nothing.

## Project Structure

```
oms/
├── oms-contracts/               # Shared contracts — the only copy
│   ├── src/main/openapi/        # OpenAPI specifications
│   ├── src/main/avro/           # Avro schema definitions
│   └── build.gradle
├── oms-kafka-errors/            # Kafka error policy library — the only copy
├── oms-core/                    # Main OMS application
│   ├── src/main/java/
│   │   └── org/example/
│   │       ├── common/          # Common models and utilities
│   │       └── oms/             # OMS-specific logic
│   ├── src/main/resources/
│   └── build.gradle
├── oms-streaming-service/       # Kafka → RSocket streaming service
├── oms-exchange-simulator/      # Simulated venue
├── oms-price-service/           # Prices and reference data
├── mission-control/             # Load runs and latency investigation (Node/React)
├── oms-ui/                      # React frontend
│   └── frontend/
├── oms-knowledge-base/          # Documentation (OKF bundle; start at index.md)
│   ├── capabilities/            # Capabilities, use cases, actors, FR/NFR requirements
│   ├── domain/                  # Domain model, concepts, interfaces
│   ├── framework/               # State machine, validation, task orchestrator, query engine, errors
│   ├── architecture/            # Context, concepts, decisions (ADRs), patterns, technical debt
│   ├── infrastructure/          # Docker stack, Cozystack (planned), observability
│   ├── ui/  tools/  delivery/   # UI specs and design system; dev tools; how we build and ship
│   └── semantic-layer/          # How the KB is organised and checked
└── CLAUDE.md                    # This file
```

## Code Conventions

### Java Code Style
- Use **Lombok** annotations (@Data, @Builder, @SuperBuilder, @Jacksonized)
- Use **MapStruct** for entity-to-DTO mapping
- Follow Spring Boot best practices
- Package structure: `org.example.<module>.<layer>` (e.g., `org.example.oms.model`)

### API Models
- Command models use suffix from config: `modelNameSuffix: ""`
- Generated models use `@SuperBuilder` and `@Jacksonized` annotations
- Enum naming: use `original` (preserves case from spec)

### Testing
- Tests in `src/test/java/`
- Use JUnit 5 (Jupiter)
- Use Spring Boot Test for integration tests
- Run tests: `./gradlew test` (unit, no Docker), `./gradlew integrationTest` (oms-core,
  Testcontainers), `./gradlew check` (both). A class that needs Docker carries `@Tag("integration")`,
  inherited from `AbstractKafkaPostgresIntegrationTest`

## Common Commands

### Build & Run
```bash
# Quick build: compile, package and unit tests of every module (no oms-core integration tests)
./gradlew buildAll

# Everything: every module's check, oms-core integration tests included
./gradlew checkAll

# Build without tests (faster)
./gradlew build -x test

# Run oms-core
cd oms-core
./gradlew bootRun

# Run oms-streaming-service
cd oms-streaming-service
./gradlew bootRun

# Run oms-ui frontend
cd oms-ui/frontend
npm install
npm start
```

### Docker
A single `docker-compose.yml` at the repository root builds and runs every module plus the
infrastructure (Postgres, Kafka, Schema Registry, observability). There are no per-module compose
files and no Kubernetes manifests in this repository.

```bash
# Start everything from the repository root
docker compose up -d

# Rebuild and restart a single service
docker compose up -d --build oms-core

# With a second oms-core on port 8095 (needs about 8 GB for Docker)
docker compose --profile two-instances up -d
```

### Code Generation
```bash
# Regenerate all shared models after a spec or schema change
cd oms-contracts && ./gradlew build

# Regenerate everything from the repository root
./gradlew cleanAll buildAll
```

## Domain Model

JPA entities in oms-core:

- **Order** - Order state. `txNr` is the version of its latest event: the optimistic lock and the
  transaction sequence published as `eventId` (orders) and `orderVersion` (executions)
- **Execution** - Fills, unique on `(orderId, execId)`; each carries the order's `avgPx` as of that fill
- **OrderEvent** - The append-only event log
- **OutboxMessage** - Messages staged for Kafka

**Quote** and **QuoteRequest** exist as Avro schemas only; there are no entities or processors for
them yet.

Sub-domains (Equity, FX, etc.) are intended to extend these base entities through inheritance.

## MCP Server Integration

The knowledge server lives in its own repository,
[knowledge-server](https://github.com/tbaderts/knowledge-server), cloned next to this checkout. It is
general-purpose: `oms-knowledge-base` is one knowledge repository it is configured with.
- `kb-server` gives AI assistants the knowledge tools `getKnowledgeBaseOverview`,
  `searchKnowledgeBase` (optional `repository` filter) and `readKnowledgeBase`, every document as a
  `kb://` resource, and spec-driven prompts. It has no order tools; query orders through the oms-core
  query API.
- `kb-explorer` is the web UI for browsing and searching the same knowledge.

### Running it for OMS
```bash
git clone https://github.com/tbaderts/knowledge-server ../knowledge-server   # once
cd ../knowledge-server
KB_REPO_NAME=oms-knowledge-base KB_REPO_PATH=../oms/oms-knowledge-base \
KB_REPO2_NAME=openwiki KB_REPO2_PATH=../oms/openwiki docker compose up -d --build
```
(or put the four `KB_REPO*` values in `../knowledge-server/.env`).
- It serves two knowledge repositories: `oms-knowledge-base` (specs and decisions, written for agents
  and the spec workflow) and `openwiki` (the generated code wiki, for humans). Search spans both,
  and the `repository` filter selects one.
- MCP endpoint `http://localhost:8091/mcp`, registered as `knowledge` in `.mcp.json` and
  `.vscode/mcp.json`; UI `http://localhost:8097`.
- Document paths keep the `oms-knowledge-base/` prefix, so citations and links are unchanged.
- The retrieval golden queries for this knowledge base are in
  `tools/retrieval-evals/oms-golden-queries.yaml`; see
  `oms-knowledge-base/tools/knowledge-server.md` for how to run them.

## Documentation References

Key documentation files in `oms-knowledge-base/` (layout and rules:
`semantic-layer/knowledge-base-strategy.md`; checker: `node tools/okf-check/okf-check.mjs oms-knowledge-base`):
- `capabilities/index.md` - What the OMS does, what is built, use cases and requirements
- `domain/model/` - Order, execution, event log, outbox, states, quantities, glossary
- `domain/concepts/order-lifecycle.md` - Order lifecycle (transitions in force: `domain/model/order-state.md`)
- `architecture/patterns/` - How to write Kafka, transaction, logging and service code that fits
- `architecture/decisions/` - Architecture decision records (ADR-nnn)
- `framework/query-engine.md` - How queries are answered
- `delivery/manifesto.md` - Team values and principles

A moved document keeps its former path in `aliases`; the MCP server resolves old paths.
Superseded documents are deleted (git history keeps them); there is no `archive/` folder.

## Important Notes

### When Writing Code
- **Always check specifications first** - Located in `oms-knowledge-base/` and `oms-contracts/src/main/openapi/`
- **Prefer editing over creating** - Don't create new files unless necessary
- **Follow specification-driven approach** - Specs before code
- **Use generated code** - Don't manually write models covered by OpenAPI/Avro
- **Write tests first** - TDD approach
- **Keep it simple** - Avoid over-engineering

### When Modifying APIs
1. Update the OpenAPI spec in `oms-contracts/src/main/openapi/`
2. Update the Avro schema in `oms-contracts/src/main/avro/` if needed
3. Regenerate code: `./gradlew clean build`
4. Implement business logic
5. Write tests

### Git Workflow

The repository has a single maintainer for now, so all work happens directly on `main`, with no
feature branches and no pull requests.

- **Branches.** Work on `main`. Spec tickets don't create branches
  (`git.branchPerTicket: false` in `specs/config.json`), and agents don't run `git switch -c` on
  their own.
- **Commits.** Commit only when the maintainer asks, after they have reviewed the diff. Agents
  don't commit per task (`git.commitPerTask: false`).
  - Before committing, check for secrets and for build output or media that `.gitignore` should
    exclude.
- **Commit messages** follow Conventional Commits: `type(scope): summary`.
  - Types: `feat`, `fix`, `docs`, `refactor`, `test`, `chore`.
  - Scope: the module, e.g. `fix(oms-core): …`.
  - Name the spec ticket when there is one, e.g.
    `feat(oms-price-service): price service with static fallback (SPEC-0079)`.
  - Prefer one ticket per commit.
- **Push.** Run `git push origin main`.
  - If the push is rejected, run `git pull --rebase origin main`, then push again.
  - Never force-push `main`.
- **A stray local branch whose commits aren't on `main`.** If `main` has no commits of its own,
  fast-forward it:
  `git switch main && git merge --ff-only <branch> && git push origin main && git branch -d <branch>`.
  - If `git switch` refuses because of uncommitted files, move `main` without a checkout instead:
    `git push origin <branch>:main && git branch -f main <branch> && git switch main`.
- **If the team grows**, switch to Gitflow: `develop`, `feature/*`, `release/*`, `hotfix/*`, with
  PRs into `develop`. Update this section, and set `git.branchPerTicket` back to true with a
  matching branch name, at the same time.

## Monitoring

When oms-core is running (host-native bootRun on 8090; containers map to the same ports unless noted):
- Application: `http://localhost:8090`
- Actuator endpoints: `http://localhost:8090/actuator`
- Current metric values: `http://localhost:8090/actuator/metrics/{name}` (role `oms-ops`), e.g.
  `oms.outbox.pending`. There is no Prometheus endpoint (SPEC-0168)
- Swagger UI: `http://localhost:8090/swagger-ui.html`
- Read-only query service (SPEC-0021): `http://localhost:8093/api/query/**`.
  - It is the `oms-query` container: oms-core in profile `query` on `postgres-replica`.
  - Replication lag is at `http://localhost:8093/actuator/health/replica`.
  - The smoke test is `powershell -File oms-core/scripts/query-service-smoke-test.ps1`.

LGTM observability stack from the root `docker-compose.yml` (SPEC-0031, SPEC-0032, SPEC-0033):
- Grafana: `http://localhost:3000` (admin / `$GF_SECURITY_ADMIN_PASSWORD`, default `secret`);
  datasources Mimir/Loki/Tempo are provisioned at startup, with trace→log/metric links
- Alloy (telemetry agent): OTLP `localhost:4317` (gRPC) / `localhost:4318` (HTTP), UI
  `http://localhost:12345`.
  - oms-core, oms-streaming-service and oms-exchange-simulator push traces, metrics
    and logs here over OTLP/HTTP when `OTLP_EXPORT_ENABLED=true`.
  - Compose sets that, with `OTLP_ENDPOINT=http://alloy:4318`. Host-native runs are off by default,
    with the endpoint `http://localhost:4318`.
  - Alloy ships the infrastructure containers' stdout to Loki, not the three services' stdout: their
    logs arrive over OTLP.
- Everything is labelled `service_name` (`oms-core`, `oms-exchange-simulator`, …): Loki streams,
  Tempo traces and Mimir series (also `job="oms/<service>"`). The services push
  their metrics; nothing scrapes them.
- Dashboards (SPEC-0038, SPEC-0082): "OMS Overview" (`oms-overview`), "OMS Services"
  (`oms-services`) and "OMS Pipeline" (`oms-pipeline`) in the OMS folder, provisioned read-only
  from `oms-core/grafana/dashboards/*.json`.
  - oms-core's order-flow metrics: `oms_order_events{event}`, `oms_orders_by_state{state}`,
    `oms_executions_quantity_*{side}`.
  - Processing metrics: `oms_pipeline_*{oms_pipeline,outcome}`, `oms_task_*{oms_task,outcome,error}`
    and `oms_outbox_publish_*{topic}`, in milliseconds.
  - Traces: below each command's entry span there are processor, `pipeline <name>` and
    `task <name>` spans, then the relay's `outbox publish <topic>` span and the consumers, all in one
    trace (SPEC-0148). Find a flow with `{ span.oms.correlation_id = "<id>" }`.
- Grafana MCP server: compose service `grafana-mcp` on `http://localhost:8096/mcp`, registered in
  `.mcp.json` as `grafana`. It can search and query Grafana and draft dashboards. Keep a drafted
  dashboard by exporting its JSON into `oms-core/grafana/dashboards/`.
  - Its `search_tempo_traces` returns nothing. Search traces with `grafana_api_request` on
    `/api/datasources/proxy/uid/oms-tempo/api/search` instead.
- Panel check: `powershell -File oms-core/scripts/dashboard-panel-check.ps1` runs every dashboard
  query (exit 0 = no errors and no unexpected empty panel).
- Alerts (SPEC-0100): rules, the `oms-webhook` contact point and the notification policy are
  provisioned read-only from `oms-core/grafana/provisioning/alerting/` into the OMS folder.
  - Rules cover stuck outbox, backlog age, dead letters, replica lag, leadership, oms-core absent,
    SLA latency (provisional limits), calendar coverage, unknown venues, pre-trade data refusals,
    consumer lag, database down, failed and refused commands, command-log write failures, outbox
    backlog size, end-of-day failures, pool timeouts, refused venue facts and event-log inconsistencies.
  - Notifications go to `OMS_ALERT_WEBHOOK_URL` on `grafana`, by default the `alert-sink` container
    (`docker logs alert-sink`). Thresholds and runbooks: `oms-knowledge-base/infrastructure/observability.md`.
  - A rule removed from `oms-rules.yml` must be listed under `deleteRules`.
- Dead letters of `commands` hold their order tree (SPEC-0149): later commands of the tree are dead-lettered
  too or answered `409 key-held` until the tree's dead letters are redriven, oldest first. List them in
  `held_command_keys`; the gauge is `oms_commands_held_keys`, the runbook "A held key" under
  `oms-dead-letters` in `observability.md`.
- Mimir: `http://localhost:9009` (PromQL API under `/prometheus`)
- Loki: `http://localhost:3100`
- Tempo: `http://localhost:3200` (API only; OTLP arrives in-network from Alloy)
- Smoke test: `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` (exit 0 = all ACs pass)

## Questions?

For project-specific questions, refer to:
- Knowledge server (MCP) documentation: `oms-knowledge-base/tools/knowledge-server.md` and the [knowledge-server](https://github.com/tbaderts/knowledge-server) README
- Core OMS documentation: `oms-core/README.md`
- Knowledge base: `oms-knowledge-base/`
- Generated code wiki: `openwiki/` (start at `openwiki/quickstart.md`; never hand-edit it), published
  read-only to <https://github.com/tbaderts/oms/wiki> by `.github/workflows/openwiki-wiki-publish.yml`

---

**Last Updated:** 2026-12-11

<!-- OPENWIKI:START -->

## OpenWiki

See [AGENTS.md](AGENTS.md) for OpenWiki agent instructions.

<!-- OPENWIKI:END -->
