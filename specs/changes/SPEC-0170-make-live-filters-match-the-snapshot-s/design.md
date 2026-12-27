# Design — SPEC-0170: Make live filters match the snapshot's

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Specs read: [FR-025](../../../oms-knowledge-base/capabilities/functional-requirements/FR-025-filter-streams.md),
[Query Engine](../../../oms-knowledge-base/framework/query-engine.md),
[Query API](../../../oms-knowledge-base/domain/interfaces/query-api.md),
[Real-time Streaming](../../../oms-knowledge-base/capabilities/real-time-streaming.md), and the design of SPEC-0169.

**Search** (`oms-core/src/main/java/org/example/oms/`):

- `service/OrderSpecifications#dynamic` and `service/ExecutionSpecifications#dynamic` turn a
  `Map<String, String>` into SQL conditions. The two were written apart: "Contains" treats `%` differently.
  Both compare times exactly, although Kafka carries milliseconds and the tables microseconds.
- `api/QueryController#searchOrders` and `api/ExecutionViewController#searchExecutions` keep only the first
  value of a repeated parameter.
- `service/OrderEventAppender#recordExecutionLifecycle` publishes a busted or corrected fill as a copy with
  ExecType H or G and the order's `cumQty`, `leavesQty` and `avgPx` after the change. The stored row keeps
  the four values the fill had. So the live row and the search differ in four fields, not only in `execType`.

**Streaming service** (`oms-streaming-service/src/main/java/org/example/streaming/`):

- `service/FilterService` evaluates each condition for each event, from text, with one warning per event for
  an unknown field. `model/StreamFilter#toQueryParams` builds a map, so of two conditions with the same field
  and operator one is lost. `client/OmsQueryClient` puts the values into the URI template, where a `+` arrives
  as a space and `{` breaks the request.

**UI** (`oms-ui/frontend/src/`): `components/FilterBuilder.tsx` and `services/RSocketStreamingService.ts` drop
a Between that has only an upper bound; `services/OMSApiService.ts` sends one with only a lower bound in a form
the search ignores, and keeps one of two equal keys.

Closest existing example: `ExecutionSpecifications` (a table of fields with a kind for each, SPEC-0070).

## Approach

```mermaid
flowchart LR
  UI -- StreamFilter --> C[TradeBlotterController]
  C --> F[FilterService: check and compile once]
  F -- refused --> E[stream ends with the reason]
  F -- accepted --> Q[OmsQueryClient: snapshot]
  F -- predicate --> K[FilteredRows: live events]
  Q --> S[oms-core search: FilterPredicates]
  X[(filter-cases.json)] -. tests .-> F
  X -. tests .-> S
```

**1. One meaning, in two places that the same cases test.** The search stays SQL and the live filter stays
Java; the rules are these:

| Condition | Search (SQL) | Live (Java) |
|---|---|---|
| Text `eq` | `=` | `equals` |
| Text `like` | value without one `%` at each end, `\`, `%` and `_` escaped, lower case on both sides | the same value, lower case, `contains` |
| Number | `numeric` comparison | `BigDecimal.compareTo` |
| Time, `t` = the value cut to milliseconds | `eq`: ≥ t and < t+1 ms; `gt`: ≥ t+1 ms; `gte`: ≥ t; `lt`: < t; `lte`: < t+1 ms | both sides cut to milliseconds, then compared |
| `between` | `gte` and `lte`, each only if its bound is given | the same |
| Enum `eq` | `=` | `equals` on the name |
| The row has no value | never matches | never matches |

**2. oms-core.**

- `service/FilterPredicates` (new, package-private): text, number and time comparison as in the table.
  `OrderSpecifications` and `ExecutionSpecifications` both use it, and lose their own copies.
- `dynamic(...)` and the two services' `search(...)` take `Map<String, List<String>>`; every value of a key
  is one condition, combined with AND.
- `api/SearchFilters.of(HttpServletRequest)` (new): all parameters except page, size and sort, with all their
  values. Both controllers use it.
- Unknown fields and malformed values stay ignored, as the contract says.
- `OrderEventAppender#recordExecutionLifecycle` adds the stored values to the message of a taken-off fill
  (Contract Changes).

**3. oms-streaming-service.**

- `service/FilterFields` (new): for orders and for executions, each filterable field with its kind (text,
  number, time, enum with its values) and how to read it.
  - Orders: `orderId`, `rootOrderId`, `parentOrderId`, `clOrdId`, `account`, `symbol`, `securityId`; `price`,
    `orderQty`, `cashOrderQty`; `sendingTime`, `transactTime`, `expireTime`; `side`, `ordType`, `state`,
    `cancelState`.
  - Executions: `execId`, `orderId`, `rootOrderId`, `symbol`, `securityId`, `execType`, `lastMkt`; `lastQty`,
    `lastPx`, `cumQty`, `leavesQty`, `avgPx`; `transactTime`; `status`.
  - That is what the metamodel marks as filterable, plus `rootOrderId` of a fill, which the order detail uses. The
    shared cases list these fields and mark `rootOrderId` of a fill as not offered by the metamodel.
- `FilterService` checks the filter once, when the client subscribes, and returns a predicate with the values
  already parsed. It throws `FilterRefusedException` (new) for anything the proposal lists.
  A Between may still carry both bounds as `30,50` in `value`. An operator name that does not exist fails while the
  request is read, as today.
- `KafkaEventStreamProvider` asks for the predicate before it subscribes to anything or calls oms-core. The
  controller logs a refusal as one warning with the principal, and the stream ends with the exception's message.
- `StreamFilter#toQueryParams` returns `Map<String, List<String>>`; a Between always has its comma (`30,` or
  `,50`). `OmsQueryClient` passes the values as URI variables, so every character arrives as typed.
- `OrderDto` gets `cashOrderQty`, filled from the message and from the snapshot.
- `ExecutionDto` gets the four stored values, not sent to clients (`@JsonIgnore`, like `account`). The filter
  on `execType`, `cumQty`, `leavesQty` or `avgPx` reads them when they are present, else the shown value.
- `MetadataService` takes its `filterable` flags from `FilterFields`.

**4. oms-ui.**

- `FilterBuilder`: a Between rule counts and is applied when either bound is set.
- `OMSApiService.buildQueryParams`: `value,value2` with an empty side left empty; two conditions with one key
  become a list. `ApiClient` sends a list as a repeated parameter (`paramsSerializer: { indexes: null }`).
- `RSocketStreamingService.convertToStreamFilter`: keeps one-sided Betweens, and leaves the `%` to the service.
- `StreamingBlotter` shows the reason of a refusal (the error line it already has) and clears it when a new
  filter is applied.

The text of a refusal is for the trader, e.g. `Filter not accepted: orderQty LIKE "10": operator not available
for this field`. The field is named as in the filter, and a value is cut at 50 characters.

## Contract Changes

**`oms-contracts/src/main/avro/Execution.avsc`**: one optional field at the end, compatible in both directions.

```json
{
  "name": "stored",
  "type": ["null", {
    "type": "record",
    "name": "StoredExecutionValues",
    "doc": "What the execution's stored row holds where this record differs from it.",
    "fields": [
      {"name": "execType", "type": ["null", "string"], "default": null},
      {"name": "cumQty", "type": ["null", {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}], "default": null},
      {"name": "leavesQty", "type": ["null", {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}], "default": null},
      {"name": "avgPx", "type": ["null", {"type": "bytes", "logicalType": "decimal", "precision": 18, "scale": 8}], "default": null}
    ]
  }],
  "doc": "Set only on the record of an execution taken off by a bust or a correction (execRefId = execId): the values it was stored with, which the execution search still answers with. Null: the record equals the stored row (SPEC-0170).",
  "default": null
}
```

**`oms-contracts/src/main/openapi/oms-query-api.yml`** (3.4.0 → 3.5.0), descriptions only:

- A filter parameter given more than once applies every value (AND). Before, the first was used.
- `like` takes its text literally; a `%` at the start or end is dropped.
- Date-times are compared in milliseconds. `between` includes both bounds, and either may be empty.

The change for existing REST clients: `%` or `_` inside an order search's `like` is no longer a wildcard, and a
time condition takes in the whole millisecond.

**RSocket** (not in oms-contracts): **BREAKING** for ad-hoc clients as in the proposal. oms-ui is not affected.

## Data & Persistence

None. No table changes. The time conditions stay plain ranges on the column, so an index can still serve them.

## Events & Messaging

- **`oms_executions`**: the optional field above, on the H or G record of the fill taken off. The correcting
  execution and ordinary fills leave it null, because their record equals their stored row.
- **Schema:** where automatic registration is off, `./gradlew registerSchemas` runs before the new oms-core.
- **Records from before this ticket** carry no stored values; the filter then uses the shown ones, as today. This
  matters only for busts still unread during the deployment.
- **Deployment order:** schema, oms-streaming-service, oms-core, oms-ui, together with SPEC-0169.
- Idempotency and ordering do not change.

## Domain, State & Orchestration

No order state or command changes. **Errors:** a refused subscription ends with an RSocket `APPLICATION_ERROR`
whose message starts with `Filter not accepted:` and names the condition and the reason. The reasons:

| Condition | Reason |
|---|---|
| Field missing, unknown, or not filterable | not a field that can be filtered |
| Operator not available for the kind (e.g. `LIKE` on a number, `GT` on an enum) | operator not available for this field |
| Empty value; for a Between, both bounds empty | no value |
| Unreadable number, time or enum value | not a number / not a time / not one of … |
| `OR` with two or more conditions | conditions can only be combined with AND |

## Alternatives & Decisions

- **D1 — Two implementations, one set of cases.** Rejected: *the streaming service asks oms-core whether each event
  matches* (a query per event and subscriber). Rejected: *a shared Java filter library that also builds SQL*. It
  would tie the streaming service to JPA for about 100 lines.
- **D2 — The cases are test fixtures of oms-contracts** (`src/testFixtures/resources/filters/filter-cases.json`,
  Gradle's own `java-test-fixtures` plugin). Both services already include that build, the file does not end up in
  the published jar, and Gradle reruns the tests when it changes. Rejected: *a path into another module*, which Gradle
  does not track; *a copy in each service*, which is how the two halves drifted apart. This is the only build change.
- **D3 — The message carries what is stored.** Rejected: *publish H records with the stored values*; consumers use the
  order's new quantities. Rejected: *the streaming service remembers each fill's values*; it does not after a restart.
  One nested record instead of four fields, so that "stored without an average price" and "not given" stay apart.
- **D4 — Times in milliseconds on both sides.** Rejected: *microseconds in the messages*, a change of type for every
  consumer. A trader picks minutes or seconds.
- **D5 — `orderVersion` of a fill is refused on a stream**, although the search accepts it: a bust publishes a new
  version while the row keeps the old one. The UI does not offer the field. The same goes for `lastCapacity` and
  `securityIdSource`, which the UI does not offer either, and for the four order times the stream does not carry.
- **D6 — Checked in the streaming service, not in the UI.** The service is the one that has to evaluate the filter.
- **D7 — No new metric.** A refusal is a client's mistake; the warning names it.
- No new library.

## Risks & Mitigations

- **A filter that worked by accident is now refused or finds nothing**, e.g. a live-only filter on `text`, or symbol
  equals `intc`. The message says why; "Contains" still ignores case.
- **The blotter shows a busted fill as H while a filter on execType = FILL keeps it.** That is AC-6. After a reload the
  row shows the stored type, as today.
- **A saved filter still keeps one of two conditions with the same field and operator**, so the second is lost when the
  user reloads the page or switches between History and Live. SPEC-0171 fixes the saving.
- **Lower case.** PostgreSQL and Java may differ for a few letters outside ASCII (such as the Turkish İ). Instrument and
  order identifiers are ASCII; the cases cover ASCII and é.
- **The query service on the replica** runs the same code, so it changes with oms-core.
- **Resources on the development machine:** the oms-core run needs its containers alone; nothing else runs beside it.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (PostgreSQL) | oms-core `FilterCasesIntegrationTest#theSearchAnswersEveryCase` | every case of `filter-cases.json`, orders and executions, through the two services' `search` |
| AC-1 | unit | oms-streaming-service `FilterCasesTest#theLiveFilterAnswersEveryCase` | the same cases; the rows go through the Avro messages and the mappers |
| AC-2 | unit | `KafkaEventStreamProviderTest#aLiveUpdateWithTheSameQuantityAndTimeIsSent` | orderQty 100 and 100.0000; transactTime in the UI's format |
| AC-3 | unit | oms-core `SearchFiltersTest#everyValueOfARepeatedParameterApplies`; and cases with two conditions in `FilterCasesIntegrationTest` | both conditions reach the search and apply |
| AC-3 | unit | `StreamFilterTest#twoConditionsWithTheSameFieldAndOperatorAreBothSent`, `OmsQueryClientTest#valuesArriveAsTyped` | the request has both; `+`, `%`, `&` and `{` arrive unchanged |
| AC-3, AC-4 | unit (Vitest) | `OMSApiService.test.ts`, `ApiClient.test.ts`, `RSocketStreamingService.test.ts` | repeated parameters; `30,` and `,50`; both conditions on the stream |
| AC-4 | unit (Vitest) | `FilterBuilder.test.tsx` "applies a range with only one bound" | either bound alone, for a number and for a time |
| AC-5 | unit | `KafkaEventStreamProviderTest#anOrderWithACashQuantityPassesItsFilter`; `OrderMessageMapperTest` | the update is sent and carries `cashOrderQty` |
| AC-6 | integration | oms-core `ExecutionBustIntegrationTest#theBustRecordNamesTheStoredValues`, `ExecutionCorrectionIntegrationTest#onlyTheCorrectedFillNamesStoredValues` | the H record has the four stored values; for a correction the G record of the original has them, the correcting fill none |
| AC-6 | unit | `KafkaEventStreamProviderTest#aBustedFillStillMatchesItsStoredType` | filter on execType, and on cumQty: the bust is sent as a row, no `LEAVE` |
| AC-7 | unit | `FilterServiceTest#refuses…` (one per reason); `KafkaEventStreamProviderTest#aRefusedFilterSendsAndRequestsNothing` | the message; no row, no request to oms-core |
| AC-7 | integration (RSocket) | `EntitledStreamIntegrationTest#aRefusedFilterEndsTheStreamWithItsReason` | the client gets the message; one warning in the log |
| AC-8 | unit (Vitest) | `StreamingBlotter.test.tsx` "shows why a filter was refused, and loads the next one" | the reason, then the rows and no reason |
| AC-9 | unit | oms-core `MetamodelServiceTest#theFilterableFieldsAreThoseOfTheSharedCases`; `FilterFieldsTest#theLiveFilterAcceptsTheFieldsOfTheSharedCases` | each compares its fields and operators with the lists in `filter-cases.json` |

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | `Execution.avsc` and `oms-query-api.yml` only in oms-contracts |
| P-02 | Specification before code, generated models only | comply | The contract task comes first; the models are regenerated |
| P-03 | Never edit generated code | n/a | No generated file is edited |
| P-04 | Contracts evolve compatibly | comply | A new optional Avro field with a default; the REST descriptions are additive; the RSocket change is marked BREAKING in the proposal |
| P-05 | Every state change is recorded in the event log | comply | The event log is not touched; the appender only adds a field to a message |
| P-06 | Kafka only through the transactional outbox | comply | The message is staged in the outbox as before |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | comply | The search stays read-only; the live side only reads |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition changes |
| P-11 | Layering and conventions | comply | Thin controllers; the rules are in `service`, siblings of `ExecutionSpecifications` |
| P-12 | Jackson 3 only | comply | The tests read the cases with `tools.jackson`; `@JsonIgnore` is the allowed annotation |
| P-13 | Errors and validation follow the framework specs | comply | REST errors are unchanged; a refused stream ends with an RSocket error naming the condition |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | comply | One warning per refusal with the principal, in place of one per event |
| P-16 | Security | comply | Filter values are bound as SQL parameters and URI variables, field names come from a fixed list; the entitlement is applied as before |
| P-17 | Simplicity and dependencies | comply | No library; test fixtures are a Gradle feature (D2) |
| P-18 | Modules build standalone | comply | Each module and every consumer of oms-contracts is checked by `spec verify` |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-025-filter-streams.md`: AND only; the rules of each operator; refusal.
- `framework/query-engine.md`: the table of operations, repeated parameters, milliseconds, the shared cases.
- `domain/interfaces/query-api.md`: repeated parameters and `like`.
- `capabilities/real-time-streaming.md`: which fields a stream filters on, refusal, the stored values of a bust.
- `log.md`; and the README of oms-streaming-service (operators, fields, no OR).
