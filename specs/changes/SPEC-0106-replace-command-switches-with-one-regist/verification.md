# Verification — SPEC-0106: Replace command switches with one registry

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Unit results are from the `:test` run at 07:49Z. The second `spec verify` found `:test` up to date,
because the code fingerprint (`ed0a7e754ef4263b`) had not changed. Integration results are from the
08:14Z `spec verify` run (`evidence/oms-core-1.log`, `./gradlew check` exit 0). Reports are in
`oms-core/build/test-results/`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Each of the 15 Kafka record types maps to its model, with its fields and header, and is counted | `CommandListenerTest#eachRegisteredType_isMappedWithItsHeaderAndCounted` (15 cases). Checks the model class and package, every non-header field, the header ids, and `applied`=1 and `refused`=1. The 15 existing `CommandListenerTest` methods pass with their assertions unchanged (30/30) | PASS |
| AC-2 | Same processor, status, problem type and command-log row | `CommandRegistryTest#eachTypeRoutesToItsProcessor` (15 cases: only the expected processor is called; `created` only for create, fill and place) and `#refusalProblemTypes`. New `CommandControllerWebMvcTest#placementRefusal_isPlacementRefusedProblem`, `#executionLifecycleRefusal_isExecutionRefusedProblem` (×3) and `#placementNotFound_is404`. The existing `CommandDispatcherTest` (7) and `CommandControllerWebMvcTest` methods pass unchanged. Integration tests green: `OrderLifecycle`, `OrderPlace`, `ExecutionBust`, `ExecutionCorrection`, `ExecutionLifecycle`, `CommandLog`, `CommandListenerKafka`, `DuplicateCommand` | PASS |
| AC-3 | A FAILED row carries the order id (fill: `execution.orderId`; create: null) | `CommandDispatcherTest#failureLogsTheOrderIdOfEveryRegisteredType` (15 cases, exception rethrown); `CommandRegistryTest#orderIdOfEachType` | PASS |
| AC-4 | Completeness checked in both directions, naming the missing type | `CommandRegistryCompletenessTest` (3 tests: discriminator ↔ registry; Avro `CommandHeader` records ↔ registry, except the two quotes; at least 17 records found; every entry has a model and an Avro class). Manual check: with the `OrderCloseCmd` entry removed, all three tests fail and the messages name `OrderCloseCmd` | PASS |
| AC-5 | A duplicate entry fails startup, naming the type | `CommandRegistryStartupTest#duplicateEntryFailsStartup` uses `ApplicationContextRunner`: the root cause is an `IllegalStateException` naming `OrderAcceptCmd`, and the plain list starts with 15 entries. Also `CommandRegistryTest#duplicateModelClass_isRejectedNamingTheType` and `#duplicateAvroClass_isRejectedNamingTheType` | PASS |
| AC-6 | Unregistered type: over Kafka it throws, is counted failed and goes to the DLT; over REST it gets 501 and a REFUSED row | `CommandListenerTest#unhandledCommandType_throwsSoItReachesTheDlt` and `#countsAppliedRefusedFailed` (unchanged); `CommandDeadLetterIntegrationTest` (original bytes on the DLT); `CommandRegistryTest#unregisteredRecord_isUnsupportedWithTheUnchangedMessage`; `CommandDispatcherTest#unregisteredType_isUnsupportedAndLoggedRefused`; `CommandControllerWebMvcTest#unregisteredType_returns501` | PASS |
| AC-7 | No type switches or FQNs in the entry classes; no static `supports`/`orderIdOf` | `CommandRoutingStructureTest#entryClassesHaveNoTypeSwitchesOrQualifiedNames` (scans the source with comments stripped) and `#lifecycleProcessorsHaveNoStaticSupportsOrOrderIdOf` (reflection; it failed before the statics were removed) | PASS |

## Goal Assessment

The goal is met. The ticket asked for:

- each command type declared once in a registry, with its Avro mapping, its order id and its
  processor;
- the switches in `CommandListener` and `CommandDispatcher` replaced, and the inline fully qualified
  names removed, closing C-3 and C-7.

`CommandRegistrations` declares all 15 types once. Each entry holds the model, the Avro record and
its mapping, the order id, the processor with its result adapter, and the refusal problem type. The
listener, dispatcher and controller ask `CommandRegistry`, and the static `supports`/`orderIdOf`
lists are gone.

Two kinds of fully qualified name remain, on purpose and out of scope:

- the Avro classes in `CommandRegistrations`, the one place where both packages meet;
- those in the processor-internal switch in `OrderLifecycleCommandProcessor`, which the proposal
  leaves out of scope.

There is no material gap.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract files touched |
| P-02 | Specification before code, generated models only | PASS | The registry uses the generated `cmd`/`msg` classes; completeness is checked against them |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` changed |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | PASS | Processors are called with the same arguments; no new state change |
| P-06 | Kafka only through the transactional outbox | PASS | No producer use added |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Deduplication and locking unchanged; `DuplicateCommandIntegrationTest` green |
| P-09 | Commands and queries stay separate | PASS | Command path only; query-profile integration tests green |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Routing only |
| P-11 | Layering and conventions | PASS | New classes in `service.command`; constructor injection; the controller stays thin |
| P-12 | Jackson 3 only | PASS | Only the `com.fasterxml.jackson.annotation.JsonSubTypes` annotation is read, in a test |
| P-13 | Errors and validation follow the framework specs | PASS | Same problem types and statuses; an unregistered Kafka record still throws |
| P-14 | Test first, every AC proven by an automated test | PASS | Every AC traced above |
| P-15 | Observability | PASS | `oms.commands.consumed` tags, MDC and the WARN line unchanged |
| P-16 | Security | PASS | Unregistered types fail closed (501 / DLT) |
| P-17 | Simplicity and dependencies | PASS | No dependency or build change; policy check clean |
| P-18 | Modules build standalone | PASS | `cd oms-core && ./gradlew check` green |
| P-19 | Documentation follows behaviour | PASS | Updated kafka-messaging (with a new "Adding a command type" section), transaction-handling, command-log and c4-model; okf-check 0 errors |

## Independent Review

The spec-reviewer's verdict is MET: every AC is proven, with no blocking or major findings. Its four
minor findings and how each was handled:

1. **No full-suite evidence when it reviewed** (verify was still running). Resolved: the 08:14Z
   `spec verify` passed. The whole integration suite (403 tests) is green, including the
   query-profile tests.
2. **`command-log.md` implied that an unsupported command's order id comes from its registry
   entry.** Fixed: the page now says the order id is null for a type with no entry.
3. **`CommandController` looks up `refusalProblemType` twice**, in the guard and in the body. Not
   changed: the behaviour is correct and the cost is trivial. A change would only re-trigger the
   12-minute verify. Listed under Follow-ups.
4. **AC-5 is proven with a test configuration**, not the production bean. Accepted: the failure is
   thrown by the `CommandRegistry` constructor, which the production bean also calls.

The first `spec verify` (08:01Z) failed:

- **What failed:** timing assertions in `OutboxNudgeIntegrationTest` and `ReplicaIntegrationTest`;
  records were not seen within 5–15 s.
- **Conditions:** other builds were running in the shared working tree at the time.
- **Since then:** both passed when run alone and in the second full run.
- **Relevance:** they do not touch command routing.

## Automated Evidence

`evidence/last-run.json`:

- ran at 2026-12-05T08:14:54Z, result `pass`, module oms-core;
- `./gradlew check` exited 0 after 707 s (`evidence/oms-core-1.log`);
- policy check: no errors, no warnings;
- fingerprint `ed0a7e754ef4263b`.

Test totals: 716 unit tests (1 skipped, already skipped before this ticket) and 403 integration
tests, 0 failures.

## Follow-ups

- SPEC-0109 may turn `CommandRoutingStructureTest` into an ArchUnit rule.
- SPEC-0098 adds the per-type role to `CommandType`. SPEC-0108 rewrites the five result adapters
  in `CommandRegistrations`.
- Optional: resolve `refusalProblemType` once in `CommandController` (reviewer finding 3).

## Verdict

Verdict: GOAL MET
