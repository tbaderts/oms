# Verification — SPEC-0102: Make order validation rule-based and complete

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test reports: `oms-core/build/test-results/{test,integrationTest}`. The verify run's log is
`evidence/oms-core-1.log`; test results were cleaned before it, so every test below ran in it.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | LIMIT with price 0 / -1 → 400 FAILED "Price must be positive", nothing written | `OrderValidationIntegrationTest#limitOrderWithNonPositivePriceIsRefused` [0], [-1]: 400, `$.status` FAILED, message, 0 rows in `orders` (clOrdId), `order_events` (commandId), `outbox` (correlationId); `OrderRulesTest#eachRuleRefusesItsCase` (price-positive) | PASS |
| AC-2 | stopPx ≤ 0 refused; STOP_LIMIT without price refused | `ValidateOrderTaskTest#stopWithNonPositiveStopPxIsRefused` (STOP, STOP_LIMIT × 0, -1), `#stopLimitWithoutPriceIsRefused` (real `OrderRules` through the task); `OrderRulesTest` cases stop-px-positive, stop-limit-needs-price | PASS |
| AC-3 | Unknown / inactive instrument refused on HTTP and Kafka, nothing persisted | `OrderValidationIntegrationTest#unknownInstrumentIsRefused` (ZZZZ), `#inactiveInstrumentIsRefused` (inactive ZZZI row); `CommandListenerKafkaIntegrationTest#createForUnknownInstrumentIsNotPersisted` (command_log REFUSED, reason names ZZZZ, no `orders` row) | PASS |
| AC-4 | Unknown / inactive account refused, nothing persisted | `OrderValidationIntegrationTest#unknownAccountIsRefused` (ACC-NOPE), `#inactiveAccountIsRefused` (inactive ACC-INACTIVE row) | PASS |
| AC-5 | Seeded instrument/account with positive prices accepted as before; existing suites pass | `OrderValidationIntegrationTest#validOrderForSeededInstrumentAndAccountIsAccepted` (LIMIT, STOP, STOP_LIMIT: 201, UNACK as today, one `order_events` row); `ReferenceDataSeedTest#seedCoversScriptsAndClients`; `LiquibaseMigrationIntegrationTest`; the whole `integrationTest` suite (91 classes) green with set-up-only changes to two pre-existing tests | PASS |
| AC-6 | `OrderPlaceCmd` price 0 → 400 `placement-refused`, no market order | `OrderPlaceIntegrationTest#refusesNonPositivePlacementPrice` (0, -1: problem type and detail, placeQty and txNr unchanged, no child); `ValidatePlacementTaskTest` | PASS |
| AC-7 | Every rule id has a pass and a refuse case; guard fails on a rule without one | `OrderRulesTest#eachRulePassesItsCase`, `#eachRuleRefusesItsCase` (18 ids), `#everyDeclaredRuleHasACase` (both directions, at least one refusing case each), `#ruleIdsAreUnique`, `#noMarketOrderRulePassesForAnUnknownParent` | PASS |
| AC-8 | Pre-existing rules refuse with the same messages | `OrderRulesTest` cases for the 13 pre-existing rules with literal messages; `#rulesAreDeclaredInEvaluationOrder`; `ValidateOrderTaskTest` existing methods unchanged + `#firstFailingRuleWins`; `ClientOrderIntegrationTest` | PASS |

## Goal Assessment

Goal: data-driven rules with one test per rule; positive price and stop price; instrument and account
checked against reference data; close C-2 and TD-4.

- Rules are a declared list of named records (`OrderRules`), each with an id, applies-to, check and
  message, evaluated by `ValidateOrderTask`; "data-driven" is declared-in-code, not runtime-configured,
  as the approved proposal assumption says.
- Every rule id has its own pass and refuse test, guarded so a new rule without a case fails the build.
- The missing checks exist: positive price and stop price, a price on STOP_LIMIT, a positive
  placement price, and known and active instrument and account in new `instrument` / `account`
  tables (changelog 027, seeded).
- TD-4 moved to "Resolved" in the register with a pointer to this ticket; FR-002 is `implemented`.

Deliberate limits (proposal scope): no admin API for reference data, no sync with the price
service's catalogue, `securityId` not checked, execution and lifecycle validation unchanged. The
inactive-versus-absent distinction is proven by the integration tests (the unit cases mock the
service). No material gap.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract change. |
| P-02 | Specification before code, generated models only | N/A | No API or message change; rules read the generated `Order`. |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` touched. |
| P-04 | Contracts evolve compatibly | N/A | No contract change; behaviour change marked BREAKING in the proposal. |
| P-05 | Every state change is recorded in the event log | PASS | No new state change; refused creates write nothing (AC-1 asserts no event); accepted create writes its event (AC-5). |
| P-06 | Kafka only through the transactional outbox | PASS | No Kafka publishing added; `KafkaOutboxArchitectureTest` green, allow list unchanged. |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `027-reference-data.yaml` with tag and rollbacks, seed CSVs; no existing changelog edited; entities validate (`LiquibaseMigrationIntegrationTest`). |
| P-08 | Concurrency and idempotency are explicit | PASS | Read-only tables with primary keys on natural keys; validation deterministic, so a redelivered refusal is refused again. |
| P-09 | Commands and queries stay separate | PASS | Rules and `ReferenceDataService` are command-side; `CommandQuerySeparationArchitectureTest` green. |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Validation stays in `ValidateOrderTask` / `ValidatePlacementTask`; pipeline unchanged (`CommandPipelineSequenceTest` green, list not edited); `StateTransitionArchitectureTest` green. |
| P-11 | Layering and conventions | PASS | Entities in `.model`, repositories in `.repository`, service and rules under `.service`; constructor injection; `LayeringArchitectureTest` green with no list widened. |
| P-12 | Jackson 3 only | N/A | No JSON binding added. |
| P-13 | Errors and validation follow the framework specs | PASS | Same refusal shapes (CommandResult FAILED; `placement-refused`); validation-engine status note updated. |
| P-14 | Test first, every AC proven by an automated test | PASS | Tests written red first (seed, rules, task, placement); every AC row above. |
| P-15 | Observability | PASS | Refusal logged at INFO with rule id and clOrdId; existing task metrics and spans unchanged. |
| P-16 | Security | PASS | Input checked against reference data at the command boundary; refusal echoes only the client's own value. |
| P-17 | Simplicity and dependencies | PASS | Two records and one component; no engine, cache or new dependency. |
| P-18 | Modules build standalone | PASS | oms-core only; `./gradlew check` green. |
| P-19 | Documentation follows behaviour | PASS | FR-002 (rule table, implemented), FR index, order-capture, validation-engine, TD-4 resolved, new `domain/model/reference-data.md` linked from index and glossary, `order.md`; okf-check 0 errors. |

## Independent Review

spec-reviewer verdict: **MET**, all ACs proven, all policies PASS, five minor findings:

1. verification.md unfilled — fixed (this document).
2. The first verify log was a cached `UP-TO-DATE` check — fixed: test results cleaned
   (`cleanTest cleanIntegrationTest`) and `spec verify` re-run, so the evidence log shows the tests.
3. The "parent not found → passes" branch of `no-market-order-under-client-order` had no test —
   fixed: `OrderRulesTest#noMarketOrderRulePassesForAnUnknownParent`.
4. Inactive unit cases are indistinguishable from absent ones (mocked service) — accepted; the
   inactive path is cited from the integration tests only (AC-3, AC-4 rows).
5. Recorded deviations: ACC-E2E not seeded (plan brief; e2e uses ACC-SMOKE), CSV separator `,`
   instead of `;` (no name has a comma; the seed test checks column counts), fully qualified field in
   `ExecutionViewQueryIntegrationTest` — the last one fixed with imports; the others accepted.

## Automated Evidence

`evidence/last-run.json`: policy check PASS (changes since main, merge-base 789d88cf); oms-core
`.\gradlew.bat check` exit 0 (log `evidence/oms-core-1.log`), run after cleaning test results.

## Follow-ups

- SPEC-0103: give every seeded account (027-accounts.csv) high USD limits; add limit rules after
  `account-known` in `OrderRules`.
- Reference data maintenance without a release (admin API or import) and sync with the price
  service's `InstrumentCatalog` remain out of scope (proposal).
- `LoadSuiteRunnerTest` and the compose smoke scripts run only against a live stack; their values
  (load-account, ACC-SMOKE, ACC-PERF, AAPL) are seeded and pinned by `ReferenceDataSeedTest`, but
  were not executed here.

## Verdict

Verdict: GOAL MET
