# Verification — SPEC-0196: Make mission-control's core ready for scenario tests

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests ran and passed in the verify run (`evidence/mission-control-2.log`, 106 and 7 tests; `evidence/oms-knowledge-base-5.log`,
44 tests). Paths are under `mission-control/test/`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A live snapshot at 120,000 orders takes under 20 ms | `server/LiveSnapshot.test.ts` "takes under 20 ms with 120,000 orders". Measured: median 2 to 4 ms, first snapshot 4 to 6 ms; 938 ms before the change. `server/LiveStats.test.ts` and `server/OrderTracker.test.ts` "live counters match the final report" for the values | PASS |
| AC-2 | The final report is unchanged | `server/FinalReport.test.ts` "equals the recorded baseline"; the reviewer ran it against the old source too, with the same result | PASS |
| AC-3 | A run that cannot be stored is `FAILED`, with the reason | `server/RunEngine.test.ts` "reports a run that cannot be stored as FAILED"; `server/api.test.ts` "serves a failed run"; `ui/App.test.tsx` "leaves the live view when a run fails" | PASS |
| AC-4 | A record published right after the start is delivered, none from before | `server/KafkaEventSource.test.ts`, 5 tests. Also checked by hand, see below | PASS |
| AC-5 | The full record with its metadata; undecodable records are counted | `server/EventConsumer.test.ts` "keeps every field and the record's metadata"; `server/KafkaEventSource.test.ts` "counts a record that cannot be decoded and reads on" | PASS |
| AC-6 | Any command with its role's token; status and body also for a refusal | `server/OmsClient.test.ts` "sends a command with the token of its role", "returns a refusal with its status and body, and never throws" | PASS |
| AC-7 | An import from a higher layer fails the tests | `repo/layers.test.ts`, 2 tests; before the change it named three imports | PASS |
| AC-8 | `mission-control/docs/` is gone and the documentation checks pass | `tools/docs-check/test/repo.test.mjs` "legacy locations are gone"; `evidence/oms-knowledge-base-1.log` to `-5.log` | PASS |

**AC-4 against a real broker (T-12).** One `confluentinc/cp-kafka:7.9.11` container, with a temporary script that is not kept: an
old record, `start`, then new records at once.

| Reader | Result |
|---|---|
| Before the ticket | 1 of 20 new records delivered within 1.5 s; 0 of 5 within 6 s |
| Final code | 20 of 20 starts delivered exactly the four new records, and none from before |
| Final code, a second member joins and leaves the group | reading went on, no record lost; the group had committed no offsets |

## Goal Assessment

The defects that the goal names are fixed: snapshots no longer hold up the sending, a failed run is reported, no event is missed at
the start, the Kafka reader and the OMS client serve more than load runs, the layers are tested and the old design is gone.
The architecture is unchanged.

- **The one-run lock is unchanged on purpose.** The approved proposal resolved it: SPEC-0197 runs in its own process and
  asks Mission Control whether a run is active.
- **Not checked:** a load run against the live stack. The stack was in use by someone else, and load tests are not run on this
  laptop. `send` was tested against a stub, so a venue or operator command has not reached a real oms-core yet; SPEC-0197 will do that.
- **No scenario test exists yet.** That is SPEC-0197.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Tests read the Avro schemas from oms-contracts |
| P-02 | Specification before code, generated models only | PASS | No contract change |
| P-03 | Never edit generated code | N/A | No generated code touched |
| P-04 | Contracts evolve compatibly | PASS | Own types gain optional fields and one status; `run.json` stays at format 1 |
| P-05 | Every state change is recorded in the event log | N/A | No OMS state change |
| P-06 | Kafka only through the transactional outbox | PASS | Mission Control only reads Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | Repeated records are dropped; the run slot is freed in every case |
| P-09 | Commands and queries stay separate | N/A | oms-core is not changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state change |
| P-11 | Layering and conventions | PASS | Tested by `layers.test.ts` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | PASS | Problem+JSON as before; a failed run is reported |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests written first; every AC has one |
| P-15 | Observability | PASS | JSON log lines with `runId`; undecodable records now log partition and offset |
| P-16 | Security | PASS | Secrets from the environment, with the development defaults; no token or secret is logged |
| P-17 | Simplicity and dependencies | PASS | No new dependency |
| P-18 | Modules build standalone | PASS | Typecheck and tests run in the module |
| P-19 | Documentation follows behaviour | PASS | Knowledge base page and README updated |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (three rounds, the last without findings) | 5 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes (two rounds, verdict MET in both) | 6 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A healthy live run could be flagged generator-limited, because the approximate p99 lateness was compared with the limit | fixed | The flag counts the sends in time; `LoadGenerator.test.ts` "gives the live and the final result the same generator-limited flag" |
| F-2 | code-review | A run that failed before its end reported 0 incomplete orders | fixed | `RunEngine.unfinished`; `RunEngine.test.ts` "lists the open orders of a run that fails before its end" |
| F-3 | code-review | A seek lost in a rebalance was not repeated, so records could be skipped | fixed | The consumer seeks at every join; `KafkaEventSource.test.ts` "goes on where it was after a rebalance" |
| F-4 | code-review | `target-run.mjs` reported a failed run as a rate that the OMS cannot hold | fixed | It stops with the reason; `scriptsFailedRun.test.ts` |
| F-5 | code-review | Second round: kafkajs can lose a seek without a new join, when its commit fails | fixed | No commits, own position per partition; `KafkaEventSource.test.ts` "does not depend on an offset commit" |
| F-6 | acceptance-review | The first snapshot of a run that nobody had watched computed every second at once (56 to 106 ms at 120,000 orders) | fixed | Each second is computed when the next begins; `RunStats.test.ts` "leaves at most the current second to compute for the first snapshot", also asserted in `LiveSnapshot.test.ts` |
| F-7 | acceptance-review | A run showed `COMPLETED` while its save was pending, and could then turn into `FAILED` | fixed | The status changes after the save; `RunEngine.test.ts` "shows a run as ended only once it is stored" |
| F-8 | acceptance-review | The check against a real broker (T-12) was not recorded | fixed | See AC-4 above |
| F-9 | acceptance-review | No test sent an undecodable record through the consumer | fixed | `KafkaEventSource.test.ts` "counts a record that cannot be decoded and reads on" |
| F-10 | acceptance-review | The AC-1 test passes when one of up to five rounds is under 20 ms | rejected | Accepted by the reviewer: the design declares it, one round is a median of 7 as AC-1 says, and the old code needs about 900 ms in every round |
| F-11 | acceptance-review | Second round: the Stop button stayed visible while an ended run was being stored, and did nothing | fixed | `LiveRun.test.tsx` "offers no stop while an ended run is being stored" |

## Automated Evidence

`spec verify` on 2026-12-31 14:23 UTC: **pass**, policy check without errors or warnings.

| Module | Command | Exit code |
|---|---|---|
| mission-control | `npm run typecheck` | 0 |
| mission-control | `npm test` | 0 |
| oms-knowledge-base | `okf-check`, its tests, `check-kb-refs`, `docs-check`, its tests | 0 each |

Under heavy load from other programs (load average above 10), `LoadGenerator.test.ts` failed twice during implementation:
it allows a send to be 50 ms late. It is unchanged in that respect and passed whenever the machine was quieter.

## Follow-ups

- SPEC-0197: the scenario suite, which uses this ticket's reader and client.
- Fault injection, which does not exist yet, and a control API for the simulator: tickets of their own.

## Verdict

Verdict: GOAL MET
