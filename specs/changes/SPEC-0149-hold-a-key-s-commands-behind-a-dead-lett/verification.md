# Verification — SPEC-0149: Hold a key's commands behind a dead letter

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test named here ran and passed in the latest results of its module (evidence/oms-core-1.log,
evidence/oms-streaming-service-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A dead-lettered command holds its key; gauge 1 | `HeldKeyIntegrationTest#aDeadLetteredCommandHoldsItsKey` | PASS |
| AC-2 | A later command of the key is dead-lettered as held, not applied | `HeldKeyIntegrationTest#aLaterCommandOfTheKeyIsHeld` | PASS |
| AC-3 | Another key on the partition is applied | `HeldKeyIntegrationTest#anotherKeyOnThePartitionIsApplied` | PASS |
| AC-4 | Redriving in order restores the sequence and releases the key | `HeldKeyIntegrationTest#redrivingInOrderRestoresTheSequence`, `#anOutOfOrderRedriveIsRefused`, `#aRedriveThatFailsAgainKeepsItsPlace` | PASS |
| AC-5 | A command between two redrives is held | `HeldKeyIntegrationTest#aCommandBetweenTwoRedrivesIsHeld` | PASS |
| AC-6 | REST answers 409 with the held-key type | `HeldKeyIntegrationTest#aRestCommandOfAHeldOrderAnswers409`, `GlobalExceptionHandlerTest#aHeldKeyIsAConflict` | PASS |
| AC-7 | Expiry skips and counts a held order, then expires it | `HeldKeyIntegrationTest#expirySkipsAHeldOrderAndExpiresItAfterRelease`; for the close, `EndOfDayServiceTest#heldOrdersAreSkippedAndCounted` | PASS |
| AC-8 | A hold of one instance holds on the other | `TwoInstanceIntegrationTest#aHoldWrittenByOneInstanceHoldsOnTheOther` | PASS |
| AC-9 | A redelivered dead letter has one hold | `HeldKeysTest#holdingTheSameRecordTwiceKeepsOneRow`, `HeldKeyIntegrationTest#aRedeliveredDeadLetterIsNotHeldByItsOwnRow`, `#aHoldWithoutADeadLetterGoesWhenItsRecordIsAppliedAfterAll` | PASS |
| AC-10 | Duplicates and concurrency retries hold nothing | `VenueFactRefusalIntegrationTest#repeatsAreAcknowledged`, `CommandErrorPolicyIntegrationTest#concurrencyConflictNeverDeadLettered` | PASS |
| AC-11 | Versions 4, 5, 4 reach subscribers as 4, 5 | `KafkaEventStreamProviderTest#aLateVersionIsNotEmitted`, `LateVersionFilterTest#dropsAtOrBelowTheLastVersion`, `#forgetsTheLeastRecentlyUsedOrder` | PASS |
| AC-12 | The contract page states the version rule; the runbook has the held-key step | `architecture/patterns/kafka-messaging.md`: "For an order, a consumer ignores a message whose version (`eventId`) is at or below the last one it applied for that order". `infrastructure/observability.md`, under `oms-dead-letters`: "**A held key (SPEC-0149).**" with its numbered steps. Documentation checks: evidence/oms-knowledge-base-1.log to -5.log | PASS |

## Goal Assessment

The goal is met with its stronger option. Later commands of a tree with a dead letter are no longer
applied: over Kafka they join the dead letters, over REST they get `409`, and the scheduler jobs skip
the order. Redriving oldest first restores the sequence, and a redrive out of order is refused. The
version rule is in the Kafka contract and tested in oms-streaming-service. R-7 and R-8 are closed in
`oms-knowledge-base/log.md`.

Limits, documented:

- The tree is found from the order that the command or the record's key names. A record that names no
  known order holds its key only.
- Until a failing command has used up its retries it is not a dead letter, so a REST command of the
  same order can still be applied in that window.
- A create is not held unless its record's key is.
- The late-version filter is in memory. After a restart the first message of an order passes.

Stricter than the design: a redrive waits until the earlier dead letter has been handled, not only
written back. The reasons for this and the other deviations are in the notes of `tasks.md`.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-cmd-api.yml` in oms-contracts changed |
| P-02 | Specification before code, generated models only | PASS | The contract text describes the 409 and 422 cases; no hand-written model |
| P-03 | Never edit generated code | N/A | No generated code in the diff |
| P-04 | Contracts evolve compatibly | PASS | Descriptions only; a new problem type under the existing 409; headers are additive |
| P-05 | Every state change is recorded in the event log | PASS | A held command changes no state; an applied redrive appends its event as before |
| P-06 | Kafka only through the transactional outbox | PASS | No new publishing path: dead letters through the error handler, redrives through the existing service |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 035 with a tag and a rollback; no earlier changeset changed |
| P-08 | Concurrency and idempotency are explicit | PASS | The insert is idempotent on the record's position; the check runs in the command's transaction; tested with two instances and with redelivery |
| P-09 | Commands and queries stay separate | PASS | Only the command path reads or writes the table |
| P-10 | State transitions go through the state machine and task pipeline | PASS | The refusal comes before the pipeline; no transition changed |
| P-11 | Layering and conventions | PASS | `HeldKeys` is the only code that touches the table; constructor injection |
| P-12 | Jackson 3 only | N/A | No JSON code added |
| P-13 | Errors and validation follow the framework specs | PASS | Problem details `urn:oms:error:key-held` and the existing `not-redrivable`; the errors page is updated |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test, AC-12 the documentation checks. `HeldKeysTest`, `HeldKeyIntegrationTest` and the streaming tests were seen failing first; the unit tests of the listener, dispatcher, redrive and REST problem were written with the code |
| P-15 | Observability | PASS | Gauge `oms.commands.held_keys`, outcome `held`, `oms.end-of-day.skipped`, `streaming.order.events.dropped`; panels, WARN lines and runbook |
| P-16 | Security | PASS | No new endpoint. A sender on `commands` could set the reserved header `oms-redrive-hold` and pass a hold; the design accepts this and the header is documented as reserved |
| P-17 | Simplicity and dependencies | PASS | One table and one component, no new dependency; `docker-compose.yml` is not part of the ticket |
| P-18 | Modules build standalone | PASS | Each module's own `./gradlew check` passes |
| P-19 | Documentation follows behaviour | PASS | Knowledge base pages, `log.md` and `CLAUDE.md` updated; documentation checks pass |

## Independent Review

The spec-reviewer agent reviewed the ticket before the full verification and found the goal NOT MET,
with two blocking findings. All blocking and major findings were fixed or documented. **The fixes were
not reviewed again**; the tests named here cover them.

| Severity | Finding | Outcome |
|---|---|---|
| Blocking | A redrive that failed again moved behind the commands held after it | Fixed: it keeps its place (`HeldKeyIntegrationTest#aRedriveThatFailsAgainKeepsItsPlace`) |
| Blocking | A hold stayed for ever when its dead letter could not be written and the record was then applied | Fixed: the record releases its own hold (`#aHoldWithoutADeadLetterGoesWhenItsRecordIsAppliedAfterAll`) |
| Major | A NUL character in a record key failed the hold and blocked the partition | Fixed: it is replaced before it is stored |
| Major | The hold's tree is found from the record's key only | Documented as a limit; no sender in this repository is affected |
| Minor | The end-of-day close's skip had no test | Fixed: `EndOfDayServiceTest#heldOrdersAreSkippedAndCounted` |
| Minor | Orphaned Javadoc and an outdated comment about the key | Fixed |
| Minor | The retry window, the check before duplicates and the create that is not held were not stated | Documented |
| Minor | The expiry job logs a refusal per minute for each held order that is due | Follow-up |

## Automated Evidence

`evidence/last-run.json`, 2026-12-25T16:53Z: PASS. No policy errors; one warning about
`docker-compose.yml`, whose image updates are not part of this ticket and are not committed with it.

| Module | Command | Exit | Tests |
|---|---|---|---|
| oms-core | `./gradlew check` | 0 | 1,411 unit (4 skipped), 661 integration (1 skipped) |
| oms-contracts | `./gradlew check` | 0 | 51 |
| oms-streaming-service | `./gradlew check` | 0 | 113 |
| oms-exchange-simulator | `./gradlew check` | 0 | 164 |
| oms-price-service | `./gradlew check` | 0 | 71 |
| oms-knowledge-base | five documentation checks | 0 | |

Only oms-core ran in the last run. The others are results of earlier runs on the same day, reused by
the tool because their inputs had not changed.

Three earlier runs failed. The first found the skipped counter on no dashboard; it was added. The
second found two tests that sent more commands to an order that was now held; they were adapted. The
third ended in a crash of the JVM itself (SIGSEGV in G1 concurrent marking, OpenJDK 25.0.5.1) with no
failed test. It did not recur in the fourth run, and its cause is not known.

## Follow-ups

- The expiry job writes a REFUSED command-log row, a WARN and an INFO line per minute for each held
  order that is due.
- oms-ui shows only the title of a refused redrive, not the detail that names the earlier dead letter.
- Until SPEC-0151 gives the simulator's accept a derived id, a replayed second accept holds its order.
- If the JVM crashes in G1 again, investigate it.

## Verdict

Verdict: GOAL MET
