# Verification — SPEC-0175: Filter a field on several values

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Java results are from the JUnit reports of the modules' own checks, the UI's from its test run.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A list of states: exactly these orders, counted, with other filters and entitlement | `OrderSpecificationsIntegrationTest#aListOfStatesFindsExactlyTheirOrders`; `QueryEntitlementIntegrationTest#aListOfStatesIsIntersectedWithEntitlement` | PASS |
| AC-2 | A list of statuses: exactly the busted and corrected fills | `ExecutionSearchIntegrationTest#aListOfStatusesFindsExactlyTheirFills` | PASS |
| AC-3 | The shared cases with "one of" answer alike on both sides | `FilterCasesIntegrationTest` (both tests); `FilterCasesTest` (both tests); `FilterFieldsTest#everyFieldHasAMatchingCaseForEachOfItsOperators` | PASS |
| AC-4 | The row stays from NEW to LIVE and leaves when filled | `KafkaEventStreamProviderTest#aRowStaysWhileItsStateIsInTheList` | PASS |
| AC-5 | "One of" for enum fields only; nothing ticked leaves the rule out | `FilterBuilder.test.tsx` "offers One of for enum fields only", "applies the ticked values", "a list with nothing ticked is left out", "keeps the value between Equals and One of"; `MetamodelServiceTest#theFilterableFieldsAreThoseOfTheSharedCases` | PASS |
| AC-6 | The same values after a reload and between Live and History | `savedFilters.test.tsx` "a list of values goes from Live to History and back, and over a reload"; `savedBlotterState.test.ts` "keeps a list of values"; `StreamingBlotter.test.tsx` "a One of filter survives a reload"; `FilterBuilder.test.tsx` "opens with the saved values ticked"; `RSocketStreamingService.test.ts` "sends One of as IN"; `OMSApiService.test.ts` "sends One of as field__in" | PASS |
| AC-7 | An unknown value: refused by name in a stream, matches nothing in a search | `FilterServiceTest#refusesAListWithAnUnknownValueAndNamesIt`, `#refusesAnEmptyList`; `OrderSpecificationsIntegrationTest#anUnknownValueInAListMatchesNothing`; `ExecutionSearchIntegrationTest#aListOfUnknownStatusesFindsNothing` | PASS |

## Goal Assessment

One blotter can now show the open orders: "One of" NEW, UNACK and LIVE in the Filter Builder gives the same rows in the live blotter and in the history. A list never widens
a result by mistake: before the ticket the order search ignored `state__in` and returned every order.

**Left out on purpose:** lists for text fields, whose values may contain a comma (design D2).

**Where the code differs from the design:** the shared cases have no fill without a status, because a stored fill always has one. The order fields cover that case.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only the query API and the shared filter cases in oms-contracts change |
| P-02 | Specification before code, generated models only | PASS | The contract came first; no model changes |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | PASS | 3.7.0, a description only; the UI offers "One of" only if the metamodel names `in` |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No update or idempotency rule |
| P-09 | Commands and queries stay separate | PASS | Only the query side, read-only |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | One predicate for both searches, next to those for text, number and time |
| P-12 | Jackson 3 only | PASS | No JSON code in the diff |
| P-13 | Errors and validation follow the framework specs | PASS | A list with an unknown value is answered without it in a search; a stream refuses the filter with the reason |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a passing test, seen failing before; "sends One of as field__in" passed at once and guards what the UI relies on |
| P-15 | Observability | PASS | One warning for a condition with an unknown value |
| P-16 | Security | PASS | The entitlement is part of every query (AC-1); values go to the database as enum constants, never as text |
| P-17 | Simplicity and dependencies | PASS | No library; the list is one text, as a range already is |
| P-18 | Modules build standalone | PASS | Every module passed its own check |
| P-19 | Documentation follows behaviour | PASS | Seven pages, the README of the service and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes | 5 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A search logged one line for each unknown value of a list, so one request could write thousands | fixed | One line for a condition; `OrderSpecificationsIntegrationTest#unknownValuesInAListAreLoggedOnce` failed before with 51 lines. The raw text is logged as for every other filter |
| F-2 | acceptance-review | No test took a list from Live to History and back | fixed | `savedFilters.test.tsx` "a list of values goes from Live to History and back, and over a reload"; it passed at once |
| F-3 | acceptance-review | A SPEC-0174 test comment was moved to the wrong test | fixed | Moved back |
| F-4 | acceptance-review | The index lines of FR-018 and FR-025, and FR-018 itself, were stale | fixed | Texts corrected |
| F-5 | acceptance-review | "One of" to "Equals" kept a value that the field no longer has; the search ignores it and shows every order | fixed | The value is dropped; `FilterBuilder.test.tsx` "drops a value that the field no longer has when One of becomes Equals" failed before |
| F-6 | acceptance-review | A new test stood between another test and its comment | fixed | Moved |

## Automated Evidence

`evidence/last-run.json`: 2026-12-28 08:40 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 29 s |
| oms-core | `./gradlew check` | 0 | 1844 s |
| oms-streaming-service | `./gradlew check` | 0 | 163 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 137 s |
| oms-price-service | `./gradlew check` | 0 | 17 s |
| oms-ui | `npm --prefix frontend test` | 0 | 49 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 4 s |
| oms-ui | `./gradlew check` | 0 | 28 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 3 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 9 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 10 s |

The working tree also held changes that do not belong to this ticket: `docker-compose.yml` and archive moves under `specs/`.

## Follow-ups

- None for the code. **When deploying: oms-core first, then the streaming service, then oms-ui.** An older streaming service ends a stream with such a filter with an error.

- **`DeadLetterReaderTest#unreachableBrokerFailsWithinTheBound` has too little headroom on a loaded laptop.** It ran over its 3 s limit in the first full run, while the JVM loaded classes, and passed in the later ones. Not part of this ticket; SPEC-0140 recorded the same.

## Verdict

Verdict: GOAL MET
