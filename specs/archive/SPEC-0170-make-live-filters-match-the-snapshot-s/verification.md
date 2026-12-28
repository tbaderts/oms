# Verification — SPEC-0170: Make live filters match the snapshot's

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Java tests: JUnit reports of the modules; UI tests: Vitest in `oms-ui`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The shared cases give the expected answer in the search and live | `FilterCasesIntegrationTest#theSearchAnswersEveryCaseForOrders`; `FilterCasesIntegrationTest#theSearchAnswersEveryCaseForExecutions` (evidence/oms-core-1.log); `FilterCasesTest#theLiveFilterAnswersEveryCaseForOrders`; `FilterCasesTest#theLiveFilterAnswersEveryCaseForExecutions`; `FilterFieldsTest#everyFieldHasAMatchingCaseForEachOfItsOperators` (evidence/oms-streaming-service-1.log) | PASS |
| AC-2 | Quantity 100 matches 100.0000, a time matches in the UI's format | `KafkaEventStreamProviderTest#aLiveUpdateWithTheSameQuantityAndTimeIsSent` (evidence/oms-streaming-service-1.log) | PASS |
| AC-3 | Two conditions with the same field and operator both apply | `SearchFiltersTest#everyValueOfARepeatedParameterApplies` (evidence/oms-core-1.log); `StreamFilterTest#twoConditionsWithTheSameFieldAndOperatorAreBothSent`; `OmsQueryClientTest#valuesArriveAsTyped` (evidence/oms-streaming-service-1.log); ApiClient.test.ts "sendsAListAsARepeatedParameter"; OMSApiService.test.ts "sends both conditions with the same field and operator, and ranges with one bound" (evidence/oms-ui-1.log) | PASS |
| AC-4 | A Between with one bound applies in all three | FilterBuilder.test.tsx "applies a range with only one bound"; OMSApiService.test.ts "sends both conditions with the same field and operator, and ranges with one bound"; RSocketStreamingService.test.ts "keeps a range with only one bound, and drops one with none" (evidence/oms-ui-1.log); `StreamFilterTest#aRangeMayHaveOnlyOneBound` (evidence/oms-streaming-service-1.log) | PASS |
| AC-5 | cashOrderQty > 0 sends the live update | `KafkaEventStreamProviderTest#anOrderWithACashQuantityPassesItsFilter`; `OrderMessageMapperTest#carriesTheCashQuantity` (evidence/oms-streaming-service-1.log) | PASS |
| AC-6 | A busted fill still matches its stored execType | `ExecutionBustIntegrationTest#theBustRecordNamesTheStoredValues`; `ExecutionCorrectionIntegrationTest#onlyTheCorrectedFillNamesStoredValues` (evidence/oms-core-1.log); `KafkaEventStreamProviderTest#aBustedFillStillMatchesItsStoredType` (evidence/oms-streaming-service-1.log) | PASS |
| AC-7 | A filter that cannot be answered is refused with its reason, before any row or request, with one warning | `FilterServiceTest#refusesAFieldThatCannotBeFiltered`; `FilterServiceTest#refusesAnOperatorTheFieldDoesNotHave`; `FilterServiceTest#refusesAnUnreadableValue`; `FilterServiceTest#refusesOrOverSeveralConditions`; `KafkaEventStreamProviderTest#aRefusedFilterSendsAndRequestsNothing`; `EntitledStreamIntegrationTest#aRefusedFilterEndsTheStreamWithItsReason` (evidence/oms-streaming-service-1.log) | PASS |
| AC-8 | The blotter shows the reason, and a valid filter loads next | StreamingBlotter.test.tsx "shows why a filter was refused, and loads the next one" (evidence/oms-ui-1.log) | PASS |
| AC-9 | Live and search accept the same fields and operators | `MetamodelServiceTest#theFilterableFieldsAreThoseOfTheSharedCases` (evidence/oms-core-1.log); `FilterFieldsTest#theLiveFilterAcceptsTheFieldsOfTheSharedCases` (evidence/oms-streaming-service-1.log) | PASS |

## Goal Assessment

One filter now selects the same rows in the snapshot and in the live stream. Numbers compare by value, times in milliseconds, text by the
same rules, and all conditions apply. What the live side cannot answer like the search is refused when the client subscribes. The shared cases run
against PostgreSQL and against the live filter, and a test fails when a field or operator has no matching case.

**A known limit, left out on purpose:** the browser still saves a filter without the upper bound of a range, and only one of two conditions with the
same field and operator. After a reload, or a switch between Live and History, a range with only an upper bound then filters nothing while
the toolbar counts it. The approved proposal leaves saving to SPEC-0171 (AC-1 to AC-3). Deploy the two close together.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `Execution.avsc` and `oms-query-api.yml` changed there only; the shared cases are its test fixtures |
| P-02 | Specification before code, generated models only | PASS | `StoredExecutionValues` is generated; the contract task came first |
| P-03 | Never edit generated code | PASS | No generated file in the diff |
| P-04 | Contracts evolve compatibly | PASS | `stored` is optional with a default. REST clients can see other results: `%` and `_` in `like` are literal, times compare in milliseconds, and every value of a repeated parameter applies; `query-api.md` says so. Refusing a filter on the stream is marked BREAKING in the proposal |
| P-05 | Every state change is recorded in the event log | PASS | The event log is unchanged; `OrderEventAppender` only adds a field to a message |
| P-06 | Kafka only through the transactional outbox | PASS | The bust record is staged in the outbox as before |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | PASS | The search only reads |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changes |
| P-11 | Layering and conventions | PASS | The controllers only read the parameters; the rules are in `service` |
| P-12 | Jackson 3 only | PASS | No `com.fasterxml` databind or core import is added |
| P-13 | Errors and validation follow the framework specs | PASS | REST errors are unchanged; a refused stream ends with an RSocket error that names the condition |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test. Not every test was seen red first: the predicates of oms-core (T-7, T-8) were written together with their tests, and three tests of T-10 passed at once |
| P-15 | Observability | PASS | One warning for each refusal with the principal, in place of one for each event |
| P-16 | Security | PASS | Values are bound parameters and URI variables, field names come from fixed lists; the entitlement is applied as before |
| P-17 | Simplicity and dependencies | PASS | No library; `java-test-fixtures` is a Gradle plugin (design D2) |
| P-18 | Modules build standalone | PASS | Each module, and every consumer of oms-contracts, passed its own check |
| P-19 | Documentation follows behaviour | PASS | FR-025, Query Engine, Query API, Message API, Real-time Streaming, Admin UI, the README and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 2 |
| security-review | yes | 0 |
| acceptance-review | yes | 4 |

The security review was done by reading the code. The acceptance review's verdict is MET.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A range with only an upper bound is lost on a reload or a switch between Live and History; all rows show while one filter is counted | rejected | Confirmed, out of scope: saving filters is SPEC-0171, AC-1 to AC-3. See Goal Assessment |
| F-2 | code-review | The log lines of a subscription print the client's filter as it came, so a line break in it can forge a log line | rejected | Confirmed, older than this ticket; see Follow-ups. The new refusal message replaces control characters |
| F-3 | acceptance-review | The same limit as F-1 has to be stated | fixed | Stated in the Goal Assessment |
| F-4 | acceptance-review | REST clients can see different results | fixed | Described in `query-api.md`, and named under P-04 |
| F-5 | acceptance-review | `admin-ui.md` lacked the one-bound range and the refusal, and listed wrong operators | fixed | Corrected |
| F-6 | acceptance-review | Nothing checked that each field and operator has a case | fixed | Fixed test-first: `FilterFieldsTest#everyFieldHasAMatchingCaseForEachOfItsOperators`; the missing cases were added |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 14:25 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 24 s |
| oms-core | `./gradlew check` | 0 | 1937 s |
| oms-streaming-service | `./gradlew check` | 0 | 209 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 186 s |
| oms-price-service | `./gradlew check` | 0 | 25 s |
| oms-ui | `npm --prefix frontend test` | 0 | 63 s |
| oms-ui | `npm --prefix frontend run lint` | 0 | 5 s |
| oms-ui | `./gradlew check` | 0 | 38 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 3 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 1 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 4 s |

The first full run failed on one knowledge-base test: `message-api.md` listed the nested record `StoredExecutionValues` as an interface of its own. That
entry was removed. The second run repeated the knowledge-base commands and reused the passed runs of the other modules, whose files had not changed.

The working tree also held uncommitted changes of SPEC-0168. The policy warnings about `docker-compose.yml` and about the Gradle files of the simulator, the price
service and oms-ui are theirs.

## Follow-ups

- SPEC-0171 (written, waits for approval): saved filters keep every condition.
- The streaming service's log lines for a subscription should show the filter without control characters: `TradeBlotterController`,
  `KafkaEventStreamProvider`, `OmsQueryClient`.

## Verdict

Verdict: GOAL MET
