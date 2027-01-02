# Verification — SPEC-0204: Handle reused order ids and registry outages correctly

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Used id over Kafka is refused once, the partition moves on | `OrderIdReuseIntegrationTest#usedOrderIdOverKafkaIsRefusedAndThePartitionMovesOn`: one `REFUSED` row that names the id, no dead letter, the command behind it applied (evidence/oms-core-1.log) | PASS |
| AC-2 | Used id over REST is a 400 | `OrderIdReuseIntegrationTest#usedOrderIdOverRestIs400` (evidence/oms-core-1.log) | PASS |
| AC-3 | Nothing changes | Both tests above, through `assertUnchanged`: order and event rows, drained outbox, published messages, no row with the new `clOrdId` (evidence/oms-core-1.log) | PASS |
| AC-4 | Archived id is refused while the replica is away | `ArchivedOrderIdIntegrationTest#archivedOrderIdIsRefusedWhileTheReplicaIsAway`: the replica refuses connections during the create; afterwards a later order is replicated and archived (evidence/oms-core-1.log) | PASS |
| AC-5 | Concurrent creates give one order | `OrderIdReuseIntegrationTest#concurrentCreatesWithOneOrderIdGiveOneOrder` (the second create waits on a database lock and is refused without a retry), `PersistOrderTaskTest#orderIdConstraintViolationIsRefused` (evidence/oms-core-1.log) | PASS |
| AC-6 | Unused or missing id works as today | `OrderIdFormatIntegrationTest#legacyOrderIdKeepsWorking`, `#suppliedOrderIdIsKept`, `#createAssignsUlidOrderId`; `PersistOrderTaskTest#generatedIdIsNotLookedUp` (evidence/oms-core-1.log) | PASS |
| AC-7 | A registry outage within the window loses nothing | `RegistryOutageIntegrationTest#commandIsAppliedOnceWhenTheRegistryReturns` (refused connection and 503); `CommandDecoderTest#refusedConnectionIsRetryable`, `#unavailableRegistryIsRetryable` (evidence/oms-core-1.log) | PASS |
| AC-8 | After the window: dead letter with the original bytes | `RegistryOutageIntegrationTest#commandIsDeadLetteredAfterTheWindow` (evidence/oms-core-1.log) | PASS |
| AC-9 | Bad records are dead-lettered at the first attempt | `CommandDecoderTest#badRecordsAreUndecodable` (no Avro, unknown schema id, cut-off body, malformed number); `CommandDeadLetterIntegrationTest#unhandledUndecodableAndGarbageKeepTheirBytes` (evidence/oms-core-1.log) | PASS |

## Goal Assessment

The goal is met. A create with the id of a current or archived order is refused for good on both paths (TD-35), and a command that
arrives while the schema registry refuses connections is retried within the error policy's window (TD-36).

Both defects were reproduced before the fix, on 2027-01-02: the Kafka create was logged `FAILED` and not `REFUSED`, the REST create got the
retryable 409, the concurrent create failed with an `OptimisticLockingFailureException`, and with a refused connection the command was
dead-lettered after one attempt. The archived id was accepted (`APPLIED`) before `RetentionJob` recorded it.

Limits:
- TD-36 was narrower than the proposal says: a registry that answers 503 was retried already. Its attempts were only not counted.
- A concurrent create that waits longer than the 3 s lock limit is retried once and then refused. This follows from the design and has no test.
- Ids of orders archived before changelog 040 are unknown, as the proposal says. Rolling 040 back forgets the recorded ids.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or message changes |
| P-03 | Never edit generated code | PASS |  |
| P-04 | Contracts evolve compatibly | PASS | No change of shape; a 409 that could never succeed became a 400 |
| P-05 | Every state change is recorded in the event log | PASS |  |
| P-06 | Kafka only through the transactional outbox | PASS |  |
| P-07 | Schema changes through new Liquibase changesets | PASS | New changelog 040; no applied one edited; migration, repair and rollback tested |
| P-08 | Concurrency and idempotency are explicit | PASS | `uq_orders_order_id` and the key of `archived_order_ids`; the id is recorded in the deleting transaction |
| P-09 | Commands and queries stay separate | PASS |  |
| P-10 | State transitions go through the state machine and task pipeline | PASS |  |
| P-11 | Layering and conventions | PASS |  |
| P-12 | Jackson 3 only | PASS |  |
| P-13 | Errors and validation follow the framework specs | PASS |  |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Both defects failed first. One existing test was removed because the unique index rules its case out |
| P-15 | Observability | PASS |  |
| P-16 | Security | PASS | Bind parameters only; the security review has no finding |
| P-17 | Simplicity and dependencies | PASS | No dependency |
| P-18 | Modules build standalone | PASS |  |
| P-19 | Documentation follows behaviour | PASS | Also observability, state store, C4 model and UC-001, which the design did not list at first |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | yes | 0 |
| acceptance-review | yes | 5 |

The acceptance review ran twice. The second round confirmed the fixes and added F-6.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | In the `dev` profile Hibernate does not create `archived_order_ids`, so a create that brings an `orderId` fails there | rejected | Out of scope. Every command on an existing order already fails in that profile, because `held_command_keys` is missing in the same way (read in the code). See Follow-ups |
| F-2 | acceptance-review | `EventLogCoverageIntegrationTest#anOrderWithTwoRowsIsInconsistent` fails on the unique index | fixed | Test removed: the case cannot occur any more |
| F-3 | acceptance-review | Two tests of `OrderVersionNamesMigrationIntegrationTest` fail, because a rollback undoes 040 before 039 refuses | fixed | The class migrates to the tag before 040. The effect of a rollback is in the design and on the retention page |
| F-4 | acceptance-review | `EventLogCoverageCheck` and `observability.md` still speak of two rows with one id | fixed | Texts corrected, SQL simplified |
| F-5 | acceptance-review | The design does not name the effects of F-2 and F-3 | fixed | Added to Risks and to Alternatives & Decisions |
| F-6 | acceptance-review | `tasks.md` does not mention the changes made for F-2 to F-4 | fixed | Added under Notes |

## Automated Evidence

`evidence/last-run.json`, finished 2027-01-02T07:08Z: **pass**, policy check without errors or warnings.

| Module | Command | Exit |
|---|---|---|
| oms-core | `./gradlew check`: 1,533 unit tests (4 skipped), 744 integration tests (1 skipped), no failure | 0 |
| stack | `npm run verify:stack`: 11 scenarios | 0 |
| oms-knowledge-base | `okf-check`, its tests, `check-kb-refs`, `docs-check`, its tests | 0 |

The five skipped tests are load and profile runners in classes that this ticket does not touch.

## Follow-ups

- The `dev` profile lets Hibernate create the schema, without `held_command_keys` and `archived_order_ids`. Repair the profile or remove it.
- In the services that decode with the plain deserializer, a cut-off record is retried for the window before it is dead-lettered (design D6).

## Verdict

Verdict: GOAL MET
