---
type: service
title: OMS UI
description: The oms-ui module. A thin Spring Boot shell serves the React admin SPA, a runtime config endpoint and a market-data proxy to the price service. The SPA has metamodel-driven order and execution blotters in history (REST) and live (RSocket) modes, sign-in, order entry, order history, and outbox and dead-letter operator views with redrive.
tags: [oms-ui, react, frontend, oidc, blotter, rsocket, ag-grid, order-entry, metamodel]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-27af4f4a9085b6eac555cc04
    resource: repo://oms-ui/build.gradle
  - id: openwiki-source-2cafbbc49152c3fa99c35432
    resource: repo://oms-ui/frontend/src/App.tsx
  - id: openwiki-source-8fefbab52bc99fa331c5daa2
    resource: repo://oms-ui/frontend/src/loadHarness/LoadHarness.tsx
  - id: openwiki-source-85261290d048b1cfdfd1e08e
    resource: repo://oms-ui/frontend/src/services/ApiClient.ts
  - id: openwiki-source-7f62e444f818a9c834504516
    resource: repo://oms-ui/frontend/src/services/AuthService.ts
  - id: openwiki-source-6d41b971cce7fff15d05f8d4
    resource: repo://oms-ui/frontend/src/services/BackendMetamodelApiService.ts
  - id: openwiki-source-8f10431ff3a1a2d3634c946e
    resource: repo://oms-ui/frontend/src/services/backoff.ts
  - id: openwiki-source-0983780b6ba3f3b9deb1f548
    resource: repo://oms-ui/frontend/src/services/entitlements.ts
  - id: openwiki-source-c63a701bffb2b241ee4c623b
    resource: repo://oms-ui/frontend/src/services/frameScheduler.ts
  - id: openwiki-source-67aac79a325e3a9b09f9afbf
    resource: repo://oms-ui/frontend/src/services/MarketDataService.ts
  - id: openwiki-source-ef47e0d4e1e99fbf39a83eb2
    resource: repo://oms-ui/frontend/src/services/OMSApiService.ts
  - id: openwiki-source-290697d8450d05c31d79a241
    resource: repo://oms-ui/frontend/src/services/orderTicket.ts
  - id: openwiki-source-609d8dbf1cc0d8bb4717db66
    resource: repo://oms-ui/frontend/src/services/rowStore.ts
  - id: openwiki-source-0407615a3e8acbecd40801a6
    resource: repo://oms-ui/frontend/src/services/RSocketStreamingService.ts
  - id: openwiki-source-d58a5eae2ad5e0f85f0e7add
    resource: repo://oms-ui/README.md
  - id: openwiki-source-3614295b91b9fc697450c157
    resource: repo://oms-ui/src/main/java/org/omslab/ui/controller/ConfigController.java
  - id: openwiki-source-9e1d7bc01ff396f8788ebef1
    resource: repo://oms-ui/src/main/java/org/omslab/ui/marketdata/MarketDataController.java
generated: { by: "openwiki/0.11.0", at: "2026-12-30T17:27:07.520Z" }
---

# OMS UI

`oms-ui` (port **8080**) serves the **OMS Admin Tool**, a React 19 + TypeScript single-page app built
with Vite and AG Grid. The Spring Boot side is a **thin shell**: it never proxies business data. The browser
calls **oms-core** directly over REST and the **streaming service** directly over RSocket/WebSocket. The UI
specification lives in the knowledge base: [Admin Tool spec](../../oms-knowledge-base/ui/admin-ui.md),
[Order Entry](../../oms-knowledge-base/ui/order-entry.md) and the [Design System](../../oms-knowledge-base/ui/design-system.md).

The container view is in the knowledge base's
[C4 Model](../../oms-knowledge-base/architecture/context/c4-model.md). Inside it:

```mermaid
flowchart LR
  core["oms-core :8090"]:::container
  str["oms-streaming-service :7000"]:::container
  price["oms-price-service :8098"]:::container
  kc["Keycloak :8180"]:::ext
  subgraph spa["Browser: React SPA (frontend/src)"]
    tabs["App.tsx tabs: orders, executions, orderEntry, outbox, deadLetters"]
    blot["Blotters (AG Grid) metamodel-driven columns, FilterBuilder"]
    entry["Order entry"]
    hist["OrderHistory, DetailModal"]
    ops["OutboxView, DeadLetterView"]
    auth["AuthService (oidc-client-ts)"]
  end
  subgraph shell["oms-ui :8080 (Spring Boot shell)"]
    cfg["ConfigController /api/config"]
    md["MarketDataController PriceServiceClient"]
  end
  tabs --> blot & entry & hist & ops
  spa --"REST /api/config" --> cfg
  blot --"REST /api/query/search, /executions/search, /api/v1/metamodel" --> core
  blot --"RSocket over WebSocket /trade-blotter/stream" --> str
  entry --"REST /api/command/execute (OrderCreateCmd)" --> core
  entry --"REST /api/market-data/*" --> md
  md --"REST /api/market-data/*" --> price
  hist --"REST /api/query/orders/{id}/events, /commands" --> core
  ops --"REST /api/query/admin/**, redrive /api/command/admin/**" --> core
  auth --"OIDC code flow with PKCE" --> kc

  classDef container fill:#438dd5,stroke:#2e6295,color:#fff
  classDef ext fill:#8a8a8a,stroke:#6b6b6b,color:#fff
```

The Spring Boot shell serves the SPA and two small APIs; business data never passes through it. The
only server-side hop is the market-data proxy, so the price service needs no CORS.

## Spring Boot shell (`src/main/java/org/omslab/ui`)

| Piece | What it does |
|---|---|
| `controller/ConfigController` `GET /api/config` | Runtime configuration for the SPA: app name, oms-core base URL, streaming URL, the identity provider and client id, the order-entry session id, and feature flags (`quotes-enabled`, `quote-requests-enabled`, `streaming-enabled`). The same build can be pointed at any environment without rebuilding |
| `controller/HealthController` `GET /api/health` | Health |
| `config/WebConfig` | Forwards SPA routes to `index.html` |
| `marketdata/MarketDataController` (+ `PriceServiceClient`) | Implements the market-data API from `oms-marketdata-api.yml` (instrument lookup and quotes) by forwarding to oms-price-service. Validates parameters locally. Answers **503** when the price service cannot be reached, and order entry then accepts a hand-typed symbol |

Configuration (environment variables): `OMS_API_BASE_URL` (default `http://localhost:8090`),
`OMS_STREAMING_URL` (`ws://localhost:7000/trade-blotter/stream`), `OMS_UI_STREAMING_ENABLED`
(true), `OMS_UI_QUOTES_ENABLED` and `OMS_UI_QUOTE_REQUESTS_ENABLED` (false), `OMS_UI_SESSION_ID`
(`OMS-UI`), `OMS_AUTH_AUTHORITY` (`http://localhost:8180/realms/oms`), `OMS_AUTH_CLIENT_ID` (`oms-ui`)
and `PRICE_SERVICE_URL` (`http://localhost:8098`). Except for the last one, these URLs are what the
**browser** uses, so in compose they point at host ports. oms-core's CORS allows `http://localhost:8080`.

### Build

`build.gradle` uses the node-gradle plugin, which provisions Node 22 and npm. It runs `npmInstall`
(`frontend/.npmrc` sets `legacy-peer-deps`), then `buildReact` (type check and Vite build, SPEC-0110), then `copyReactBuild` into the static resources, then
`bootJar`. A single `./gradlew build` therefore produces a jar containing the SPA. The module
includes oms-contracts for the market-data models. Its Docker image builds the jar inside Docker,
with oms-contracts as a named build context.

## Frontend (`frontend/src`)

### Tabs

`App.tsx` defines the tabs `orders`, `executions`, `orderEntry`, `outbox` and `deadLetters`. A
`quotes` and a `quoteRequests` tab sit behind feature flags. Order entry, outbox and dead letters are
offered only to a user who may use them (see [Sign-in and entitlements](#sign-in-and-entitlements)). Views
are mounted the first time they are
shown and then kept mounted. Switching tabs or modes therefore never re-downloads a snapshot and
never loses a REST blotter's page, filter or open detail.

### Metamodel-driven blotters

Columns, filter controls and value types come from oms-core's metamodel API (`/api/v1/metamodel`):

- `BackendMetamodelApiService` fetches it, `MetamodelCacheService` caches it, and
  `MetamodelMappingService` maps it to grid columns. See
  [Query API, Metamodel and Projections](../oms-core/query-api-and-projections.md).
- `FilterBuilder` produces conditions in oms-core's `field__op` filter language, a list of values for an
  enum (`in`, SPEC-0175) and a relative "today" for times included.
- `ColumnSelector` chooses columns, persisted by `ColumnConfigService` and `BlotterStateService`.
- `DetailModal`, `DetailPanel` and `JsonTree` show a row in full.
- `OrderHistory` shows an order's event log (`/api/query/orders/{id}/events`) and command log
  (`/api/query/orders/{id}/commands`).

### Two data modes

| Mode | Components | Source |
|---|---|---|
| **History (REST)** | `OrderBlotter`, `ExecutionBlotter`, `Blotter` | `OMSApiService` → `/api/query/search` and `/api/query/executions/search`, with server-side paging, sorting and filtering |
| **Live (streaming, default)** | `StreamingOrderBlotter`, `StreamingExecutionBlotter`, `StreamingBlotter` | `RSocketStreamingService` → the streaming service. A snapshot first, then live events |

**Recovery.** When the connection drops, the client reconnects by itself after a delay that doubles up to
16 times its base. A blotter whose stream ends keeps its rows, marked as not live, and subscribes again; the
new snapshot replaces the rows in one step (SPEC-0174).

Live mode is built for high event rates (SPEC-0057):

- **Request-n flow control.** The client requests events in batches and asks for more only after
  processing half a batch, so at most one batch is outstanding and a slow blotter back-pressures the
  server.
- **`rowStore`** keeps rows outside React state, with O(1) updates. It evicts the least recently
  updated row beyond a cap and computes one AG Grid add/update/remove delta. A held row is replaced only by
  a newer version, whichever way it arrives (SPEC-0173).
- **`frameScheduler`** applies all events received since the last frame in a single grid
  transaction before the next paint.
- **`streamedFields`** (`config/streamedFields.json`) lists the fields the streaming DTOs carry. A
  column the stream cannot fill is hidden in live mode but kept for history mode. The streaming
  service's `StreamedFieldsTest` keeps the list honest.

Filters in live mode are sent to the streaming service as `StreamFilter` conditions (EQ, IN, BETWEEN, …)
and mean the same as in history mode (SPEC-0170).
See [Streaming Service](streaming-service.md).

### Order entry (SPEC-0072)

`OrderEntry` and `orderTicket.ts` hold the order ticket; the form's fields and economics are
specified in the knowledge base's [Order Entry](../../oms-knowledge-base/ui/order-entry.md). The ticket validates the same rules as
oms-core's `ValidateOrderTask`: required fields, a positive quantity, a price for LIMIT orders and a
stopPx for STOP orders. GOOD_TILL_DATE needs an expire time; GOOD_TILL_CANCEL is not offered. Invalid
tickets never leave the browser. The ticket becomes an
`OrderCreateCmd` with `sessionId = OMS_UI_SESSION_ID`, posted to `/api/command/execute`. oms-core's
answer (201 with orderId, or a refusal reason) is read back into the form. `MarketDataService` looks up
instruments and quotes through oms-ui's `/api/market-data/*`. Creating orders is the only command the UI
sends besides the operators' redrives; it has no form to place, cancel or replace an order.

### Operator views (SPEC-0075)

`OutboxView` and `DeadLetterView` use oms-core's admin API (`/api/query/admin/outbox/*`
and `/api/query/admin/dead-letters/*`). They show waiting or parked outbox rows and dead-lettered
records with their decoded value and failure headers. `RedriveAction` sends a parked row or a dead-lettered
command again (SPEC-0099). See
[Kafka Error Policy and Dead Letters](../integrations/kafka-error-policy-and-dead-letters.md).

### Sign-in and entitlements

`AuthService` signs the user in at the identity provider with the OIDC authorization code flow and PKCE
(SPEC-0097) and keeps the session in `sessionStorage`. `ApiClient` (Axios) adds the access token to every
REST call. `RSocketStreamingService` sends it with every stream request, so a new subscription always uses
the current token (SPEC-0105).

What the UI offers follows `GET /api/query/me` (SPEC-0130). `entitlements.ts` maps each tab to what it
needs: order entry the command type `OrderCreateCmd`, the operator views admin access. The UI reads no roles
from the token. Until the answer arrives, or when it fails, only Orders and Executions are offered. oms-core
enforces every request anyway. See [Security and Entitlements](../oms-core/security-and-entitlements.md).

## Running and testing

```bash
cd oms-ui/frontend && npm start          # Vite dev server on :3000, /api forwarded to oms-core
cd oms-ui && ./gradlew bootRun           # shell on :8080
cd oms-ui && ./gradlew build             # React + jar
cd oms-ui/frontend && npm test           # Vitest + React Testing Library, one run
cd oms-ui/frontend && npm run lint       # ESLint hook rules
cd oms-ui/frontend && npm run e2e        # Playwright, against the running stack
docker compose up -d --build oms-ui      # http://localhost:8080
```

Grafana in the compose stack also uses port 3000. While it runs, start the dev server with
`npx vite --port 3001`.

**Load harness.** Open the app with `?loadHarness&domain=Order&rate=2000&duration=60&keys=10000&maxRows=2000`.
A real `StreamingBlotter` reads a synthetic stream (`loadHarness/`). The page reports ingest lag,
frame intervals, long tasks and heap use, and sets `window.__omsLoadResult`. Run it on the production
build in Chrome.
