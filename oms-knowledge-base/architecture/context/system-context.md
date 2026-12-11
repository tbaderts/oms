---
aliases: [architecture/system-context]
type: Architecture
title: "System Context"
description: "The OMS components, the infrastructure they use and how commands, events and queries flow between them."
tags: [architecture, system-context, overview]
status: draft
updated: "2026-12-11T12:00:00Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:settings.gradle"
  - resource: "repo:CLAUDE.md"
---
# System Context

> For the layered C4 views (context, containers, messaging, storage, order round trip) see
> [C4 Model](c4-model.md). This page is the component inventory.

```mermaid
flowchart LR
  client([Clients / traders]) -->|commands REST| core
  sim[Exchange Simulator] -->|commands topic| core
  core[oms-core] -->|outbox → oms_orders, oms_executions, oms_order_executions| kafka[(Kafka + Schema Registry)]
  kafka -->|oms_orders| sim
  kafka -->|oms_orders, oms_executions| stream[Streaming Service]
  core <-->|JPA| pg[(PostgreSQL primary)]
  pg -->|logical replication| replica[(PostgreSQL replica)]
  query[oms-query: read-only oms-core] --> replica
  stream -->|snapshot via Query API| core
  ui[OMS UI] -->|RSocket| stream
  ui -->|REST| core
  ui -->|market data REST| price[Price Service]
  sim -->|reference price REST| price
  core -->|reference price for limits| price
  price -->|budgeted| av[(Alpha Vantage)]
  kc[Keycloak] -.->|JWT| core & stream & ui
  agents([AI assistants]) -->|MCP| kbs[Knowledge Server, external]
  kbs -->|reads| kb[(oms-knowledge-base, openwiki)]
  mc[Mission Control] -->|REST commands| core
  kafka --> mc
```

| Component | Role |
|---|---|
| [oms-core](oms-core.md) | Commands, state, events, queries (port 8090); the same image in profile `query` on the replica is the read-only query service `oms-query` (8093, SPEC-0021) |
| [Streaming Service](streaming-service.md) | Real-time feed for the UI (8092 HTTP, 7000 RSocket) |
| [Exchange Simulator](exchange-simulator.md) | Simulated venue (8094) |
| [OMS UI](oms-ui.md) | Admin tool and trade blotter (8080) |
| [Price Service](price-service.md) | Market data for order entry and the simulator: instrument list, quotes within a request budget, end-of-day closes (8098) |
| [Knowledge Server](../../tools/knowledge-server.md) | Knowledge tools for AI assistants over MCP (8091); external, from the knowledge-server repository |
| [KB Explorer](../../tools/kb-explorer.md) | Web UI for the knowledge base (8097); external, from the knowledge-server repository |
| [oms-contracts](oms-contracts.md) | Shared OpenAPI and Avro contracts |
| [Developer Cockpit](../../tools/developer-cockpit.md) | Desktop tool for the spec workflow and the knowledge base |
| [Mission Control](../../tools/mission-control.md) | Local load-test tool: creates orders over REST, follows them on Kafka |
| Market adapter | Planned: connectivity to real venues, replacing the simulator ([Market Adapter](market-adapter.md)) |

Infrastructure in the root `docker-compose.yml` ([Local Docker Stack](../../infrastructure/local-docker-stack.md)):
PostgreSQL with pgAdmin, Kafka with Schema Registry and Control Center, the Grafana LGTM observability stack — Grafana (3000, provisioned with
Mimir/Loki/Tempo datasources), Mimir (9009, metrics), Loki (3100, logs), Tempo 3 (3200, traces)
and Grafana Alloy as the single telemetry agent (SPEC-0032) — plus the Grafana MCP server (8096). See
[Observability](../../infrastructure/observability.md).

The four Spring services push traces, metrics and logs over OTLP/HTTP to Alloy, labelled by
`service_name` (SPEC-0033):
- the switch is `OTLP_EXPORT_ENABLED`;
- `OTLP_ENDPOINT` is `http://alloy:4318` in compose and `http://localhost:4318` for host-native
  runs.

Alloy ships only the infrastructure containers' stdout to Loki. See
[NFR-007](../../capabilities/non-functional-requirements/NFR-007-observability.md).

Decisions: [Event Sourcing](../decisions/ADR-002-event-sourcing.md), [Transactional Outbox](../decisions/ADR-005-transactional-outbox.md),
[Shared-table CQRS](../decisions/ADR-003-shared-table-cqrs.md), [Contracts Module](../decisions/ADR-001-contracts-module.md),
[Task Pipeline and State Machine](../decisions/ADR-004-task-pipeline-and-state-machine.md).

Methodology: [Software Architecture Methodology](../../delivery/software-architecture-methodology.md),
[Architecture Convergence Assessment](../assessments/architecture-convergence-assessment.md).
Team: [Manifesto](../../delivery/manifesto.md), [Skill Profiles](../../delivery/skill-profiles.md).
