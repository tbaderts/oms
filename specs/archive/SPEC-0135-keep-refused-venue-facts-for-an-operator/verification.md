# Verification — SPEC-0135: Keep refused venue facts for an operator

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test below ran in the `spec verify` run of 2026-12-17 10:28 UTC, the second run, made after the review
fixes (`evidence/oms-core-1.log`, `./gradlew check`). Its JUnit report is in
`oms-core/build/test-results/test` (unit) or `oms-core/build/test-results/integrationTest`, with no
failure, error or skip in any class named here. `VenueFactRefusalIntegrationTest` runs against
Kafka and PostgreSQL in Testcontainers, through the real listener, error handler and redrive
endpoint.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A fill on an expired order: one dead letter with the original key and bytes and the reason; nothing applied; one `REFUSED` row; the partition moves on | `VenueFactRefusalIntegrationTest#fillOnAnExpiredOrderIsDeadLetteredAtOnce`: the order is expired with `OrderExpireCmd`; exactly one record on `<command topic>.oms-core.DLT` under the order's key, on the source partition, its value equal to the bytes read back from the command topic at the fill's offset; exception message contains `ExecutionCreateCmd refused` and `Order must be in LIVE state`, cause `VenueFactRefusedException`; no execution, event count unchanged, state `EXP`; one command-log row for the fill's `commandId`, `REFUSED`; the command sent behind it under the same key is `APPLIED`, and the listener received it less than `kafka.error-policy.retry-for` after the refused fill | PASS |
| AC-2 | An overfill: one dead letter with `exceed orderQty`; `cumQty` unchanged | `VenueFactRefusalIntegrationTest#overfillIsDeadLettered`: LIVE order of 100, fill of 150; one dead letter whose message contains `exceed orderQty`; no execution, `cumQty` 0, state `LIVE` | PASS |
| AC-3 | Of the fifteen types, a non-repeat refusal over Kafka is dead-lettered exactly for the six kept types | `CommandListenerTest#refusalIsKeptExactlyForVenueFacts` (fifteen rows against the real `CommandRegistrations`): `handle` throws `VenueFactRefusedException` for the six, returns for the nine. `KafkaConsumerConfigTest#keptRefusalIsNotRetried`: that exception, wrapped as the container wraps it, gets the no-retry back-off. `CommandRegistryTest#refusalPolicyOfEachType`. End to end: `VenueFactRefusalIntegrationTest#refusedLifecycleFactsOfTheVenueAreDeadLettered` (accept, reject, cancel, cancel reject and replace on an expired order: five dead letters, each type once, five `REFUSED` rows, no event) and the fill tests of AC-1 and AC-2; for a final type `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged` (a refused `OrderCancelRequestCmd`: one `REFUSED` row, no dead letter, the command behind it applied) | PASS |
| AC-4 | A repeat of an applied fill (same `commandId`; same `execId` under another `commandId`) is refused and acknowledged | `VenueFactRefusalIntegrationTest#repeatsAreAcknowledged`: the order is `FILLED` by the fill; the same record again is `REFUSED` as a duplicate; the same `execId` under a new `commandId` is `REFUSED` with `Execution already applied`; no dead letter for the key; one execution, `cumQty` 100. `DeduplicateExecutionTaskTest` (3 tests); `CommandListenerTest#repeatOfAKeptTypeIsAcknowledged`; `CommandRegistryTest#aRepeatedFillIsARepeatNotADuplicate` | PASS |
| AC-5 | REST: status and body as before, no dead letter; a stored `execId` always answers `Execution already applied` (400) | `VenueFactRefusalIntegrationTest#restRefusalIsAnsweredAndNotDeadLettered`: fill on an expired order answers 400, `FAILED`, message `Execution processing failed: Order must be in LIVE state for execution, current state: EXP`; a repeated fill on a `FILLED` order answers 400, `FAILED`, message contains `Execution already applied`; no dead letter for either order. `CommandControllerWebMvcTest` refusal tests unchanged by this ticket and green | PASS |
| AC-6 | Redrive after the accept applies the fill once; redrive while still UNACK makes a second dead letter | `VenueFactRefusalIntegrationTest#redriveAppliesOnceTheCauseIsGone`: fill on an UNACK order is dead-lettered (`current state: UNACK`); after the accept, the redrive endpoint (real filter chain, ops token) answers 200; one execution, `cumQty` 10, command-log outcomes `[REFUSED, APPLIED]`, still one dead letter. `#redriveWhileStillRefusedIsDeadLetteredAgain`: two dead letters with the same bytes, no execution, state `UNACK`, outcomes `[REFUSED, REFUSED]` | PASS |
| AC-7 | `kafka.dead.letters{…exception="VenueFactRefusedException"}` +1, `oms.commands.consumed{outcome="refused"}` +1, `failed` +0 | `VenueFactRefusalIntegrationTest#fillOnAnExpiredOrderIsDeadLetteredAtOnce`: the dead-letter counter with tags `service=oms-core`, `topic=<command topic>`, `side=consumer`, `exception=VenueFactRefusedException` grows by exactly 1; `oms.commands.consumed{type=ExecutionCreateCmd, outcome=refused}` by 1; `outcome=failed` by 0 | PASS |
| AC-8 | `oms-dead-letters` fires for oms-core and the command topic | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` (`promtool test rules` on the provisioned rules), with the case "a refused venue fact fires oms-dead-letters for oms-core and the command topic" in `src/test/resources/alerting/rule-tests.yml`: no alert before the series appears, alert with `service_name="oms-core"`, `topic="commands"` after | PASS |
| AC-9 | One WARN line naming type, order id, reason and dead-letter topic; no ERROR line | `VenueFactRefusalIntegrationTest#oneWarnLineAndNoError` (Logback list appender on the root logger): exactly one WARN event that contains `ExecutionCreateCmd`, the order id, `Order must be in LIVE state` and the dead-letter topic; no ERROR event that names the order, and none from `org.example.oms.config` or `org.springframework.kafka` | PASS |

## Goal Assessment

The goal, part by part:

- **A venue fact that oms-core refuses is no longer acknowledged and forgotten.** Over Kafka, a
  refused fill, accept, reject, cancel, cancel reject or replace that is not a repeat is written to
  `commands.oms-core.DLT` at once, shown end to end for all six types (AC-1, AC-2, AC-3).
- **Decide per command type whether a refusal is final.** `RefusalPolicy` is a required attribute
  of every `CommandType`; a type without it does not build
  (`CommandRegistryTest#missingRefusal_isNamedWithTheType`). Six kept, nine final.
- **With its payload and reason, so that an operator can apply or book it.** The dead letter has
  the original bytes and `<type> refused: <reason>`; the redrive applies it once the cause is gone
  (AC-6). "Book" has no function in the OMS: the runbook tells the operator to book it outside,
  as the approved proposal says.
- **An alert fires on every one.** The existing rule fires on any growth of the counter (AC-8).
- **Closes R-5.** Recorded in `oms-knowledge-base/log.md` (2026-12-17).

Where the result is narrower than the goal's words. Each of these is named in the approved
proposal or was found by the review:

- **The alert is per service and topic, not per fact.** While it fires, further refused facts
  raise no new notification; it resolves five minutes after the last one, whether or not anyone
  acted; and a dead letter within five minutes after a restart of oms-core can be missed (the
  rule's known blind spot, named in the proposal). The dead letter and the `REFUSED` row are
  written all the same. A rule of its own is noted on SPEC-0140.
- **The payload is kept for seven days** (the dead-letter topic's broker retention). After that
  only the `REFUSED` row with the reason remains. SPEC-0146 keeps the payload in the command log.
- **REST is unchanged**: a venue fact refused over the command API is answered 400 and not kept;
  the caller has it.
- **`OrderExpireCmd` and the execution bust, whack and correct types are final.** No venue sends
  them over Kafka today; when an adapter does, the type's flag changes.

Two consequences found during verification, not in the proposal:

- **A replayed order event in oms-exchange-simulator now raises a dead letter and the alert.**
  The simulator sends each accept with a fresh `commandId`, so a second accept for an order that
  is already LIVE is refused by state, is not a repeat, and is kept. The design said the
  simulator's ids are all derived; that was wrong and is corrected there. It needs the simulator
  to see an order event twice (a restart before its offset commit). Nothing needs booking for
  such a record; the runbook says so. Fix: SPEC-0151.
- **A venue fill refused on a stale `expectedVersion` is kept too**, where it was acknowledged
  (`ExpectedVersionIntegrationTest#staleVersionIsRefusedOverKafka`, changed from no dead letter to
  one). That follows from AC-3: a version mismatch is not a repeat. Such a record cannot be
  redriven, since the redrive sends the same version again; the runbook says so. The simulator
  sets no `expectedVersion`.

## Policy Review

Answered against the working-tree diff of this ticket's files (the tree also holds the
uncommitted changes of SPEC-0133 and SPEC-0134; the `R09` and `R10` warnings of the policy check
are about SPEC-0133's files).

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or schema change. One REST message changes (a repeated fill says `Execution already applied`); the status and the `CommandResult` shape do not |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` changed |
| P-04 | Contracts evolve compatibly | N/A | No contract touched |
| P-05 | Every state change is recorded in the event log | PASS | A refusal changes no state; the tests assert the event count is unchanged (AC-1, AC-3). `OrderEventAppender` not touched by this ticket |
| P-06 | Kafka only through the transactional outbox | PASS | No new Kafka write path: the listener throws, and the container's existing error handler writes the dead letter with the existing `deadLetterTemplate`. `KafkaOutboxArchitectureTest` passed |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Repeats are recognised on both keys, `(orderId, commandId)` and `(orderId, execId)`, before anything is written and under the order's lock; the unique constraint stays (AC-4). Two limits of "repeat by id alone" are stated in the pattern page (review findings 5, 6) |
| P-09 | Commands and queries stay separate | PASS | Command path only; `CommandQuerySeparationArchitectureTest` passed |
| P-10 | State transitions go through the state machine and task pipeline | PASS | No transition added. The repeat check is a pipeline task (`DeduplicateExecutionTask`), pinned in `CommandPipelineSequenceTest` |
| P-11 | Layering and conventions | PASS | `VenueFactRefusedException` beside `UndecodableCommandException` in `config`; `RefusalPolicy` beside `CommandType`; the task beside the other execution tasks. `LayeringArchitectureTest` passed |
| P-12 | Jackson 3 only | N/A | No JSON code touched |
| P-13 | Errors and validation follow the framework specs | PASS | A refusal stays a result; only the Kafka entry point turns a kept one into an exception, after the dispatch has returned. REST answers are the existing 400 `CommandResult`. `framework/exception-handling.md` updated |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | T-1 to T-5 each began with tests that failed for the expected reason; every AC has a test in the table above. The lifecycle end-to-end test (T-13) was added after the review asked for it |
| P-15 | Observability | PASS | One WARN line with type, `orderId`, `commandId`, reason, target topic and source coordinates (AC-9); the existing counters, with `exception="VenueFactRefusedException"` (AC-7); no new meter. The consumer span of a kept refusal is marked as an error, since the listener throws (design D1) |
| P-16 | Security | PASS | No secret, input boundary or entitlement touched. The redrive stays an ops-only endpoint (the test uses an ops token through the real filter chain) |
| P-17 | Simplicity and dependencies | PASS | No dependency or build change by this ticket. Three small new classes; the dead-letter topic, screen, redrive and alert are reused |
| P-18 | Modules build standalone | PASS | `./gradlew check` in oms-core exit 0 (`evidence/oms-core-1.log`) |
| P-19 | Documentation follows behaviour | PASS | Pattern, exception handling, runbook, task orchestrator, execution reporting, and fourteen further pages and one figure (list in design.md); okf-check, check-kb-refs and docs-check exit 0 |

## Independent Review

The `spec-reviewer` agent reviewed the diff with fresh context, twice. First verdict: **NOT MET**,
on one blocking finding (knowledge base) and missing run evidence. Second verdict, after the fixes:
**MET**, on condition that the verify run passes, with no blocking or major finding left. It ran
no test itself.

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | blocking | Knowledge-base pages still described the old behaviour: `capabilities/execution-processing.md`, FR-017, `domain/model/execution.md`, `target-architecture.md` (one sentence said the overfill "is acknowledged on Kafka") and its figure, `command-api.md`, `command-log.md`, UC-005, `order-acceptance.md` | **Fixed** (T-15). The reviewer's second sweep found no page left that says a refused venue fact is acknowledged, or that `PersistExecutionTask` does the `execId` lookup |
| 2 | major | "oms-exchange-simulator derives each `commandId` from the event it answers" is false for accepts and fills; the design's mitigation for alert noise rested on it. A replayed order event yields a second accept that is now dead-lettered | **Confirmed; documents corrected, code not changed here.** The simulator is outside this ticket's modules, and the behaviour is what the proposal specifies for an accept under a new id. Corrected in the pattern page, design.md (dated), the runbook, `target-architecture.md` and `order-acceptance.md`. Filed as SPEC-0151. The reviewer accepts this |
| 3 | major | No end-to-end proof that a refused accept, cancel, reject, cancel reject or replace reaches the dead-letter topic; AC-3 was proven by the listener's unit test only | **Fixed** (T-13): `VenueFactRefusalIntegrationTest#refusedLifecycleFactsOfTheVenueAreDeadLettered` |
| 4 | minor | The alert is per service and topic, not per fact; it resolves by itself; restart blind spot | **Not changed** (the proposal chose the existing rule). The runbook says it; named in the Goal Assessment; noted on SPEC-0140 |
| 5 | minor | A `commandId` reused for another order of the same tree is acknowledged as a duplicate, through the ripple to the client order (`PipelineResults.isDuplicate`) | **Documented**, not changed: needs a sender that reuses an id across orders. Pattern page rule 6, design.md Risks. Follow-up below |
| 6 | minor | A fill with a stored `execId` but another quantity or price is acknowledged as already applied | **Documented**, not changed: it was refused the same way before. FR-017, pattern page, design.md. Follow-up below |
| 7 | minor | Flake risk: "sooner than the retry window" was measured on the test's wall clock across two sends and a wait | **Fixed**: measured between the listener's receipt times in the command log |
| 8 | minor | The runbook did not warn that a redriven lifecycle fact is judged against the order as it is now | **Fixed**: sentence in step 2 |
| 9 | minor | The runbook had no step for a fact refused on a stale `expectedVersion`, which a redrive cannot cure | **Fixed**: sentence in step 3 |

Also from the review: design.md and tasks.md named a `PersistExecutionTaskTest` that does not
exist; both corrected. The reviewer judged the changed assertion of
`ExpectedVersionIntegrationTest#staleVersionIsRefusedOverKafka` consistent with AC-3 and the goal.

## Automated Evidence

`evidence/last-run.json`, run at 2026-12-17 10:28 UTC, result `pass`, modules oms-core and
oms-knowledge-base. A first run at 10:06 UTC failed on two existing integration tests that pinned
the old behaviour (`ExpectedVersionIntegrationTest#staleVersionIsRefusedOverKafka`,
`PipelineTracingIntegrationTest#kafkaExecutionTracesUnderConsumerSpan`); both were brought up to
the new behaviour (T-14) before this run.

| Module | Command | Exit | Log |
|---|---|---|---|
| — | policy check (changes since main) | PASS, 0 errors, 4 warnings | `last-run.json` |
| oms-core | `./gradlew check` (929 s) | 0 | `evidence/oms-core-1.log` |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | `evidence/oms-knowledge-base-1.log` |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | `evidence/oms-knowledge-base-2.log` |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | `evidence/oms-knowledge-base-3.log` |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | `evidence/oms-knowledge-base-4.log` |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | `evidence/oms-knowledge-base-5.log` |

- oms-core test reports of that run: 1,246 unit and web-mvc tests in 156 classes (4 skipped: the
  load and profile runner tests, none of them named above), 522 integration tests in 109 classes;
  no failure or error. Every class report carries a timestamp of this run.
- The four policy warnings are about `docker-compose.yml` and `oms-core/build.gradle`, which
  SPEC-0133 changed and this ticket did not.

## Follow-ups

- **SPEC-0151** (filed): give the simulator's accepts a `commandId` derived from the order event,
  so that a replayed event is a repeat and not a dead letter (review finding 2).
- **SPEC-0140** (noted on the ticket): an alert rule on
  `kafka_dead_letters{exception="VenueFactRefusedException"}`, so that the notification says what
  it is (review finding 4).
- Count a `DuplicateCommandException` as a repeat only when it names the addressed order
  (review finding 5), and keep a fill whose stored `execId` has another quantity or price
  (review finding 6). Both small; not filed.
- SPEC-0146 (payload in the command log) removes the seven-day limit; SPEC-0149 decides what
  happens to the later commands of an order behind a dead letter.
- When a venue adapter reports expiries, busts or corrections over Kafka, set those types to
  `KEPT`.

## Verdict

Verdict: GOAL MET
