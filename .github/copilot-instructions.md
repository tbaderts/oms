## Quick context for AI coding agents

- Repo: OMS (Order Management System) — Java 25, Spring Boot 4 microservices with OpenAPI + Avro specs. Modules: `oms-contracts` (contracts), `oms-kafka-errors` (Kafka error policy), `oms-core` (command and query service), `oms-streaming-service`, `oms-exchange-simulator`, `oms-price-service`, `oms-ui`, `oms-knowledge-base`; [README.md](../README.md) has the map and [CLAUDE.md](../CLAUDE.md) the conventions. The knowledge server (MCP) lives in its own repository, [knowledge-server](https://github.com/tbaderts/knowledge-server).
- Spec-driven: APIs and DTOs are defined in OpenAPI YAML under `oms-contracts/src/main/openapi/` (e.g. `oms-query-api.yml`, `oms-cmd-api.yml`). Models are generated once in `oms-contracts`; a service generates only the API interfaces it implements (oms-core the command and query APIs, oms-price-service and oms-ui the Market Data API).
- Migrations & DB: Liquibase changelogs in `oms-core/src/main/resources/db/changelog/`, numbered, included from `db.changelog-master.yaml`; never edit an applied one. Integration tests use Testcontainers (`@Tag("integration")`).
- Spec-driven workflow: non-trivial changes go through spec tickets in `specs/` (see `specs/README.md`).

## Immediate tasks you can help with

- Implement thin Spring controllers that implement the generated API interfaces (`ExecuteApi`, `SearchApi`, `OrdersApi`, `ExecutionsApi`, `AdminApi`, `RedriveApi`) and call the service layer. See `oms-core/src/main/java/org/example/oms/api/*Controller.java` and `oms-contracts/src/main/openapi/oms-query-api.yml`.
- Prefer small immutable DTOs and explicit mappers (controller -> dto/mapper -> service -> repository).
- When asked to generate DB migrations, produce Liquibase changelogs and comments; add corresponding tests and note compatibility concerns in PR description.

## Build / run / test (concrete commands)

- Quick build of every module, unit tests only (Windows PowerShell):
  .\gradlew.bat buildAll
- Everything, oms-core integration tests included (Docker):
  .\gradlew.bat checkAll
- The whole stack: `docker compose up -d` from the repository root
- Knowledge server (MCP tools over `oms-knowledge-base` and `openwiki`), from its checkout next to this one:
  docker compose -f ..\knowledge-server\docker-compose.yml up -d   # with KB_REPO_NAME=oms-knowledge-base, KB_REPO_PATH=../oms/oms-knowledge-base, KB_REPO2_NAME=openwiki, KB_REPO2_PATH=../oms/openwiki
  MCP at http://localhost:8091/mcp (registered as `knowledge` in `.vscode/mcp.json`), UI at http://localhost:8097.
- Semantic search (optional): the knowledge server keeps its own Lucene index and embeds with Ollama on the host (`mxbai-embed-large` by default); without Ollama it falls back to keyword search. No vector database is needed.

## Project-specific conventions & patterns

- OpenAPI-first: OpenAPI YAML under `oms-contracts/src/main/openapi/` is the source of truth. Service modules must not keep their own copies.
- Two API families: the command API (`POST /api/command/execute`, plus the Kafka `commands` topic) and the query API (`/api/query/**`). Examples: `CommandController.java`, `QueryController.java`, `OrderQueryController.java`.
- DTO nullability: repo uses jackson-databind-nullable and OpenAPI generator nullables — be explicit about nullable filters. See `build.gradle` for `org.openapitools:jackson-databind-nullable`.
- Error format: RFC7807 Problem+JSON is used in examples — follow that shape for error responses.
- Logging & observability: structured SLF4J logging with correlation and order ids in the MDC. Services push traces, metrics and logs over OTLP to Grafana Alloy (LGTM stack); see `oms-knowledge-base/infrastructure/observability.md`.

## Integration points to be aware of

- OMS backend APIs: controllers under `oms-core/src/main/java/org/example/oms/api` expose endpoints consumed by `oms-ui`.
- Code generation: `oms-contracts` generates the models once; oms-core generates its API interfaces with `openApiGenerateCmd` and `openApiGenerateQuery`, oms-price-service and oms-ui with `openApiGenerateMarketData`. Never edit generated code.
- Knowledge server: kb-server serves `oms-knowledge-base` over MCP; see `oms-knowledge-base/tools/knowledge-server.md`.

## What reviewers expect from generated code

- Keep controllers thin and delegate to services. Add unit tests (JUnit 5 + Mockito) and at least one integration test if touching persistence or migrations.
- Include changelog/migration files for DB changes and document breaking changes in PR description.
- Follow existing package structure and naming (packages under `org.example.*`). Update `build.gradle` only when necessary and run `./gradlew clean build` locally.

## Helpful file pointers (examples to open)

- OpenAPI specs: `oms-contracts/src/main/openapi/{oms-cmd-api,oms-query-api,schema}.yml`.
- Controllers: `oms-core/src/main/java/org/example/oms/api/*Controller.java`.
- Knowledge server docs: `oms-knowledge-base/tools/knowledge-server.md` and the knowledge-server repository's README.
- Gradle build config: `oms-core/build.gradle`, `oms-ui/build.gradle`.

## Safety & guardrails for AI agents

- Never add secrets (API keys, passwords) to code. Use environment variables.
- Always generate tests for substantive code changes and flag DB migration scripts for human review.
- Make small, focused changes per PR; include a short summary linking changed OpenAPI spec (if applicable) and tests run locally.

## Knowledge Base Quick Reference

When working on these areas, consult these files in `oms-knowledge-base/` (start at `index.md`; how it is
organised: `semantic-layer/knowledge-base-strategy.md`). Each document's front matter says whether it is
current (`status`, `updated`), and capabilities and requirements say what is built (`maturity`,
`implementation`). A specification that describes more than is built starts with an *Implementation
status* note. Superseded documents are deleted, so everything here is current.

### Domain & Business Logic

| Task | Files |
|------|-------|
| **What the OMS does, what is built** | `capabilities/index.md`, the capability's use cases and requirements |
| **Order entity fields & mappings** | `domain/model/order.md`, `domain/model/domain-model.md` (field reference) |
| **Order states and transitions** | `domain/model/order-state.md` (in force), `domain/concepts/order-lifecycle.md` |
| **Quantities (cumQty, leavesQty, avgPx)** | `domain/model/order-quantities.md`, `domain/concepts/order-quantity-calculations.md` |
| **Cancel, reject, replace** | `capabilities/order-cancellation.md`, `domain/concepts/order-replace.md` (replace not built) |
| **Executions and fills** | `capabilities/execution-processing.md`, `domain/concepts/execution-reporting.md` |
| **APIs, topics, Avro messages** | `domain/interfaces/` (command, query, REST read and message APIs) |

### Framework & Architecture

| Task | Files |
|------|-------|
| **State machine, task pipelines** | `framework/state-machine.md`, `framework/task-orchestrator.md` |
| **Validation and errors** | `framework/validation-engine.md`, `framework/exception-handling.md` |
| **Queries** | `framework/query-engine.md` |
| **Event log, outbox, projections** | `architecture/concepts/state-store.md`, `architecture/decisions/` |
| **Kafka, transactions, logging, new services** | `architecture/patterns/` |
| **Known debt** | `architecture/technical-debt/technical-debt-register.md` |

### Integration & UI

| Task | Files |
|------|-------|
| **Real-time streaming (RSocket)** | `architecture/concepts/event-streaming.md`, `capabilities/real-time-streaming.md` |
| **Admin UI (React/AG Grid)** | `ui/admin-ui.md`, `ui/design-system.md` |
| **Order state visual indicators** | `ui/order-state-indicator.md` |
| **Local stack and observability** | `infrastructure/local-docker-stack.md`, `infrastructure/observability.md` |

### Development Process

| Task | Files |
|------|-------|
| **Spec tickets** | `delivery/spec-driven-development.md` |
| **AI-augmented development** | `delivery/ai-augmented-development.md`, `tools/knowledge-server.md` |
| **Testing** | `delivery/testing.md` |
| **Team manifesto & values** | `delivery/manifesto.md` |

