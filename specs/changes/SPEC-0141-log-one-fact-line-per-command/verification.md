# Verification — SPEC-0141: Log one fact line per command

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | One INFO line for an accepted create, with its business fields | `CommandLogLinesIntegrationTest#anAcceptedCreateLogsOneInfoLine` (counts lines without an order id too), `CommandFactsTest#createNamesAccountSymbolSideAndQuantity` | PASS |
| AC-2 | One INFO line for a fill over Kafka, published | `CommandLogLinesIntegrationTest#anAppliedFillOverKafkaLogsOneInfoLine`, `CommandFactsTest#fillNamesExecIdQuantitiesAndState` | PASS |
| AC-3 | One WARN with the reason for a refusal | `CommandLogLinesIntegrationTest#aRefusedCommandLogsOneWarn` (REST and Kafka), `#aRefusedVenueFactLogsOneWarnOnTheCommandPath`, `CommandDispatcherTest#aRefusalLogsOneWarnWithItsReason` | PASS |
| AC-4 | One INFO for a repeated fill | `CommandLogLinesIntegrationTest#aRepeatedFillLogsOneInfoLine`, `#aRepeatedCommandIdOverRestLogsOneInfoLine` | PASS |
| AC-5 | One ERROR with one stack trace for a fault | `CommandLogLinesIntegrationTest#aTaskThatThrowsLogsOneError` (REST and Kafka), `CommandDispatcherTest#aFaultLogsOneErrorWithItsStackTrace` | PASS |
| AC-6 | One WARN without a stack trace per attempt that meets a lock timeout | `CommandLogLinesIntegrationTest#aLockTimeoutThatIsRetriedLogsOneWarn` (a real row lock) | PASS |
| AC-7 | The ids are in the MDC of every line of a dispatch | `CommandLogLinesIntegrationTest#everyLineOfADispatchCarriesTheIds` (REST, a create with its own id, Kafka, the scheduler) | PASS |
| AC-8 | No id of one command is left for the next | `CommandDispatcherTest#theNextCommandOnTheThreadStartsWithoutTheFirstOnesIds`, `CommandMdcTest#closingRestoresWhatWasThere` | PASS |
| AC-9 | A payload line is JSON that replays as the same command | `CommandPayloadLogIntegrationTest#thePayloadLineReplaysAsTheSameCommand` | PASS |
| AC-10 | No payload at the default level | `CommandPayloadLogIntegrationTest#noPayloadAtTheDefaultLevel` | PASS |

**The tests fail without the change.** In a copy of the module with the new logging taken out, the
nine new `CommandDispatcherTest` cases, the changed `TaskOrchestratorObservationTest` and
`CommandListenerTest` cases and all eleven integration tests of the time failed, each for the missing
or surplus line. The cases added after the review were not run that way.

**On the running stack** (2026-12-24, rebuilt `oms-core`): one create gave one INFO line and one payload
line in Loki. The queries documented in `observability.md` by `orderId`, `commandId`, `correlationId` and
for the payload lines returned them. The query for refused fills was tried with a refused create
only: the development client may not send fills.

## Goal Assessment

Met. A command leaves one line at INFO or above, from one place, whatever its entry point, and that
line carries the business facts. The steps, the pipeline summaries, the relay's line and the payloads
are at DEBUG. The ids are set for REST, Kafka and the schedulers by the dispatcher alone. The
maintainer's wish for replayable JSON lines is met by the logger `oms.command.payload`. R-13 and R-23
are closed in the knowledge base log.

What stays at INFO or above besides that line, on purpose: what the error policy did with a Kafka
record (so a refused fact of the venue has two WARN lines) and the state of the system (an unknown
venue, the price service, the relay's failures).

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract involved |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | N/A | None touched |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | PASS | `OrderEventAppender` changed only its log level |
| P-06 | Kafka only through the transactional outbox | PASS | `MessagePublisher` changed only its log level |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Retries are unchanged; the check for a concurrency failure moved to `ConcurrencyFailures`, same code |
| P-09 | Commands and queries stay separate | PASS | Command side only |
| P-10 | State transitions go through the state machine and task pipeline | PASS | No transition or task order changed |
| P-11 | Layering and conventions | PASS | `CommandRoutingStructureTest` and the architecture tests pass; `service.command` does not import `config` |
| P-12 | Jackson 3 only | PASS | The payload is written with the application's `tools.jackson` `JsonMapper` |
| P-13 | Errors and validation follow the framework specs | PASS | Answers and dead-lettering are unchanged; only who logs changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Table above |
| P-15 | Observability | PASS | This ticket's subject; ids checked in Loki |
| P-16 | Security | PASS | Payloads are off by default and on in the local compose stack only; line breaks in client text and ids are collapsed, so a client cannot forge a line |
| P-17 | Simplicity and dependencies | PASS | No new dependency |
| P-18 | Modules build standalone | PASS | `./gradlew check` in `oms-core` |
| P-19 | Documentation follows behaviour | PASS | Logging pattern, orchestrator, Kafka, exception handling, FR-057, observability and README updated |

## Independent Review

The spec-reviewer agent reviewed the working tree on 2026-12-24, before the last fixes: goal met, no
blocking finding, nine findings that do not block. The fixes were not reviewed a second time.

| # | Finding | What was done |
|---|---|---|
| 1 | A create with its own `orderId` ran without it in the MDC | Fixed, with a case in the AC-7 test |
| 2 | A refused create often named no client order | Fixed: the line adds `clOrdId` |
| 3 | The "exactly one line" tests missed lines without an order id | Fixed: creates are also counted by thread |
| 4 | A refused fact of the venue has two WARN lines, comments said one; no test | Comments and page corrected, test added |
| 5 | Five texts still described removed lines | Corrected |
| 6 | Extra INFO or WARN lines of some commands | The no-quote line goes to DEBUG. Hibernate's own lock-timeout WARN lines and the unknown-venue WARN stay: they are not the command path's, or are about the system |
| 7 | A Java `Error` (not an exception) in a task leaves no outcome line | Not changed: such an error is the JVM's, not a command's outcome. See Follow-ups |
| 8 | A line break in `commandId` or `correlationId` could split a console line | Fixed, with a test |
| 9 | One assertion also matched a refused line | Fixed |

It also doubted P-11, because the dispatcher imported a class of `config`; the check moved.

## Automated Evidence

`spec verify SPEC-0141`, 2026-12-24 14:58 UTC: PASS.

- oms-core: `./gradlew check`, exit 0 after 1,076 s: 1,323 unit tests (4 skipped) and 566 integration
  tests, no failure.
- oms-knowledge-base: okf-check, its tests, check-kb-refs, docs-check and its tests, all exit 0 (run at
  14:20 UTC, reused: unchanged since).
- Policy check: 0 errors. R10 is about the variable added to `docker-compose.yml`, which the design
  decides. The R11 warnings are about the restored `openwiki/` pages, not this ticket.

The full run before it failed on one test, `OtlpExportIntegrationTest#logRecordsCarryTraceAndMdc`, which
waited for a line this ticket removes. The test now waits for the dispatcher's line.

## Follow-ups

- A Java `Error` thrown by a task is logged by the REST exception handler without the command's ids,
  and leaves no command-log row (review finding 7).
- `lgtm-smoke-test.ps1` was changed (its log query looked for a removed line). The new query was tried by
  hand; the script itself was not run.

## Verdict

Verdict: GOAL MET
