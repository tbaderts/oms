---
aliases: [ui/oms-admin-ui_spec, ui/order-state-indicator, illustrations/order-state-indicator-spec]
type: Specification
title: "User Interface Specification: OMS Admin Tool"
description: "The React and AG Grid admin tool of the OMS: tabs by role, live and historical blotters for orders and executions, filters and columns, order details with executions and history, the operator tabs Outbox and Dead letters, runtime configuration and frontend services."
tags: [ui, react, ag-grid, blotter, live-streaming, filters, rsocket]
status: stable
updated: "2026-12-28T23:45:32Z"
sources:
  - resource: "repo:oms-ui/src/main/java/org/omslab/ui/controller/ConfigController.java"
  - resource: "repo:oms-ui/frontend/src/App.tsx"
  - resource: "repo:oms-ui/frontend/src/App.entitlements.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/Blotter.tsx"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.tsx"
  - resource: "repo:oms-ui/frontend/src/components/StreamingBlotter.test.tsx"
  - resource: "repo:oms-ui/frontend/src/components/FilterBuilder.tsx"
  - resource: "repo:oms-ui/frontend/src/components/DetailModal.tsx"
  - resource: "repo:oms-ui/frontend/src/components/DetailPanel.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderHistory.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OrderExecutions.tsx"
  - resource: "repo:oms-ui/frontend/src/components/OutboxView.tsx"
  - resource: "repo:oms-ui/frontend/src/components/DeadLetterView.tsx"
  - resource: "repo:oms-ui/frontend/src/services/RSocketStreamingService.ts"
  - resource: "repo:oms-ui/frontend/src/services/rowStore.ts"
  - resource: "repo:oms-ui/frontend/src/services/savedBlotterState.ts"
  - resource: "repo:oms-ui/frontend/src/config/streamedFields.json"
relations:
  specifies:
    - /capabilities/admin-ui.md
    - /capabilities/real-time-streaming.md
    - /capabilities/failure-recovery.md
    - /capabilities/access-control.md
---
# User Interface Specification: OMS Admin Tool

The OMS Admin Tool (`oms-ui`) is the web application in which traders enter and follow orders and
operators look after messages that got stuck. This page describes its screens and how the frontend
gets its data. The new-order form is specified in [Order entry](order-entry.md), and colours, type
and grid theme in the [Design system](design-system.md).

## Architecture

The frontend is a React 19 application in TypeScript, built with Vite, with AG Grid Community 36 for
the tables and SCSS for the styles. A small Spring Boot service serves the built files on port 8080.
The browser talks to the other services directly.

```mermaid
flowchart LR
    B[Browser: React app]
    U[oms-ui service]
    K[Keycloak]
    C[oms-core]
    S[oms-streaming-service]
    P[oms-price-service]
    B -->|files, /api/config, /api/market-data| U
    B -->|sign-in, OIDC with PKCE| K
    B -->|query, command and metamodel APIs| C
    B -->|RSocket over WebSocket| S
    U -->|quotes, instruments| P
```

oms-core allows the browser's origin through its own CORS setting (`cors.allowed-origins`).

### Server endpoints

The `oms-ui` service has these endpoints. `/` and any other path of one segment without a dot return
`index.html`.

| Endpoint | Purpose | Class |
|---|---|---|
| `GET /api/config` | Runtime configuration of the frontend | `ConfigController` |
| `GET /api/health` | Health answer for the frontend's host | `HealthController` |
| `/api/market-data/**` | Instrument search and quotes, forwarded to the [price service](../architecture/context/price-service.md) | `MarketDataController` |
| `/actuator/health`, `info`, `metrics` | Operations | Spring Boot |

### Runtime configuration

`GET /api/config` tells the frontend where the services are, so one build runs in every environment.

| Field | Default | Environment variable |
|---|---|---|
| `apiBaseUrl` | `http://localhost:8090` | `OMS_API_BASE_URL` |
| `streamingUrl` | `ws://localhost:7000/trade-blotter/stream` | `OMS_STREAMING_URL` |
| `maxStreamingRows` | 2000 | property `oms.ui.max-streaming-rows` |
| `orderEntry.sessionId` | `OMS-UI` | `OMS_UI_SESSION_ID` |
| `auth.authority`, `auth.clientId` | the local Keycloak realm | `OMS_AUTH_AUTHORITY`, `OMS_AUTH_CLIENT_ID` |
| `features.quotesEnabled` | `false` | `OMS_UI_QUOTES_ENABLED` |
| `features.quoteRequestsEnabled` | `false` | `OMS_UI_QUOTE_REQUESTS_ENABLED` |
| `features.streamingEnabled` | `true` | `OMS_UI_STREAMING_ENABLED` |

If the endpoint cannot be reached, `ConfigService` uses built-in defaults with an empty API base URL.
That suits the Vite development server, which runs on port 3000 and proxies `/api` to oms-core.

## UI Components

The sections below follow the application from its frame to the detail dialogs.

### 1. Main Application Shell (`App.tsx`)

The shell shows a header, the tabs and the active view.

- **Header:** the OMSLab logo, the application name, the **Live | History** switch, the user's name
  and **Sign out**. The switch is there only when streaming is enabled, and starts on Live.
- **Footer:** copyright with the current year, and the application name.
- **Tabs:** Orders, Executions, Order Entry, Outbox and Dead letters. Quotes and Quote Requests
  appear when their feature flags are on, but only say "coming soon".

**Tabs by role.** The UI shows only what oms-core lets the signed-in user do. It does not read roles
from the token. It asks `GET /api/query/me`
([Query API](../domain/interfaces/query-api.md#caller-entitlements)) and maps the answer in
`services/entitlements.ts`:

| Tab | Shown when |
|---|---|
| Orders, Executions | always; the query API filters the rows by account |
| Order Entry | `commandTypes` contains `OrderCreateCmd` |
| Outbox, Dead letters | `admin` is true |

In the development realm, `trader-1` gets Order Entry and `ops-1` gets the two operator tabs.

- The UI asks on start and on every sign-in or token renewal. Until the answer arrives, and when the
  call fails, only Orders and Executions are shown.
- When an answer withdraws a feature, its view is closed and a user on it is taken to Orders.
- This is only presentation: oms-core enforces every request.

### Views stay mounted

Each combination of data mode and tab is mounted the first time it is shown and stays mounted while
hidden. Switching tabs therefore keeps the rows, and does not subscribe again or reload a snapshot.

- A hidden Live blotter keeps receiving events and catches up when it is shown.
- A hidden History blotter keeps its page and does not refresh.
- The operator tabs keep their filter, page and open detail.

### 2. Blotter Component (`Blotter.tsx`)

The blotter is the table of orders or executions. `Blotter.tsx` is the History version and
`StreamingBlotter.tsx` the Live version; `OrderBlotter`, `ExecutionBlotter` and their streaming
counterparts configure them. Both share these properties:

- **Columns come from the metamodel** that oms-core publishes (`/api/v1/metamodel/{entity}`). It
  gives the fields, types, enum values, default columns and allowed filter operations. There is no
  built-in fallback.
- **No column filters in the grid.** AG Grid Community filters only the rows a grid holds. The
  [Filter Builder](#3-filter-builder-filterbuildertsx) is the only filter, and the backend applies it.
- **Primary key pinned:** `execId` for executions, `id` for orders when that column is shown.
- **Details:** a double click or Enter on a row opens them.
- **Column widths** fit the grid's width, with a minimum of 110 px at first and 80 px when the grid
  is resized or its columns change. **Auto-Size** fits them to their contents.

### Row identity and executions columns

Rows are identified by their business key (`rowIdOf` in `services/rowId.ts`), in both modes and in
every list. An order's key is `orderId`. An execution's key is `orderId` with `execId`, because a
venue's `execId` is unique per order only.

The executions blotter shows these columns by default: `execId`, `orderId`, `symbol`, `execType`,
`lastQty`, `lastPx`, `lastMkt`, `cumQty`, `leavesQty`, `avgPx`, `transactTime`. `securityId` and
`status` (applied or reversed) can be added. Fields the OMS does not fill are not offered; the list is
`MetamodelService.EXECUTION_FIELDS` in oms-core. What the fields mean is in
[Execution](../domain/model/execution.md).

A saved column that is no longer offered is skipped, and the others are shown.

### 3. Filter Builder (`FilterBuilder.tsx`)

The Filter Builder is a dialog in which the user adds rules of field, operator and value. All rules
apply together, also two rules on the same field. The metamodel says which fields can be filtered.
The operators depend on the field's type; **one of** also needs `in` in the field's operations:

| Type | Operators |
|---|---|
| Text | equals, contains |
| Number | equals, greater, greater or equal, less, less or equal, between |
| Date | the same as number, and **Today** |
| Enum | equals, one of (a checkbox per value) |
| Boolean | equals |

- **Between** needs only one bound; the range is then open on the other side.
- **Dates** are entered in local time and sent as instants. A bound that the user did not change
  keeps its instant, also in the repeated hour when daylight saving time ends.
- **One of** with nothing ticked is left out when the filter is applied.
- **A refused filter:** when the stream refuses a filter, the blotter shows the reason, and the user
  changes the filter to continue.

In History the rules become query parameters of the [Query API](../domain/interfaces/query-api.md),
in Live the filter of the stream subscription. The [Query engine](../framework/query-engine.md)
describes how oms-core applies them.

#### Today filter

**Today** means the browser's current calendar day, from local midnight to the next. It is stored as
the relative operator `__today` and turned into instants each time a filter is sent
(`services/dateFilter.ts`). A saved Today therefore means the new day when it is opened tomorrow.

A Live blotter that is left open over midnight keeps the day it subscribed with, until it subscribes
again.

### 4. Column Selector (`ColumnSelector.tsx`)

The Column Selector is a dialog that lists every field with its type and a checkbox. It has buttons
for all, none and the default columns. A newly ticked column is added at the end. In Live mode it
offers only the fields the stream carries.

### 5. Sign-in Gate (`AuthGate` in `App.tsx`)

The UI shows nothing until the user is signed in. `AuthService` uses the authorization code flow
with PKCE against the identity provider named in `/api/config`.

- A browser without a session goes to the sign-in page and returns to the page it started on.
- Tokens are kept in the session storage and renewed in the background.
- When oms-core answers 401, the UI starts a new sign-in instead of showing a data error.
- A 403 is shown as an error like any other. Roles and accounts are explained in
  [Access control](../capabilities/access-control.md).

### Blotter Data Modes

The switch in the header changes all blotters between two modes.

| | Live | History |
|---|---|---|
| Source | RSocket stream of the [streaming service](../architecture/context/streaming-service.md) | REST query API of oms-core |
| Rows held | the newest changes, at most `maxStreamingRows` (2000) | one page of 50, 100 (default), 250 or 500 |
| Order | `transactTime`, newest first, sorted in the browser | newest first, sorted by oms-core |
| Refresh | by itself | **Refresh**, or **Auto-refresh** every 30 s |
| Extra actions | Pause, Connect, Include Snapshot | page and page size |

The two blotters of a domain share one saved choice of filters and columns. Only the visible one
saves it, and a blotter that is shown again applies only what changed.

### History mode

A History blotter reads one page at a time, so every order and execution can be reached.

- A click on a column header sorts on the server. Only the first sorted column counts.
- Changing the page size or the filter returns to the first page.
- Auto-refresh reloads the current page every 30 s while the blotter is visible.

### Live mode: rolling window

A Live blotter keeps the most recently changed rows in memory, outside React's state
(`services/rowStore.ts`).

- When the window is full, the row that has gone longest without an update is dropped. A busy order
  stays.
- A row is replaced only by a newer version of itself: an order by `eventId`, an execution by
  `orderVersion`. Late or repeated events change nothing.
- A `LEAVE` event removes a row that no longer matches the filter.
- Changes are collected and given to the grid once per animation frame, as one transaction. Changed
  cells flash.
- The client asks for 256 events, and for 128 more after each 128 it has processed. The server never
  sends an unlimited number.

**Pause** freezes the grid and shows how many updates are waiting. **Resume** applies the latest state
of each row at once. A hidden view behaves as if it were paused.

### Live mode: snapshot and row count

With **Include Snapshot**, a subscription starts with the newest matching rows, at most
`maxStreamingRows`. They are held back until the server marks the end of the snapshot and then shown
in one step. If no end mark comes, a first snapshot is shown after 1 s without a new row. When a blotter subscribes again for the same filter, the old rows stay until then.

The bar below the toolbar reads "Showing N of M". N is the number of rows held. M is the server's count of matching
rows at the snapshot, plus those that came to match since, less those that left. M is an estimate
when the snapshot was cut at the limit or when more than 100,000 rows have been dropped. Without a
snapshot it reads "Showing N".

### Live mode: connection and recovery

All Live blotters and open details share one RSocket connection. Each subscription carries the
user's current token.

- **Connection lost:** the status shows `reconnecting`. The client retries after 3, 6, 12, 24 and
  then every 48 s, and every blotter subscribes again, with a fresh snapshot if **Include Snapshot** is on. A blotter
  whose filter was refused waits for a new filter.
- **One stream ended,** while the connection is up: the blotter shows `not live`, gives the reason and
  retries at the same intervals. The rows stay on screen. **Retry** tries at once.
- **Filter refused:** there is no retry until the user changes the filter.
- **Disconnect** closes the shared connection for all blotters and details, and there is no automatic retry.
  **Connect** opens it again. So does anything that subscribes anew: a changed filter, a Live blotter
  shown for the first time or an opened detail.

How the server side limits and closes streams is described in
[Real-time streaming](../capabilities/real-time-streaming.md).

### Live mode: columns the stream carries

Live mode shows only the fields listed in `src/config/streamedFields.json`. `StreamedFieldsTest` in the
streaming service compares that list with its own data model.

A saved column that is not streamed stays in the saved choice for History mode. In Live a note names
it: "History only: …". Examples are `id`, `txNr` and the SLA timestamps of orders. All default columns
and every column offered for executions are streamed.

### Formatting, Toolbar and Keyboard (SPEC-0059)

`services/fieldFormat.ts` formats numbers (locale `en-US`) and names `execType` codes, for the grids and
the details. `DateTimeService` formats dates.

| Value | Shown as |
|---|---|
| Prices | right-aligned, 2 to 8 decimals: `1,234.50` |
| Quantities and other numbers | right-aligned, only the decimals they have: `1,000`, `10.5` |
| Dates | local time |
| Booleans | Yes, No |
| `execType` | the name of the FIX code, as a badge: `F` is Trade, `H` is Trade Cancel; an unknown code as it is |
| Enums | the metamodel's label, as a badge coloured by meaning. The details do this for side, order type, state, cancel state and time in force only; other enums show their raw value |
| Ids | at least 220 px wide; a narrower cell cuts the start, because ids made close together begin alike |

The toolbar shows the title, the record count, **Filters** with the number of active rules, **Columns**
and **Auto-Size**, then the actions of the mode.

| Key | Where | Action |
|---|---|---|
| F | blotter | open Filters |
| C | blotter | open Columns |
| R | History blotter | refresh |
| P | Live blotter | pause or resume |
| Enter | focused row | open its details |
| Escape | dialog | close |

Shortcuts work in the visible blotter only. They do nothing while the user types in a text field,
holds Ctrl, Meta or Alt, or has a dialog open (`hooks/useKeyboard.ts`).

### Dialogs

Details, filters and columns are modal dialogs built on `useDialog`. Opening one moves the focus into
it, and closing it returns the focus. Dialogs can be stacked: an execution opened from an order lies
over the order, and Escape closes only the topmost. A dialog in a hidden view is hidden with it and
ignores Escape.

### 7. Detail Panel (`DetailPanel.tsx`)

The detail panel shows the fields of one order or execution, in sections that can be collapsed. It shows what the
opened row carries and loads nothing more: opened from a Live blotter, an order has only the streamed fields, so
`txNr` and the SLA timestamps are missing.

| Object | Sections |
|---|---|
| Order | Identification, Instrument, Order Details, Execution, Status, Notices, Timing, Settlement, Derivatives, Other |
| Execution | Execution, Instrument, Order Progress, Identification, Timing, Other |

An execution shows only what the fill itself carries. Nested objects are shown as JSON text. A section
without values is hidden, and fields that belong to no section appear under **Additional Fields**.

**Notices** lists what the OMS recorded about the order, such as an expiry or a refusal
([Order](../domain/model/order.md#notices-spec-0094)). Each has its time, severity, type and text,
oldest first. The order blotters offer a Notices column with the latest text; it cannot be sorted or
filtered.

An order's dialog has three tabs: **Details**, **Executions** and **History**. An execution's dialog
has no tabs.

### 8. Order History (`OrderHistory.tsx`, SPEC-0074)

The History tab shows how the order reached its state, as one timeline with the oldest entry first.
`buildTimeline` in `services/orderHistory.ts` combines two endpoints:

- `GET /api/query/orders/{orderId}/events` gives one entry per change, with version, event, resulting
  state, time, source and user.
- `GET /api/query/orders/{orderId}/commands` gives the commands. An applied command is shown on the
  event it caused. A refused, forbidden or failed command is an entry of its own, with its reason. So
  is an operator's redrive.

Each event lists the changed fields (old and new value). The causing command and the order snapshot
are JSON trees that can be opened and copied.

The history is loaded when the tab is first opened, and again with **Refresh**. It is not live. Orders
that have been moved to the archive are not listed in the blotters
([Retention and archive](../capabilities/retention-and-archive.md)).

### Executions tab (`OrderExecutions.tsx`, SPEC-0125)

The Executions tab lists the fills of an order, newest first.

- **Which fills:** a root order shows the fills of its whole tree (`rootOrderId`), a child order only
  its own (`orderId`).
- **How many:** the newest 500. A note says when there are more; the tab has no pages.
- **Columns** are fixed: Exec ID, Order ID, Symbol, Exec Type, Last Qty, Last Px, Cum Qty, Leaves Qty,
  Avg Px, Last Mkt and Transact Time. This grid holds all its rows, so it does have column filters.
- **Opening:** a click or Enter on a row opens the execution over the order.
- **Live:** new fills appear by themselves. A bust or correction changes only Cum Qty, Leaves Qty and Avg Px of its
  row, because the tab has no status column. The tab first
  subscribes and then loads, so no fill is missed between the two. After a reconnect it loads again.

### Live details

An open dialog follows its object in both data modes. `useLiveObject` subscribes to the one order or
execution and replaces the streamed fields; the other fields keep their loaded values. Older events
are ignored.

If no blotter has opened the connection, the dialog opens it. When the stream is not available, the
dialog keeps its data and shows no error. It subscribes again only after the connection was lost and is back: when
just its own stream ends, it stops following until it is opened again. An execution keeps the `execType` it was
loaded with; its `status`, under **Additional Fields**, shows a bust or correction.

### 9. Operations: Outbox and Dead letters

Two tabs help an operator find messages that did not arrive. They need the role `oms-ops`. What the
states mean and what to do is in [Failure recovery](../capabilities/failure-recovery.md).

**Outbox** (`OutboxView.tsx`):

- Tiles show the number of pending, stuck and held messages and the age of the oldest.
- A table of 50 per page can be limited to one state. It shows topic, key, order, type, attempts,
  creation time and last error.
- The detail shows the fields and the payload as a JSON tree. A pointer message has no payload: the
  detail names the order, execution and version from which its record is built.

**Dead letters** (`DeadLetterView.tsx`):

- The dead-letter topics are listed with their record counts.
- The latest 50 records of the chosen topic show time, key, original position and exception.
- The detail shows the failure, the value (a JSON tree for Avro, else text or hex) and every header.
- When Kafka is not reachable, the tab shows oms-core's message and **Retry**.

### Redrive from the operator tabs

**Redrive** sends a message again after the cause has been fixed. Both tabs use the shared component
`RedriveAction.tsx`, which asks for confirmation and then calls the command API once.

| Tab | Offered for | Effect |
|---|---|---|
| Outbox | stuck messages | the message and those held behind it are published |
| Dead letters | records of `commands.oms-core.DLT` | the record is written back to its topic; it also stays on the dead-letter topic |

A refusal shows the reason in the detail, and nothing changes.

## Frontend services

The components reach the backend only through the classes in `oms-ui/frontend/src/services`.

| Service | Responsibility |
|---|---|
| `ConfigService` | loads `/api/config`, with defaults |
| `AuthService` | sign-in, token renewal, sign-out |
| `ApiClient` | HTTP with the bearer token, a 30 s timeout and a new sign-in on 401; it does not retry |
| `OMSApiService` | the query, command and operator endpoints of oms-core |
| `MarketDataService` | instrument search and quotes through the oms-ui service |
| `MetamodelService` | loads the metamodel once per entity and keeps it until the page is reloaded |
| `ColumnConfigService` | turns metamodel fields into AG Grid columns |
| `RSocketStreamingService` | the shared stream connection and its subscriptions |
| `BlotterStateService` | the saved filters, columns, sort and paging of each domain |

### Endpoints the UI calls

`OMSApiService` calls these endpoints of oms-core. Their parameters are described in the
[Query API](../domain/interfaces/query-api.md) and the [Command API](../domain/interfaces/command-api.md).

| Purpose | Endpoint |
|---|---|
| Orders, executions | `GET /api/query/search`, `GET /api/query/executions/search` |
| Order history | `GET /api/query/orders/{orderId}/events`, `…/commands` |
| Entitlements | `GET /api/query/me` |
| Which symbols are tradable | `GET /api/query/instruments` |
| Create an order | `POST /api/command/execute` |
| Outbox | `GET /api/query/admin/outbox/summary`, `…/messages`, `…/messages/{id}` |
| Dead letters | `GET /api/query/admin/dead-letters`, `…/{topic}/records` |
| Redrive | `POST /api/command/admin/outbox/messages/{id}/redrive`, `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive` |

### 5. State Persistence Flow

A History blotter saves its filters, columns, sort and paging whenever they change, a Live blotter only filters and
columns. Both read them when they are opened. `BlotterStateService` keeps them in memory and in the browser's local storage, under
`oms.blotter.state.Order` and `oms.blotter.state.Execution`.

```json
{ "filters": {},
  "filterRules": [{ "field": "price", "operation": "__between", "value": "30", "value2": "50" }],
  "visibleColumns": ["orderId"], "sortModel": [], "pageSize": 100, "currentPage": 1 }
```

- `filterRules` holds the filter. `filters` is an older form that is still read; it is written empty,
  so that an older version of the UI opens without a filter.
- If one rule cannot be read, the whole filter is dropped, because the remaining rules would show rows
  that the user had filtered out.
- Columns, sort and paging are each kept if they can be read (`services/savedBlotterState.ts`).

## Layout

The page has a fixed frame, and the grid takes the remaining space.

| Element | Size |
|---|---|
| Header | 56 px |
| Footer | 28 px |
| Grid header, grid row | 36 px, 30 px |
| Smallest column | 110 px at first, 80 px after a resize; id columns 220 px |

## Streaming load harness

`/?loadHarness&domain=Order&rate=2000&duration=60&keys=10000&maxRows=2000` opens a Live blotter that is
fed with synthetic events (`src/loadHarness/`). It measures the delay from event to grid, frame times,
long tasks and memory, and judges them against fixed budgets. The result is on the page and in
`window.__omsLoadResult`.

Run it against the production build, in Chrome and in a foreground window, because Chrome slows down
hidden windows. It needs a sign-in, and oms-core for the metamodel.

## Known gaps

- Orders can be created but not cancelled, replaced or placed from the UI.
- Quotes and Quote Requests are placeholders ([Quotes](../capabilities/quotes.md)).
- After a change of the page size on the first page, auto-refresh keeps loading the old size until the
  filter, sort or page changes, or auto-refresh is switched off and on.
- The history of an archived order cannot be opened.

## Related

- [Admin UI capability](../capabilities/admin-ui.md) — what the tool is for and its requirements
- [oms-ui container](../architecture/context/oms-ui.md) — its place in the architecture
- [Testing](../delivery/testing.md#browser-end-to-end-test) — unit tests and the browser end-to-end test
