# Design — SPEC-0123: Align tradable instruments with price service search

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **oms-core reference data (SPEC-0102).** `027-reference-data.yaml` creates `instrument (symbol PK,
  name, active)` and loads `data/027-instruments.csv` (33 rows). `Instrument` (entity),
  `InstrumentRepository.existsBySymbolAndActiveTrue` and `ReferenceDataService.isActiveInstrument`
  back the order rule `instrument-known` in `OrderRules` (rule 16). The changelog has no context,
  so the archive replica gets the same rows. `028-account-limits.yaml` is the highest changelog, so
  the next one is **029**.
- **Price service catalog (SPEC-0079).** `InstrumentCatalog` serves search from
  `<dataDir>/instruments.csv` (`symbol,name,type,region,currency`, with a header and no quoting).
  `ReferenceDataRefresher` replaces that file daily from Alpha Vantage `LISTING_STATUS`. The running
  container's file has 14,570 rows (8,452 Stock, 6,118 ETF, all USD). Every row has exactly 5
  fields, and no symbol appears twice. It contains 32 of the 33 seeded symbols; `BTCUSD` is the one
  it lacks.
- **Query API.** The contract is `oms-contracts/src/main/openapi/oms-query-api.yml` (v3.3.0).
  oms-core generates the `*Api` interfaces with `openApiGenerateQuery` (generator `spring`,
  `interfaceOnly`, bean validation on by default). The closest example is `ExecutionViewController
  implements ExecutionsApi`: `@RestController @RequestMapping("/api/query")`, thin and delegating to
  a service, with a MapStruct mapper. Controllers without `@Profile("!query")` are also served by
  the read service (`query` profile), as SPEC-0021 requires. `SecurityConfig` requires a valid
  token on `/api/**`; only `/api/query/admin/**` needs `oms-ops`.
- **oms-ui order entry (SPEC-0072).** `OrderEntry.tsx` debounces `MarketDataService.search(query)`.
  That calls oms-ui's backend, which forwards to the price service. The component then renders
  `lookup.instruments` as `role="option"` items that `choose()` on click or Enter. oms-core is called
  through `OMSApiService` (an `ApiClient` with a bearer token). `OrderEntry.test.tsx` mocks both
  services with `vi.mock`.
- **KB read:** `domain/model/reference-data.md`, `capabilities/functional-requirements/FR-002`,
  `FR-057` (reference price), `domain/interfaces/query-api.md`, `framework/query-engine.md`,
  `ui/order-entry.md`, `architecture/technical-debt/technical-debt-register.md` (highest id TD-17).

## Approach

```mermaid
sequenceDiagram
    participant UI as OrderEntry (oms-ui)
    participant MD as oms-ui backend → price service
    participant Q as oms-core /api/query/instruments
    UI->>MD: search("fo")
    MD-->>UI: instruments [F, FOX, …] (≤ 25)
    UI->>Q: GET ?symbols=F,FOX,…
    Q-->>UI: [{symbol:F, name:…}, …] (active ones only)
    Note over UI: not in answer → "Not tradable", not choosable<br/>Q fails → all choosable + notice
```

1. **Import (What Changes: reference data).**
   - Commit the container's `instruments.csv` verbatim as
     `oms-core/src/main/resources/db/changelog/data/029-instrument-listing.csv`.
   - New changelog `029-instrument-listing.yaml`, included from `db.changelog-master.yaml` after
     028, with no context.
   - It loads the CSV into a staging table, inserts the rows that are not already present, and
     drops the staging table (see Data & Persistence). The 33 rows of 027 are untouched.
   - `active` is true for every imported row; the column default gives that.
2. **Query (What Changes: query API).**
   - Add the `/instruments` operation to `oms-query-api.yml`, tagged `Instruments`, so the generator
     produces `InstrumentsApi` and the model `org.example.common.model.query.InstrumentDto`.
   - New `InstrumentQueryController implements InstrumentsApi` in `org.example.oms.api`, with no
     profile, so both oms-core and the read service serve it. It is thin and calls
     `ReferenceDataService.activeInstruments(Collection<String>)`.
   - That calls the new `InstrumentRepository.findBySymbolInAndActiveTrueOrderBySymbol(Collection<String>)`.
   - New MapStruct `InstrumentDtoMapper` (`org.example.oms.mapper`) maps `Instrument` →
     `InstrumentDto` (symbol, name).
3. **UI (What Changes: order entry).**
   - Add `OMSApiService.tradableSymbols(symbols: string[]): Promise<Set<string> | null>`. It returns
     `null` when the call fails (any error or a non-2xx status) and never throws. For an empty list
     it returns an empty set without calling the API.
   - Add a type `TradableInstrument { symbol: string; name?: string }` in `types/types.ts`.
   - In `OrderEntry.tsx`, when a lookup answer with results arrives, call `tradableSymbols` with
     its symbols and store the outcome in state `tradable: Set<string> | null | undefined`:
     `undefined` while pending or not asked, `null` when the call failed.
   - A sequence ref, the same pattern as `quoteSeq`, drops answers for older lookups.
   - Rendering:
     - When `tradable` is a Set and lacks the symbol, the `<li>` gets `aria-disabled="true"`, class
       `not-tradable`, and a trailing `<span className="lookup-tradable">Not tradable</span>`.
       `onClick` and `onKeyDown` do nothing.
     - When `tradable === null`, a `role="status"` notice appears in the results: `Tradability
       could not be checked: oms-core did not answer`. Every result stays choosable.
     - While `tradable` is pending, results are shown unmarked and can be chosen. The create is
       still checked server-side.
   - Add the `.not-tradable` style (muted, `cursor: not-allowed`) in `OrderEntry.scss`.
4. **Docs (What Changes: knowledge base).** See Knowledge Base Updates.

## Contract Changes

`oms-contracts/src/main/openapi/oms-query-api.yml`: `info.version` 3.3.0 → **3.4.0**. Add a line
to `info.description`:

```yaml
    Instruments (SPEC-0123):
      - `/instruments?symbols=…` returns which of the given symbols oms-core accepts on a new order
        (active rows of its instrument reference data). Any authenticated reader; no entitlement.
```

New path, after `/executions/search`:

```yaml
  /instruments:
    get:
      operationId: getInstruments
      summary: Which of the given symbols are tradable
      description: |
        The active instruments of oms-core's reference data among the given symbols (SPEC-0123):
        the symbols a new order may name (order rule `instrument-known`). Symbols that are unknown
        or inactive are left out; matching is exact and case-sensitive. Sorted by symbol.
        Not entitlement-filtered: instruments are not account data.
      tags:
        - Instruments
      parameters:
        - name: symbols
          in: query
          required: true
          style: form
          explode: false
          schema:
            type: array
            minItems: 1
            maxItems: 100
            items:
              type: string
              maxLength: 64
          description: Comma-separated symbols to check, at most 100
      responses:
        '200':
          description: The active instruments among the given symbols, sorted by symbol
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: '#/components/schemas/InstrumentDto'
        '400':
          description: No symbols, more than 100, or a symbol longer than 64 characters
        '401':
          description: Missing or invalid access token
```

New schema under `components.schemas`:

```yaml
    InstrumentDto:
      type: object
      description: An instrument a new order may name (SPEC-0123)
      required: [symbol]
      properties:
        symbol:
          type: string
        name:
          type: string
```

- **Compatibility (P-04):** additive only, with a new path, a new tag and a new schema. Nothing
  existing changes, and no Avro change.
- **Generated classes:** `org.example.common.model.query.InstrumentDto` (oms-contracts) and
  `org.example.common.api.InstrumentsApi` (oms-core `build/generated`).

## Data & Persistence

New file `oms-core/src/main/resources/db/changelog/029-instrument-listing.yaml`:

```yaml
databaseChangeLog:
  # SPEC-0123: oms-core's tradable instruments, filled once from the price service's instrument
  # listing (Alpha Vantage LISTING_STATUS, snapshot 2026-12-14, data/029-instrument-listing.csv,
  # committed verbatim). Rows already in instrument (027) are kept as they are. A later refresh is a
  # new changeset, never an edit of this one. No context: the replica is migrated with it too.
  - changeSet:
      id: 029-tag-before-instrument-listing
      author: oms
      changes:
        - tagDatabase:
            tag: before-029-instrument-listing
  - changeSet:
      id: 029-instrument-listing
      author: oms
      changes:
        - createTable:
            tableName: instrument_listing_import
            columns:
              - column: { name: symbol,   type: varchar(255) }
              - column: { name: name,     type: varchar(255) }
              - column: { name: type,     type: varchar(32) }
              - column: { name: region,   type: varchar(64) }
              - column: { name: currency, type: varchar(3) }
        - loadData:
            tableName: instrument_listing_import
            file: db/changelog/data/029-instrument-listing.csv
            separator: ","
            columns:
              - column: { name: symbol,   type: STRING }
              - column: { name: name,     type: STRING }
              - column: { name: type,     type: STRING }
              - column: { name: region,   type: STRING }
              - column: { name: currency, type: STRING }
        - sql:
            sql: >-
              INSERT INTO instrument (symbol, name, active)
              SELECT symbol, name, true FROM instrument_listing_import
              WHERE symbol IS NOT NULL
              ON CONFLICT (symbol) DO NOTHING
        - dropTable:
            tableName: instrument_listing_import
      rollback:
        - sql:
            sql: >-
              DELETE FROM instrument WHERE symbol NOT IN (<the 33 symbols of 027-instruments.csv>)
```

- The rollback lists the 33 symbols of 027 explicitly, written out in the file, so a rollback leaves
  exactly the 027 state. A test checks that the list matches 027.
- **No schema change** to `instrument` and no entity change, so `ddl-auto: validate` is unaffected.
  The staging table lives only inside the changeset's transaction (one changeset runs in one
  transaction on Postgres).
- **Idempotent and conflict-free (AC-2):** `ON CONFLICT (symbol) DO NOTHING` skips the 32
  overlapping symbols and any row added by a later changeset. Liquibase runs the changeset once, by
  its id.
- **P-07:** a new file and a new include; 027 and 028 are not edited.
- **Test cleanup:** SPEC-0102's database reset already excludes `instrument`, so the imported rows
  survive between integration tests.

## Events & Messaging

None. Reference data has no events. The query endpoint is read-only, and no order state changes.

## Domain, State & Orchestration

- **Order rules are unchanged.** `instrument-known` now accepts every imported symbol, because they
  are active rows. Its message (`Unknown or inactive instrument: <symbol>`) and its refusal path
  (400, `FAILED`, nothing written) are unchanged.
- **The query endpoint's errors** use the existing `GlobalExceptionHandler`: bean-validation and
  missing-parameter failures give 400 Problem+JSON, as for the other query parameters (P-13).
  Unknown symbols are not errors; they are just missing from the 200 answer.
- There are no state machine or task pipeline changes.

## Alternatives & Decisions

- **Import mechanism.** Chosen: commit the snapshot verbatim and use a staging table with
  `INSERT … ON CONFLICT DO NOTHING`. Rejected:
  - *Filter the 32 overlapping rows out of the CSV and `loadData` straight into `instrument`.* It
    is simpler, but the committed file would no longer be the listing, and the load would fail
    with a PK conflict if any later changeset had added one of those symbols first.
  - *Fetch from the price service at oms-core startup.* That brings back the runtime dependency
    SPEC-0102 refused, and it is not a one-time import.
- **Endpoint shape.** Chosen: check a given set of symbols (`?symbols=`, at most 100). This fits the
  UI's need (at most 25 lookup results) and stays small. Rejected:
  - *A paged list of all ~14.6k instruments.* The UI would have to download it all or search
    oms-core separately.
  - *A search endpoint mirroring the price service.* That duplicates search ranking in two places.
- **Mark, not filter.** Non-tradable results stay visible and are marked, so a trader sees why a
  known instrument cannot be chosen. A filtered list would look like a broken search.
- **Fail open in the UI.** If oms-core cannot answer, results stay choosable, because
  `instrument-known` still guards the create. Failing closed would make the lookup unusable
  whenever the query API is down.
- **Same columns, no new attributes.** `type`, `region` and `currency` stay in the price service.
  Nothing in oms-core reads them (proposal, Out of scope).
- **Changed during implementation (T-5):** the size limits (≤ 100 symbols, ≤ 64 chars) are checked in
  `InstrumentQueryIntegrationTest`, not in the WebMvc test. The generated interface is `@Validated`, so the
  limits are enforced by Spring's method-validation proxy, which a standalone MockMvc does not create. The
  same applies to `/executions?limit=` (`ExecutionViewQueryIntegrationTest#limitOutOfBounds_is400`).
- **Changed during implementation (T-1):** `/instruments` declares no `'401'` response. No other
  operation in `oms-query-api.yml` does, because the document-level `security: bearerAuth` and its
  scheme description cover 401 for every operation. The 401 is still tested
  (`ApiAuthenticationIntegrationTest`).
- **Changed during implementation (T-5, T-6):** `Instrument` gains a Lombok `@AllArgsConstructor` so
  tests can build instances. The entity stays read-only to the application. `InstrumentQueryIntegrationTest`
  extends `AbstractFillFlowIntegrationTest`, not `AbstractKafkaOffIntegrationTest`, so it shares the
  default test world's context and its `mockMvc()` with every role (SPEC-0113).
- **No new dependency or build change** (P-17). The generator, MapStruct and Liquibase are already
  in use.

## Risks & Mitigations

- **Migration time on every fresh database.** Each integration test's isolated database, and each
  new installation, loads about 14.6k rows. Liquibase `loadData` batches inserts on Postgres, so a
  few seconds are expected. AC-8 bounds it at 15 s, measured from `databasechangelog.dateexecuted`.
  If it fails, the fallback is a single `INSERT … VALUES` SQL file (`sqlFile`), decided at
  implementation and recorded here.
- **Odd symbols** such as `CAPTW(EXP20260807)`, `NYCB- PR-U` and `-P-HIZ`. They are stored
  exactly; the UI URL-encodes the query string (axios `params`), and the generator splits on
  commas. No listed symbol contains a comma, and a unit test on the snapshot asserts that.
- **Tradable but unpriceable.** Many imported symbols have no quote. MARKET orders for them are
  refused by `reference-price-available`, and the simulator rejects unknown symbols. That is
  existing, correct behaviour, documented in reference-data.md and in TD-18.
- **The snapshot goes stale.** Delistings stay active. This is recorded as debt TD-18, and a refresh
  is a new changeset of the same shape.
- **Repository size:** a 0.8 MB text file. That is acceptable, and it compresses well in git.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `InstrumentListingMigrationIntegrationTest#emptyDatabaseGetsEveryListedInstrument` (new) | Fresh `MigrationDatabase`, full Liquibase update: `instrument` count = distinct symbols of 029 CSV ∪ 027 CSV (14,571); every row active; each 027 row's `name` equals 027's; a sample (`F`, `CAPTW(EXP20260807)`) present |
| AC-1 | unit | `ReferenceDataSeedTest#listingSnapshotIsWellFormed` (new) | 029 CSV: header `symbol,name,type,region,currency`; 5 fields per row; no blank or duplicate symbol; no comma in a symbol; ≥ 14,000 rows; contains AAPL; the 029 rollback symbol list equals 027's symbols |
| AC-2 | integration | `InstrumentListingMigrationIntegrationTest#upgradeFrom027AddsTheListingWithoutConflict` (new) | `updateToTag before-029-instrument-listing` → 33 rows; `update` succeeds → same state as AC-1; a second `update` runs no changeset (`databasechangelog` count and `instrument` count unchanged) |
| AC-3 | integration | `OrderValidationIntegrationTest#importedInstrumentIsAccepted` (new) and existing `#unknownInstrumentIsRefused` | LIMIT order for `F` / `ACC-1` is created (201, order persisted); `ZZZZ` still 400 `Unknown or inactive instrument: ZZZZ` |
| AC-4 | integration | `InstrumentQueryIntegrationTest#listsActiveInstrumentsAmongTheGivenSymbols` (new, `AbstractKafkaOffIntegrationTest`) | `GET /api/query/instruments?symbols=AAPL,F,ZZZZ,ZZZI` (ZZZI inserted inactive) → `[AAPL, F]` with names, sorted |
| AC-4 | web-mvc | `InstrumentQueryControllerWebMvcTest#rejectsMissingSymbols` (new) | No `symbols` → 400; the service is not called |
| AC-4 | integration | `InstrumentQueryIntegrationTest#rejectsTooManyOrOverlongSymbols` (new) | 101 symbols, a 65-char symbol → 400 (the `@Validated` interface's constraints need the Spring context) |
| AC-4 | integration | `ApiAuthenticationIntegrationTest#withoutATokenEveryApiAnswers401AndNothingIsWritten` (extended) | `/api/query/instruments?symbols=AAPL` without a token → 401 |
| AC-4 | integration | `QueryProfileIntegrationTest#servesInstruments` (new) | The `query`-profile instance answers the same `[AAPL, F]` as the primary |
| AC-5 | unit (vitest) | `OrderEntry.test.tsx` › "marks results oms-core will not accept as not tradable" (new) | Lookup `[AAPL, ZZZZ]`, `tradableSymbols` → `{AAPL}`: ZZZZ has `aria-disabled="true"` and "Not tradable"; click and Enter on ZZZZ leave the symbol unchosen and ask for no quote; clicking AAPL chooses it |
| AC-6 | unit (vitest) | `OrderEntry.test.tsx` › "keeps results choosable when tradability cannot be checked" (new); `OMSApiService.test.ts` › "tradableSymbols returns null when the call fails" (new) | `tradableSymbols` → `null`: no result disabled, notice "Tradability could not be checked…" shown, ZZZZ can be chosen; the service maps a rejected request to `null` and an empty list to an empty set without a call |
| AC-7 | review + checkers | `oms-knowledge-base` verify commands (`okf-check`, `check-kb-refs`, `docs-check`) and the spec-reviewer | The pages listed under Knowledge Base Updates carry the import, the split and TD-18; all checkers pass |
| AC-8 | integration | `InstrumentListingMigrationIntegrationTest#listingChangesetTakesUnder15Seconds` (new) | On the AC-1 database: `dateexecuted` of `029-instrument-listing` minus that of `029-tag-before-instrument-listing` < 15 s |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Only `oms-contracts/src/main/openapi/oms-query-api.yml` changes |
| P-02 | Specification before code, generated models only | comply | The contract is changed and regenerated first; `InstrumentDto` and `InstrumentsApi` are generated |
| P-03 | Never edit generated code | comply | Nothing under `build/generated` is touched |
| P-04 | Contracts evolve compatibly | comply | Additive path, tag and schema; minor version 3.4.0; no Avro change |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes; reference data and a read-only query |
| P-06 | Kafka only through the transactional outbox | n/a | No messages |
| P-07 | Schema changes through new Liquibase changesets | comply | New `029-instrument-listing.yaml` plus include; 027/028 untouched; no schema change to `instrument`, so `ddl-auto: validate` holds |
| P-08 | Concurrency and idempotency are explicit | comply | Import is conflict-safe (`ON CONFLICT DO NOTHING`) and runs once by changeset id; the query is read-only |
| P-09 | Commands and queries stay separate | comply | The new endpoint lives in the query API, is read-only, and is served by the read service |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions |
| P-11 | Layering and conventions | comply | Thin controller → `ReferenceDataService` → `InstrumentRepository`; MapStruct `InstrumentDtoMapper`; sibling of `ExecutionViewController` |
| P-12 | Jackson 3 only | comply | No new Jackson use; generated model only |
| P-13 | Errors and validation follow the framework specs | comply | 400s come from bean validation through the existing `GlobalExceptionHandler` (Problem+JSON); unknown symbols are not errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC is mapped above; tests are written before the code in the plan |
| P-15 | Observability | comply | Covered by the existing `http.server.requests` metrics and traces for the endpoint; the migration logs through Liquibase; no new flow needs its own metric |
| P-16 | Security | comply | The endpoint requires a token (`/api/**`); input is bounded (≤ 100 symbols, ≤ 64 chars); not entitlement-scoped, because instruments are not account data (stated in the contract) |
| P-17 | Simplicity and dependencies | comply | No new dependency or build change; the smallest endpoint that serves the UI |
| P-18 | Modules build standalone | comply | Verified across oms-contracts and its consumers (`impacts`), oms-core, oms-ui and the KB |
| P-19 | Documentation follows behaviour | comply | Pages listed below are updated in this ticket |

## Knowledge Base Updates

- `domain/model/reference-data.md`:
  - the import: changelog 029, snapshot date, 14,571 rows, a later refresh is a new changeset;
  - the split: the price service owns market data and search, and oms-core decides what may be
    traded; the UI shows the difference;
  - tradable does not mean priceable;
  - new sources.
- `domain/interfaces/query-api.md`: new section "Instruments" with the endpoint, parameters,
  response, and why it has no entitlement.
- `framework/query-engine.md`: an endpoint table row for `GET /api/query/instruments` →
  `InstrumentQueryController` → `ReferenceDataService.activeInstruments`.
- `ui/order-entry.md` § Instrument lookup and quotes: *Not tradable* marking and the fail-open
  notice.
- `capabilities/functional-requirements/FR-002-validate-new-orders.md`: the reference-data sentence
  now says the instrument list is the 027 seed plus the 029 listing import.
- `architecture/technical-debt/technical-debt-register.md`: **TD-18** (M) says oms-core's instrument
  list is a one-time snapshot of the price service's listing. New listings are not tradable, and
  delisted ones stay active until a new changeset. The fix is a scheduled or event-driven sync.
