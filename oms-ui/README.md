# oms-ui

**The OMS Admin Tool.** A React 19 single-page app with live blotters for orders and executions,
order entry, and operator views of the outbox and dead letters. A thin Spring Boot server delivers
it.

| | |
| --- | --- |
| HTTP port | `8080` |
| Frontend | React 19, TypeScript (strict), Vite 6, AG Grid Community 36, oidc-client-ts, rsocket-js, SCSS |
| Backend | Java 25, Spring Boot 4.1 (Spring MVC, Actuator); Gradle builds both through the node-gradle plugin |
| Talks to | oms-core (REST), oms-streaming-service (RSocket), Keycloak (sign-in), oms-price-service (via its server) |
| Package | `org.omslab.ui`; the app is in `frontend/` |

## Purpose

oms-ui is where people see and work the order book:

- **Traders** watch orders and fills change live, open an order's detail and history, and enter
  new orders.
- **Operations** (role `oms-ops`) see what is staged in the outbox or parked as a dead letter, and
  redrive it.

The UI hard-codes no columns or filters. It builds them from oms-core's metamodel, so a field added
to the backend appears in the blotter without a UI change.

## Architecture

![oms-ui architecture](docs/images/oms-ui-architecture.svg)

- **The browser does the work.** It calls oms-core (REST) and oms-streaming-service (RSocket over
  WebSocket) directly, with a bearer token on every call. It reads their URLs and the feature flags
  from `GET /api/config` at start-up, so one build runs anywhere.
- **The server is a thin shell.** It serves the built app and forwards SPA routes to `index.html`.
  - `ConfigController` serves `/api/config`.
  - The Market Data API (`/api/market-data/**`) is forwarded to oms-price-service, so the browser
    never calls the price service. If the price service cannot be reached, the API answers 503 and
    order entry falls back to a symbol typed by hand.
- **Two data modes** share one filter and column state:

  | | Streaming (default) | REST |
  | --- | --- | --- |
  | Component | `StreamingBlotter` | `Blotter` |
  | Source | oms-streaming-service `orders.stream`, `executions.stream` | oms-core `/api/query/search`, `/api/query/executions/search` |
  | Rows | Snapshot, then live changes; changed rows flash | Server-side paging and sorting |
  | Filters | Sent as a `StreamFilter` (`EQ`, `LIKE`, `GT`… with AND/OR) | Query parameters (`field__op=value`) |
  | Refresh | Live | Manual, or every 30 s |

- **Columns come from the metamodel.** `MetamodelService` reads `/api/v1/metamodel/{entity}`.
  `MetamodelCacheService` keeps it for 5 minutes, and `ColumnConfigService` turns it into AG Grid
  column definitions: headers, filters, widths and enum cells.
- **State.**
  - `AuthService` signs the user in with the OIDC authorization-code flow and PKCE, and keeps the
    session in `sessionStorage`.
  - `BlotterStateService` keeps each blotter's filters, columns, sort and page in `localStorage`.
- **Resilience.**
  - An `ErrorBoundary` wraps the app.
  - The RSocket client reconnects with capped exponential backoff and shows the connection state.
  - A blotter whose stream ends, for example because the client fell behind, keeps its rows, marked as
    not live, and subscribes again by itself.

## Core features

- **Live blotters** for orders and executions. They have filter builders, column selection and
  per-user saved layouts.
- **Order detail.** A panel shows every field, the order's event and command history, and the raw
  JSON.
- **Order entry.**
  - Searches instruments and shows a quote.
  - Sends an `OrderCreateCmd` under the session `OMS_UI_SESSION_ID`, then shows the order in the
    blotter.
- **Operator views.** The Outbox and Dead letters tabs, with redrive. They need role `oms-ops`.
- **Tabs by entitlement.** Order Entry, Outbox and Dead letters are shown only when oms-core's
  `GET /api/query/me` says the user may use them; oms-ui reads no roles from the token.
- **Feature flags.**
  - The Quotes and Quote Requests tabs (placeholders) and the streaming mode switch on and off
    through `/api/config`, without a rebuild.

## Run

The whole stack, from the repository root:

```bash
./gradlew bootJarAll                      # first: the other services' images copy their jars
docker compose up -d --build              # oms-ui on http://localhost:8080
docker compose up -d --build oms-ui       # rebuild only the UI
```

Sign in as `trader-1` / `trader-1`, or as `ops-1` / `ops-1` for the operator tabs. The image builds
the jar itself (a multi-stage `Dockerfile`), and gets oms-contracts as the named build context
`oms-contracts`.

**Development with hot reload:**

```bash
cd oms-ui/frontend
npm install
npm start             # Vite dev server on http://localhost:3000, /api proxied to oms-core on :8090
```

The compose stack's Grafana also uses port 3000, so `npm start` fails while Grafana runs. Either
stop Grafana, or run `npx vite --port 3001` instead.

**Build and test:**

| Command | What it does |
| --- | --- |
| `./gradlew build` | npm install, type check and Vite build, copied into the Spring Boot jar, plus every test |
| `./gradlew bootRun` | Runs the packaged app on `:8080` |
| `npm test` (in `frontend/`) | Vitest and React Testing Library, single run (what CI and spec verify run) |
| `npm run lint` | ESLint hook rules, also run by CI and oms-ui's `spec verify`: an error fails it, warnings do not |
| `node scripts/bundle-size.js` | After `npm run build`: raw and gzipped size of the main bundle |

**Browser end-to-end test.** One Playwright test drives a trader's main journey through the
running stack:

1. enter a MARKET BUY in Order Entry;
2. see the order reach FILLED in the streaming Orders blotter;
3. see its fill in the Executions blotter, all within 30 s.

```bash
./gradlew bootJarAll                 # from the repository root: the images copy the jars
docker compose up -d --build
cd oms-ui/frontend
npx playwright install chromium      # once
npm run e2e
```

- **Overrides:** `E2E_BASE_URL` (default `http://localhost:8080`), `E2E_SYMBOL` (`AAPL`),
  `E2E_ACCOUNT` (`ACC-SMOKE`) and `E2E_QTY` (`10`).
- **On failure:** the test names the step that did not complete, and keeps a screenshot and
  `trace.zip` under `test-results/`.
- **When it runs:** on demand only. It is not part of `npm test` or CI.

## Configuration

The server serves these settings to the app through `GET /api/config`. Every one can be overridden
by an environment variable:

| Property | Env var | Default |
| --- | --- | --- |
| `oms.ui.app-name` | — | `OMS Admin Tool` |
| `oms.api.base-url` | `OMS_API_BASE_URL` | `http://localhost:8090` |
| `oms.streaming.url` | `OMS_STREAMING_URL` | `ws://localhost:7000/trade-blotter/stream` |
| `oms.ui.auth.authority` | `OMS_AUTH_AUTHORITY` | `http://localhost:8180/realms/oms` |
| `oms.ui.auth.client-id` | `OMS_AUTH_CLIENT_ID` | `oms-ui` |
| `oms.ui.order-entry.session-id` | `OMS_UI_SESSION_ID` | `OMS-UI` |
| `oms.ui.market-data.price-service-url` | `PRICE_SERVICE_URL` | `http://localhost:8098` (compose: `http://price-service:8098`) |
| `oms.ui.features.streaming-enabled` | `OMS_UI_STREAMING_ENABLED` | `true` |
| `oms.ui.features.quotes-enabled` | `OMS_UI_QUOTES_ENABLED` | `false` |
| `oms.ui.features.quote-requests-enabled` | `OMS_UI_QUOTE_REQUESTS_ENABLED` | `false` |

The URLs the browser uses must be reachable from the host: published ports, not in-network names.
Only `PRICE_SERVICE_URL` is called server to server.

## Further reading

- [oms-ui in the system context](../oms-knowledge-base/architecture/context/oms-ui.md)
- [UI specifications and design system](../oms-knowledge-base/ui/index.md)
- [Streaming filters](../oms-streaming-service/README.md#filters)
