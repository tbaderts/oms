# Verification — SPEC-0160: Report process metrics with spec stats

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The tests are in `specs/tools/stats.test.mjs` and passed in the latest `spec verify` (evidence/spec-tooling-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Stage and ticket lead times | `stage and ticket lead times are the differences of the log times`; `time spent at done is not lead time` | PASS |
| AC-2 | Human wait, apart from the stages | `time awaiting approval is the human wait, apart from the stages`; `a block during an approval wait does not end the wait` | PASS |
| AC-3 | Blocked time and the block's class | `blocked time and the block's class`; `the first keyword of a reason names the class of a block` | PASS |
| AC-4 | Verify runs and failed runs | `verify runs and failed runs` | PASS |
| AC-5 | Reopens by cause | `reopens by cause`; `a failed run before the move to verify is still the cause of a reopen` | PASS |
| AC-6 | Verify command durations per module | `verify command durations per module` | PASS |
| AC-7 | `--since`/`--until`, median and p90 | `since and until select by created date`; `median and p90 are nearest-rank` | PASS |
| AC-8 | Text and JSON agree | `every number of the text form is in the JSON`; `the text form puts each figure in its place` | PASS |
| AC-9 | Unusable logs are left out and counted | `a log it cannot time is left out and counted`; `notes and long reasons do not disturb the figures` | PASS |
| AC-10 | Withdrawn and unfinished are not done | `withdrawn and unfinished tickets are not done` | PASS |
| AC-11 | Whole archive under 5 s, nothing changed | `reads this repository's tickets within 5 seconds and changes nothing` | PASS |

## Goal Assessment

The goal is met: `spec stats` reports every figure the goal names, as text and as JSON, over all 176 tickets in about
0.2 seconds, so a period before a process change can be compared with one after it. The acceptance review recomputed
all times, counts and causes with a program of its own and got the same numbers.

What limits a comparison is stated in `specs/README.md`: causes and classes are read from free text, and the time
before a ticket's first logged action is unknown. Deviations from the design are in the notes of `tasks.md`; the main one
is that a failed run counts as the cause of a reopen until the next reopen. With the design's rule it never did.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No contract or generated model |
| P-03 | Never edit generated code | N/A | No generated code |
| P-04 | Contracts evolve compatibly | N/A | No OMS contract; the JSON is new |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | N/A | Reads only, takes no lock |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order transition |
| P-11 | Layering and conventions | PASS | One command with small helpers, like the engine's other commands |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | PASS | Usage message and exit 1 for an unknown ticket or a bad date |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has tests, written and seen failing before the code |
| P-15 | Observability | N/A | No service code |
| P-16 | Security | PASS | Prints only what is in the repository already |
| P-17 | Simplicity and dependencies | PASS | No dependency, no new engine file, no new log line |
| P-18 | Modules build standalone | PASS | No module build touched |
| P-19 | Documentation follows behaviour | PASS | README, delivery page and `log.md` updated; documentation checks pass |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 8 |
| security-review | n/a — no security-relevant path is changed | 0 |
| acceptance-review | yes (three rounds) | 7 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | `failed-verify` was always 0: a stage change cleared the failed run | fixed | Cleared at the next reopen only |
| F-2 | code-review | After a block, an approval wait went on as stage work | fixed | The wait resumes |
| F-3 | code-review | An approval that ends no wait still moved the clock | fixed | It moves none |
| F-4 | code-review | Lead time contained the time between done and a reopen | fixed | Lead time is the sum of the clocks |
| F-5 | code-review | A first line out of order gave negative minutes | fixed | The ticket is left out |
| F-6 | code-review | A note such as `red → green` was read as a stage change | fixed | Only stage names count; a note that copies an engine line exactly is a limit stated in the README |
| F-7 | code-review | A keyword mentioned in passing decided a block's class | fixed | The earliest keyword decides |
| F-8 | code-review | A reason with line breaks hid later events | fixed | The log is read to its end |
| F-9 | acceptance-review | `failed-verify` missed failed runs before `implement → verify` | fixed | Same fix as F-1 |
| F-10 | acceptance-review | A wait did not resume after a block | fixed | Same fix as F-2 |
| F-11 | acceptance-review | `review` matches any mention of the word | fixed | Stated in the README |
| F-12 | acceptance-review | The test of the text form could not see swapped columns | fixed | New test with labelled lines |
| F-13 | acceptance-review | Second round: design holds were classed as `decision` | fixed | Words for people decide only when no other word matches; checked against all 114 blocks |
| F-14 | acceptance-review | Second round: a test comment stated the old rule | fixed | Corrected |
| F-15 | acceptance-review | Third round: the comment above the block classes does not mention the fallback | rejected | The comment of the fallback stands right below it |

## Automated Evidence

`evidence/last-run.json`, 2026-12-26T11:37Z: PASS. One policy warning about `docker-compose.yml`, which is not part of this
ticket. `node --test`: 202 pass, 0 fail.

| Module | Command | Exit |
|---|---|---|
| spec-tooling | `node --test` | 0 |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 |

## Follow-ups

- Write the time on the `created` log line (design D3), so that the first stage is timed from its start.
- The refreshed engine in developer-cockpit and knowledge-server is not committed there; the maintainer does that.

## Verdict

Verdict: GOAL MET
