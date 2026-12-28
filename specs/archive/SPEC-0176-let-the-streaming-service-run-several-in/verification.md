# Verification — SPEC-0176: Let the streaming service run several instances

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Results are from the JUnit reports of the modules' own checks. `TwoInstancesIntegrationTest` starts the whole service twice against one real Kafka.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Two instances: each subscriber gets all 100 orders and 100 fills, in order | `TwoInstancesIntegrationTest#bothSubscribersGetEveryEventInOrder`; `KafkaConfigTest#eachStartHasAGroupOfItsOwn` | PASS |
| AC-2 | An instance that starts and stops costs the other nothing | `TwoInstancesIntegrationTest#anInstanceThatComesAndGoesCostsTheOtherNothing` | PASS |
| AC-3 | A new instance sends no past event as a live one | `TwoInstancesIntegrationTest#aNewInstanceSendsNoPastEvent`; `KafkaConfigTest#bothReceiversStartAtLatest` | PASS |
| AC-4 | Refused and not ready until it reads; nothing missed after the first snapshot | `TwoInstancesIntegrationTest#readinessFollowsTheReading`, `#anEventRightAfterTheFirstSnapshotArrives`; `KafkaEventStreamProviderTest#aSubscriptionBeforeTheReadingIsRefused`; `KafkaReadingHealthIndicatorTest` | PASS |
| AC-5 | Events published while Kafka was lost arrive | `TwoInstancesIntegrationTest#eventsPublishedWhileKafkaWasAwayArrive` (broker paused for 50 s), `#eventsPublishedWhileTheConsumerWasGoneArrive`; `LivePositionsTest`; `KafkaEventStreamProviderTest#aHandledRecordMovesThePosition` | PASS |
| AC-6 | No lag alert for a stopped instance, one for a running one that is behind | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` with the new cases of `rule-tests.yml` | PASS |
| AC-7 | A bad record: each instance goes on, one dead letter for each at most | `TwoInstancesIntegrationTest#aRecordThatCannotBeDecodedIsParkedOncePerInstance` | PASS |

## Goal Assessment

Several instances can run on one Kafka and each serves every event. Before, they shared one group, and each blotter missed what the other instance got:
with one shared group the test of AC-1 fails.

**Where the code differs from the design:** D8 and D9 were changed at the code review and are in the design. CLAUDE.md has no list of alerts any more, so it does not change.

**Accepted limit:** a running instance that alone loses Kafka stays "ready" and raises no alert while others read (D4, D5). Its blotters get the missed events when it is back.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract changes |
| P-02 | Specification before code, generated models only | N/A | No contract or model changes |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contract changes |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | A record read twice is dropped (orders) or replaces its row (fills), as before |
| P-09 | Commands and queries stay separate | N/A | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | Positions in the Kafka package, the check in the provider, readiness in the actuator |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | PASS | The new error reaches the client by the way of a refused filter, with a fixed text |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a passing test; those for the shared group and the kept positions fail with the old behaviour |
| P-15 | Observability | PASS | Group and positions logged, readiness, the lag alert corrected, a new rule with runbook |
| P-16 | Security | PASS | Security review without a finding; authentication and entitlement come first, as before |
| P-17 | Simplicity and dependencies | PASS | No library; compose only loses a setting |
| P-18 | Modules build standalone | PASS | Every module passed its own check |
| P-19 | Documentation follows behaviour | PASS | Three pages, the README of the service and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 3 |
| security-review | yes | 0 |
| acceptance-review | yes | 8 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | After a topic was created again, the kept position stayed at the old, higher offset and events were skipped | fixed | The position follows the last record; `LivePositionsTest#aTopicThatWasCreatedAgainGoesOnAtItsNewOffsets` failed before |
| F-2 | code-review | The new alert had no data once the broker removed an empty group without offsets, and ended | fixed | It also fires without any group while the broker is up; the new case in `rule-tests.yml` failed before |
| F-3 | code-review | One instance that alone loses Kafka raises no alert and stays ready | rejected | Accepted by the design (D4, D5); in the runbook and under Follow-ups |
| F-4 | acceptance-review | No report of the two-instance tests from the final code was on disk | fixed | The full run executed all 8 tests |
| F-5 | acceptance-review | No test really took Kafka away | fixed | `TwoInstancesIntegrationTest#eventsPublishedWhileKafkaWasAwayArrive` pauses the broker for longer than the session; orders and fills |
| F-6 | acceptance-review | `.env` of the service still set `CONSUMER_GROUP` | fixed | Line removed |
| F-7 | acceptance-review | The panel behind the new alert hides groups without members, but its text said "0 means nobody is reading" | fixed | Panel description and runbook say what a missing line means |
| F-8 | acceptance-review | A topic created again, with no record handled since, is still read from its end after a consumer is lost | rejected | As before this ticket; the limit and why the beginning would be worse are in D8 |
| F-9 | acceptance-review | `/actuator/health`, which compose checks, is also down until the instance reads | fixed | Intended; now in the README |
| F-10 | acceptance-review | The log entry stood under the day before | fixed | Moved to 2026-12-28 |
| F-11 | acceptance-review | The new test has no `@Tag("integration")` | rejected | The module runs its Kafka tests in `test` and none has the tag |

## Automated Evidence

`evidence/last-run.json`: 2026-12-28 10:04 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-streaming-service | `./gradlew check` | 0 | 30 s |
| oms-core | `./gradlew check` | 0 | 1327 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 5 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 4 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 8 s |

The streaming service's tests ran at 09:19 to 09:22 UTC, in a run that was cancelled later for lack of memory; in the run above Gradle found
them up to date, on the same code. oms-core: 1457 unit and 687 integration tests, 0 failed, 5 skipped.

The working tree also held changes that do not belong to this ticket: archive moves and other tickets under `specs/`.

## Follow-ups

- **An instance that alone loses Kafka is not reported.** It needs a metric from the instance itself, for example whether its consumers have partitions.
- **When deploying:** the old group `streaming-service-group` stays on the broker for 7 days, hidden from the alert and the panels. A load balancer should check `/actuator/health/readiness`.

## Verdict

Verdict: GOAL MET
