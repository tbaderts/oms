# Verification — SPEC-0140: Alert on measured conditions that raise none

## Acceptance Criteria Results

All tests named here ran and passed in the `spec verify` of 2026-12-24 13:48 UTC (`evidence/oms-core-1.log`):
1,301 unit tests (4 skipped, none of them this ticket's) and 554
integration tests, with no failures. Gradle took the unit tests as up to date from the run just before, on
unchanged code. "Case" means a case of `rule-tests.yml`, run by
`AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | 11 failed attempts of a type in 5 min fire, 10 do not | Cases `11 failed attempts of one type in 5 min fire`, `10 failed attempts stay quiet` | PASS |
| AC-2 | 21 refusals of a type in 10 min fire, 20 or applied ones do not | Cases `21 refusals of one type in 10 min fire`, `20 refusals stay quiet`, `applied commands stay quiet` | PASS |
| AC-3 | One command-log write failure is critical, and resolves | Cases `one command-log write failure fires and resolves after 5 min`, `a flat counter stays quiet` | PASS |
| AC-4 | 1,001 pending rows for 5 min fire; 2 min, or 1,000, do not | Cases `1,001 pending rows for 5 min fire`, `1,001 for 2 min stay quiet`, `1,000 for 5 min stay quiet` | PASS |
| AC-5 | An end-of-day failure fires with step and venue | Case `an end-of-day failure fires with step and venue` | PASS |
| AC-6 | A pool timeout fires; an absent counter does not | Cases `a pool timeout fires`, `an absent pool counter stays quiet` | PASS |
| AC-7 | A refused venue fact fires with its topic; another exception does not | Cases `a refused venue fact fires with its topic`, `a dead letter with another exception stays quiet` | PASS |
| AC-8 | The command consumer's lag fires the existing rule | Case `the command consumer's lag fires` | PASS |
| AC-9 | Every rule loads, has its annotations and a runbook that exists | `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms` (Grafana 13.3.0 loads all 20), `AlertRulesProvisioningTest#everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel`, `#everyRunbookUrlPointsToAHeadingOfObservability` | PASS |
| AC-10 | Every metric read is one the stack reports | `AlertRulesProvisioningTest#everyRuleQueriesAKnownMetric` | PASS |

The firing cases failed before their rules existed, and `an instance that restarts does not hide a
failure on the other` failed before the `clamp_min` of D7.

## Goal Assessment

Each condition the goal names now raises an alert with a runbook: failed and refused commands,
command-log write failures, the outbox backlog's size, end-of-day failures, pool timeouts and refused
facts of the venue. The command consumer's lag was already covered by `oms-kafka-consumer-lag`
(SPEC-0133) and now has a test.

What it does not do:

- **Commands over REST raise no alert.** `oms_commands_consumed` counts Kafka commands only. The
  runbooks say so.
- **The event-log gauges have no rule yet.** It comes with the completeness check (SPEC-0147).
- **Three thresholds are provisional**: 10 failed, 20 refused, 1,000 pending rows. They are not
  derived from measured production load.
- The count rules resolve when the rise leaves their window, whether or not the cause is gone; each
  runbook says so.

## Policy Review

Judged on this ticket's part of the uncommitted working tree.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or model |
| P-03 | Never edit generated code | PASS | None touched. The restored `openwiki/` pages in the tree are a separate `git restore` the maintainer asked for |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No state change |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change; the runbooks' SQL only reads |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling changed |
| P-09 | Commands and queries stay separate | N/A | No API change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition |
| P-11 | Layering and conventions | PASS | Rules in the one provisioned file, in the form of the existing ones |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | N/A | No error handling changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test; firing cases were red first |
| P-15 | Observability | PASS | This is the change; `everyRuleQueriesAKnownMetric` ties the rules to reported metrics |
| P-16 | Security | PASS | No secret; labels carry command types, topics, steps and venues, no ids |
| P-17 | Simplicity and dependencies | PASS | No dependency, no code outside tests |
| P-18 | Modules build standalone | PASS | oms-core's test reads `../oms-knowledge-base`, as others there already read files outside the module; see Follow-ups |
| P-19 | Documentation follows behaviour | PASS | observability.md (table, runbooks, limits), NFR-007, order-sla-monitoring.md, log.md, CLAUDE.md |

## Independent Review

- **Round 1** (`spec-reviewer`): ten findings, all fixed. The main ones:
  - a restart of one instance could hide another's rise in a sum: each series is now clamped at 0
    before summing (D7, added after the design was approved);
  - runbooks that would not have worked: a failed create has no order id, and the command-log ERROR
    line does not say why the command failed.
- **Round 2**: the ten were resolved; one major finding on a fix. The runbook's query for unclosed
  orders would have missed most of them. It was replaced by one based on the end of day's cutoff; it
  runs on the real schema. Two wording points were fixed too.
- **Not reviewed again:** the fixes of round 2, which are text and one read-only query in a runbook.

## Automated Evidence

`spec verify SPEC-0140`, 2026-12-24 13:48 UTC: PASS.

- oms-core: `./gradlew check`, exit 0 after 1,097 s.
- oms-knowledge-base: okf-check, its tests, check-kb-refs, docs-check and its tests, all exit 0.
- Policy check: 0 errors. Its R11 warnings are about the restored `openwiki/` pages, not this ticket.

Earlier runs of the day were stopped or failed for lack of memory and CPU: the full compose stack and
another session's test suites shared the machine. In one, Grafana did not answer within three minutes;
in another, the time-bound `DeadLetterReaderTest#unreachableBrokerFailsWithinTheBound` ran over. This
run had the compose stack stopped; nothing was changed in the tests or code because of those failures.

## Follow-ups

- `oms-dead-letters`, `oms-dead-letter-failures` and `oms-unknown-venue` (older rules) still sum before
  they clamp, so a restart of one instance can hide another's rise (D7).
- `AlertRulesProvisioningTest` reads `observability.md`, which is not a declared verify input of
  oms-core: after an edit to that page alone, oms-core's evidence is reused (SPEC-0163).
- `DeadLetterReaderTest#unreachableBrokerFailsWithinTheBound` has little headroom on a loaded machine.

## Verdict

Verdict: GOAL MET
