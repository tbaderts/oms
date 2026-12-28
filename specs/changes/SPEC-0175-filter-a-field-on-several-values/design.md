# Design — SPEC-0175: Filter a field on several values

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The two searches** read `field__op` parameters. For an enum field, `OrderSpecifications.buildEnum` ignores the operator and compares the
  whole text with one value; a text that is no value is ignored, so `state__in=NEW,LIVE` returns **every** order today.
  `ExecutionSpecifications.enumEquals` does the same, but an unknown value matches nothing.
- **The live filter** (SPEC-0170) is compiled in `FilterService` from the fields in `FilterFields`. An enum field takes `EQ` only and refuses a
  value it does not have.
- **`filters/filter-cases.json`** in oms-contracts holds the cases that both sides are tested with. `FilterFieldsTest` checks that each field has a
  matching case for each of its operators.
- **The metamodel** tells the UI each field's `filterOperations` and `enumValues`. The Filter Builder has its own list of operators by field type
  and does not read `filterOperations`.
- **Saved filters** are, with SPEC-0171, lists of rules with `field`, `operation`, `value` and `value2`.

Read: `framework/query-engine.md`, `domain/interfaces/query-api.md`, `ui/admin-ui.md` (Filter Builder), FR-025.

## Approach

A list is one text everywhere, `A,B,C`: in the URL, in the stream's condition, in the Filter Builder's rule and in the saved filter. Enum values
contain no comma. So neither the stream's message nor the saved form needs a new field.

**1. oms-contracts.** `oms-query-api.yml` 3.7.0: the text about filters. `filter-cases.json`: cases with the operator `IN` for each of the five
fields: one value, several, every value, a list without the row's value, and a row without a value.

**2. oms-core.**
- `FilterPredicates.enumIn(root, field, value, cb)` (new), used by both searches when the operator is `in` and the field an enum. It splits at the
  comma, trims, drops empty and unknown entries (an unknown one is logged as today) and returns `field in (…)`; without any known value it
  matches nothing.
- `MetamodelService`: enum fields get `["eq", "in"]`, for orders and executions.
- For a text, number or time field `__in` stays what every unknown operator is there today.

**3. oms-streaming-service.**
- `FilterCondition.Operator` gets `IN`. `toQueryParam` gives `state__in` and `toQueryValue` the list, without a change.
- `FilterFields.Kind`: `ENUM` takes `EQ` and `IN`. `NUMBER` and `TIME` name their operators instead of "all but LIKE", so that they do not take `IN`.
- `FilterService.oneOf` reads one value for `EQ` and the list for `IN`, into a set. An unknown entry refuses the filter and is named; a list
  without any entry is refused with "no value".

**4. oms-ui.**
- `types/streaming.ts`: `StreamFilterOperator` gets `IN`; `RSocketStreamingService` maps `__in` to it. `OMSApiService` needs no change.
- `FilterBuilder`: a new operator `{ value: '__in', label: 'One of', types: ['enum'] }`, offered when the field's `filterOperations` contains `in`.
  Its input is a `fieldset` named after the field, with a checkbox for each value, in the order of the metamodel.
  - Ticking writes the ticked values into the rule's `value`, joined by a comma in the metamodel's order. With none ticked it is empty, so
    `hasValue` already leaves the rule out.
  - From "Equals" to "One of" the chosen value stays ticked. From "One of" to "Equals" a single ticked value stays; several are dropped.
  - A saved value that the metamodel does not have is shown, ticked, with its raw name. The user can then untick it.

```mermaid
graph LR
  B[Filter Builder: state One of NEW, LIVE] --> H[History: state__in=NEW,LIVE]
  B --> S[Stream: state IN NEW,LIVE]
  S --> P[Snapshot: state__in=NEW,LIVE]
  S --> L[Live predicate]
  H --> Q[oms-core search]
  P --> Q
```

## Contract Changes

`oms-query-api.yml`, 3.7.0 (after SPEC-0173's 3.6.0), description only; additive:

```yaml
- Enum fields support equality and `__in`, a comma-separated list of values: `state__in=NEW,UNACK,LIVE`
  finds the orders in one of these states. An unknown value in the list matches nothing; the others still apply.
```

The same in the description of `/executions/search`: `field__in=a,b` for enum fields. The stream's condition, whose operators are described in the
README of oms-streaming-service:

```json
{ "field": "state", "operator": "IN", "value": "NEW,UNACK,LIVE" }
```

Avro: none. The metamodel's `filterOperations` gets one more text for enum fields.

## Data & Persistence

None. In the browser a rule is saved as `{ "field": "state", "operation": "__in", "value": "NEW,LIVE" }`, in SPEC-0171's form.

## Events & Messaging

None on Kafka. A row that stops matching leaves by SPEC-0169's `LEAVE` event, which works on the predicate and needs no change.

## Domain, State & Orchestration

| Input | Search | Stream |
|---|---|---|
| `NEW,LIVE` | one of the two | one of the two |
| `NEW,WORKING` | NEW | refused: `"WORKING" is not one of NEW, UNACK, …` |
| `WORKING` | nothing | refused, as above |
| `,` | nothing | refused: no value |
| empty | no filter, as today | refused: no value, as today |
| `NEW,NEW` or `NEW, LIVE` | as without the repetition or the space | the same |
| two lists on one field | both apply | both apply |

## Alternatives & Decisions

- **D1 — One text with commas, not a list.** `__between` already is one. A list would need a new field in the stream's condition, in the saved
  form and in every place that compares filters.
- **D2 — Only enum fields.** For a text field a comma may be part of the value.
- **D3 — The search ignores an unknown entry, but not the filter.** Decided in the proposal. An unknown value with "Equals" stays as it is: ignored
  in the order search. Changing that is not part of this ticket.
- **D4 — "One of" depends on the metamodel.** Against an older oms-core the operator would be ignored and every order shown, so the UI offers it
  only when oms-core says that it can. The other operators keep their list by type.
- **D5 — Checkboxes, not a multi-select list.** A multi-select needs Ctrl to tick a second value. The longest list has eight values.
- **D6 — Every value ticked is still a filter.** For `cancelState` it means "has a value", so it cannot be dropped.
- No new dependency and no build change.

## Risks & Mitigations

- **Order of deployment.** oms-core, then the streaming service, then oms-ui. An older streaming service cannot read `IN` and ends the
  stream with an error, in place of wrong rows.
- **A saved filter opened with an older oms-ui.** SPEC-0171's form opens there without a filter.
- **A new enum value** (a new state) is offered by the metamodel, but the streaming service refuses it until it is built with the new contract. That is so
  for "Equals" today; the error names the value.
- **Speed.** `state in (…)` uses the same index as `state =`, once for each value; a list has eight values at most.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `OrderSpecificationsIntegrationTest#aListOfStatesFindsExactlyTheirOrders` | one order in each state; ids and count; with a second filter |
| AC-1 | integration (REST) | `QueryEntitlementIntegrationTest#aListOfStatesIsIntersectedWithEntitlement` | rows and `totalElements` |
| AC-2 | integration (REST) | `ExecutionSearchIntegrationTest#aListOfStatusesFindsExactlyTheirFills` | busted and corrected, not applied |
| AC-3 | integration; unit | `FilterCasesIntegrationTest` and `FilterCasesTest` (existing, over the extended cases); `FilterFieldsTest#everyFieldHasAMatchingCaseForEachOfItsOperators` | every case, on both sides |
| AC-4 | unit | `KafkaEventStreamProviderTest#aRowStaysWhileItsStateIsInTheList` | NEW, UNACK, LIVE sent; FILLED gives `LEAVE` |
| AC-5 | component | `FilterBuilder.test.tsx` "offers One of for enum fields only", "applies the ticked values", "a list with nothing ticked is left out", "keeps the value between Equals and One of" | what `onApply` gets |
| AC-5 | unit | `MetamodelServiceTest#theFilterableFieldsAreThoseOfTheSharedCases` (extended) | `eq` and `in` for enum fields |
| AC-6 | unit; component | `savedBlotterState.test.ts` "keeps a list of values"; `StreamingBlotter.test.tsx` "a One of filter survives a reload"; `FilterBuilder.test.tsx` "opens with the saved values ticked" | the same rule and ticks |
| AC-6 | unit | `RSocketStreamingService.test.ts` "sends One of as IN"; `OMSApiService.test.ts` "sends One of as field__in" | both requests |
| AC-7 | unit | `FilterServiceTest#refusesAListWithAnUnknownValueAndNamesIt`, `#refusesAnEmptyList` | the message |
| AC-7 | integration | `OrderSpecificationsIntegrationTest#anUnknownValueInAListMatchesNothing`, `ExecutionSearchIntegrationTest#aListOfUnknownStatusesFindsNothing` | known ones still apply; only unknown ones return nothing |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The query API is changed in oms-contracts first |
| P-02 | Specification before code, generated models only | comply | No model is written by hand; the enum values come from the generated enums |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | comply | Additive: a new operator, described in 3.7.0; oms-core is deployed first |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | comply | Only the query side changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition changes |
| P-11 | Layering and conventions | comply | Predicates in `FilterPredicates`, the live filter in `FilterService` |
| P-12 | Jackson 3 only | comply | The condition stays an immutable-by-use DTO read by Jackson 3; one more enum constant |
| P-13 | Errors and validation follow the framework specs | comply | An unknown value is refused by the stream with the existing `FilterRefusedException` |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | comply | A refused filter is logged as today |
| P-16 | Security | comply | The entitlement stays a separate AND; AC-1 tests it with a list |
| P-17 | Simplicity and dependencies | comply | No library; the list uses the existing condition and saved form |
| P-18 | Modules build standalone | comply | Each module is checked on its own |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-025-*.md`: "one of" for enum fields. `framework/query-engine.md`: the operator and its table row.
- `domain/interfaces/query-api.md`: `__in`, unknown values. `ui/admin-ui.md`: "One of" in the Filter Builder.
- `oms-streaming-service/README.md`: the operator `IN`. `log.md`: one entry.
