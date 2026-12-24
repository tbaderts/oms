# Verification — SPEC-0166: Keep double-dash words in free-text notes

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests are in `specs/tools/spec.test.mjs`; the log is `evidence/spec-tooling-1.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A note keeps a `--word` and what follows | `a note keeps a --word and the words after it` (ok 109) | PASS |
| AC-2 | A note may start or end with a `--word` | `a note may start or end with a --word` (ok 110) | PASS |
| AC-3 | A block reason keeps its `--words` | `a block reason keeps its --words` (ok 111) | PASS |
| AC-4 | `request-changes` keeps `--words` and reads `--by` | `request-changes keeps --words and reads --by` (ok 112) | PASS |
| AC-5 | Without `--by` the requester is the git user | `request-changes without --by keeps --words` (ok 113) | PASS |
| AC-6 | `reopen`, `withdraw` and `step` keep `--words` | `reopen, withdraw and step keep --words` (ok 114) | PASS |
| AC-7 | `set title` keeps `--words` | `set title keeps --words` (ok 115) | PASS |
| AC-8 | A note without text fails with its usage | `a note without text still fails with its usage` (ok 116) | PASS |
| AC-9 | Other commands read options as before | `commands without free text read their options as before` (ok 117) | PASS |
| AC-10 | Both siblings have the current engine | `developer-cockpit install is current and its config is valid`, `knowledge-server install is current and its config is valid` (ok 21, 22); `spec install <repo> --check` exits 0 for both | PASS |

## Goal Assessment

The goal is met. `request-changes`, `block` and `note` store unquoted text with its `--words` as
written, and so do `reopen`, `withdraw`, `step` and `set`, which had the same defect.

One gap remains on purpose: an unquoted `--by` in the feedback of `request-changes` is still read as
the option, so `keep the --by option here` loses two words. The approved proposal accepts this
(second open question); quoting the feedback avoids it, and `HELP` and the README name the exception.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OMS contract |
| P-02 | Specification before code, generated models only | N/A | No API or model |
| P-03 | Never edit generated code | N/A | No generated code |
| P-04 | Contracts evolve compatibly | PASS | Calls that worked store the same or more text |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database |
| P-08 | Concurrency and idempotency are explicit | N/A | Argument parsing only |
| P-09 | Commands and queries stay separate | N/A | No OMS API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order transition |
| P-11 | Layering and conventions | PASS | One table and one parameter on `parseArgs`; the commands are unchanged |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No OMS error path |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test; AC-10 uses the existing install tests |
| P-15 | Observability | N/A | No service code |
| P-16 | Security | PASS | Line breaks in a text are still replaced, so it cannot add front-matter lines |
| P-17 | Simplicity and dependencies | PASS | No dependency |
| P-18 | Modules build standalone | PASS | `node --test` in `specs/tools`; siblings carry the same engine |
| P-19 | Documentation follows behaviour | PASS | `HELP` and `specs/README.md`; no knowledge base page covers this |

## Independent Review

spec-reviewer, one round, 2026-12-24: **MET**, every AC proven, no policy failure, two minor findings.

1. *An unquoted `--by` inside feedback still loses text.* Accepted, not changed: it is the approved
   behaviour, recorded under Goal Assessment.
2. *The `HELP` line is longer than the one in design.md.* Accepted: the delivered line also names the
   `--by` exception, which is more accurate.

The reviewer also noted that T-1's claim that the tests failed before the change has no recorded
evidence. The removed code in the diff does swallow these words.

## Automated Evidence

`evidence/last-run.json`, run on 2026-12-24 (11:45 UTC), result pass:

- Policy check: no errors, no warnings.
- `[spec-tooling] node --test`: exit 0 after 316 s; 117 tests, 117 passed, none skipped.

The change itself is committed in `5174520`, so the policy check's diff against `main` no longer
contains it. The run of 2026-12-20, made before that commit, had no policy errors either.

## Follow-ups

<!-- Optional: work discovered but out of scope, filed as new tickets. -->

## Verdict

Verdict: GOAL MET
