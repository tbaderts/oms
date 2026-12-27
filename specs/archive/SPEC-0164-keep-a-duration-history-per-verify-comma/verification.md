# Verification — SPEC-0164: Keep a duration history per verify command

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | 30, 31, 30, 150, 152, 155, 154, 153 s give an estimate of 153 s | "the expected time follows the latest executions"; "the history holds the measured time and the next run expects it" (evidence/spec-tooling-1.log) | PASS |
| AC-2 | Three complete runs leave three entries per command with five fields | "every executed command is added to the history"; "the history holds the measured time and the next run expects it" (evidence/spec-tooling-1.log) | PASS |
| AC-3 | Only the executed module gains entries | "a reused module adds no history" (evidence/spec-tooling-1.log) | PASS |
| AC-4 | Failures are recorded and not used | "failed executions are recorded and not used" (evidence/spec-tooling-1.log) | PASS |
| AC-5 | Without history: the median of the entries not reused, 40 | "without history the estimate comes from the tickets, without reused entries" (evidence/spec-tooling-1.log) | PASS |
| AC-6 | A first run has no estimate | "a first run has no estimate" (evidence/spec-tooling-1.log) | PASS |
| AC-7 | At most the 50 latest executions stay | "the history keeps the 50 latest executions of a command" (evidence/spec-tooling-1.log) | PASS |
| AC-8 | Two runs that end together are both recorded | "two runs that end together both reach the history" (evidence/spec-tooling-1.log) | PASS |
| AC-9 | A missing or damaged history stops nothing | "a damaged history does not stop a run" (evidence/spec-tooling-1.log) | PASS |
| AC-10 | Git and the evidence do not see the history | "the history is invisible to git and to the evidence" (evidence/spec-tooling-1.log) | PASS |
| AC-11 | Both siblings have the engine | "developer-cockpit install is current and its config is valid"; "knowledge-server install is current and its config is valid" (evidence/spec-tooling-1.log) | PASS |

## Goal Assessment

The estimate follows the latest executions of a command, whichever ticket they were for: once three of the last five
successful runs are slow, the estimate is. Before, a ticket counted once, however often it was verified, and a reused result
counted as a new one.

The history is kept in the git directory, as the approved design decided (D1), so it is local to a machine. A new clone starts
with the estimate from the tickets' evidence.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract |
| P-02 | Specification before code, generated models only | N/A | Tooling, no service code or model |
| P-03 | Never edit generated code | N/A | No generated file is touched |
| P-04 | Contracts evolve compatibly | N/A | No contract |
| P-05 | Every state change is recorded in the event log | N/A | No application behaviour |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No application behaviour; ticket stages are unchanged |
| P-11 | Layering and conventions | PASS | The change is in `specs/tools/spec.mjs` and its test file, in their style |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No service error; the exit codes of the CLI are as designed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were written first and seen failing, also for the review findings |
| P-15 | Observability | N/A | No service |
| P-16 | Security | N/A | No secret and no access rule |
| P-17 | Simplicity and dependencies | PASS | Node built-ins only |
| P-18 | Modules build standalone | PASS | No module build changed |
| P-19 | Documentation follows behaviour | PASS | `specs/README.md`, its copies in the siblings and `oms-knowledge-base/log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 0 |
| security-review | yes | 0 |
| acceptance-review | yes | 3 |

The security review was asked for because `SecurityConfig.java` is changed in the same working tree by SPEC-0168. It covered this ticket's
files only; that change is reviewed with its own ticket. The code review and the security review found nothing.

The acceptance review's first verdict was NOT MET, for the test of AC-4. After the fixes, which changed tests only, the second round's verdict: MET.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | acceptance-review | The test of AC-4 passed also when failed executions counted: with its numbers the median was 40 either way | fixed | Other numbers; the test now fails against an engine that uses failures |
| F-2 | acceptance-review | No test checked that the recorded seconds are the measured ones | fixed | New test with a command of 1.1 seconds |
| F-3 | acceptance-review | No test noticed when the process id and random part were missing from the file name | fixed | The test of AC-2 checks the name |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 07:36 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| spec-tooling | `node --test` | 0 | 313 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 4 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 15 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 4 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 3 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 20 s |

The working tree also held uncommitted changes of SPEC-0168; the policy warnings about Gradle files and `docker-compose.yml` are theirs.

## Follow-ups

- The maintainer commits the engine and README in developer-cockpit and knowledge-server.

## Verdict

Verdict: GOAL MET
