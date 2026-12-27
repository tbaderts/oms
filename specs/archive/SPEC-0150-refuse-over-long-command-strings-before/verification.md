# Verification — SPEC-0150: Refuse over-long command strings before the database

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test named here ran and passed in the latest results of its module (evidence/oms-core-1.log
unless another is named).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | An over-long clOrdId over REST is a 400 naming field and limit; nothing written | `CommandControllerWebMvcTest#anOverLongClOrdIdIsRefusedWith400`, `CommandStringLimitsIntegrationTest#aRefusedCreateWritesNothing` | PASS |
| AC-2 | A clOrdId at its limit is stored unchanged | `CommandStringLimitsIntegrationTest#aClOrdIdAtTheLimitIsStoredUnchanged` | PASS |
| AC-3 | An over-long execId, lastMkt or execRefId of a fill is a 400 naming it | `CommandControllerWebMvcTest#anOverLongFillStringIsRefusedWith400` (three fields) | PASS |
| AC-4 | A client's create over Kafka is refused once, logged and acknowledged; the partition moves on | `CommandStringLimitsIntegrationTest#anOverLongClientRequestOverKafkaIsRefusedOnce`, `CommandDispatcherTest#anOverLongStringIsRefusedBeforeTheTransaction` | PASS |
| AC-5 | A fill over Kafka is dead-lettered at once as a refused venue fact | `CommandStringLimitsIntegrationTest#anOverLongFillOverKafkaIsDeadLetteredAtOnce` | PASS |
| AC-6 | Every command string has a maxLength | `StringLengthContractTest#everyCommandStringHasAMaxLength` (evidence/oms-contracts-1.log) | PASS |
| AC-7 | No limit above its column; a shortened column fails | `CommandStringColumnsIntegrationTest#noLimitIsAboveItsColumn`, `#everyTextColumnIsAccountedFor`, `CommandStringColumnsTest#aShortenedColumnIsReported`, `#aPropertyWithoutColumnsIsReported` | PASS |
| AC-8 | A database data exception is dead-lettered on its first failure | `ErrorClassifierTest#aDatabaseDataExceptionIsNotRetryable` (evidence/oms-kafka-errors-1.log), `CommandStringLimitsIntegrationTest#aDataExceptionIsDeadLetteredOnItsFirstFailure` | PASS |
| AC-9 | Transient database errors are still retried | `ErrorClassifierTest#transientDatabaseErrorsStayRetryable` | PASS |
| AC-10 | Kafka and REST name the same field and limit | `CommandStringLimitsTest#theKafkaReasonNamesTheFieldAndLimitRestReports` | PASS |

## Goal Assessment

The goal is met, with one exception that the requester decided. An over-long string is refused at the
boundary on both paths, against the limits of one contract, and a database data exception that gets
past it is dead-lettered without a retry.

Deviations from the design (reasons in the notes of `tasks.md`):

- **The free `text` of a lifecycle command over Kafka is cut, not refused** (requester, 2026-12-26). A venue's
  long explanation must not hold an order. REST refuses it, as before.
- **`commandId` allows 255 characters in the contract, not 64**: the width of its column and what the Kafka
  contract promised.
- **The principal is cut to 255.** For Kafka it is the header's `producer`, which is only diagnostic.

Limits:

- A value that the OMS derives can still be too long. A market order's `clOrdId` is the client's plus
  `-<number>`, so a client order with a `clOrdId` of 254 or 255 characters cannot be placed. This was so
  before the ticket; see Follow-ups.
- Lengths count UTF-16 units, so an emoji counts as two although the column counts one character.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-cmd-api.yml` in oms-contracts changed |
| P-02 | Specification before code, generated models only | PASS | The limits are in the contract; the `@Size` annotations are generated |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | Each limit is the column's length; `commandId` is widened. Avro unchanged |
| P-05 | Every state change is recorded in the event log | N/A | A refused command changes no state; it is in the command log |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing new is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | The check is stateless: a redelivered record gets the same answer. The jobs' ids stay unique per order, step and day |
| P-09 | Commands and queries stay separate | PASS | Only the command path changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed; the check runs before the pipeline |
| P-11 | Layering and conventions | PASS | `CommandStringLimits` is a component of `service/command`, used by the dispatcher |
| P-12 | Jackson 3 only | N/A | No JSON handling in main code |
| P-13 | Errors and validation follow the framework specs | PASS | REST uses the existing validation problem; Kafka gives the same field and message |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test; the tests of the behaviour were seen failing first. The integration and web tests were written after the code they cover, as planned |
| P-15 | Observability | PASS | REFUSED row, the existing `refused` counter and dead-letter metrics; no new metric |
| P-16 | Security | PASS | Input is bounded at the boundary; the reason names field and limit, never the value |
| P-17 | Simplicity and dependencies | PASS | The existing validator and annotations; no dependency. `docker-compose.yml` is not part of the ticket |
| P-18 | Modules build standalone | PASS | Each module's own `./gradlew check` passes; no error-policy class copied |
| P-19 | Documentation follows behaviour | PASS | Command API, message API, validation, Kafka messaging, command log, runbook and `log.md` updated; documentation checks pass |

## Independent Review

The spec-reviewer agent reviewed the ticket before the full verification and found the goal NOT MET.
**The fixes were not reviewed again**; the tests named here cover them.

| Severity | Finding | Outcome |
|---|---|---|
| Blocking | The Kafka header's `producer` reached `order_events.principal` unchecked | Fixed: cut in `CommandOrigin` (`CommandOriginTest`) |
| Major | A `clOrdId` of 254 or 255 characters makes the order unplaceable | Not fixed: existed before, needs a decision on derived ids. Follow-up |
| Major | An over-long command id of the scheduler jobs was refused without counting a failure | Fixed: `JobCommandIds` keeps it within 255 (`EndOfDayServiceTest#theCommandIdOfALongOrderIdFitsItsColumn`) |
| Major | Over-long lifecycle `text` over Kafka was refused where it was applied before | The requester decided to keep cutting it (`CommandStringLimitsIntegrationTest#aRejectWithALongTextIsAppliedWithTheTextCut`) |
| Major | The column table was incomplete and partly wrong | Fixed, with a check that every text column is named |
| Minor | The runbook did not cover a length refusal | Fixed |
| Minor | A command applied with its text cut and delivered again was no longer a repeat | Gone, as the text is not refused |
| Minor | UTF-16 units against characters | Documented in `command-api.md` |
| Minor | The `commandId` deviation was only in `tasks.md` | Stated above |

## Automated Evidence

`evidence/last-run.json`, 2026-12-26T09:03Z: PASS. No policy errors; one warning about
`docker-compose.yml`, whose image updates are not part of this ticket and are not committed with it.

| Module | Command | Exit | Tests |
|---|---|---|---|
| oms-core | `./gradlew check` | 0 | 1,427 unit (4 skipped), 669 integration (1 skipped) |
| oms-contracts | `./gradlew check` | 0 | 52 |
| oms-kafka-errors | `./gradlew check` | 0 | 25 |
| oms-streaming-service | `./gradlew check` | 0 | 113 |
| oms-exchange-simulator | `./gradlew check` | 0 | 164 |
| oms-price-service | `./gradlew check` | 0 | 71 |
| oms-knowledge-base | five documentation checks | 0 | |

Only oms-core ran in the last run; the others are results of the run before it, reused by the tool
because their inputs had not changed.

The first run failed for two reasons:

- `CommandAuthorizationIntegrationTest#aForbiddenCommandWithAnUnstorableIdStillLeavesARow` expected 403 for
  an over-long id. The body is validated before the role, so it is a 400 now, and leaves no FORBIDDEN
  row. The test was adapted.
- The test JVM crashed (SIGSEGV in G1, OpenJDK 25.0.5.1), as in a run of SPEC-0149. Both reports point at the
  same class in the JVM's shared class archive. The passing run had the archive off
  (`JAVA_TOOL_OPTIONS=-Xshare:off`, an environment variable of the run only). That the archive is the cause is
  likely, not proven.

## Follow-ups

- Placing a market order for a client order whose `clOrdId` has 254 or 255 characters fails: decide whether
  to shorten the derived id or refuse the placement with a reason.
- If the JVM crash does not come back with the shared class archive off, set `-Xshare:off` for the
  integration tests in the build.

## Verdict

Verdict: GOAL MET
