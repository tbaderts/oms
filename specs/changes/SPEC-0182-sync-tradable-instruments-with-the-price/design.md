# Design — SPEC-0182: Sync tradable instruments with the price service

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Tradable instruments.** `ReferenceDataService#isActiveInstrument` reads `instrument` (`symbol`,
  `name`, `active`) for the rule `instrument-known` (`OrderRules`), which runs at order creation only.
  `InstrumentQueryController` serves the active rows. Rows come from changelogs 027 (33 seeds) and 029
  (listing of 2026-12-14); only `BTCUSD` is not from a listing.
- **The listing.** `InstrumentCatalog` in oms-price-service holds the downloaded listing or its
  five-symbol seed; `ReferenceDataRefresher` replaces it daily. `isDownloaded()` tells them apart.
- **Existing call to the price service.** `PriceServiceConfig` builds a `RestClient` with timeouts for
  `PriceServiceReferencePriceSource`, over HTTP with the generated models.
- **Closest example for the job:** `EventLogReconciler`: `@Scheduled`, an `enabled` switch,
  `Leadership.holds(Role.SCHEDULER)`, `JdbcTemplate` with a `TransactionTemplate`, metrics.
- **The replica.** `ReplicaSchema` migrates it with the same changelog in context `replica`, then
  creates the subscription, or refreshes it with `copy_data = true`. Changelog 022 is the example of a
  table that joined the publication later. Unlike that table, `instrument` already holds rows on the
  replica, so an initial copy would hit its primary key.
- Pages read: `reference-data.md`, `price-service.md`, `market-data-api.md`, `observability.md`,
  `retention-and-archive.md`, `query-engine.md`.

## Approach

```mermaid
sequenceDiagram
    participant S as InstrumentSync (scheduler leader)
    participant C as InstrumentListingClient
    participant P as oms-price-service
    participant DB as instrument (primary)
    participant R as instrument (replica)
    S->>C: fetch()
    C->>P: GET /api/market-data/instruments/listing
    P-->>C: 200 listing, or 404 (seed only)
    S->>DB: one transaction: check the limit, deactivate, reactivate, insert
    DB-->>R: publication oms_history
```

**oms-price-service**

- `InstrumentCatalog#listing()` returns `Optional<InstrumentListing>`: empty while only the seed is
  used. It is `synchronized` like `replace`, so the instruments and the download time belong together.
- New `api/ReferenceDataController implements ReferenceDataApi`: 200 with the listing, or a
  `ResponseStatusException` 404, which becomes Problem+JSON like an unknown quote. It goes through
  `PriceService#listing()`, which counts `oms.price.requests{kind=listing}`. No provider call.

**oms-core**, new package `org.omslab.core.service.instrument`

- `InstrumentListingClient`: `Optional<InstrumentListing> fetch()`. A 404 is empty. No connection, a
  timeout, another error status, an unreadable body, or a body without `downloadedAt` or `instruments`
  throws `InstrumentListingUnavailableException`. Built in `PriceServiceConfig` on the same URL and
  connect timeout, with its own read timeout of 20 s.
- `InstrumentSync`: `scheduled()` checks the switch and the leadership, then calls `run()`, which
  returns an `Outcome`. `run()` never throws for an unavailable price service.
- `run()` cleans the listing first: symbols are kept exactly as sent; blank ones and ones longer than
  255 characters are skipped, names are cut at 255, and for a repeated symbol the first entry counts.
- It then works in one transaction, with the symbols and names passed as two `text[]` arrays:

```sql
-- 1. the limit: both numbers from one read
select count(*) filter (where active),
       count(*) filter (where active and not (symbol = any(:symbols)))
from instrument where listed;
-- 2. delisted
update instrument set active = false, delisted_at = now()
where listed and active and not (symbol = any(:symbols));
-- 3. listed again: only what the sync itself deactivated
update instrument i set active = true, delisted_at = null, name = l.name
from unnest(:symbols, :names) as l(symbol, name)
where i.symbol = l.symbol and i.delisted_at is not null;
-- 4. new
insert into instrument (symbol, name, active, listed)
select l.symbol, l.name, true, true from unnest(:symbols, :names) as l(symbol, name)
on conflict (symbol) do nothing;
```

  The "not in" is written as an anti-join on `unnest` in the code, so that PostgreSQL can hash it.

| Outcome | When | Log |
|---|---|---|
| `APPLIED` | at least one row changed | INFO with the three counts and the listing's time |
| `UNCHANGED` | nothing to change | DEBUG |
| `NO_LISTING` | 404: the price service has only its seed | INFO |
| `UNAVAILABLE` | `InstrumentListingUnavailableException` | WARN |
| `STALE` | `downloadedAt` is longer ago than `max-listing-age` | WARN with the time and the setting |
| `REFUSED` | the listing is empty, or step 1 finds `missing > share × active` | WARN with both numbers and the setting |
| `FAILED` | a database error; the transaction is rolled back | ERROR |

**Dashboard** (`oms-core/grafana/dashboards/oms-overview.json`, datasource `oms-mimir`): two time series
panels side by side under "Trading calendar coverage"; the Services row and its panels move down by
their height.

| Panel | Query |
|---|---|
| Instrument sync runs (24 h) | `sum by (outcome) (increase(oms_instrument_sync_runs{service_name="oms-core"}[1d]))` |
| Instrument listing age | `max(oms_instrument_sync_listing_age{service_name="oms-core"} >= 0)`, in seconds; the comparison drops the `NaN` of a follower |

**Settings** (`application.yml`, `oms.instrument-sync.*`)

| Property | Environment | Default |
|---|---|---|
| `enabled` | `OMS_INSTRUMENT_SYNC_ENABLED` | `true`; `false` in `application-query.yml` |
| `interval` | `OMS_INSTRUMENT_SYNC_INTERVAL` | `PT1H` |
| `initial-delay` | `OMS_INSTRUMENT_SYNC_INITIAL_DELAY` | `PT1M` |
| `read-timeout` | `OMS_INSTRUMENT_SYNC_READ_TIMEOUT` | `20s` |
| `max-listing-age` | `OMS_INSTRUMENT_SYNC_MAX_LISTING_AGE` | `P7D`; the start fails unless positive |
| `max-deactivated-share` | `OMS_INSTRUMENT_SYNC_MAX_DEACTIVATED_SHARE` | `0.10`; the start fails outside 0 to 1 |

The test configuration (`src/test/resources/config/application.yml`) switches the job off, so that a
compose stack running on the developer's machine cannot change test databases. The sync tests call `run()` or `scheduled()`.

## Contract Changes

`oms-marketdata-api.yml`, version 1.1.0 → 1.2.0. Additive, no existing path or schema changes (P-04).
The own tag generates a separate interface, `ReferenceDataApi`, so oms-ui's `MarketDataApi`
controller compiles unchanged and does not have to serve the operation.

```yaml
  /api/market-data/instruments/listing:
    get:
      operationId: getInstrumentListing
      summary: The whole downloaded instrument listing
      description: >
        Served by the price service only, for oms-core's instrument sync (SPEC-0182). Never asks the
        provider.
      tags:
        - ReferenceData
      responses:
        '200':
          description: Every instrument of the listing downloaded last
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/InstrumentListing'
        '404':
          description: No listing has been downloaded; the price service has only its seed (Problem+JSON)
components:
  schemas:
    InstrumentListing:
      type: object
      required:
        - downloadedAt
        - instruments
      properties:
        downloadedAt:
          type: string
          format: date-time
          description: When the price service downloaded this listing
        instruments:
          type: array
          x-field-extra-annotation: "@lombok.Builder.Default"
          items:
            $ref: '#/components/schemas/Instrument'
```

New generated model: `org.omslab.common.model.marketdata.InstrumentListing`. No Avro change.

## Data & Persistence

New changelog `036-instrument-sync.yaml`, included after 035. 027 and 029 are not edited (P-07).

| Changeset | Context | Change | Rollback |
|---|---|---|---|
| `036-tag-before-instrument-sync` | none | tag `before-036-instrument-sync` | none needed |
| `036-instrument-origin` | none | `instrument` gets `listed boolean not null default false` and `delisted_at timestamptz`; then `listed = true` for the symbols in `029-instrument-listing.csv`, loaded into a temporary import table as 029 does | drop both columns |
| `036-instrument-publication` | `primary`, and a precondition that `oms_history` exists (as in 022) | `ALTER PUBLICATION oms_history ADD TABLE instrument (symbol, name, active)` | `DROP TABLE instrument` from the publication |
| `036-reactivate-on-rollback` | none | nothing | `active = true` where `delisted_at` is set. It is the last changeset, so its rollback runs first, while the table is still published and the replica gets the change |

- **`listed`**: the row came from the listing, so the sync may deactivate it. An instrument that a
  later changeset adds is `false` by default, so the sync leaves it alone.
- **`delisted_at`**: set only by the sync. An inactive row without it was deactivated by an operator
  and is never reactivated.
- **Order on upgrade.** The primary is migrated first, and its backfill runs before the table is
  published. The replica is then migrated, and `ReplicaSchema` empties its copy and refreshes the
  subscription, which copies all rows.
- **When the replica's copy is emptied.** `ReplicaSchema` does it right before it creates or refreshes
  the subscription, and only when the subscription does not know `instrument` yet (`pg_subscription_rel`):
  exactly then PostgreSQL copies the table, and rows already there would hit the primary key. Rows that
  are visible while a copy is pending (states `i` and `d`) made it fail and are emptied too. It never
  does it on a database that publishes `oms_history`. This holds for a first start, an upgrade, and an
  upgrade after a rollback of one or both databases.
- **Column list.** Only the three columns that every replica already has are published. A replica that
  has not run 036 yet therefore has every published column, and its apply worker does not stop. The two
  sync columns have no meaning on the replica.
- **`Instrument` entity:** unchanged apart from its comment. The two columns are written by the sync's
  SQL only, so the query service also starts against a replica that has not run 036.
- **From now on a changeset that writes `instrument` rows needs context `primary`.** Without it, the
  row is inserted on the replica and replicated as well, and the conflict stops replication of the
  order history too. The changelog and the knowledge base page say so.
- **Concurrency (P-08).** Only the scheduler leader runs. If leadership changes during a run, two runs
  can overlap: the insert ignores conflicts and the updates are idempotent, so the result is the same.

## Events & Messaging

None — instruments are reference data, not order state: no `order_events` entry, no outbox message,
no topic. Replication uses the existing PostgreSQL publication.

## Domain, State & Orchestration

- No state machine or pipeline change. `instrument-known` keeps its text and its 400 answer, and it
  still runs at order creation only. Existing orders are not touched.
- `GET /api/market-data/instruments/listing` answers 404 Problem+JSON
  (`urn:oms:error:not-found`) without a downloaded listing.

## Alternatives & Decisions

- **D-1: Scheduled HTTP pull.** Rejected: a Kafka reference-data topic. It would bring Kafka, an
  outbox and a schema to a service that has none of them, for one change a day.
- **D-2: Send the whole listing and compare in SQL.** Rejected: a change feed. It needs history in the
  price service, and a missed change would stay missed. A full comparison repairs itself.
- **D-3: Two columns on `instrument`.** Rejected: one status column that replaces `active`. Every
  reader and the replica depend on `active`.
- **D-4: Publish the table to the replica.** Rejected: the primary writing to the replica directly
  (`ReplicaDatabase` is read-only on purpose), and the query service running its own sync (its session
  is read-only).
- **D-5: A publication column list.** Rejected: publishing the whole row and holding the sync back
  until the replica is migrated. Tradable instruments would then depend on the replica being up. The
  list needs PostgreSQL 15 or later; compose runs 18 and the tests 16.
- **D-6: A refused listing changes nothing, additions included.** Rejected: applying only the
  additions. A listing that lost a tenth of its rows should not be trusted for the rest.
- **D-7: The limit is a share of the active listed rows.** Rejected: a fixed number, which would need
  adjusting as the list grows.
- **D-8: No circuit breaker and no retry in the client.** It is called once an hour, and the next run
  is the retry.
- **D-9: Own tag and controller for the listing.** Rejected: adding the operation to the `MarketData`
  tag. `skipDefaultInterface` would force oms-ui to implement an operation that it must not offer.
- **D-10: A fixed maximum age for a listing.** Rejected: storing the time of the listing applied last
  and refusing an older one. With a daily download, a listing of at most seven days can undo only a few
  days, and the next download repairs that.
- **D-11: `ReplicaSchema` empties the replica's copy.** Rejected: a changeset that does it, which was the
  first version. Liquibase runs it once, but the copy is needed whenever the subscription learns the
  table again, as after a rollback of the primary alone.
- No new dependency and no build change (P-17).
- **Changed during implementation:** `PriceExceptionHandler` also covers `ReferenceDataController`,
  because it was limited to `MarketDataController` and the 404 was not Problem+JSON. The job is switched
  off in the shared test configuration, not in one base class, because several test contexts do not use
  that class.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A truncated or wrong listing deactivates many instruments | The limit (AC-7); a missing symbol is active again with the next listing that has it (AC-4) |
| The replica's `instrument` is empty between its migration and the end of the copy, or until the next start if subscribing fails | It is one small table, normally copied in seconds. Orders are checked on the primary and are not affected. Documented |
| The initial copy or a changed row stops the apply worker | The copy starts from an empty table; the column list; AC-9 tests a new and an upgraded installation and checks that order history still arrives |
| A later changeset without context `primary` stops replication | Written in the changelog's header and on the reference data page |
| After a rollback and a second upgrade, symbols that the sync had added are no longer marked as listed, so it does not deactivate them when they are delisted | They cannot be told from an operator's rows any more, and leaving a row active is the safer mistake. The reference data page has the statement that marks them again |
| Instruments changed by hand between a rollback and the second upgrade do not reach a replica whose subscription was not refreshed in between | Rare: it needs a rollback, a manual change and a replica that the old version could not reach. The reference data page has the steps for a new copy, which are those of `#upgradeAfterRollbackOfThePrimary` |
| Two instances start together, and the second empties what the first has copied | An advisory lock on the replica around the check, the truncate and the subscription; `InstrumentReplicationIntegrationTest#twoInstancesStartTogether` |
| A slow answer blocks a scheduler thread | The read timeout of 20 s applies to each read, so an answer that trickles in can take longer. It holds one of four threads, once an hour, from a service in the same deployment. Accepted |
| The first run after a long outage exceeds the limit | WARN and the `REFUSED` count name it; the page tells the operator to raise the setting for one start |
| The live listing has never been seen by the local stack, which has no provider key | Tests use the committed 14,570-row listing of 029. A run against the real provider is not part of this ticket |

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | API (Spring Boot) and unit | `PriceServiceApiTest#listingIsServedAfterADownload`, `InstrumentListingSeedApiTest#seedIsNotAListing`, `InstrumentCatalogTest#listingIsEmptyForTheSeed` | all symbols, names and the time; 404 Problem+JSON on the seed; no provider request |
| AC-2 | integration | `InstrumentSyncIntegrationTest#newSymbolBecomesTradable` | the row, the query API answer, and a create answered 201 |
| AC-3 | integration | `InstrumentSyncIntegrationTest#delistedSymbolIsRefused` | the row kept inactive, the query API answer, a create answered 400 with the text, an open order and its events unchanged |
| AC-4 | integration | `InstrumentSyncIntegrationTest#relistedSymbolIsActiveWithTheNewName` | active, new name, `delisted_at` empty |
| AC-5 | integration | `InstrumentSyncIntegrationTest#operatorDecisionsAreKept` | `BTCUSD` active; a row deactivated by hand stays inactive |
| AC-6 | unit and integration | `InstrumentListingClientTest` (404, 500, no connection, timeout, unreadable, incomplete), `InstrumentSyncIntegrationTest#noAnswerChangesNothing` | the client's results; no row changed, a create still accepted, the outcome counted, the next run applies |
| AC-7 | integration | `InstrumentSyncIntegrationTest#tooManyDelistingsAreRefused`, `#limitIsInclusive`, `#emptyListingIsRefused` | no row changed or added, the WARN with both numbers, the `REFUSED` count; exactly the share is applied |
| AC-8 | integration and unit | `InstrumentSyncIntegrationTest#sameListingWritesNoRow`, `InstrumentSyncTest#onlyTheLeaderRuns`, `#switchedOffDoesNothing` | every row's `xmin` unchanged; no request without the leadership |
| AC-9 | integration | `InstrumentReplicationIntegrationTest#newInstallation`, `#upgradedInstallation` | both changes on the replica within 10 s; the upgrade starts from databases migrated to `before-036-instrument-sync` with a live subscription; an order event written afterwards arrives |
| AC-10 | integration | `InstrumentSyncIntegrationTest#fullListingIsFast` | under 15 s into an empty table, under 5 s without a change |
| AC-11 | documentation checks | `okf-check`, `docs-check`; read in the acceptance review | both tools pass; the pages say what AC-11 lists |
| AC-12 | unit and integration | `DashboardMetricCoverageTest#everyRegisteredMetricIsOnADashboard`, `GrafanaDashboardsTest#everyOmsMetricInTheDashboardsExists` (both existing) | both metrics are queried by a dashboard; the queried names exist |
| AC-13 | integration and unit | `InstrumentSyncIntegrationTest#oldListingIsRefused`, `InstrumentSyncTest#maximumAgeMustBePositive` | no row changed, the WARN, the `STALE` count; exactly the maximum age is applied |
| AC-14 | integration | `InstrumentSyncMigrationIntegrationTest#onlyListedSymbolsAreMarked`, `InstrumentSyncIntegrationTest#operatorDecisionsAreKept` | a row added by hand before 036 has `listed = false`; the sync leaves such a row active |
| AC-15 | integration | `InstrumentSyncMigrationIntegrationTest#rollbackReactivates`, `InstrumentReplicationIntegrationTest#upgradeAfterRollbackOfBoth`, `#upgradeAfterRollbackOfThePrimary` | the instrument is active after the rollback; after the second upgrade both databases hold the same rows, and a later change and an order event arrive |

`PipelineTracingIntegrationTest#noIdLikeMetricTags` allows four values for a tag `outcome`; for
`oms.instrument_sync.runs` the bound is its enum, as for `event`. Also `InstrumentSyncMigrationIntegrationTest`: the 036 backfill (`listed` for the symbols of 029's
listing), the publication's column list, and the rollback. The existing
`InstrumentListingMigrationIntegrationTest`, `LiquibaseMigrationIntegrationTest`,
`ReplicaIntegrationTest`, `InstrumentQueryIntegrationTest` and `QueryProfileIntegrationTest` must pass
unchanged. oms-ui is not a configured consumer of the contracts, so a task compiles it and runs its
market data tests.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Only `oms-contracts/src/main/openapi/oms-marketdata-api.yml` changes |
| P-02 | Specification before code, generated models only | comply | The contract is the first task; `InstrumentListing` and `ReferenceDataApi` are generated |
| P-03 | Never edit generated code | comply | Nothing under `build/generated` is edited |
| P-04 | Contracts evolve compatibly | comply | One new path and one new schema; no existing one changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes; instruments are reference data |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is sent to Kafka |
| P-07 | Schema changes through new Liquibase changesets | comply | New changelog 036; 001 to 035 are not edited |
| P-08 | Concurrency and idempotency are explicit | comply | Scheduler leader only, one transaction, conflict-free insert, idempotent updates |
| P-09 | Commands and queries stay separate | comply | The query API stays read-only; the job is off in the query profile |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transition |
| P-11 | Layering and conventions | comply | Thin controller → service; the job follows `EventLogReconciler`, the client `PriceServiceReferencePriceSource` |
| P-12 | Jackson 3 only | comply | `RestClient` with the generated models; no `com.fasterxml` data binding |
| P-13 | Errors and validation follow the framework specs | comply | 404 as Problem+JSON; `instrument-known` unchanged; every failure has an outcome and a log line |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; AC-11 is documentation, checked by the two tools and the review |
| P-15 | Observability | comply | `oms.instrument_sync.runs{outcome}`; `oms.instrument_sync.listing.age`, in seconds, `NaN` on an instance that has applied none; the request is observed, so it is traced; both metrics are on OMS Overview |
| P-16 | Security | comply | No secret; the listing is public data; the response is checked and its values are bound parameters |
| P-17 | Simplicity and dependencies | comply | No new dependency; the simpler options are weighed in D-1 to D-9 |
| P-18 | Modules build standalone | comply | `spec verify` runs the contracts' consumers; oms-ui is compiled in a task |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `domain/model/reference-data.md`: the sync, the two columns, the limit and what to do when it
  refuses, how to add or deactivate an instrument by changeset (context `primary`), the replica.
- `architecture/context/price-service.md`: the listing operation, and oms-core as its consumer.
- `domain/interfaces/market-data-api.md`: the new endpoint; oms-ui does not serve it.
- `capabilities/functional-requirements/FR-002-validate-new-orders.md`: where active instruments come
  from.
- `architecture/concepts/retention-and-archive.md`: `instrument` in the publication, with its column
  list.
- `infrastructure/observability.md`: the two metrics, what each outcome means, and the two panels in
  the list of dashboards.
- `architecture/technical-debt/technical-debt-register.md`: the TD-18 entry goes; SPEC-0184 keeps only
  open debt there.
- `capabilities/market-and-reference-data.md` and FR-089 (both new with SPEC-0184): the endpoint and the
  job under `features`, the closed gap, FR-089 as implemented.
- `domain/model/index.md`, `architecture/patterns/transaction-handling.md`, `capabilities/actors/scheduler.md`
  and the index of that folder, `architecture/context/c4-model.md`: the sync as a scheduled job and as a
  reason to call the price service; also the two architecture SVGs of oms-core and oms-price-service.
- `log.md`: an entry. Also the settings table in `oms-core/README.md`.
