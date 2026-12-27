# Verification — SPEC-0167: Ignore .autopilot.json when installing the engine

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A target without a .gitignore gets the three lines | "install ignores the engine's local files" (evidence/spec-tooling-1.log) | PASS |
| AC-2 | Earlier content is unchanged, the lines follow | "install keeps what .gitignore holds" (evidence/spec-tooling-1.log) | PASS |
| AC-3 | Only the missing line is added | "install adds only the missing ignore line" (evidence/spec-tooling-1.log) | PASS |
| AC-4 | A second install changes nothing | "a second install leaves .gitignore alone" (evidence/spec-tooling-1.log) | PASS |
| AC-5 | --check names a missing line and writes nothing | "install --check names a missing ignore line" (evidence/spec-tooling-1.log) | PASS |
| AC-6 | --check passes with the lines there | "install --check reports drift" (evidence/spec-tooling-1.log) | PASS |
| AC-7 | A commented or negated line does not count | "a commented or negated ignore line does not count" (evidence/spec-tooling-1.log) | PASS |
| AC-8 | Both siblings have the lines | "developer-cockpit install is current and its config is valid"; "knowledge-server install is current and its config is valid" (evidence/spec-tooling-1.log) | PASS |

## Goal Assessment

The Goal offers two ways: `spec install` adds the line, or `--check` reports its absence. Both are there, for
`.autopilot.json` and, as the approved proposal decided, for the progress file and the run logs too.

AC-8 also asks that the siblings' earlier lines are unchanged: `git diff --numstat -- .gitignore` gives `1 0` in both, the added
line is `specs/*/*/evidence/*.log`.

Left out on purpose: a run log that was committed before stays tracked. knowledge-server has 25 of them.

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
| P-19 | Documentation follows behaviour | PASS | `specs/README.md`, its copies in the siblings and the CLI help |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 1 |
| security-review | n/a — no security-relevant path is changed | 0 |
| acceptance-review | yes | 2 |

The acceptance review's verdict: MET. The fixes after it are small and covered by tests, so it was not repeated.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A `.gitignore` that is a symbolic link was written through and passed the check, although git does not read it | fixed | Refused before anything is written, with and without `--check`; tested with a link, a broken link and a folder |
| F-2 | acceptance-review | The CLI help and a README comment did not name the ignore lines | fixed | Both entries of the help and the comment; tested |
| F-3 | acceptance-review | The test of `--check` compared only `.gitignore` | fixed | It compares content and time of every file of the target |

## Automated Evidence

`evidence/last-run.json`: 2026-12-26 18:56 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| spec-tooling | `node --test` | 0 | 532 s |

## Follow-ups

- The maintainer commits the engine, README and `.gitignore` in developer-cockpit and knowledge-server.
- In knowledge-server, `git rm --cached 'specs/*/*/evidence/*.log'` ends the tracking of the committed run logs.

## Verdict

Verdict: GOAL MET
