# Verification — SPEC-0146: Record refused payloads and redrives in command log

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All ran and passed in the latest `spec verify`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Refused REST command keeps its payload | `CommandLogIntegrationTest#aRefusedRestCommandKeepsItsPayload`: every sent field, one with 8 decimals, and the command read back | PASS |
| AC-2 | The same over Kafka | `CommandLogKafkaIntegrationTest#aRefusedKafkaCommandKeepsItsPayload`: source, type, header command id, order id | PASS |
| AC-3 | Failed command keeps its payload | `CommandLogIntegrationTest#aFailedCommandKeepsItsPayload`: FAILED row with payload, no event | PASS |
| AC-4 | Applied command has none | `CommandLogIntegrationTest#anAppliedCommandHasNoPayload` | PASS |
| AC-5 | Missing role leaves one FORBIDDEN row | `CommandAuthorizationIntegrationTest#aForbiddenCommandLeavesOneRow`, `#aForbiddenCommandWithAnUnstorableIdStillLeavesARow` | PASS |
| AC-6 | Dead-letter redrive leaves a row | `RedriveAuditTest#aCommandRedriveWritesARow`, `CommandRedriveIntegrationTest#aDeadLetterRedriveIsInTheCommandLog` | PASS |
| AC-7 | Refused redrive leaves a row | `RedriveAuditTest#aRefusedRedriveWritesARow` (six outcomes), `CommandLogIntegrationTest#aRedriveOfNothingIsInTheCommandLog` | PASS |
| AC-8 | Outbox redrive names row and operator | `CommandLogIntegrationTest#anOutboxRedriveIsInTheCommandLog`, `OutboxRedriveServiceTest#aRedrivenRowIsAuditedWithItsOrder` | PASS |
| AC-9 | A failing log write changes no answer | `CommandLogIntegrationTest#aFailingLogWriteDoesNotChangeARefusal`: refused and forbidden, counter +1 each. The failure is a stubbed repository, not a refusing database | PASS |
| AC-10 | Query API returns both rows with payload | `OrderCommandQueryIntegrationTest#refusedAndForbiddenCommandsAreReturnedWithTheirPayload`; the caller without entitlement: `QueryEntitlementIntegrationTest` (existing, covers `/commands`) | PASS |
| AC-11 | Old rows unchanged, payload empty | `LiquibaseMigrationIntegrationTest#commandLogRowsKeepTheirValuesAndGetAnEmptyPayload`, rollback included | PASS |
| AC-12 | oms-ui labels the new rows | `OrderHistory.test.tsx`, "shows a forbidden command and a redrive row with their labels"; an unknown outcome still renders | PASS |

## Goal Assessment

The goal is met: a command that was not applied can be read back as it was sent, a command refused for a
missing role is on record, and so is every operator redrive that reaches the service.

Limits:
- A payload over 32,768 characters (design D5) or with a NUL character is not stored; the reason says so.
- With no database connection to be had, a redrive's row is lost like any other; that is counted and
  alerted on, and the `[redrive]` log line remains.
- Rows without an order id are not served by the query API and never deleted (TD-24).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts` holds the changed contract |
| P-02 | Specification before code, generated models only | PASS | The contract changed first (T-1); the DTO and enums are generated |
| P-03 | Never edit generated code | PASS | No generated file edited |
| P-04 | Contracts evolve compatibly | PASS | One optional property and two enum values added; the only consumer, oms-ui, treats them as text. `oms-cmd-api.yml` changed in one description |
| P-05 | Every state change is recorded in the event log | N/A | No state change is added |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing new is published; redrives keep their approved path |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 032 with tag and rollback |
| P-08 | Concurrency and idempotency are explicit | PASS | One insert per row in its own transaction, after the redrive's transaction has ended |
| P-09 | Commands and queries stay separate | PASS | The query API gains read-only fields |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | The writer is the one place that writes the log; ArchUnit rules pass |
| P-12 | Jackson 3 only | PASS | `tools.jackson` only |
| P-13 | Errors and validation follow the framework specs | PASS | `403` and the redrive problems are unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test. The planned tests were seen failing first; the tests added after the review were written with their fixes and not seen failing |
| P-15 | Observability | PASS | Log line, counters and the write-failure alert stay |
| P-16 | Security | PASS | Refused access is recorded; ids are cut and cleaned before they are stored and logged; payloads are served under the order's entitlements |
| P-17 | Simplicity and dependencies | PASS | No dependency. The gate's warning is about `docker-compose.yml`, which this ticket does not change |
| P-18 | Modules build standalone | PASS | Each module's own check passes |
| P-19 | Documentation follows behaviour | PASS | Knowledge base pages updated; the point-in-time review page is not rewritten, `log.md` closes R-9 and R-11 |

## Independent Review

The `spec-reviewer` agent read the code and tests (it ran nothing): goal met, no blocking finding.
The fixes below were made after the review and were not reviewed again.

1. A refused caller could lose its own row with an id the column cannot hold: **fixed**, tested.
2. The outbox redrive's row needed a second connection: **fixed**, written after the transaction, tested with a pool
   of one. The problem itself was derived from the code, not reproduced.
3. Pages and descriptions that no longer matched: **fixed**.
4. A text that spells `\\u0000` was taken for a NUL: **fixed**, tested.
5. The row is built outside the guard that makes writing never throw: **not changed**; no input was found that
   makes building it throw.
6. A package cycle between the command log and `admin`: **fixed**.
7. The review page listed in T-9 is unchanged: **on purpose**, see P-19.

## Automated Evidence

`evidence/last-run.json`, PASS on 2026-12-25; every command exited 0.

| Module | Tests |
|---|---|
| oms-core | 1,373 unit (4 skipped), 615 integration (1 skipped) |
| oms-contracts | 51 |
| oms-streaming-service | 110 |
| oms-exchange-simulator | 164 |
| oms-price-service | 71 |
| oms-ui | 499, lint without errors, Gradle check |
| oms-knowledge-base | its five checks |

The first run the same day failed on one command, oms-ui's Windows-only `..\gradlew.bat -p .. check`. The
maintainer applied `gate-config.patch`, which runs the same three checks on either system; the second run
reused the results of the five unchanged Gradle modules. The new commands were run on Linux only.

## Follow-ups

- TD-24: retention of command-log rows without an order, and an admin view of them.

## Verdict

Verdict: GOAL MET
