---
aliases: [ui/oms-admin-ui_spec]
type: Specification
title: "User Interface Specification: OMS Admin Tool"
description: "React and AG Grid admin tool for viewing and managing orders, executions, quotes and quote requests."
tags: [ui, react, ag-grid]
status: draft
updated: "2026-12-28T17:21:13Z"
---
# User Interface Specification: OMS Admin Tool

## Overview

The OMS Admin Tool provides a web-based user interface for viewing and managing domain objects such as Orders, Quote Requests, Quotes, and Executions. The UI is built using **React 19** with **TypeScript** and leverages **AG Grid Community Edition** (v36) for advanced table rendering. The application is served by a **Spring Boot 4** microservice (Java 25) that provides static content hosting and a configuration API.

The UI connects to the Order Management System (OMS) backend via a REST API for querying domain objects and fetches metadata from the backend MetaModel service to dynamically configure table columns and filters.

## Architecture Components

### 1. Spring Boot Wrapper

The React application is packaged and served by a Spring Boot microservice (`oms-ui`):

- **Purpose**: Provides a production-ready deployment container for the React SPA
- **Technology**: Spring Boot 4.1 with Java 25
- **Key Components**:
  - `OmsUiApplication.java`: Main Spring Boot application entry point
  - `WebConfig.java`: Configures SPA routing support and CORS for development
  - `ConfigController.java`: Provides runtime configuration to the React frontend
  - `HealthController.java`: Health check endpoints for monitoring

**Configuration Endpoint** (`/api/config`):

```json
{
  "appName": "OMS Admin Tool",
  "apiBaseUrl": "http://localhost:9001",
  "maxStreamingRows": 2000
}
```

This allows the React app to dynamically discover the OMS backend URL based on the deployment environment (local, Kubernetes, etc.). `maxStreamingRows` (default 2000, configurable server-side via `oms.ui.max-streaming-rows`) bounds the streaming blotter's rolling window — see [Blotter Data Modes](#blotter-data-modes).

### 2. Frontend React Application

Built with modern React patterns using functional components and hooks:

- **React 19**: functional components and hooks, built with Vite (SPEC-0110)
- **TypeScript**: Type-safe component and service development
- **AG Grid Community**: High-performance data grid with filtering, sorting, and virtual scrolling
- **React Router**: Not currently used (single-page with tab navigation)
- **SCSS**: Component-scoped styling

### 3. Backend Integration Services

**MetaModel Service Integration**:

- Fetches entity metadata from OMS backend (`/api/v1/metamodel`)
- Provides field definitions, types, constraints, and display options
- Supports both synchronous (cached) and asynchronous (backend) data fetching
- Falls back to hardcoded metamodel if backend is unavailable

**Query API Integration**:

- Calls oms-core's contracted query API (`/api/query/search` for orders, `/api/query/executions/search`
  for executions, SPEC-0070)
- Supports dynamic filtering with multiple operators
- Server-side pagination and sorting
- Filter operators: equals, `like` (contains), `gt`, `gte`, `lt`, `lte` and `between`; which ones a field has depends on
  its type (see [Query Engine](../framework/query-engine.md))

## Key Features

- **Blotter Display**: Tabular view (blotter) for Orders, Quote Requests, Quotes, and Executions
- **Dynamic Filtering**: Filters (the Filter Builder, toolbar button or F) is the only filter, and
  the backend applies it: the Query API in History, the stream subscription in Live (SPEC-0132).
  - The History and Live blotter columns have **no AG Grid column filters**, no filter icon and no
    column menu filter. AG Grid Community filters only the rows a grid holds, so in Live it hid rows
    without asking the stream for the matching ones. In History it overwrote the Filter Builder's filters.
  - **Today** on a date field (for example Transact Time) needs no value. It is the browser's local
    calendar day, the zone times are shown in: `field__gte=<today 00:00 local>&field__lt=<tomorrow
    00:00 local>` in History, and `GTE`/`LT` in Live (`services/dateFilter.ts`). A daylight saving
    day is 23 or 25 hours long.
  - Today stays relative in the blotter state and the saved filters (operation `__today`). Its
    bounds are worked out each time filters are sent, in `OMSApiService.buildQueryParams` and
    `RSocketStreamingService.convertToStreamFilter`. So a saved Today restored on a later day means
    that day, and every History load or Live (re)subscribe takes the current day.
  - A Live blotter left open over midnight keeps the day it subscribed with until it subscribes
    again: a filter change, a reconnect or the Include Snapshot toggle. Switching back from History
    with unchanged filters does not resubscribe (SPEC-0056), so it does not move to the new day either.
  - The order detail's Fills grid keeps its client-side column filters: it holds every fill of
    its order.
- **Metamodel-driven Table**: Table columns generated from backend metamodel with automatic type handling
- **Configurable Columns**: Users can select which attributes to display with state persistence
- **State Persistence**: Filter, column, and sort preferences saved per domain object type
- **Paging and Sorting**: Server-side pagination with configurable page sizes (default 100)
- **Auto-refresh**: Optional automatic data refresh with configurable intervals
- **REST Integration**: All data fetched via REST calls with dynamic query generation
- **OAuth Token Support**: Users can configure OAuth bearer tokens for authenticated requests
- **Complex Field Support**: Expandable detail panels for nested objects (parties, accounts)

## UI Components

### 1. Main Application Shell (`App.tsx`)

The main application component provides:

- **Header**: OMSLab logo, application title (dynamically configured), and OAuth authorization button
- **Tab Navigation**: Orders, Executions, **Order Entry** for placing a new order ([Order Entry](order-entry.md), SPEC-0072), the operator tabs Outbox and Dead letters, and Quotes and Quote Requests when their flags are on. Only the tabs oms-core says the user is entitled to are shown (see Tabs by role)
- **Feature Flags**: tab visibility and the streaming mode come from `GET /api/config`, so no rebuild is needed
- **Signed-in User**: the user's name and a Sign out button (SPEC-0097)
- **Footer**: Copyright with the current year and the app name (see Visual design)

**Tab Configuration**:

The flags are the oms-ui server's `oms.ui.features.*` properties: `quotes-enabled`,
`quote-requests-enabled` and `streaming-enabled`, overridden by `OMS_UI_QUOTES_ENABLED`,
`OMS_UI_QUOTE_REQUESTS_ENABLED` and `OMS_UI_STREAMING_ENABLED`. `ConfigService` reads them from
`/api/config` and falls back to `DEFAULT_FEATURE_FLAGS` (quotes off, quote requests off, streaming
on). The Quotes and Quote Requests tabs are placeholders.

**Tabs by role (SPEC-0129, SPEC-0130).** oms-ui shows only the features oms-core says the
signed-in user is entitled to, so a user is never offered what oms-core would refuse with `403`.
oms-ui reads no roles from the token: it asks oms-core, `GET /api/query/me`
([Query API](../domain/interfaces/query-api.md#caller-entitlements)), and maps the answer:

| Tab | Shown when `/api/query/me` answers |
|---|---|
| Orders, Executions | always: the query API filters the rows by account (SPEC-0097) |
| Order Entry | `commandTypes` contains `OrderCreateCmd` |
| Outbox, Dead letters | `admin` is true |

With the dev realm, `trader-1` (`oms-client`, `oms-trader`) sees Orders, Executions and Order
Entry, and `ops-1` (`oms-ops`) sees Orders, Executions, Outbox and Dead letters.
- **When it asks.** `App.tsx` fetches the entitlements (`OMSApiService.getMyEntitlements()`) on
  start and on every user change (sign-in, token renewal). Until the answer arrives only Orders and
  Executions are shown; a late answer to an earlier request is dropped.
- **Failure means deny.** If the call fails (an error status, no answer), oms-ui logs a warning and
  shows Orders and Executions only, with no blocking error. The next user change asks again.
- **Withdrawn features.** When a new answer withdraws a feature, its view is closed, so it stops
  loading, and a user on its tab is taken to Orders.
- **Only the UI.** The mapping lives in `services/entitlements.ts` (`isEntitled`); the rules
  themselves stay in oms-core, which still enforces every request.

### 2. Blotter Component (`Blotter.tsx`)

The core data grid component with the following features:

**State Management**:

- `data`: Current page of domain objects
- `loading`: Loading indicator state
- `error`: Error message display
- `totalCount`: Total records available (for pagination)
- `currentPage`: Current page number (1-based)
- `pageSize`: Records per page (default 100)
- `filters`: Active filter conditions
- `sortModel`: Active sort configuration
- `visibleColumns`: Currently displayed columns

**Grid Configuration**:

- AG Grid with server-side data model
- Custom cell renderers for different data types (date, number, boolean, enum, object)
- Automatic column sizing with min/max width constraints
- Pinned columns for key fields (id, clOrdId)
- No column filters: Filters (Filter Builder) is sent to the backend query API (SPEC-0132)
- Sort synchronization with backend query API

**Event Handlers**:

- `onGridReady`: Initializes grid API reference
- `onSortChanged`: Updates sort model for backend queries
- `onRowDataUpdated`: Debug logging for data updates

### 3. Filter Builder (`FilterBuilder.tsx`)

Advanced filter UI for constructing complex queries:

- **Rule-based Filtering**: Add/remove multiple filter rules. Each rule is on its own, and all of them apply, also two on
  one field with the same operator (SPEC-0171)
- **Field Selection**: Dropdown of all filterable fields
- **Operator Selection**: Dynamic operators based on field type
- **Value Inputs**: Type-appropriate input controls (text, number, date, enum)
- **One of** (SPEC-0175): for enum fields, a checkbox for each value; the rows with one of the ticked values are shown.
  With nothing ticked, Apply leaves the rule out. It is offered only if the metamodel names `in` among the field's
  operations, because an oms-core that does not know it would show every row
- **Range Support**: Special handling for `between` operator with two value inputs. One of the two is enough
  (SPEC-0170): the range is then open on the other side
- **Date Handling**: Automatic UTC/local time conversion for date filters. A reopened rule shows the local time of its
  instant. A bound that is not changed keeps its instant, also in the hour that comes twice when daylight saving time
  ends (SPEC-0171)
- **Today** (date fields only, SPEC-0132): no value input; the rule counts as active and is saved as
  `__today`, resolved to the local day's midnights when the filters are sent (see Dynamic Filtering)
- **Apply/Clear Actions**: Apply filters to grid or clear all filters. When the live stream refuses a filter, the
  blotter shows the reason, and the next filter applied starts afresh (SPEC-0170)

**Filter Rule Structure**:

```typescript
interface FilterRule {
  id: string;
  field: string;      // Field name from metamodel
  operator: string;   // '', '__like', '__gt', '__gte', '__lt', '__lte', '__between', '__today'
  value: any;         // Primary value
  value2?: any;       // Secondary value for range operators
  opened?: { value?: string; value2?: string }; // The instants a date rule was opened with
}
```

### 4. Column Selector (`ColumnSelector.tsx`)

Column visibility and ordering management:

- **Checkbox List**: All available fields with selection state
- **Field Type Indicators**: Shows field type (string, number, date, etc.)
- **Complex Object Badges**: Special indicators for nested objects
- **Bulk Actions**: Select All, Select None, Default Columns buttons
- **Apply/Cancel**: Apply column changes or cancel without saving

### 5. Sign-in Gate (`AuthGate` in `App.tsx`)

The UI shows nothing until the user is signed in (SPEC-0097):

- **Sign-in**: the settings (`authority`, `clientId`, `scope`) come from `/api/config`; a browser
  without a session goes to the identity provider's sign-in (authorization code with PKCE) and comes
  back to the page it started on.
- **Header**: the signed-in user's name and a **Sign out** button. There is no paste-a-token dialog
  any more.
- **Expired session**: when oms-core answers 401, the UI starts a new sign-in instead of showing
  data errors.
- **Roles** (SPEC-0098): what the user may do follows the roles in its token. `trader-1` holds
  `oms-client` and `oms-trader` (order entry); the Outbox and Dead letters tabs need `oms-ops`
  (dev user `ops-1`). The UI shows only the tabs oms-core says those roles allow (SPEC-0130, see Tabs by role
  in §1). A request oms-core still refuses answers `403` (`urn:oms:error:forbidden`), shown as any
  other error.

### 6. Specialized Blotters

Domain-specific blotter components that configure the base `Blotter` component:

- `OrderBlotter.tsx`: Orders view with default page size 100
- Quote and quote-request views: not built (quotes exist as Avro schemas only, see [Quotes](../capabilities/quotes.md))
- `ExecutionBlotter.tsx`: Executions view

**Row identity (SPEC-0041).** Rows are keyed by their business key, never by the database `id`.
The same `rowIdOf` (`services/rowId.ts`) is used for the AG Grid row id in REST and streaming mode,
and for the streaming blotter's row map:

- Orders: `orderId`.
- Executions: `orderId` + `execId`. A venue's `execId` is unique per order only, so two orders' fills
  with the same `execId` are two rows, and every fill of one order is its own row.

**Executions columns.** The Execution metamodel (`/api/v1/metamodel/Execution`) has
`primaryKey: execId`, which is pinned. Since SPEC-0068 it offers only the execution report fields
the OMS records, in FIX reading order:
`execId` (17), `orderId` (37), `execType` (150), `lastQty` (32), `lastPx` (31), `lastMkt` (30),
`leavesQty` (151), `cumQty` (14), `avgPx` (6), `transactTime` (60), plus the OMS's own `status`
(applied or reversed). These are the column chooser and filter options in both modes.

Its default columns are
`execId, orderId, symbol, execType, lastQty, lastPx, lastMkt, cumQty, leavesQty, avgPx, transactTime`
(`symbol` since SPEC-0069). Each of these is filled on the REST feed (the execution search,
`/api/query/executions/search`, SPEC-0070) and on the streaming `ExecutionDto`, so no default column
is empty.
- **Not offered:** `dayOrderQty`, `dayCumQty`, `dayAvgPx`, `secondaryExecID`, `creationDate`,
  `execRefId` and `lastCapacity`, which the OMS never fills, and the internal `bustedAtVersion`,
  `orderVersion`, `rootOrderId` and surrogate `id`. They stay on the entity, in the database and in
  the APIs; only the blotter stops offering them. A ticket that fills one adds it back to
  `MetamodelService.EXECUTION_FIELDS` (SPEC-0030 for `execRefId`).
- A saved column layout that names a field no longer offered skips it and shows the rest.
- `status` is not streamed, so Live mode lists it as "History only".
- `execID` and `executionId` no longer exist.
- `avgPx` is the order's volume-weighted average price as of the fill (see
  [Execution](../domain/model/execution.md)).

### Blotter Data Modes

The header's mode toggle switches every blotter between two data modes (SPEC-0054). Since SPEC-0059
the toggle reads **Live** (streaming, the default) and **History** (REST paging); the internal mode
names and saved blotter state are unchanged.

**Live (streaming) mode.** The blotter subscribes over RSocket and keeps a **rolling window**
of the most recent objects in memory:

- The window size is `maxStreamingRows` from `/api/config` (default **2000**; server-side property
  `oms.ui.max-streaming-rows`). Missing, non-numeric or non-positive values fall back to the
  default.
- When the window is full, the row that has gone **longest without an update** is evicted
  (SPEC-0057; before, the first to arrive). An update moves a row to the newest end, so a busy order
  that keeps getting fills stays. The toolbar record count never exceeds the limit.
- When a blotter subscribes again for the same filter and snapshot option, its rows stay until the new snapshot is in
  (SPEC-0174). Then the window and the counters are the new subscription's.
- **Rows are sorted by `transactTime`, newest on top,** for orders and executions, including rows
  that arrive or change later. It is the grid's initial sort, so clicking a header sorts otherwise.
  When Transact Time is not a chosen column, a hidden one carries the sort. Times compare as
  instants; rows without one go to the bottom (`sortNewestFirst` in `theme/gridOptions.ts`).
- **A dropped connection is re-established on its own.**
  - `RSocketStreamingService` watches the RSocket connection status. When the connection closes
    or fails without Disconnect (a server restart, a network drop, missed keep-alives), it shows
    `reconnecting` and retries with backoff: 3, 6, 12, 24, then every 48 s, without a limit.
  - When it is back, every blotter whose stream died re-subscribes, with a fresh snapshot.
  - Disconnect stays disconnected until Connect. Concurrent connects share one connection.
  - Before, the status kept showing `connected` over a dead stream, and nothing reconnected.
- **A stream that ends is subscribed again on its own (SPEC-0174),** while the connection is up: after an error, such as
  a blotter that was too slow or an oms-core that did not answer, and when the server completes it.
  - It waits 3, 6, 12, 24, then every 48 s (`services/backoff.ts`, as the connection does), and from 3 s again once a
    subscription has delivered its snapshot. Without a snapshot, its first event or 3 s without an error count.
  - Until then the status reads `not live`, and a note says "These rows are not live: <reason>. Trying again." The rows
    stay on screen and are replaced in one step by the new snapshot, also when a try fails halfway.
  - **Retry**, in the note, subscribes this blotter at once and leaves the shared connection alone. While the connection
    is down there is **Connect** instead, which opens it for every blotter.
  - A filter that the server refuses is not tried again. The note gives the reason and "Change the filter to continue."
  - Disconnect, another filter and leaving the page cancel the next try. A blotter has one stream at most.
  - The order detail dialog does not do this; it keeps the data it has.
- **A row never goes back (SPEC-0173).** The blotter replaces a row only by a newer version of it, whether it comes live, in
  the snapshot or late: an order by `eventId`, a fill by `orderVersion` (`rowVersionOf` in `services/rowId.ts`). The same
  version again changes nothing, so a repeated event of a fill does not undo its bust. A row without a version replaces
  as it comes. A row that was dropped for lack of room is not remembered, so an old event can show it again until its
  next change.
- **Updates are batched per frame (SPEC-0057).**
  - The rows live outside React state, in `services/rowStore.ts`, so an event costs O(1) and
    renders nothing.
  - Once per animation frame (`services/frameScheduler.ts`), what changed since the last frame
    reaches AG Grid as one transaction (rows added, updated, removed), never as a new `rowData`.
    The counters then render once.
  - Updated cells flash through the columns' `enableCellChangeFlash`.
  - The counters' once-per-frame render does not reach AG Grid. The `AgGridReact` element, its
    column definitions and its callbacks are memoised, so React skips it. Row animation is off:
    under churn every eviction would animate every row below it.
- **The snapshot is bounded and loaded in bulk (SPEC-0057).**
  - The blotter asks for at most `maxStreamingRows` snapshot rows (`snapshotLimit` in the stream
    filter), and the server sends the newest.
  - Snapshot rows are held back until the `SNAPSHOT_END` marker, then added in one transaction,
    oldest first, so the newest counts as the most recently updated. A live event before any marker
    (an older server) also ends the snapshot.
  - "Loading snapshot..." shows until then.
  - The time from subscribing to the snapshot being in the grid is recorded:
    - a `performance.measure` named `oms:snapshot:<Order|Execution>`;
    - the console line "<domain> snapshot shown: N rows in T ms".
- **Requests in batches (SPEC-0057).** The client asks the server for 256 events and for 128 more
  after each 128 it has taken in (`STREAM_BATCH`), never an unbounded number.
- **Pause / Resume (SPEC-0057).**
  - Pause freezes the grid. Events keep arriving into the bounded window.
  - The info bar reads "Paused — N updates pending".
  - Resume applies each row's latest state in one transaction.
  - A hidden view behaves as paused, and catches up when shown. A background browser tab, where
    frames stop, catches up the same way.
- **Rows that leave the filter (SPEC-0169).** With a filter, the server sends a `LEAVE` event when a shown order or
  fill no longer matches, and the row is removed with the next update of the grid. While the blotter is paused or
  hidden the row stays, and goes on Resume or when the view is shown. It comes back when it matches again. Open
  detail dialogs follow their object by id and ignore the event.
- **"Showing N of M" (SPEC-0057).** N is the rows held.
  - M is the server's count of matching rows at the snapshot (from `SNAPSHOT_END`), plus the rows that came to
    match since, less those that left the filter (SPEC-0169). It is never smaller than N.
  - A live row that is not held counts as new when it was created since (an order's first version, a fill that is
    not a bust or a correction), when it was seen leaving before, or when the snapshot held every matching row. A
    row that was only dropped for lack of room is not new.
  - After a snapshot cut at the limit, or once more than 100,000 rows were dropped for lack of room, M is an
    estimate: an older order that enters the filter by a change looks the same as one that was already counted.
    Such a row is neither added nor, when it leaves, subtracted, so M does not drift while orders pass through
    the filter.
  - Rows deleted on the server are not subtracted.
  - Without a snapshot it reads "Showing N".
- **Load harness (SPEC-0057).** `/?loadHarness&domain=Order&rate=2000&duration=60&keys=10000&maxRows=2000`
  opens a page with a real live blotter fed by a synthetic stream (`src/loadHarness/`). The code
  is loaded only for that URL.
  - It measures, per run:
    - events sent and applied;
    - each event's ingest lag;
    - frame intervals and long tasks;
    - the JS heap minimum per minute.
  - It judges the result against the budgets of SPEC-0057 AC-9 (sustained rate) and AC-10 (flat
    memory), and sets `window.__omsLoadResult`.
  - Run it on the production build, in Chrome (`performance.memory` is Chrome-only), with the
    window in the foreground: Chrome throttles frames in background or covered windows.
  - It needs oms-core for the metamodel.
- **Status.** All live blotters share one RSocket connection. Each shows that connection's current
  state from its first render, and every change after it. A blotter opened after the connection is
  up therefore shows Connected and offers Disconnect (SPEC-0056).
- **Views are kept mounted (SPEC-0056).**
  - `App.tsx` mounts each view (data mode × tab) the first time it is shown, and then keeps it
    mounted while hidden. A tab or mode switch never unsubscribes a live blotter and never
    re-downloads its snapshot.
  - Coming back shows the rows it had, plus the events that arrived meanwhile, within the window.
  - A hidden REST blotter keeps its page, and does not auto-refresh until it is shown again.
  - A live blotter subscribes again, with a fresh snapshot, only when:
    - its filters or the Include Snapshot option change;
    - the user clicks Connect in it;
    - the shared connection comes back while its own stream is gone, because another blotter's
      Connect re-opened it, after a Disconnect, or after its own connect failed.
  - Closing the app unsubscribes.
- **Shared saved state (SPEC-0056).** The live and paging blotters of a domain share one saved
  column and filter choice (`BlotterStateService`).
  - Only the blotter on screen saves it, and only after it has read the saved choice.
  - A blotter shown again re-reads the choice and applies only what changed. Filters are compared
    rule by rule, upper bounds and order included (SPEC-0171), so an unchanged filter does not reload the snapshot.
  - History goes to its first page when it takes over a changed filter (SPEC-0171).
- **History-only columns (SPEC-0056).**
  - Live mode shows only the columns the stream carries, listed in
    `src/config/streamedFields.json`. oms-streaming-service's `StreamedFieldsTest` checks that list
    against its DTOs.
  - A saved column the stream does not carry stays in the saved choice for paging mode. It is not
    shown live, and a note reads "History only: …". The live column selector does not offer it.
    Examples: `id` on executions, `txNr` and the SLA timestamps on orders.
  - Every default column is streamed, so the default columns are the same in both modes.

**History (REST paging) mode.** The blotter fetches from the query API page by page, so all data stays
reachable regardless of volume:

- The page size is selected in the pagination bar: **50 / 100 / 250 / 500** (500 is the query API
  maximum). The selection is persisted per domain object in `BlotterStateService`.
- Changing the page size resets to the first page.
- A partial last page (total not a multiple of the page size) renders its remaining rows.

### Formatting, Toolbar and Keyboard (SPEC-0059)

**Numbers.** Number columns are right-aligned (cell and header, AG Grid `rightAligned`). Prices
(`price`, `strikePrice`, `stopPx` and every `*Px` field) show at least 2 and at most 8 decimals with thousands
separators (`170.00`, `1,234.50`); quantities and other numbers show separators and only the
decimals they have (`1,000`, `10.5`). The detail panel uses the same rules. One module holds them:
`services/fieldFormat.ts` (locale `en-US`).

**Exec Type.** `execType` is the FIX ExecType code (a string, not an enum), so the UI names it:
`0` New, `4` Canceled, `5` Replaced, `8` Rejected, `C` Expired, `F` Trade, `G` Trade Correct,
`H` Trade Cancel, and the other FIX 4.4 codes. An unknown code is shown as it is. It is drawn as a
badge, in the grid and the detail panel.

**Identifiers.** `orderId`, `execId`, `clOrdId`, `rootOrderId`, `parentOrderId` and the other id
columns are at least 220 px wide. Ids created close together share a long prefix (a ULID starts with
its timestamp), so a narrower cell truncates the *start* and keeps the distinguishing end visible;
hovering shows the full id (`components/IdCell.tsx`).

**Default sort.** Executions in History load newest first (`sort=id,DESC`) until the user sorts a
column, like orders; the execution search does that by default too (SPEC-0070).

**Toolbar.** Both blotters use one `BlotterToolbar` component: title, record count, Filters
(with the active filter count), Columns and Auto-Size, plus each mode's own actions (Live:
connection status, Pause/Resume, Connect/Disconnect, Include Snapshot; History: Refresh,
Auto-refresh).

**Keyboard.**

| Key | Where | Action |
|---|---|---|
| Escape | detail modal, filter builder, column selector, authorization | close |
| Enter | a focused grid row | open its details |
| Enter or click | an execution row in an order's Executions tab | open that execution's details over the order (SPEC-0125) |
| F | blotter | open Filters |
| C | blotter | open Columns |
| R | History blotter | refresh |
| P | Live blotter | pause or resume |

Shortcuts work in the visible blotter only, not while typing in a text field (a focused checkbox
does not block them), not with Ctrl, Meta or Alt held, and not while a visible dialog is open
(`hooks/useKeyboard.ts`). Each button's tooltip and `aria-keyshortcuts` name its key.

The four dialogs (details, filters, columns, authorization) are `role="dialog"` with `aria-modal`:
opening one moves focus into it, Escape or Close returns focus to where it was, and a dialog left
open in a hidden view ignores Escape (`useDialog`). When dialogs are stacked (an execution's details
opened over its order's, SPEC-0125), Escape closes only the topmost shown one: `useDialog` keeps the
open dialogs in the order they opened, and a second Escape closes the one below. A stacked dialog is
rendered next to its parent's overlay, through a portal (`DialogLayerContext` in `DetailModal.tsx`,
SPEC-0127), not inside the parent dialog. So no style of the parent (a transform, filter or
`contain`) can trap its fixed overlay. It stays inside the same view, so a hidden view hides it too.

### 7. Detail Panel (`DetailPanel.tsx`)

Expandable row detail for viewing complex nested objects:

- **Master-Detail Pattern**: Click to expand row and show nested data
- **JSON Display**: Formatted JSON view of complex objects (parties, accounts)
- **Syntax Highlighting**: Color-coded JSON for readability
- **Collapsible**: Click again to collapse detail view

**Notices (SPEC-0094).** An order's notices (expiries and refusals the OMS recorded; see
[Order](../domain/model/order.md#notices-spec-0094)) have their own section, Notices, after Status,
expanded by default. It lists every notice oldest first: local time, a severity badge (INFO, WARNING
in the warning tone, ERROR in the danger tone), the type code and the text. "None" when there are
none. Both blotters offer a **Notices** column showing the latest notice's text. The column is not
sortable or filterable, since the query API does not search notices (`ColumnConfigService`,
`FieldValue.noticeList`).

### 8. Order History (`OrderHistory.tsx`, SPEC-0074)

An order's detail modal (`DetailModal.tsx`) has three tabs, in this order (SPEC-0131): **Details**
(the detail panel, selected when the modal opens), **Executions** (SPEC-0125,
[below](#executions-tab-orderexecutionstsx-spec-0125)) and **History**.
An execution's detail has no tabs.

The History tab shows how the order reached its state, as one timeline, oldest first.

**Sources.** It combines two existing query endpoints of oms-core (SPEC-0049):
- `GET /api/query/orders/{orderId}/events`: the event log, one entry per change in ascending
  `version`;
- `GET /api/query/orders/{orderId}/commands`: the command log, refused, forbidden and failed
  commands and operator redrives included.

**How they are combined** (`buildTimeline` in `services/orderHistory.ts`):
- Each event is one entry. It shows the version, event, resulting state, time, source and principal.
- An applied command joins the event it appended, by `eventVersion` (or by `commandId` when the
  version is missing). It is shown on that event as its type and outcome, not as an entry of its
  own.
- A command that changed nothing (refused, forbidden or failed) is an entry of its own, in time order by
  `receivedAt`. It shows its type, outcome and reason, set apart in the warning tone (refused,
  forbidden) or the danger tone (failed). An outcome the UI does not know is shown as text.
- An operator's redrive of the order's outbox message is an entry of its own too: source `REDRIVE`,
  with the operator (SPEC-0146). Payloads are not shown.

**The JSON content of an event:**
- `changes` (jsonb) as a field list, *old → new*. Values are formatted as in the detail panel
  (`FieldValue.tsx`, one set of rules), and a field set for the first time has an empty old value.
- The causing command (`transaction`) and the `orderSnapshot` as JSON trees (`JsonTree.tsx`):
  - strings, numbers, booleans and null are coloured by type;
  - objects and arrays are collapsible buttons (`aria-expanded`, Enter and Space), collapsed by
    default;
  - **Copy JSON** puts the raw JSON on the clipboard.
  - Values render as text, never as markup.

**Loading:**
- The history is fetched when the History tab is first selected, not when the modal opens. It is
  kept while the modal stays open, and **Refresh** fetches it again.
- A failed request shows the error with **Retry**, and the Details tab keeps working.
- An order without history shows "No history recorded for this order".

**Not shown:**
- Archived orders: closed longer than the retention period, so only on the archive replica
  (SPEC-0052). The blotters don't list them, and reading their history from the replica belongs to
  SPEC-0021.
- Live updates: the view is a snapshot until refreshed.

#### Live details (SPEC-0128)

An open order or execution detail shows what the stream reports about its object, in both data
modes and wherever it was opened: from either blotter, or an execution from an order's Executions
tab. `DetailModal` reads its object through `useLiveObject`.
- **The subscription.** An order subscribes to `orders.stream` on `orderId` EQ, and an execution to
  `executions.stream` on `execId` and `orderId` EQ. Both take a snapshot of one row, so each
  subscription starts from the object as it is now.
- **Merging.** Streamed fields replace the loaded ones; fields the stream does not carry keep their
  loaded values. An event older than what is shown (a lower `eventId`, or `txNr`, for an order; a
  lower `orderVersion` for an execution) is ignored, as is one for another object.
  - A REST-loaded order's `txNr` follows the streamed `eventId`.
  - A known execution keeps its loaded `execType`. oms-core stores the type the venue reported,
    while a bust or correction is streamed as H or G; its status shows what happened.
- **The connection.** `useLiveSubscription` joins the blotters' shared connection (`liveStream.ts`),
  connecting it if no blotter has, so a detail opened in REST mode opens the socket. If the stream is
  unavailable or drops, the dialog keeps its data and shows no error. When the connection is back it
  subscribes again, and the snapshot brings it up to date. Closing the dialog cancels its
  subscriptions.
- **The History tab is not live:** the event log is not streamed. It is fetched when first shown.

#### Executions tab (`OrderExecutions.tsx`, SPEC-0125)

The Executions tab lists the order's fills in an AG Grid, newest first by transact time (SPEC-0131).

**Which fills.** `OMSApiService.getOrderExecutions(order)` reads
`GET /api/query/executions/search`, sorted `transactTime,DESC`, page size 500, so with more fills the newest 500 are loaded:
- a root order (its `rootOrderId` is itself, or it has none) is filtered on `rootOrderId`, so a
  client order, which never has fills of its own, shows every fill of its market orders;
- a child order is filtered on `orderId`, so it shows its own fills only.

**Columns.** A fixed set, not from the metamodel (`ORDER_EXECUTION_COLUMNS`), formatted with the
blotters' helpers: Exec ID and Order ID (`IdCell`), Symbol (SPEC-0131), Exec Type (labelled badge), Last Qty, Last Px,
Cum Qty, Leaves Qty, Avg Px (right-aligned, `formatNumber` / `formatPrice`), Last Mkt and Transact
Time (local time). The grid is 320 px high and scrolls. Its headers sort and filter the loaded rows
in the browser; unlike the blotters (SPEC-0132) it keeps column filters, since it holds every fill
of its order. A header click can change the newest-first order.

**Opening an execution.** A click on a row, or Enter on a focused row, opens that execution's
detail modal ("Execution details") over the order's, rendered next to the order's dialog rather than
inside it (SPEC-0127). Closing it, or Escape, returns to the order's modal on the Executions tab.

**Loading:**
- Fetched when the tab is first selected, and kept while the modal stays open. **Refresh** fetches
  them again, keeping the rows in view while it loads.
- A failed request shows the error with **Retry**; the other tabs keep working.
- No fills shows "No executions for this order".
- More than 500 shows "Showing the newest 500 of N executions"; the tab does not page.

**Live (SPEC-0128).** While the tab is open it subscribes to `executions.stream` without a snapshot,
on `rootOrderId` for a root order and `orderId` for a child order (the same rule as the fetch).
- A streamed fill that isn't in the grid takes its place by transact time, newest on top, without
  Refresh.
- A known fill (same `orderId|execId`) is updated in place, so a bust or a correction changes its
  row. An older `orderVersion` is ignored.
- Fills streamed while a fetch is in flight are kept when it completes.
- The first fetch waits for the subscription to be active (or to fail, at most 1 s), so no fill falls
  between the two.
- A subscription that becomes active after the fetch started fetches again: after a reconnect, or
  when the stream was down when the tab opened. Fills made while it was down are not streamed again.
- Rows added live are counted: after a truncated fetch the note reads "Showing N of T executions".

### 9. Operations: Outbox and Dead letters (SPEC-0075)

Two tabs after Order Entry help operators see what didn't get where it was going. Each loads when
its tab is first opened and stays mounted, keeping its filter, page and open detail, until the
user's entitlements stop allowing it (then it is closed). A failure in one never affects the other. Both
read the Admin operations and redrive through the command API's Redrive operations (SPEC-0099), all
of which need the role `oms-ops` (SPEC-0098), so the two tabs are shown only to a user oms-core reports as
`admin` (SPEC-0130): `ops-1` in dev, not `trader-1`.

**Outbox** (`OutboxView.tsx`):
- **Summary tiles:** pending, stuck (in the danger tone when above 0), held (in the warning tone) and
  the oldest waiting age (`1 h 5 min`), with a line explaining stuck and held. Since SPEC-0077 a
  stuck message is one that was dead-lettered (or refused by its dead-letter topic); its dead letter
  is in the Dead letters tab under `<topic>.oms-core.DLT`.
- **State filter** (All, Pending, Stuck, Held) and a paged table: state badge, id, topic, key, order,
  type, attempts against the maximum, created time, and last error.
- **Detail.** Opening a message shows every field and its last error. The payload is a JSON tree
  (`JsonTree.tsx`); a pointer message says what its record is built from. A message published
  meanwhile says so.
- **Redrive (SPEC-0099).** A stuck message's detail has a **Redrive** button (pending and held
  messages have none). It asks inline: "Redrive message {id}? It and the messages held behind it will
  be published." with **Confirm** and **Cancel**. Confirm calls the redrive once, with the buttons
  disabled meanwhile; on success the detail closes, a status line says "Message {id} redriven;
  {heldBehind} held message(s) will follow" and the summary and table reload. A refusal shows the
  problem's `title` (e.g. "Not Parked") in the detail as an alert, and nothing else changes.
- **States:** an empty outbox says "Outbox is empty: every message has been published"; errors show
  with Retry; Refresh reloads.

**Dead letters** (`DeadLetterView.tsx`):
- **The `.DLT` topics** with their record counts. The first with records is selected.
- **The selected topic's latest 50 records,** newest first: time, key, original topic and
  partition@offset, exception (its simple name) and message.
- **Detail.** Opening a record shows the failure details, the value, and every header. The value is
  a JSON tree when Avro, and text or hex otherwise.
- **Redrive (SPEC-0099).** A record of `commands.oms-core.DLT` (`REDRIVABLE_DLT`) has a **Redrive**
  button in its detail; other topics' records have none (oms-core refuses them with `422` anyway).
  The same inline confirmation; Confirm writes the record back to its topic with its partition and
  offset, then shows "Written to {topic}-{partition} at offset {offset}" and reloads. The record
  stays on the dead-letter topic. A refusal shows the problem's `title`.
- **States:** without topics, "No dead-letter topics: nothing has been dead-lettered". When Kafka is
  unavailable (503), the error carries oms-core's detail, with Retry.

The Redrive button, confirmation and error are one shared component, `RedriveAction.tsx`.
Styles: `Operations.scss`, shared, plus one file per view, all on design-system tokens.

## Service Architecture

The frontend uses a layered service architecture with clear separation of concerns:

### 1. MetaModel Service (`MetamodelService.ts`)

**Purpose**: Provides domain object metadata for dynamic UI generation

**Key Features**:

- Singleton pattern for global access
- Dual-mode operation: synchronous (cached) and asynchronous (backend)
- Fallback to static metamodel if backend unavailable
- Caching layer via `MetamodelCacheService`

**Core Methods**:

```typescript
getMetamodel(domainObject: DomainObjectType): DomainObjectMetadata
getMetamodelAsync(domainObject: DomainObjectType): Promise<DomainObjectMetadata>
getField(domainObject, fieldName): FieldMetadata
getFilterableFields(domainObject): FieldMetadata[]
getSortableFields(domainObject): FieldMetadata[]
refreshCache(): Promise<void>
```

**Metadata Structure**:

```typescript
interface DomainObjectMetadata {
  name: string;              // Entity name
  displayName: string;       // Human-readable name
  fields: FieldMetadata[];   // All field definitions
  defaultColumns: string[];  // Default visible columns
  defaultSort?: string;      // Default sort (e.g., "sendingTime,DESC")
  primaryKey: string;        // Primary key field name
}

interface FieldMetadata {
  name: string;
  displayName: string;
  type: 'string' | 'number' | 'date' | 'boolean' | 'enum' | 'object';
  required: boolean;
  enumValues?: { value: string; label: string }[];
  filterOperations?: string[];
  sortable?: boolean;
  filterable?: boolean;
  width?: number;
  minWidth?: number;
  maxWidth?: number;
  isComplexObject?: boolean;    // True for nested objects
  complexObjectType?: string;   // Type name for nested objects
}
```

### 2. Backend MetaModel API Service (`BackendMetamodelApiService.ts`)

**Purpose**: Communicates with OMS backend MetaModel API

**Endpoints**:

- `GET /api/v1/metamodel`: Get all entity metadata
- `GET /api/v1/metamodel/{entityName}`: Get specific entity metadata
- `GET /api/v1/metamodel/entities`: List all available entities
- `GET /api/v1/metamodel/health`: Health check

**Integration Pattern**:

```typescript
// Singleton with dynamic configuration from ConfigService
const service = await BackendMetamodelApiService.getInstance();
const metadata = await service.getEntityMetadata('Order');
```

### 3. MetaModel Mapping Service (`MetamodelMappingService.ts`)

**Purpose**: Converts between backend and frontend metamodel formats

**Responsibilities**:

- Maps backend entity names to frontend `DomainObjectType` enum
- Transforms backend field definitions to frontend `FieldMetadata`
- Handles type conversions and default values

### 4. MetaModel Cache Service (`MetamodelCacheService.ts`)

**Purpose**: In-memory caching for metamodel data

**Features**:

- TTL-based expiration (default 5 minutes)
- Cache hit/miss tracking
- Cache statistics for monitoring
- Automatic cleanup of expired entries

**Usage**:

```typescript
const cacheService = MetamodelCacheService.getInstance();
cacheService.set('order-metadata', metadata, 300000); // 5 minutes
const cached = cacheService.get<DomainObjectMetadata>('order-metadata');
```

### 5. OMS API Service (`OMSApiService.ts`)

**Purpose**: Query domain objects from OMS backend

**Endpoints**:

- `GET /api/query/search`: search orders with filters, paging and sorting (`getOrders`); one order by
  `orderId` (`getOrderById`) or `clOrdId` (`findOrderByClOrdId`) is the same search with one filter
- `GET /api/query/executions/search`: search executions (`getExecutions`, SPEC-0070)
- `POST /api/command/execute`: send an `OrderCreateCmd` from Order Entry (`createOrder`, SPEC-0072)
- There is no quote or quote-request endpoint: quotes exist as Avro schemas only
- `GET /api/query/orders/{orderId}/events` and `GET /api/query/orders/{orderId}/commands`: an
  order's event log and command log, for the History tab (`getOrderEvents`, `getOrderCommands`,
  SPEC-0074). A failed request rejects, so the view can show it
- `GET /api/query/executions/search` filtered on `rootOrderId` or `orderId`: an order's fills, for
  the Executions tab (`getOrderExecutions`, SPEC-0125)
- `GET /api/query/admin/outbox/summary`, `…/outbox/messages`, `…/outbox/messages/{id}`,
  `GET /api/query/admin/dead-letters` and `…/dead-letters/{topic}/records`: the Outbox and Dead
  letters tabs (`getOutboxSummary`, `getOutboxMessages`, `getOutboxMessage`, `getDeadLetterTopics`,
  `getDeadLetterRecords`, SPEC-0075)

**Filter Conversion**:

```typescript
interface FilterCondition {
  field: string;
  operation: string;  // '', '__like', '__gt', '__gte', '__lt', '__lte', '__between', etc.
  value: any;
  value2?: any;       // Upper bound of '__between'
}

// Builds query parameters from filters
private buildQueryParams(filters: FilterCondition[], sort?, page?, size?): QueryParams
```

**Helper Methods**:

```typescript
OMSApiService.equals(field, value)
OMSApiService.like(field, pattern)
OMSApiService.greaterThan(field, value)
OMSApiService.between(field, min, max)
// ... and more
```

### 6. Blotter State Service (`BlotterStateService.ts`)

**Purpose**: Persist user preferences per domain object type

**State Snapshot**:

```typescript
interface BlotterStateSnapshot {
  filters: FilterCondition[];
  visibleColumns: string[];
  sortModel: any[];
  pageSize: number;
  currentPage: number;
}
```

**Features**:

- The state is kept in memory and in the browser's local storage, one entry per domain object
  (`oms.blotter.state.<domain object>`), so it survives a reload. It is not sent to the backend
- The stored form holds the whole filter, see [State Persistence Flow](#5-state-persistence-flow)
- State change listeners for reactive updates
- Per-domain-object state isolation

**Usage Pattern**:

```typescript
const stateService = BlotterStateService.getInstance();

// Save state when it changes
stateService.saveState(domainObject, {
  filters: [{ field: 'price', operation: '__between', value: '30', value2: '50' }],
  visibleColumns: [...],
  sortModel: [...],
  pageSize: 100,
  currentPage: 1
});

// Restore state when component mounts
const savedState = stateService.getState(domainObject);
if (savedState) {
  setState(savedState);
}
```

### 7. Column Config Service (`ColumnConfigService.ts`)

**Purpose**: Generate AG Grid column definitions from metamodel

**Key Methods**:

```typescript
getColumnConfig(domainObject, visibleColumns?): ColumnConfig
getAllColumnConfig(domainObject): ColumnConfig
getGroupedColumnConfig(domainObject): ColumnConfig  // Grouped by category
```

**Column Definition Features**:

- Type-specific cell renderers (date, number, boolean, enum, object)
- Automatic filter type selection based on field type
- Min/max width constraints
- Pinned columns for key fields
- Custom comparators for sorting

**Cell Renderers**:

- **Date Renderer**: Formats ISO timestamps to localized date/time
- **Number Renderer**: Adds thousand separators
- **Boolean Renderer**: Shows ✓ or ✗
- **Enum Renderer**: Displays human-readable labels
- **Object Renderer**: Custom component for nested objects

### 8. Config Service (`ConfigService.ts`)

**Purpose**: Fetch runtime configuration from Spring Boot backend

**Configuration**:

```typescript
interface AppConfig {
  appName: string;      // Application title
  apiBaseUrl: string;   // OMS backend base URL
}
```

**Discovery Pattern**:

```typescript
// Automatically detects context path (/ri-oms/ in production)
const config = await ConfigService.getConfig();
// Falls back to development defaults if backend unavailable
```

### 9. Auth Service (`AuthService.ts`)

**Purpose**: Sign the user in at the identity provider and hand out the access token (SPEC-0097)

**Features**:

- Singleton wrapping `oidc-client-ts`' `UserManager`: authorization code with PKCE, the session in
  `sessionStorage`, silent renewal before the token expires
- `ensureSignedIn()` completes a sign-in callback or redirects to the sign-in page
- `getAccessToken()` for `ApiClient`; `getUserName()` and `onUserChanged()` for the header
- `signInAgain()` after a 401 (one redirect, however many requests failed) and `signOut()`

### 10. API Client (`ApiClient.ts`)

**Purpose**: Low-level HTTP client with common features

**Features**:

- Configurable base URL, timeout, and retry logic
- The access token from `AuthService` on every request; a 401 starts a new sign-in
- Error handling and response parsing
- Request/response interceptors

## Data Flow Diagrams

### 1. Application Initialization

```mermaid
sequenceDiagram
    participant User
    participant App
    participant ConfigService
    participant SpringBoot
    participant MetamodelService
    participant OMS

    User->>App: Load application
    App->>ConfigService: getConfig()
    ConfigService->>SpringBoot: GET /api/config
    SpringBoot-->>ConfigService: { appName, apiBaseUrl }
    ConfigService-->>App: Configuration

    App->>MetamodelService: getMetamodelAsync(Order)
    MetamodelService->>OMS: GET /api/v1/metamodel/Order
    OMS-->>MetamodelService: EntityMetadata
    MetamodelService-->>App: DomainObjectMetadata

    App->>App: Render blotter with metadata
```

### 2. Data Query Flow

```mermaid
sequenceDiagram
    participant User
    participant Blotter
    participant BlotterState
    participant OMSApiService
    participant OMS

    User->>Blotter: Apply filter/sort
    Blotter->>BlotterState: saveState(filters, sort)
    Blotter->>OMSApiService: getOrders(filters, sort, page, size)
    OMSApiService->>OMSApiService: buildQueryParams(filters)
    OMSApiService->>OMS: GET /api/v1/queries/orders?symbol__like=%AAPL%&page=0&size=100
    OMS-->>OMSApiService: PageResponse<Order>
    OMSApiService-->>Blotter: { content: [...], totalElements: 1234 }
    Blotter->>Blotter: Update grid data
```

### 3. Metamodel Caching Flow

```mermaid
sequenceDiagram
    participant Blotter
    participant MetamodelService
    participant CacheService
    participant BackendAPI
    participant OMS

    Blotter->>MetamodelService: getMetamodelAsync(Order)
    MetamodelService->>CacheService: get('order-metadata')

    alt Cache Hit
        CacheService-->>MetamodelService: Cached metadata
        MetamodelService-->>Blotter: DomainObjectMetadata
    else Cache Miss
        CacheService-->>MetamodelService: null
        MetamodelService->>BackendAPI: getEntityMetadata('Order')
        BackendAPI->>OMS: GET /api/v1/metamodel/Order
        OMS-->>BackendAPI: Backend metadata
        BackendAPI-->>MetamodelService: Mapped metadata
        MetamodelService->>CacheService: set('order-metadata', metadata, ttl)
        MetamodelService-->>Blotter: DomainObjectMetadata
    end
```

### 4. Filter Application Flow

```mermaid
sequenceDiagram
    participant User
    participant FilterBuilder
    participant Blotter
    participant OMSApiService
    participant AGGrid

    User->>FilterBuilder: Filters (F): Transact Time Today, Symbol contains 'BTC'
    FilterBuilder->>Blotter: onApply([{transactTime,__today,today}, {symbol,__like,BTC}])
    Note over Blotter: saved as the same list of rules
    Blotter->>OMSApiService: getOrders(filters)
    OMSApiService->>OMSApiService: resolveRelativeFilters: Today → __gte/__lt local midnights
    OMSApiService-->>Blotter: Filtered results
    Blotter->>AGGrid: rowData(results)
```

### 5. State Persistence Flow

```mermaid
graph LR
    A[User Changes Filter/Columns] --> B[Blotter Component]
    B --> C[BlotterStateService]
    C --> D[In-Memory State Map]

    E[User Switches Tabs] --> F[Unmount Blotter]
    F --> G[State Preserved in Service]

    H[User Returns to Tab] --> I[Mount Blotter]
    I --> J[BlotterStateService]
    J --> K[Restore Saved State]
    K --> L[Render with Previous Filters/Columns]
```

**The stored form (SPEC-0171, `services/savedBlotterState.ts`)** is the list of the rules under `filterRules`:

```json
{ "filters": {}, "filterRules": [ { "field": "price", "operation": "__between", "value": "30", "value2": "50" } ],
  "visibleColumns": ["orderId"], "sortModel": [], "pageSize": 100, "currentPage": 1 }
```

- **Before SPEC-0171** `filters` was a map from `field + operation` to one value. It lost the upper bound of a range and one
  of two rules on the same field and operator. The map is still read, and the next save replaces it.
- `filters` stays as an empty map, so that an older version of the UI opens without a filter and keeps the columns.
- **Damaged state.** One rule that cannot be read drops the whole filter, because the others alone would show rows the user had
  filtered out. The columns, the sort order and the paging are each kept if they can be read.

## Layout Specifications

### Overall Page Structure

```
Header (Fixed, 56px)
├── Navigation Tabs (about 44px)
│   └── Toolbar / Controls (about 56px)
│       └── Data Grid (Flexible, scrollable)
│           └── Pagination (about 44px)
└── Footer (Fixed, 28px)
```

### Responsive Behavior

- **Desktop Layout**: Full-width table with horizontal scrolling
- **Column Layout**: Left-to-right, with fixed left columns (id, clOrdId)
- **Table Scroll**: Horizontal scroll bar for overflow columns
- **Vertical Scroll**: Grid body scrolls independently with fixed header

### Visual design (SPEC-0058)

- **Tokens are the only source of colour and type.**
  - `src/theme/_tokens.scss` declares every colour, font size, spacing, radius and shadow as an
    `--oms-*` custom property. No other stylesheet may write a colour literal (hex, `rgb()`,
    `rgba()`, `hsl()`) or a font size other than `var(--oms-font-size-*)`.
  - `src/theme/tokens.ts` mirrors the values AG Grid needs (`theme/agGridTheme.ts`).
  - `src/theme/styleRules.test.ts` enforces this, and also that every stylesheet is imported and
    that no rule targets a class nothing renders. `src/theme/contrast.test.ts` computes the WCAG
    contrast of the palette.
- **Palette.** Dark only.
  - Slate neutrals: `--oms-bg` (page), `--oms-surface` (panels, header, footer),
    `--oms-surface-raised` (inputs, grid header), `--oms-surface-overlay` (modals).
  - Text: `--oms-text`, `--oms-text-muted`, `--oms-text-strong`.
  - The brand accent is the OMSLab logo's green, `--oms-accent`: primary buttons, the active
    tab, the current page. Text on it uses `--oms-text-on-accent`.
  - Tones, each with a `-bg` tint, for status and badges: `success`, `warning`, `danger`, `info`,
    `neutral`, `violet`, `orange`, `teal`.
  - Body text meets 4.5:1 on every surface; muted and badge text meet 3:1.
- **Type.**
  - The system UI font stack (no web font) and `--oms-font-mono` for ids and JSON.
  - Six sizes, `--oms-font-size-2xs` (11 px) to `-xl` (20 px).
  - Tabular figures in the grids and counters.
- **Icons.** `src/components/icons/Icon.tsx` holds about 20 inline SVG icons drawn for the app.
  - They are stroked in the current text colour and marked `aria-hidden`, so every use sits next
    to its text, or on a button with an `aria-label`.
  - Names: `id`, `instrument`, `order`, `execution`, `status`, `time`, `settlement`, `derivative`,
    `misc`, `unassigned` (detail sections); `filter`, `columns`, `refresh`, `autosize`, `pause`,
    `play`, `connect`, `disconnect`, `close`, `key`, `chevron` (actions).
- **Badges.**
  - Enum cells show the metamodel's label as it is ("Buy", "Sell Short", "Good Till Cancel"; domain
    codes such as "CXL" or "ETF" stay as they are). oms-core's `MetamodelService.formatEnumLabel`
    builds these labels.
  - The colour comes from the value's tone:
    - side: buy is success, sell is danger;
    - state: new and live are info, filled is success, CXL is warning, REJ is danger, closed is
      neutral;
    - order type: market is violet, limit is info, stop is orange;
    - time in force is teal.
- **Header.** The logo, a divider and the app name sit on the left. On the right are the
  Live | History segmented control, the signed-in user's name and a quiet green-tinted Sign out
  button. The tabs sit below, on the page background, with a green
  underline for the active tab.
- **Footer.** A quiet 28 px bar on the surface colour: "© <current year> OMSLab · <app name>".
- **Grid sizing.** Both blotters fit their columns to the grid's width (`theme/gridSizing.ts`:
  AG Grid's `fitGridWidth` strategy, minimum 110 px).
  - They fit again when the grid resizes or gets a new column set.
  - Auto-Size fits the columns to their contents on demand.
  - AG Grid's feature modules are registered once, in `theme/agGridModules.ts`.

## UI Wireframe Mockups

### Main Blotter Screen (Detailed Layout)

```text
┌─────────────────────────────────────────────────────────────────────────────┐
│                          HEADER / BANNER SECTION                            │
│  ┌──────────────┐                                                           │
│  │  OMSLab      │  OMS Admin Tool                        trader-1  Sign out │
│  └──────────────┘                                             [Button]      │
└─────────────────────────────────────────────────────────────────────────────┘
┌─────────────────────────────────────────────────────────────────────────────┐
│                      NAVIGATION TABS SECTION                                │
│  [Orders]  [Executions]                                                     │
│  ──────────────────────────                                                 │
│  (Active tab = Orders with underline)                                       │
└─────────────────────────────────────────────────────────────────────────────┘
┌─────────────────────────────────────────────────────────────────────────────┐
│                      TOOLBAR / CONTROLS SECTION                             │
│  Orders  19 records                                                         │
│                    [Filters] [Columns] [Auto-Size] [Refresh] ☐ Auto-refresh │
│  (History; Live shows status, [Pause] [Connect] ☐ Include Snapshot instead) │
└─────────────────────────────────────────────────────────────────────────────┘
┌─────────────────────────────────────────────────────────────────────────────┐
│                      DATA GRID / TABLE SECTION                              │
│  ┌────┬───────────┬────────┬──────┬──────────┬──────────┬─────────┬────────┐│
│  │ id │ clOrdId   │ symbol │ side │ orderQty │ ordType  │ordStatus│currency││
│  ├────┼───────────┼────────┼──────┼──────────┼──────────┼─────────┼────────┤│
│  │ 1  │ QUERY-... │ JPM    │ SELL │  100     │ LIMIT    │ NEW     │ USD    ││
│  ├────┼───────────┼────────┼──────┼──────────┼──────────┼─────────┼────────┤│
│  │ 2  │ QUERY-... │ T      │ BUY  │  250     │ LIMIT    │ NEW     │ USD    ││
│  ├────┼───────────┼────────┼──────┼──────────┼──────────┼─────────┼────────┤│
│  │ 3  │ QUERY-... │ JPM    │ BUY  │  150     │ LIMIT    │ NEW     │ USD    ││
│  │ ...│ ...       │ ...    │ ...  │ ...      │ ...      │ ...     │ ...    ││
│  └────┴───────────┴────────┴──────┴──────────┴──────────┴─────────┴────────┘│
│  (Scrollable horizontally - more columns to right: sendingTime, etc.)       │
└─────────────────────────────────────────────────────────────────────────────┘
┌─────────────────────────────────────────────────────────────────────────────┐
│                      PAGINATION SECTION                                     │
│  Page 1 of 1 (19 of 19 records)                                             │
│  [First] [Previous] [1] [Next] [Last]        Rows per page: [100 ▼]         │
│  ◄────────────── Horizontal Scroll Bar ──────────────────► ►                │
└─────────────────────────────────────────────────────────────────────────────┘
┌─────────────────────────────────────────────────────────────────────────────┐
│                          FOOTER SECTION                                     │
│  © <current year> OMSLab · OMS Admin Tool                                   │
└─────────────────────────────────────────────────────────────────────────────┘
```

**Component Breakdown**:

#### 1. Header / Banner Section

**Location**: Top of page
**Height**: ~60px

| Element | Description | Alignment |
|---------|-------------|-----------|
| OMSLab logo | The flask and the outlined name, "Lab" in the accent green ([Design System](design-system.md)) | Left |
| App Title | "OMS Admin Tool" heading (H1) | Left (next to logo) |
| Signed-in user and Sign out | The user's name and a Sign out button | Right |

#### 2. Navigation Tabs Section

**Location**: Below header
**Height**: ~50px

| Element | Description |
|---------|-------------|
| Orders Tab | Primary navigation tab (currently active - underlined in red) |
| Executions Tab | Secondary navigation tab |

**Behavior**: Clicking tabs switches between Orders and Executions views.

#### 3. Toolbar / Controls Section

**Location**: Below navigation tabs
**Height**: ~60px

| Element | Type | Description | Position |
|---------|------|-------------|----------|
| "Orders" Label | Text | Section label | Left |
| "19 records" | Text | Record count display | Left |
| Filters Button | Button | Opens filter panel | Right |
| Columns Button | Button | Configure visible columns | Right |
| Refresh Button | Button | Manually refresh data | Right |
| Auto-Size Button | Button | Auto-fit column widths | Right |
| Auto-refresh Checkbox | Checkbox | Enable auto-refresh mode | Right |

#### 4. Data Grid / Table Section

**Location**: Main content area
**Height**: ~500px (scrollable)

**Visible Columns**:

| Column | Type | Description |
|--------|------|-------------|
| id | String | Unique order identifier |
| clOrdId | String | Client order ID |
| symbol | String | Stock ticker symbol (JPM, T, JJX, etc.) |
| side | Enum | BUY or SELL |
| orderQty | Number | Order quantity |
| ordType | String | Order type (LIMIT, MARKET) |
| ordStatus | String | Order status (NEW, FILLED, etc.) |
| currency | String | Currency code (USD) |
| sendingTime | Timestamp | Order sending time |

**Features**:

- Horizontal scrolling to reveal additional columns
- Sortable columns (click headers to sort)
- Row selection with alternating row colors for readability
- Expandable rows for nested data (parties, accounts)

#### 5. Pagination Section

**Location**: Bottom of table
**Height**: ~50px

| Element | Type | Description |
|---------|------|-------------|
| Page Info | Text | "Page 1 of 1 (19 of 19 records)" |
| First Button | Button | Jump to first page |
| Previous Button | Button | Go to previous page |
| Page Number | Text/Input | Current page indicator |
| Next Button | Button | Go to next page |
| Last Button | Button | Jump to last page |
| Rows per Page | Dropdown | Select page size (default: 100) |
| Scroll Bar | Control | Horizontal scroll for table |

#### 6. Footer Section

**Location**: Bottom of page
**Height**: 28px

| Element | Description |
|---------|-------------|
| Copyright Text | "© <current year> OMSLab · <app name>", muted text on the surface colour (SPEC-0058) |

### Interactive Elements

**Buttons**:

1. **Sign out** - Ends the session at the identity provider
2. **Filters** - Opens filter configuration panel
3. **Columns** - Opens column visibility selector
4. **Refresh** - Reloads data from API
5. **Auto-Size** - Adjusts column widths
6. **Pagination Buttons** - Navigate between pages

**Dropdowns**:

- **Rows per page** - Select: 50, 100, 250, 500

**Tabs**:

- **Orders** - Current view
- **Executions** - Alternative view

**Checkbox**:

- **Auto-refresh** - Toggle automatic data refresh

### Filter Panel (Wireframe)

```text
+---------------------- Filters ----------------------+
| Field      | Operator | Value                      |
|------------+----------+----------------------------|
| [symbol ▼] | [like ▼] | [BTC                    ] |
| [side   ▼] | [=    ▼] | [BUY ▼
...
```

---

## Related Documents

- [Domain Model](../domain/model/domain-model.md) — Domain objects displayed (Order, Execution, Quote, QuoteRequest)
- [Streaming Architecture](../architecture/concepts/event-streaming.md) — Real-time UI updates via WebSocket/RSocket streaming
- [Order State Indicator](order-state-indicator.md) — Visual component for order status (4-bar indicator)
- [Order Entry](order-entry.md) — The Order Entry tab: new orders, instrument lookup and quotes (SPEC-0072)
- [Order Allocation Diagrams](../architecture/illustrations/order-allocation-diagrams.md) — Reference for order allocation visualization patterns
