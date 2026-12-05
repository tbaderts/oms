# Verification — SPEC-0109: Enforce architecture policies in the build

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All test results are from the `spec verify` run of 2026-12-05 11:22Z (`./gradlew check`, 790 s,
evidence/oms-core-1.log; JUnit XML in `oms-core/build/test-results/{test,integrationTest}/`):
`test` 750 tests, 0 failures, 1 skip (the opt-in load suite); `integrationTest` 403 tests, 0 failures.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | P-06 test passes on production; fixtures outside the allowed set reported, naming P-06 and the class | `KafkaOutboxArchitectureTest#productionClassesComply`, `#reportsKafkaTemplateOutsideAllowedSet`, `#reportsMessagePublisherOutsideAllowedSet`, `#reportsDeadLetterSenderOutsideAllowedSet` (4/4 pass). `assertViolation` requires an `AssertionError` containing `P-06` and the fixture's FQN | PASS |
| AC-2 | P-09 both directions | `CommandQuerySeparationArchitectureTest#productionClassesComply`, `#reportsQueryControllerReachingCommandPath`, `#reportsQueryServiceUsingCommandModel`, `#reportsCommandControllerUsingQueryModel` (4/4 pass) | PASS |
| AC-3 | P-10 Order state only in tasks, explicit exception list with reasons | `StateTransitionArchitectureTest#productionClassesComply`, `#reportsStateWriteOutsideTask`, `#reportsSetterStateWriteOutsideTask`, `#reportsCancelStateWriteOutsideTask`, `#reportsStateWriteByMethodReferenceOutsideTask`, `#exceptionListHasNoStaleEntries` (6/6 pass). `STATE_WRITE_EXCEPTIONS` = `{PendingRequestResolver: reason}` | PASS |
| AC-4 | P-11 four rules | `LayeringArchitectureTest#productionClassesComply` (5 rule constants), `#reportsControllerUsingRepository`, `#reportsRepositoryUsingService`, `#reportsFieldInjection`, `#reportsSetterInjection`, `#reportsClassOutsideAllowedPackages` (6/6 pass) | PASS |
| AC-5 | A production violation fails `./gradlew test`, naming policy and class; tests untagged | Mutation check (tasks.md Notes): removing `OutboxRelay` from `KAFKA_ALLOWED_CLASSES` and `PendingRequestResolver` from `STATE_WRITE_EXCEPTIONS` made `./gradlew test` fail ("Rule 'P-06 …'" naming `org.example.oms.service.OutboxRelay`; "Rule 'P-10 …'" naming `…tree.PendingRequestResolver`); restored. Fixture tests prove id + FQN in the message. No `@Tag` in `org.example.oms.architecture`; the suites are in `build/test-results/test/`; `TestTierGuardTest` passes | PASS |
| AC-6 | `check` writes XML + HTML JaCoCo report with integration data; no coverage gate | `node oms-core/scripts/coverage-report-check.mjs` exit 0 after this run: both files under `build/reports/jacoco/test/`; `OrderSpecifications` (referenced only by `OrderSpecificationsIntegrationTest`) 26 lines covered; module 5493/6472 lines (84.9 %). `build.gradle` has no `violationRules` / `jacocoTestCoverageVerification` | PASS |
| AC-7 | No Jackson 2 import; `JsonHelper` matches the app mapper; unchecked exception | `JsonHelperTest#serializesNestedObjectAndInstantLikeTheApplicationMapper` (compares with Boot's `JacksonAutoConfiguration` `JsonMapper`), `#throwsUncheckedForUnserializableValue` (2/2 pass; red first on Jackson 2 with `InvalidDefinitionException`). `grep -rE "import com.fasterxml.jackson.(databind\|core\|datatype)" oms-core/src`: no match. `spec check`: no R03 | PASS |
| AC-8 | okf-check 0 errors; no TD-1 row; Check lines name tests; testing.md names task and path | `okf-check`: 211 concepts, 0 errors (262 pre-existing drift warnings, none in changed files). `grep "| TD-1 |"`: 0. P-06/P-09/P-10/P-11 Check lines name `KafkaOutboxArchitectureTest`, `CommandQuerySeparationArchitectureTest`, `StateTransitionArchitectureTest`, `LayeringArchitectureTest`; no `JsonHelper` in the policy file. `testing.md` names `jacocoTestReport` and `build/reports/jacoco/test/jacocoTestReport.xml` | PASS |
| AC-9 | Architecture tests < 15 s | Sum of suite `time` in this full run: 4.114 + 0.437 + 0.439 + 0.340 = 5.33 s; warm-daemon filtered runs 4.93 s and 4.59 s (tasks.md Notes) | PASS |

## Goal Assessment

The goal was: P-06, P-09, P-10 and P-11 fail the build instead of relying on review; oms-core gets
a coverage report; `JsonHelper` moves to Jackson 3; TD-1 and C-8 close. All of that is in place:

- the four policies are ArchUnit rules in `./gradlew test`, so they also run in `buildAll`, `check`
  and CI;
- `check` produces one JaCoCo report from both suites;
- no Jackson 2 data-binding import is left in oms-core;
- TD-1 is out of the register.

C-8 is not written down in the repository, so there is nothing to strike textually.

Residual limits, by design:
- The rules check direct dependencies, and P-09's query side is defined by name and interface.
- P-11's package rule cannot see behavioural layering beyond the four rules.
- `PendingRequestResolver` stays an exception, which the proposal puts out of scope.

None of these is a gap against the goal.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched. |
| P-02 | Specification before code, generated models only | N/A | No API or message change. |
| P-03 | Never edit generated code | PASS | Generated `*Api` interfaces are only read by the tests. |
| P-04 | Contracts evolve compatibly | N/A | No contract change. |
| P-05 | Every state change is recorded in the event log | N/A | No write path changed. |
| P-06 | Kafka only through the transactional outbox | PASS | No production change. Now enforced by `KafkaOutboxArchitectureTest`; `R04` kept. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. |
| P-08 | Concurrency and idempotency are explicit | N/A | No command or update path changed. |
| P-09 | Commands and queries stay separate | PASS | Enforced by `CommandQuerySeparationArchitectureTest`. |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Enforced by `StateTransitionArchitectureTest`. The one exception was declared in the design and is in the test with its reason. |
| P-11 | Layering and conventions | PASS | Enforced by `LayeringArchitectureTest`. New test code is plain JUnit 5 in `org.example.oms.architecture`; fixtures sit outside the scanned packages (D5). |
| P-12 | Jackson 3 only | PASS | `JsonHelper` uses `tools.jackson.databind.json.JsonMapper`; R03 clean. |
| P-13 | Errors and validation follow the framework specs | PASS | `JsonHelper` lets Jackson's unchecked exception propagate; nothing swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC traced above. Red then green recorded for `JsonHelper`; fixtures prove each rule. |
| P-15 | Observability | N/A | No runtime flow changed. |
| P-16 | Security | N/A | No input boundary, secret or entitlement touched. |
| P-17 | Simplicity and dependencies | PASS | ArchUnit 1.4.2 is test scope only, and the jacoco plugin is built into Gradle. Both are in design D1/D2 with alternatives, which answers the R10 warn. |
| P-18 | Modules build standalone | PASS | Changes are inside oms-core; `cd oms-core && ./gradlew check` passed standalone. |
| P-19 | Documentation follows behaviour | PASS | Updated `architecture-policies.md`, the debt register, `service-template.md`, `delivery/testing.md` and `framework/state-machine.md` §9.3 (stale coverage command). |

## Independent Review

The spec-reviewer agent's verdict was MET, with these findings:

1. **[major] The P-06 rule missed the `DeadLetterSender` publishing port, and the allowed set took
   the whole `org.example.oms.kafka.errors..` package.** Fixed (reopened to implement):
   - `DeadLetterSender` is now a rule target, with fixture `P06DeadLetterSenderFixture`.
   - The error-policy classes are listed by name, which narrows the list.
   - Production still complies. The design records the change.
2. **[minor] The design said `Order` has `@Setter` on `txNr` only, but `state` and `cancelState`
   have setters too; only the builder `state` path had a fixture.** Fixed: the design Context is
   corrected, and `P10SetterFixture` and `P10CancelStateFixture` were added.
3. **[minor] `callMethodWhere` misses method references.** Fixed: the rule uses `accessTargetWhere`
   on code-unit accesses, so calls and method references both count. `P10MethodReferenceFixture`
   proves it.
4. **[minor] verification.md not filled.** Fixed: this document.
5. **[minor] The first verify run took 3 s because every task was UP-TO-DATE.** Superseded: the
   final verify run executed every task (790 s, see Automated Evidence).
6. **[minor, AC-4 note] No fixture for `@jakarta.inject.Inject`.** Accepted: `jakarta.inject` is not
   on oms-core's classpath, so no production class can use it today. Listed under Follow-ups.

## Automated Evidence

`evidence/last-run.json`:
- ran at 2026-12-05T11:22:46Z; result `pass`; modules oms-core and oms-knowledge-base.
- Policy check: 0 errors and 1 warn (R10 P-17 on `build.gradle`, addressed by design D1/D2).
- `./gradlew check` in oms-core: exit 0 after 790 s (evidence/oms-core-1.log). It ran `test`,
  `integrationTest` and `jacocoTestReport`.
- None of the integration tests that time out under load failed, so no re-run was needed.

## Follow-ups

- A coverage threshold, once a baseline is agreed (out of scope by the proposal).
- Move `PendingRequestResolver`'s state write into a task, then remove the last P-10 exception.
- SPEC-0099: if its redrive publishes outside the outbox, add that one class to
  `KAFKA_ALLOWED_CLASSES` with its reason and ticket id. The `ArchitectureRules` Javadoc and
  `delivery/testing.md` say how.
- Optional: a fixture for `@jakarta.inject.Inject` if that dependency ever enters oms-core.

## Verdict

Verdict: GOAL MET
