# Verification — SPEC-0156: Review the diff before the full verify run

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests ran and passed in the latest `spec verify` (evidence/spec-tooling-1.log). They are in
`specs/tools/reviews.test.mjs`, those of AC-10 in `spec.test.mjs`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Missing section or leftover marker fails and names it | `the verify gate requires the Reviews section` | PASS |
| AC-2 | A finding without a resolution fails | `a finding needs a resolution`; `a finding may contain an escaped pipe` | PASS |
| AC-3 | A rejection needs a reason | `a rejected finding needs a reason` | PASS |
| AC-4 | Reviews that found nothing pass | `reviews that found nothing pass` | PASS |
| AC-5 | A security-relevant path requires the security review | `a security-relevant path requires the security review`; `an unreadable base is a gate error, not a crash`; `every security-relevant path of this repository matches a file` | PASS |
| AC-6 | Review steps are accepted before any run and shown | `review steps are accepted before any verify run`; `a review step can follow an interrupted run` | PASS |
| AC-7 | The progress line counts seven steps | `the progress line counts seven steps` | PASS |
| AC-8 | `spec ci` accepts a ticket that passed before | `spec ci accepts a done ticket in the old form` | PASS |
| AC-9 | Without configured paths the review is never required | `without configured paths the security review is never required` | PASS |
| AC-10 | No drift in the sibling repositories | `developer-cockpit install is current and its config is valid`; `knowledge-server install is current and its config is valid` | PASS |

For AC-10, `spec install <repo> --check` also reported no drift for both repositories before the run.

## Goal Assessment

The goal is met: the code review and, where a security-relevant path is touched, the security review
stand next to the acceptance review; each finding is recorded with its resolution; the gate checks the
record; and the full run comes after the reviews. This ticket was verified in that order: seventeen findings,
none of which cost a run of its own. The full run did run twice: the first failed because two edits to the engine
had not been applied yet.

Deviations from the design (notes of `tasks.md`):

- `spec advance` has no `--base` option; only the read-only `spec gate` has it.
- More security-relevant paths than the design's four.
- A base that cannot be read, and both names of a moved file, count as security-relevant.

Limits: the gate checks what is written, not that a review ran, and a change already committed on `main` is
not seen by the path check. Both are stated in `specs/README.md`.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No contract or generated model |
| P-03 | Never edit generated code | N/A | No generated code |
| P-04 | Contracts evolve compatibly | N/A | No contract; `status --json` only gains values |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database change |
| P-08 | Concurrency and idempotency are explicit | PASS | A second round or an interrupted run leaves a consistent progress file (tests) |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order transition |
| P-11 | Layering and conventions | PASS | The checks sit with the other gate checks; the setting is in `config.json` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | PASS | Gate errors name file, finding and path; an unreadable base is an error, not a crash |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a passing test, written and seen failing before its code |
| P-15 | Observability | PASS | `spec status` shows the review steps |
| P-16 | Security | PASS | The security review becomes mandatory for security-relevant paths; `advance` cannot be pointed at another base |
| P-17 | Simplicity and dependencies | PASS | No dependency; one function for the record, one for the paths |
| P-18 | Modules build standalone | PASS | No module build touched |
| P-19 | Documentation follows behaviour | PASS | README, both guides, skills, templates, the delivery page and `log.md` updated; documentation checks pass |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (level medium) | 6 |
| security-review | n/a — no security-relevant path is changed | 0 |
| acceptance-review | yes (two rounds) | 11 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | `securityPaths` left out the filter chain, the admin and redrive controllers and the streaming service's security | fixed | Paths added; `every security-relevant path of this repository matches a file` |
| F-2 | code-review | On `main`, a change that is already committed is invisible to the path check (also found by the acceptance review) | rejected | Same limit as the policy check, whose diff the design uses; tickets are committed after they are done (CLAUDE.md). Stated in the README |
| F-3 | code-review | After an interrupted run no review step could be announced | fixed | `a review step can follow an interrupted run` |
| F-4 | code-review | An escaped pipe in a finding shifted its columns | fixed | `a finding may contain an escaped pipe` |
| F-5 | code-review | The reviews can miss new, untracked files | fixed | The skill tells the author to name them |
| F-6 | code-review | Code written after a reopen could reach done without a review | fixed | The skill asks for all three reviews again after a reopen for a change of the approach. The gate does not check it: the proposal leaves a second round to the author |
| F-7 | acceptance-review | With a security path changed and no security review row, the gate did not name the path | fixed | AC-5 test extended |
| F-8 | acceptance-review | A leftover fill marker was reported without its section | fixed | AC-1 test extended |
| F-9 | acceptance-review | Rows with a malformed or duplicate id, duplicate review rows and `yes, still to do` passed | fixed | AC-1 and AC-2 tests extended |
| F-10 | acceptance-review | After a review step, the steps after the run were accepted without a finished run | fixed | `a review step can follow an interrupted run` |
| F-11 | acceptance-review | The skill named two routes after a failed run with different costs | fixed | Default is a fix at the verify stage |
| F-12 | acceptance-review | The process guide still listed only the independent review | fixed | Section 4.1 updated |
| F-13 | acceptance-review | `RestPrincipal` and `CommandListener` were not security-relevant paths | fixed | Added |
| F-14 | acceptance-review | SPEC-0159 relies on `spec advance --base`, which does not exist | rejected | Not part of this ticket; logged on SPEC-0159 |
| F-15 | acceptance-review | Second round: a row named like another review was ignored | fixed | AC-2 test extended |
| F-16 | acceptance-review | Second round: findings written as a bullet, a heading or in a second section went unseen | fixed | AC-2 test extended. A row without any id or pipe is still seen only through the count |
| F-17 | acceptance-review | Second round: a remark such as `yes (not yet)` passes | rejected | The gate checks the record, not that a review ran; the proposal puts that out of scope |

The first round of the acceptance review ended NOT MET, the second MET. The fixes after the second
round (the last three rows) were not reviewed again.

## Automated Evidence

`evidence/last-run.json`, 2026-12-26T09:50Z: PASS. One policy warning about `docker-compose.yml`, which is not
part of this ticket.

| Module | Command | Exit | Tests |
|---|---|---|---|
| spec-tooling | `node --test` | 0 | 144 pass, 0 fail, 0 skipped |
| oms-knowledge-base | five documentation checks | 0 | reused from 09:45Z, unchanged |

## Follow-ups

- SPEC-0159's design uses `spec advance --base origin/main`; settle it when that ticket is picked up.
- The refreshed engine in developer-cockpit and knowledge-server is not committed there; the maintainer does that.

## Verdict

Verdict: GOAL MET
