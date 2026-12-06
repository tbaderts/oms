# Verification — SPEC-0099: Redrive parked outbox rows and dead letters

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test reports: `oms-core/build/test-results/{test,integrationTest}/TEST-*.xml` from the oms-core
`./gradlew check` of the final `spec verify` (evidence/oms-core-1.log); oms-ui from evidence/oms-ui-1.log.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Redrive a parked row: 2xx, it and the held row published in version order within 10 s, aggregate no longer listed | `OutboxRedriveIntegrationTest#redriveReleasesParkedRowAndHeldRowsInOrder` (202, `heldBehind ≥ 1`, eventIds exactly [2, 3] on `orders` within 10 s, no row of the order left, `GET /api/query/admin/outbox/messages` no longer lists it) (evidence/oms-core-1.log) | PASS |
| AC-2 | Pending row → 409, unknown id → 404, retry columns unchanged | `OutboxRedriveIntegrationTest#redriveOfPendingOrUnknownChangesNothing`; `OutboxRedriveServiceTest#unknownIdIsNotFound`, `#pendingRowIsConflictAndUnchanged` | PASS |
| AC-3 | Persistent cause: dead-lettered and parked again, held rows stay held, nothing out of order | `OutboxRedriveIntegrationTest#persistentCauseParksAgainAndKeepsHold` (later `parked_at`, second DLT record, held rows `attempts == 0`, no eventId ≥ 2 within QUIET) | PASS |
| AC-4 | Redriven fill: 2xx with topic/partition/offset, one new event, command log APPLIED | `CommandRedriveIntegrationTest#redrivenFillIsAppliedOnce` (original bytes and key at the answered offset, `oms-redrive-of`, DLT headers dropped, APPLIED within 10 s, one new `order_events` row); `DeadLetterReaderIntegrationTest#rawRecordReturnsBytesAndHeaders`; `MessagePublisherTest#commandRedriveSendUsesDeadLetterTemplate` | PASS |
| AC-5 | Second redrive: no second fill, REFUSED (duplicate) | `CommandRedriveIntegrationTest#secondRedriveIsRefusedAsDuplicate` (event and execution counts unchanged, last entry REFUSED with a duplicate reason) | PASS |
| AC-6 | Other DLT / no header → 422, no record → 404, Kafka down → 503, nothing written | `CommandRedriveIntegrationTest#unknownOffsetIs404`, `#recordWithoutHeaderIs422AndNothingWritten` (end offsets of `commands` unchanged); `CommandRedriveServiceTest` (8: 422 cases before any Kafka call, 503 on reader failure, disabled Kafka and unconfirmed send; sender never called on a refusal); `DeadLetterReaderIntegrationTest#rawRecordOutsideOffsetsIsNotFound`; `RedriveControllerWebMvcTest#problemTypesForEachRefusal` | PASS |
| AC-7 | One audit line (principal, kind, target, outcome) and `oms_admin_redrive_total` +1 per call; 401 unauthenticated, nothing changed | `RedriveAuditTest#logsPrincipalKindTargetOutcomeAndCounts`; `OutboxRedriveServiceTest#auditedOncePerOutcome`, `#successIsAuditedAfterCommitOrAsErrorOnRollback`; `CommandRedriveServiceTest#auditedOncePerOutcome`; `RedriveControllerWebMvcTest#unauthenticatedIs401AndServiceNotCalled`, `#principalFromTokenIsPassedToService`, `#withoutOpsRoleIs403AndServiceNotCalled`; `OperatorAccessIntegrationTest#redriveNeedsOpsRole` (oms-ops required, SPEC-0098) | PASS |
| AC-8 | Query profile: both endpoints 404 | `QueryProfileIntegrationTest#redriveEndpointsDoNotExist` (ops token, 404 on both paths, no `RedriveController` bean, counts unchanged) | PASS |
| AC-9 | oms-ui Redrive buttons: confirm, one call, reload, problem title on error; DLT button only on `commands.oms-core.DLT` | `OutboxView.test.tsx` (3 redrive cases), `DeadLetterView.test.tsx` (3 redrive cases), `OMSApiService.test.ts` (`posts the redrive endpoints`, `rejects a refused redrive with the error`) (evidence/oms-ui-1.log) | PASS |

## Goal Assessment

Goal: redrive parked outbox rows and dead-lettered commands from the admin API and the UI, so a
stuck order is released without editing the database by hand (closes C-1). Met: an operator with
`oms-ops` releases a parked row (`POST /api/command/admin/outbox/messages/{id}/redrive`) and writes a
`commands.oms-core.DLT` record back to `commands` (`POST /api/command/admin/dead-letters/.../redrive`),
both from the Outbox and Dead letters tabs, audited, with the KB's hand-written SQL reset replaced by
the redrive procedure. Left out on purpose (proposal non-goals): discarding a row whose cause is
permanent (it parks again, AC-3; documented), bulk redrive, other services' DLTs, payload editing.
The endpoints are behind `oms-ops` (stricter than the proposal's interim "any authenticated user",
as the requester asked).

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Paths and schemas only in `oms-contracts/src/main/openapi/oms-cmd-api.yml` |
| P-02 | Specification before code, generated models only | PASS | `OutboxRedriveResult`, `CommandRedriveResult`, `RedriveApi` generated; UI types are hand-written UI types as for the existing admin views |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited; the `AdminApi` clash was solved in the generator config (`useTags` on the cmd task) |
| P-04 | Contracts evolve compatibly | PASS | Additive, 3.9.0 → 3.10.0; tag `Execute` on `/execute` changes grouping only (`ExecuteApi` unchanged); `CommandBaseContractTest` updated |
| P-05 | Every state change is recorded in the event log | N/A | A redrive changes no order state; a redriven command is applied by the normal command path |
| P-06 | Kafka only through the transactional outbox | EXCEPTION | Approved in design D-1: `CommandRedriveService` writes synchronously through `CommandRedriveSender` (implemented by `MessagePublisher` with the existing dead-letter producer). Recorded as one `KAFKA_ALLOWED_CLASSES` entry with reason; the rule also targets `CommandRedriveSender` so no other class may use it (`KafkaOutboxArchitectureTest#reportsCommandRedriveSenderOutsideAllowedSet`). The outbox redrive complies: it only resets the row and nudges `OutboxRelay` |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Conditional `UPDATE … WHERE parked_at IS NOT NULL` (409 for a second concurrent redrive); repeated command redrive refused by FR-010 (AC-5) |
| P-09 | Commands and queries stay separate | PASS | Mutating operations in the command API; `RedriveApi` added to the P-09 rule's `COMMAND_API_INTERFACES`; `CommandQuerySeparationArchitectureTest` green |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state transition |
| P-11 | Layering and conventions | PASS | Thin `RedriveController` → services in `org.example.oms.admin` → repository / reader; `LayeringArchitectureTest` green |
| P-12 | Jackson 3 only | PASS | No Jackson code added |
| P-13 | Errors and validation follow the framework specs | PASS | RFC 7807: new `not-parked` (409) and `not-redrivable` (422), existing 404/503/400; documented in `framework/exception-handling.md` |
| P-14 | Test first, every AC proven by an automated test | PASS | Every AC mapped above; tests written red first per task |
| P-15 | Observability | PASS | `[redrive]` line with MDC fields, `oms.admin.redrive{kind,outcome}`; documented in `infrastructure/observability.md` |
| P-16 | Security | PASS | `SecurityConfig.ADMIN_PATHS` gains `/api/command/admin/**` (oms-ops); DLT topic allow-listed, original topic must be the command topic, path bounds validated |
| P-17 | Simplicity and dependencies | PASS | No new dependency; R10 warning on `oms-core/build.gradle` is the `useTags` change, recorded in design (Changed during implementation, T-2) |
| P-18 | Modules build standalone | PASS | `spec verify` ran oms-contracts and every consumer plus oms-ui, all exit 0 |
| P-19 | Documentation follows behaviour | PASS | 10 KB pages updated; `okf-check` 0 errors |

## Independent Review

spec-reviewer, first pass: no blocking code finding; NOT MET only because the integration tests had
no recorded run (the first verify had been stopped for disk space). Minors, all fixed before the
final verify: (2) the outbox redrive is audited after commit; (3) `rawRecord` answers 404 when an
empty poll moves past the offset; (5) AC-4 waits 10 s and AC-5 asserts the duplicate reason;
(4, 6) KB wording in `kafka-messaging.md` and `event-publication.md`.

spec-reviewer, re-check: VERDICT MET, all ACs proven, no goal gap. Its remaining points:
(1) verification.md unfilled — done here; (2) no test for the after-commit audit — added
`OutboxRedriveServiceTest#successIsAuditedAfterCommitOrAsErrorOnRollback`, then verify re-run;
(3) design Audit section did not mention it — sentence added; (4) the new 404 path in `rawRecord`
for an offset past which nothing is readable has no test (hard to produce with plain producers) —
accepted, listed under Follow-ups.

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-06T09:51:06Z, result **pass**, after the last code change.
Policy check (changes since main, merge-base 6fd4c240): PASS, one WARN (R10 P-17, `oms-core/build.gradle`,
recorded in design.md). Commands, all exit 0:
- oms-contracts `gradlew check` (oms-contracts-1.log)
- oms-core `gradlew check`, unit and Testcontainers integration tests, 804 s (oms-core-1.log); no
  `<failure>` or `<error>` in any oms-core test report
- oms-streaming-service, oms-exchange-simulator, oms-price-service `gradlew check` (consumers of the contract)
- oms-ui `npm test` (oms-ui-1.log) and `gradlew -p .. check` (oms-ui-2.log)

None of the known-flaky integration tests failed, so no re-run was needed.

## Follow-ups

- A test for `DeadLetterReader.rawRecord`'s 404 when the offset is followed only by a transaction
  marker (needs a transactional producer in the test).
- Discarding a parked row whose cause is permanent (deferred open question of the proposal).
- Bulk redrive, if operations need it.

## Verdict

Verdict: GOAL MET
