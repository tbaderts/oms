---
aliases: [architecture/developer-cockpit]
type: Component
title: "Developer Cockpit"
description: "Desktop workbench for the people who build the OMS: spec tickets, knowledge base, capability catalogue, storyboards, API explorer and service monitoring; what cockpit.yaml configures for the OMS."
tags: [component, electron, tooling, spec-workflow, storyboards, monitoring]
status: stable
updated: "2026-12-31T15:06:08Z"
component: "developer-cockpit"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-29T12:00:00Z" }
sources:
  - resource: "repo:cockpit.yaml"
  - resource: "repo:tools/api-templates/orders.http"
  - resource: "repo:tools/api-templates/lifecycle.http"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/services/RequirementsService.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/services/kbLayout.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/services/OkfCli.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/services/MonitorService.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/services/ApiCatalogService.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/storyboards/StoryboardService.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/storyboards/cli/checkStoryboards.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/ai/KbChatTools.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/ai/KeyStore.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/shared/projectConfig.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/spec/03-views.md"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/spec/05-ai.md"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/test/main/RequirementsService.test.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/test/main/kbChat.ipc.test.ts"
---
# Developer Cockpit

An Electron desktop app for the people who build the OMS. It shows spec tickets, the knowledge base, the capability
catalogue, storyboards, an API explorer, Docker and service monitoring. It is not part of the running system.

This page says what the OMS configures and which views read this knowledge base. Everything else (every view, the AI
provider keys, the settings) is documented in the cockpit's own repository,
[developer-cockpit](https://github.com/tbaderts/developer-cockpit), in `README.md` and `spec/`.

## A generic tool, configured by `cockpit.yaml`

The cockpit's source contains nothing about the OMS. Everything OMS-specific comes from `cockpit.yaml` at the root of
this repository:

| Section | OMS value |
|---|---|
| `knowledgeBase` | `oms-knowledge-base`; `openwiki` as an additional root; the `okf-check` script; `domain/model/order-state.md` as the state diagram that storyboard steps link to; the [knowledge server](knowledge-server.md) (`http://localhost:8091/mcp`) for the chat |
| `specs` | `specs/tools/spec.mjs`; contracts in `oms-contracts/src/main/{openapi,avro}` |
| `codegen` | The model generation of oms-contracts, then the API interfaces of oms-core |
| `watch` | Source folders whose changes refresh the cockpit |
| `storyboards` | The sketch library |
| `apiExplorer` | The command and query API of oms-core, and the `.http` templates in `tools/api-templates/` and `oms-core/rest.http` |
| `monitoring` | The services and metric panels below |
| `links` | Grafana, Swagger UI, the OMS UI, Alloy |

Personal settings (theme, AI provider, workspace) are in `~/.developer-cockpit/config.json`. AI keys are stored next to
it, encrypted with the operating system account.

## Running the cockpit

Clone it next to the OMS checkout, start it, and pick the OMS in the workspace selector at the right of the status bar:

```bash
git clone https://github.com/tbaderts/developer-cockpit.git   # beside oms/
cd developer-cockpit && npm ci && npm run dev
```

The selector lists the saved workspaces and every sibling folder with a `cockpit.yaml`, here also developer-cockpit and
knowledge-server. Switching needs no restart. `COCKPIT_WORKSPACE_ROOT=/path/to/oms` sets the workspace for one run.

## Requirements

The **Requirements** view shows the [capability catalogue](../capabilities/index.md). It reads fixed folders
(`src/main/services/kbLayout.ts`), the same that `okf-check` enforces:

| Tab | Folder | Shows |
|---|---|---|
| Capabilities (default) | `capabilities/` | Maturity, commands, use cases and requirements |
| Use Cases | `capabilities/use-cases/` | Capability, actors, preconditions, flows, postconditions, linked requirements |
| Functional Requirements | `capabilities/functional-requirements/` | Priority, implementation, storyboards that refer to it |
| Non-Functional Requirements | `capabilities/non-functional-requirements/` | Category, metric, target, implementation |
| Actors | `capabilities/actors/` | People and systems by kind |

The view reads the sections of a use case by their headings, so keep the headings that the
[conventions](../okf-conventions.md#keys-of-the-structured-types) name.

## Knowledge Base

The **Knowledge Base** view shows the bundle as a folder tree, with `openwiki` as a second section. `index.md` and `log.md`
are not listed but can be searched. An opened document shows its front matter under the title.

### Health

The **Health** switch runs `tools/okf-check` of this repository and shows the same report as the command line:

- **Statistics:** documents by type, status and folder, requirements by implementation and priority, review age.
- **Findings:** errors, then the
  [freshness warnings](../semantic-layer/schema-and-constraints.md#freshness-warnings-spec-0064); a click opens the document.
- **Fix indexes:** lists the entries that folder indexes miss, and adds them on **Apply**.

If the panel shows an error of the checker, run `npm --prefix tools/okf-check install`.

### KB Chat

The **Chat** switch opens a chat that answers questions about the knowledge base and summarises the open document, with
the AI provider set under Settings → AI.

- **Tools.** It uses three read-only tools of the [knowledge server](knowledge-server.md) over MCP: `searchKnowledgeBase`,
  `readKnowledgeBase` and `getKnowledgeBaseOverview`. It does not offer `getRelatedKnowledge` to the model.
- **Without the server** it searches and reads with the cockpit's own index, says so in the panel, and tries the server
  again after 60 seconds.
- **Sources.** Each answer lists the documents that its tools found or read, with rank and section; a click opens one.

## Storyboards

The **Storyboards** view reads and edits the process journeys in `oms-knowledge-base/storyboards/`. They are not part of
the bundle and have their own file format; see the [conventions](../okf-conventions.md).

- **Safe writes.** A save is refused when the file changed since it was read.
- **Evidence.** An optional `story.card.yaml` pins commits and source lines, and the view reports when those lines
  changed.
- **Check.** Run it in the cockpit's checkout; it reads the roots and the library from `cockpit.yaml`:

  ```bash
  npm run check:storyboards -- --workspace ../oms --strict
  ```

## Monitoring

The **Monitoring** view polls the services and metrics listed under `monitoring` in `cockpit.yaml` every 10 seconds while it is
open. It is read-only.

- **Service board.** One tile per listed service, with UP, DOWN (and the reason) or UNKNOWN, response time and recent
  checks:

  | Group | Services |
  |---|---|
  | Application | oms-core, streaming-service, exchange-simulator, price-service, oms-ui, kb-server |
  | Messaging | broker, schema-registry, control-center |
  | Data | postgres, postgres-replica, pgadmin |
  | Observability | grafana, grafana-mcp, loki, alloy, mimir, tempo |

- **Not on the board:** `keycloak`, `kafka-exporter`, `alert-sink`, `oms-query` and the optional `oms-core-2` of the
  [Docker stack](../infrastructure/local-docker-stack.md).
- **Panels.** Orders by state, order events per minute, time to ack and time to market (p99), outbox pending, stuck and
  oldest age, price service requests left, heap, and active database connections of oms-core. Each is a PromQL query to
  Mimir, so the panels need the observability stack, and a service that runs outside Docker needs
  `OTLP_EXPORT_ENABLED=true`.

Check history is kept only while the cockpit runs; Grafana holds the long-term series
([Observability](../infrastructure/observability.md)).

## API Explorer

The **API Explorer** lists the operations of the two OpenAPI specs of oms-core. The `Command` discriminator becomes one
body variant per command type. Requests are checked against the contract while they are edited. Findings are
shown but do not stop a request; only invalid JSON or an unresolved variable does. Ready-made order and
lifecycle requests are the `.http` templates in `tools/api-templates/`.

It is the console for trying a request by hand. Automated checks of the running stack are scenarios in Mission Control
([Testing](../delivery/testing.md#scenario-suite-on-the-running-stack)).

## Docker and Kubernetes

Both views are read-only. The **Docker** view also marks a container that runs an old image: a newer image has its tag, or a file
in its build folder changed after the build. It checks only the build folder of a service, so a change in
`oms-contracts` alone does not mark `oms-core`. The **Kubernetes** view shows pods, deployments and services of a local
cluster ([ADR-006](../architecture/decisions/ADR-006-local-kubernetes-platform.md)) and the last 200 lines of a pod's log. It
needs `kubectl` and is off until it is enabled in Settings → Infrastructure.
