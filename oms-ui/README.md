# OMS UI Microservice

A Spring Boot 4 microservice that serves the **OMS Admin Tool** — a React 19 + TypeScript single-page application (SPA) providing real-time blotters for Orders and Executions.

## Overview

The OMS Admin UI is a metamodel-driven blotter application:

- **Columns, filters, and types are generated from backend metadata** (`oms-core` metamodel API) rather than hardcoded in the frontend.
- **Dual data modes**: a REST mode (server-side pagination/sort/filter via the oms-core query API) and a **streaming mode** (default) that subscribes to RSocket streams from `oms-streaming-service` for real-time updates.
- The Spring Boot backend is a **thin shell**: it serves the built SPA, exposes a runtime configuration endpoint (`/api/config`), and forwards SPA routes to `index.html`. It never proxies business data — the browser talks directly to `oms-core` (REST) and `oms-streaming-service` (RSocket WebSocket).

## Technology Stack

### Backend
- **Java 25** (toolchain), **Spring Boot 4.1**, Spring MVC, Actuator
- **Gradle** with the node-gradle plugin (provisions Node 22.20 + npm 10.9)

### Frontend
- **React 19** + **TypeScript** (strict mode)
- **AG Grid Community 36** (data grid, shared theme)
- **Axios** (REST client with OAuth bearer-token injection)
- **rsocket-core / rsocket-websocket-client** (real-time streaming)
- **SCSS** component styles, **Vite 6** build and dev server, **Vitest** unit tests, **Playwright** e2e test (SPEC-0110)

## Project Structure

```
oms-ui/
├── build.gradle                    # Gradle build (Java + orchestrated npm build)
├── Dockerfile                      # Container image (matches oms-core pattern)
├── src/main/java/org/example/omsui/
│   ├── OmsUiApplication.java       # Main Spring Boot application
│   ├── config/WebConfig.java       # SPA route forwarding → index.html
│   └── controller/
│       ├── ConfigController.java   # GET /api/config (URLs + feature flags)
│       └── HealthController.java   # Health check API
├── src/main/resources/application.yml
└── frontend/                       # React SPA
    ├── index.html                  # Vite entry page
    ├── vite.config.mts             # Build (→ build/), dev server (:3000, /api → :8090), Vitest
    ├── playwright.config.ts        # Browser e2e test config (npm run e2e)
    ├── e2e/                        # order-fill.spec.ts: order entry → FILLED → executions
    └── src/
        ├── polyfills.ts            # Global Buffer for the rsocket libraries (imported first)
        ├── App.tsx                 # Shell: header, tabs, REST/Streaming mode toggle
        ├── components/             # Blotter, StreamingBlotter, FilterBuilder,
        │                           #   ColumnSelector, DetailModal/Panel,
        │                           #   ErrorBoundary, …
        ├── services/               # ApiClient, OMSApiService, RSocketStreamingService,
        │                           #   Metamodel* services, ConfigService,
        │                           #   AuthService (OIDC sign-in), BlotterStateService, …
        ├── types/                  # Domain, metamodel, and streaming types
        └── theme/agGridTheme.ts    # Shared AG Grid theme
```

## Build Process

The Gradle build orchestrates both the Java and JavaScript builds:

1. **npmInstall** — installs Node dependencies (`frontend/.npmrc` sets `legacy-peer-deps`)
2. **buildReact** — `npm run build`: type check (`tsc --noEmit`) and Vite production build into `frontend/build`
3. **copyReactBuild** — copies `frontend/build` into Spring Boot static resources
4. **processResources / bootJar** — packages everything into an executable JAR

### Gradle Tasks

- `./gradlew build` — builds the entire application (React + Spring Boot)
- `./gradlew bootRun` — runs the application locally
- `./gradlew test` — runs all tests
- `./gradlew npmInstall` / `npmBuild` — frontend-only tasks

### Frontend Tests

```powershell
cd oms-ui/frontend
npm start           # Vite dev server on http://localhost:3000, /api proxied to oms-core on :8090
npm test            # Vitest + React Testing Library, single run (the spec verify and CI command)
npm run test:watch  # watch mode
npm run lint        # ESLint hook rules, on demand (not part of build, test or CI)
node scripts/bundle-size.js   # after npm run build: raw and gzipped size of the main entry bundle
```

The compose stack's Grafana also listens on port 3000; with it running, `npm start` stops with
"Port 3000 is already in use"; stop Grafana, or use `npx vite --port 3001` for a session.

### Browser End-to-End Test (SPEC-0110)

One Playwright test drives the trader's main journey through the real UI and the running stack:
it enters a MARKET BUY in Order Entry, waits for the order to show FILLED (cumQty = quantity) in
the streaming Orders blotter and for its fill in the Executions blotter, within 30 s of submitting.

```powershell
docker compose up -d                       # from the repository root; oms-ui on :8080
cd oms-ui/frontend
npx playwright install chromium            # once
npm run e2e
```

- `E2E_BASE_URL` (default `http://localhost:8080`), `E2E_SYMBOL` (`AAPL`), `E2E_ACCOUNT`
  (`ACC-SMOKE`), `E2E_QTY` (`10`) override the target and the order.
- If nothing answers at the base URL the run stops at once with an error naming it.
- A failure names the step that did not complete and keeps a screenshot and `trace.zip` under
  `test-results/` (`npx playwright show-trace <file>`).
- It runs on demand only: not in `npm test`, the spec verify command or CI.

## Configuration

Runtime configuration is served to the SPA by `GET /api/config` and driven by these properties (all overridable via environment variables):

| Property | Env var | Default |
|---|---|---|
| `oms.ui.app-name` | — | `OMS Admin Tool` |
| `oms.api.base-url` | `OMS_API_BASE_URL` | `http://localhost:8090` |
| `oms.streaming.url` | `OMS_STREAMING_URL` | `ws://localhost:7000/trade-blotter/stream` |
| `oms.ui.features.quotes-enabled` | `OMS_UI_QUOTES_ENABLED` | `false` |
| `oms.ui.features.quote-requests-enabled` | `OMS_UI_QUOTE_REQUESTS_ENABLED` | `false` |
| `oms.ui.features.streaming-enabled` | `OMS_UI_STREAMING_ENABLED` | `true` |

Feature flags control tab visibility and the REST/Streaming mode toggle without rebuilding the frontend.

**Order entry (SPEC-0072).** The Order Entry tab sends `OrderCreateCmd`s to oms-core and looks up
instruments and quotes through this backend's Market Data API (`/api/market-data/...`, specified in
`oms-contracts/src/main/openapi/oms-marketdata-api.yml`):

| Property | Env var | Default |
|---|---|---|
| `oms.ui.order-entry.session-id` | `OMS_UI_SESSION_ID` | `OMS-UI` (sent with every order; served in `/api/config`) |
| `oms.ui.market-data.price-service-url` | `PRICE_SERVICE_URL` | `http://localhost:8098` (compose: `http://price-service:8098`) |

The Market Data API is forwarded to `oms-price-service` (SPEC-0079), which holds the market data
key, its request budget and the end-of-day fallback; oms-ui has no provider settings. When the price
service cannot be reached, the API answers 503 and order entry takes a symbol typed by hand. The
backend includes oms-contracts (`settings.gradle`), and the Docker image gets it as the named build context
`oms-contracts` (see the root `docker-compose.yml`).

## Running

### Development (hot reload)

```powershell
# Terminal 1 — React dev server (proxies /api to oms-core)
cd oms-ui/frontend
npm start

# Terminal 2 — Spring Boot shell
cd oms-ui
.\gradlew.bat bootRun
```

### Production build

```powershell
cd oms-ui
.\gradlew.bat clean build
java -jar build/libs/oms-ui-0.0.1-SNAPSHOT.jar
```

### Docker Compose

`oms-ui` is part of the root `docker-compose.yml` stack:

```powershell
docker compose up -d --build oms-ui   # http://localhost:8080
```

The image builds the jar itself (multi-stage `Dockerfile`: Gradle `bootJar` in a JDK stage, then a
JRE runtime stage), so no host-side Gradle run is needed first.

## Integration Points

- **oms-core** (REST, `:8090`): `/api/query/search` (orders), `/api/query/executions/search` (executions), `/api/v1/metamodel/{entity}` (column/filter metadata)
- **oms-streaming-service** (RSocket WebSocket, `:7000`): routes `orders.stream`, `executions.stream` with server-side stream filters; each snapshot read from oms-core, nothing cached (SPEC-0071)
- The user signs in at the identity provider before the UI shows anything (OIDC, SPEC-0097); the session is kept in `sessionStorage`; blotter preferences (filters, visible columns) persist in `localStorage`

## Monitoring

- Application: `http://localhost:8080`
- Actuator: `http://localhost:8080/actuator`
- Prometheus metrics: `http://localhost:8080/actuator/prometheus`

See `docs/ARCHITECTURE.md` for detailed architecture diagrams.
