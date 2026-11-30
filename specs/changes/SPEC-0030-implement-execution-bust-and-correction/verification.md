# Verification — SPEC-0030: Implement execution bust and correction

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the `spec verify` of 2026-11-30T15:43Z (evidence/oms-core-1.log;
`oms-core/build/test-results/test`, no `<failure>` or `<skipped>` in these classes).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Bust of a partial fill recomputes the order; H records with `execRefId` | `ExecutionBustIntegrationTest#bustOfPartialFillRecomputesTheOrder`: `cumQty` 200, `leavesQty` 800, `avgPx` 172, LIVE; E1 BUSTED with `busted_at_version`; `EXEC_BUST` with `exec_id` E1; ExecType H with `execRefId` E1, `lastQty` 300 and `cumQty` 200 consumed from `oms_executions` and `oms_order_executions`; the order on `orders` | PASS |
| AC-2 | Bust reopens a FILLED order | `#bustReopensAFilledOrder`: LIVE, `cumQty` 0, `leavesQty` 500, no `avgPx` | PASS |
| AC-3 | Bust on a cancelled order keeps it CXL | `#bustOnACancelledOrderKeepsItCancelled` | PASS |
| AC-4 | Whack acts as a bust | `#whackActsAsABust`: `cumQty` 300, `avgPx` 170, E2 BUSTED, `EXEC_WHACK`, H record with `execRefId` E2 | PASS |
| AC-5 | Correction replaces the execution | `ExecutionCorrectionIntegrationTest#correctionReplacesTheExecution` (E1 CORRECTED; E1-C APPLIED, G, `execRefId`; `cumQty` 450, `leavesQty` 550, `avgPx` 77150/450; `EXEC_CORRECT` naming E1; G records on both topics), `#correctionToFullFillsTheOrder`, `#correctionDownReopensAFilledOrder`; D10: the corrected execution's own G record with `execRefId` = itself on `oms_executions`, and the live status by `ExecutionMessageMapperTest#statusFollowsExecRefId` (oms-streaming-service) | PASS |
| AC-6 | Refusals change nothing | `ExecutionBustIntegrationTest#refusalsChangeNothing` (unknown order for bust, whack and correction, unknown execution, no `orderId`, second bust, whack of a busted one: 400 problem detail `urn:oms:error:execution-refused`, or `validation-failed` for a REST body without `orderId`; `txNr`, executions and events unchanged); `ExecutionCorrectionIntegrationTest#unsoundCorrectionsAreRefused` (non-positive values, existing `execId`, overfill, unknown execution; corrected execution not correctable or bustable again); `ExecutionTreeRippleIntegrationTest#correctionThatWouldOverplaceTheClientIsRefused`; `ExecutionLifecycleKafkaIntegrationTest#refusedOnKafkaIsAcknowledgedAndLogged` (REFUSED, one attempt, no DLT); `ValidateExecutionLifecycleTaskTest` (each reason) | PASS |
| AC-7 | Duplicate delivery | `ExecutionBustIntegrationTest#redeliveredCommandIsADuplicate` (409 `duplicate-command`, one `EXEC_BUST`); `ExecutionLifecycleKafkaIntegrationTest#redeliveredOnKafkaIsAcknowledged` (APPLIED then REFUSED, no DLT) | PASS |
| AC-8 | Tree ripple | `ExecutionTreeRippleIntegrationTest#bustOfAFilledMarketOrderReopensItAndTheClient` (M1 LIVE 400; C `cumQty` 100, `leavesQty` 900, `avgPx` 172, `placeQty` 700; `CHILD_EXEC_BUST` caused by M1's `EXEC_BUST`), `#bustReopensAFilledClient`, `#bustOnACancelledMarketOrderReturnsPlacedQuantity` (M2 stays CXL; C `cumQty` and `placeQty` 400), `#correctionRipplesCumQtyAndAvgPx`; `ParentEffectsTest` new rows; D11: `#bustReopeningUnderPendingCancelResolvesAsRefused` | PASS |
| AC-9 | Bust and fill at once | `ExecutionLifecycleConcurrencyIntegrationTest#bustAndFillAtOnce`: 5 rounds, both applied (200, 201), `cumQty` 300, `avgPx` 51500/300, contiguous versions, no FAILED in `command_log` | PASS |
| AC-10 | Replay | `ExecutionBustIntegrationTest#replayAndExecutionsAt` (replay equals the row; `executionsAt` before and after), `ExecutionTreeRippleIntegrationTest#replayEqualsRows`; `ProjectionRebuildIntegrationTest#rebuildIncludesBustsAndCorrections` (rebuilt projection equals the live one) | PASS |

Also: `ExecutionLifecycleIntegrationTest` (SPEC-0044, updated for D2), `CommandListenerTest`
(Kafka mappings), `ExecutionMessageMapperTest` (`execRefId`), contract tests in oms-contracts.

## Goal Assessment

The goal asks for:
- bust and correction implemented as lifecycle actions on the execution, reversing or replacing its
  quantities on the order;
- a definition of what they publish on the execution topics (booking paper E5);
- the change rippling upward now that order trees exist.

All three are built and proven. AC-1 to AC-7 cover bust, whack, correction and their refusals; the
published records carry ExecType H or G with `execRefId` on both execution topics (AC-1, AC-4,
AC-5). AC-8 covers the ripple, with the client's `placeQty` rule the proposal set. The finding that
motivated the ticket, commands dead-lettering for lack of a handler, is gone: both REST and Kafka
process them (AC-6, AC-7).

Left out on purpose, as the proposal says:
- desk approval and auto-bust thresholds;
- busts sent by the simulator;
- corrections of fields other than quantity and price;
- the booking adapter.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | All Avro and OpenAPI changes in oms-contracts |
| P-02 | Specification before code, generated models only | PASS | Contracts first (T-1); generated `cmd`, `msg` and `query` models used |
| P-03 | Never edit generated code | PASS | Regenerated only |
| P-04 | Contracts evolve compatibly | PASS | Additive: optional fields with null defaults appended, a new record, cmd 3.7.0, query 2.11.0; compatibility baselines and `execRefIdIsOptional`; oms-contracts `check` passes |
| P-05 | Every state change is recorded in the event log | PASS | One `EXEC_*` event per command; `CHILD_EXEC_*` on the client; replay equals rows (AC-10) |
| P-06 | Kafka only through the transactional outbox | PASS | Appender and `ProjectTask` stage in the command's transaction |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change: the columns exist since SPEC-0044 |
| P-08 | Concurrency and idempotency are explicit | PASS | Root lock (AC-9), command dedup and `(order_id, command_id)` (AC-7), status checked in validation and the appender, unique `(order_id, execid)` |
| P-09 | Commands and queries stay separate | PASS | Commands through the dispatcher; `execRefId` read through `ExecutionDto` |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Order transitions checked with `OrderStateMachines` in `ApplyExecutionLifecycleTask` and the ripple; execution status with `ExecutionStatusMachineConfig` in the appender |
| P-11 | Layering and conventions | PASS | New processor and tasks in `service/execution`, beside the fill pipeline |
| P-12 | Jackson 3 only | PASS | No Jackson 2 imports added (the test helper uses Avro's generic API) |
| P-13 | Errors and validation follow the framework specs | PASS | Refusals are results with reasons: 400, 409, acknowledged on Kafka |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC traced above |
| P-15 | Observability | PASS | Pipeline and task spans from the orchestrator, `oms_order_events{event}`, logs with orderId and execId; `PipelineTracingIntegrationTest` passes with the new command types |
| P-16 | Security | PASS | No new endpoint or secret. The `docker-compose.yml` warning is SPEC-0021's local default |
| P-17 | Simplicity and dependencies | PASS | No dependency. The R10 warning is SPEC-0021's compose change |
| P-18 | Modules build standalone | PASS | Each module's `check` passes on its own |
| P-19 | Documentation follows behaviour | PASS | Pages listed in the design, plus the capability, use-case and requirement indexes; okf-check 0 errors, okf tests pass |

## Independent Review

The spec-reviewer agent reviewed the ticket twice.

**Round 1: NOT MET, two major and five minor findings.** The design was reopened; D9–D11 were
reviewed and unblocked by the maintainer.
- **F1 (major), REST refusals answered a `CommandResult`, not the problem detail AC-6 requires:** fixed
  (D9). `CommandController` throws a 400 `urn:oms:error:execution-refused`; the tests assert the type.
- **F2 (major), the live blotter read ExecType G as CORRECTED, so it labelled the correcting execution
  as corrected and never marked the original:** fixed (D10).
  - A correction now also publishes the corrected execution (G, `execRefId` = itself).
  - oms-streaming-service derives the status from ExecType and `execRefId`
    (`ExecutionMessageMapperTest#statusFollowsExecRefId`).
- **F3, a bust reopening a market order under a pending client cancel:** decided (D11). The resolver's
  reason now says so honestly, tested by
  `ExecutionTreeRippleIntegrationTest#bustReopeningUnderPendingCancelResolvesAsRefused`.
- **F4, stale javadoc in `ParentEffects` and `RippleToParentTask`:** fixed.
- **F5, knowledge base:** fixed. It covers the problem type, the REST validation path (not logged),
  the record rule and the reopened-order case.
- **F6, test gaps:** fixed, except that the outbox is still checked through the event count. The
  appender stages only together with an event, so an unchanged event count proves nothing was staged.
  Kept as is.
- **F7, unused `notFound`:** removed.

**Round 2: MET.** All findings confirmed fixed, with one new minor one: the `oms_executions` row of the
topic table in `message-api.md` left out the corrected execution's record. Fixed, and evidence
refreshed.

No blocking or major finding is open.

## Automated Evidence

`evidence/last-run.json`: ran 2026-11-30T15:48:56Z, result **pass**, fingerprint a250cf01b3b11ca3,
after the review fixes (T-11 to T-15) and the round-2 documentation fix. The full oms-core suite ran
at 15:43:59Z (734 s); the later run found every module up to date. Policy check PASS (no errors; the
two `docker-compose.yml` warnings are SPEC-0021's).

| Module | Command | Exit code | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 1 s |
| oms-core | `./gradlew check` | 0 | 734 s (full suite) |
| oms-streaming-service | `./gradlew check` | 0 | 4 s (up to date from the T-13 run, which passed) |
| oms-exchange-simulator | `./gradlew check` | 0 | 3 s (up to date) |
| oms-price-service | `./gradlew check` | 0 | 3 s (up to date) |

## Follow-ups

- Desk approval of busts and whacks, and auto-bust thresholds (Execution Reporting §5.2, §6.2).
- The exchange simulator could send busts and corrections, for end-to-end exercise.
- Closing an open market order still returns no quantity to its client (from SPEC-0023).

## Verdict

Verdict: GOAL MET
