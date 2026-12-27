# Verification — SPEC-0145: Require command ids on the REST command API

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the full verification.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A command without a `commandId` gets 400 naming the field; nothing changes; every type but the create | `CommandControllerWebMvcTest#aCommandWithoutCommandIdIsRefused` (14 types; absent, null, empty, blank), `CommandIdRequiredIntegrationTest#aRefusedCancelRequestChangesNothing` | PASS |
| AC-2 | A create without an id is accepted; a resend answers as before | `CommandControllerWebMvcTest#aCreateWithoutCommandIdIsDispatched`, `CommandIdRequiredIntegrationTest#aResentCreateAnswersAsBefore` | PASS |
| AC-3 | A cancel request repeated after a cancel reject is a 409 | `CommandIdRequiredIntegrationTest#aCancelRequestRepeatedAfterACancelRejectIsADuplicate` | PASS |
| AC-4 | Two identical commands at once: one applied, one 409, one event | `CommandIdRequiredIntegrationTest#twoIdenticalCommandsAtOnceApplyOnce` | PASS |
| AC-5 | A repeated fill is `409 duplicate-command`; Kafka acknowledges it | `CommandIdRequiredIntegrationTest#aRepeatedFillAnswers409`, `GlobalExceptionHandlerTest#aRepeatedFillIsADuplicateCommandProblem`; Kafka: `VenueFactRefusalIntegrationTest`, `CommandListenerTest` | PASS |
| AC-6 | Without a `correlationId`, event and outbox row carry the same id | `CommandIdRequiredIntegrationTest#aCommandWithoutCorrelationIdGetsTheRootOrderId` | PASS |
| AC-7 | A sent `correlationId` is kept exactly | `CommandIdRequiredIntegrationTest#aSentCorrelationIdIsKept` | PASS |
| AC-8 | The contract requires `commandId` on every command but the create | `LifecycleCommandsContractTest#everyCommandButTheCreateRequiresACommandId`, `CommandIdRequiredContractTest#theValidatorAgreesWithTheContract` | PASS |
| AC-9 | Every template command but a create has a `commandId` | `RequestTemplatesTest#everyTemplateCommandButACreateHasACommandId` | PASS |
| AC-10 | A create as the clients send it is applied, with a `correlation_id` | `CommandIdRequiredIntegrationTest#aCreateAsTheClientsSendItIsApplied` | PASS |

The tests for AC-1, AC-5, AC-6, AC-8, AC-9 and AC-10 were seen failing before the change. Those for AC-2,
AC-3, AC-4 and AC-7 guard behaviour that existed when an id is sent.

## Goal Assessment

Met. A REST client that got no answer can send the same command again and learns whether it was applied.

- **Breaking for REST clients** that send a command other than a create without a `commandId`. In this
  repository those were the request templates and one the proposal missed, the load suite's close pass
  (`LoadSuiteRunnerTest#close`, opt-in). All now send ids. The load suite's change is compiled, not run.
- **The default correlation id is on the event and the outbox rows only.** The command's own spans and log
  lines still carry none when the caller sent none, as the design says; its trace is found by order id.
  `logging-and-tracing.md` says so.
- **Generated constructors drop the `commandId`.** No production code uses them; `contract-first-codegen.md`
  warns about it.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts` holds the contract |
| P-02 | Specification before code, generated models only | PASS | The contract changed first; models are generated |
| P-03 | Never edit generated code | PASS | None edited |
| P-04 | Contracts evolve compatibly | EXCEPTION | As declared in the design: marked BREAKING and its consumers listed, but the API version stays 3.10.0, because every caller is in this repository |
| P-05 | Every state change is recorded in the event log | PASS | Events are appended as before; new ones always have a correlation id |
| P-06 | Kafka only through the transactional outbox | N/A | Publishing is unchanged |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | One id per command, unique per order; the race is tested (AC-4) |
| P-09 | Commands and queries stay separate | PASS | Only the command API changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed |
| P-11 | Layering and conventions | PASS | A validator in the API layer; the default id is set where the event is written |
| P-12 | Jackson 3 only | PASS | No JSON code added |
| P-13 | Errors and validation follow the framework specs | PASS | The existing validation and duplicate-command problems are used |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Table above |
| P-15 | Observability | PASS | Repeats are logged and counted as before; the outbox row always has a correlation id |
| P-16 | Security | PASS | Validation runs before authorization, as for any invalid body; roles are unchanged |
| P-17 | Simplicity and dependencies | PASS | No dependency. `oms-core/build.gradle` declares the templates as test inputs, which the design does not name; see `tasks.md`. The policy check also warns about `docker-compose.yml`: those image versions are not part of this ticket |
| P-18 | Modules build standalone | PASS | Each module passed its own `./gradlew check` |
| P-19 | Documentation follows behaviour | PASS | Command API, patterns, FR-010, FR-017, event and outbox pages, and the log updated |

## Independent Review

The spec-reviewer agent reviewed the change on 2026-12-25, before the full verification: all ten criteria
proven, **one blocking finding**, five others. It had no other objection to the diff.

| Finding | What was done |
|---|---|
| **Blocking:** the load suite's close pass sends no `commandId` and would get 400 | It sends `load-close-<orderId>` |
| The default correlation id does not reach the command's own spans and log lines | Accepted by the design; documented |
| `logging-and-tracing.md` said a search by correlation id always finds both traces | Corrected |
| Stale sentences in `order-lifecycle.md`, `execution-processing.md` and `OrderTaskContext` | Corrected |
| The `400` in the contract did not mention validation failures | Added |
| Generated constructors drop the `commandId` | Warning added to `contract-first-codegen.md` |

These fixes, and the test fix in oms-streaming-service below, were not reviewed again.

## Automated Evidence

`node specs/tools/spec.mjs verify SPEC-0145`, finished 2026-12-25 12:23 UTC: **PASS**
(`evidence/last-run.json`), policy check without errors. Each module's command exited 0:

| Module | Tests | Failures | Skipped |
|---|---|---|---|
| oms-contracts | 52 | 0 | 0 |
| oms-core, unit | 1,354 | 0 | 4 |
| oms-core, integration | 601 | 0 | 1 |
| oms-streaming-service | 110 | 0 | 0 |
| oms-exchange-simulator | 164 | 0 | 0 |
| oms-price-service | 71 | 0 | 0 |
| oms-knowledge-base | the documentation checks | 0 | |

It took three runs. Only oms-streaming-service was run in all of them; the last run reused the other modules'
results from the first, as they were unchanged.

1. `OtlpExportIntegrationTest` timed out. The test could send its one record before the consumer had joined.
   Not caused by this ticket; it now sends until the record is read.
2. A Kafka test container could not start: the Docker VM was out of memory with the OMS stack running.
3. Passed, with the stack stopped.

## Follow-ups

- Put the resolved correlation id on the command's own spans and log lines, if searching by it should find
  commands sent without one.

## Verdict

Verdict: GOAL MET
