# Verification — SPEC-0195: Resolve the open CodeQL findings

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A script between CDATA sections is reported | docs-check.test.mjs "an SVG cannot hide content between CDATA sections" (evidence/oms-knowledge-base-5.log); failed before the fix | PASS |
| AC-2 | SVG checks end within 2 s | docs-check.test.mjs "svg checks are fast on repeated markup", "dark-mode styles are found as before" (evidence/oms-knowledge-base-5.log); 22 s before the fix | PASS |
| AC-3 | okf-check ends within 2 s and adds the entry | fix-indexes.test.mjs "a link with a very long fragment" (evidence/oms-knowledge-base-2.log) | PASS |
| AC-4 | Scoring ends within 2 s with an equal score | reviewer-eval.test.mjs "lines of # or * do not slow the scoring", "a section heading is read with every mix of # and *" (evidence/spec-tooling-1.log); the first failed before the fix | PASS |
| AC-5 | Same output on the repository, existing tests pass | docs-check and okf-check, old and new, on a copy of the last commit: outputs byte-identical; all tests of the tools pass (evidence/oms-knowledge-base-2.log, -5.log, spec-tooling-1.log, -3.log) | PASS |
| AC-6 | spec-gates token reads only; a workflow without permissions fails a test | ci-workflow.test.mjs "every workflow limits its token", "a workflow without permissions is reported" (evidence/spec-tooling-1.log) | PASS |
| AC-7 | A cookie is no login in oms-core | `SecurityConfigWebTest#aCookieIsNoLogin` (evidence/oms-core-1.log; report: 4 tests, 0 failed, 0 skipped) | PASS |
| AC-8 | The streaming service's HTTP endpoints only read | `HttpEndpointsReadOnlyTest#everyHttpEndpointOnlyReads`, `#aPostIsRefused` (evidence/oms-streaming-service-1.log; report: 2 tests, 0 failed, 0 skipped) | PASS |
| AC-9 | 7 alerts dismissed with a reason | `gh api …/code-scanning/alerts` on 2026-12-31: 6, 7, 9 to 13 `dismissed`, each with a comment | PASS |

## Goal Assessment

All 13 alerts were assessed one by one in the code. The 7 that are no real problem are dismissed on GitHub with
a written reason. The other 6 are fixed; GitHub closes them only when CodeQL has analysed the pushed commit. That
is checked after the push, and an alert that stays open gets a follow-up commit in this ticket.

Two points differ from the approved proposal:
- **docs-check is stricter than "on every other input stay the same".** It also refuses a DOCTYPE with an internal
  subset, reports elements written with a namespace prefix, such as `<s:script>`, and no longer lets content
  hide between attribute values. The code review showed that a script could hide there. Every SVG of the
  repository still passes.
- **After the push:** CI passed for `136747c0` and GitHub closed alerts 1 to 5 and 8. CodeQL then reported alert
  14 for an older line of docs-check, which reads the attributes of a tag. It cannot be slow, because only
  complete attributes reach it; the pattern was tightened in a follow-up commit all the same.
- **Alert 4 could not be reached by real input** (design.md, Alternatives & Decisions). It is fixed all the same.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No contract touched |
| P-03 | Never edit generated code | PASS | No generated file edited |
| P-04 | Contracts evolve compatibly | N/A | No contract touched |
| P-05 | Every state change is recorded in the event log | N/A | No state change touched |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging touched |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No concurrent code touched |
| P-09 | Commands and queries stay separate | N/A | No endpoint added or changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition touched |
| P-11 | Layering and conventions | PASS | Tests follow the existing examples named in the design |
| P-12 | Jackson 3 only | N/A | No JSON binding added |
| P-13 | Errors and validation follow the framework specs | PASS | Unchanged; AC-7 asserts the existing 401 answer |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests for AC-1, 2, 4 and 6 failed before the fix. AC-3, 7 and 8 hold existing behaviour (design.md says why) |
| P-15 | Observability | N/A | No new flow |
| P-16 | Security | PASS | Workflow token limited to reading; no secret added; reasons for running without CSRF protection are tested |
| P-17 | Simplicity and dependencies | PASS | No dependency; small local functions |
| P-18 | Modules build standalone | PASS | `./gradlew check` passed in both Java modules |
| P-19 | Documentation follows behaviour | PASS | `delivery/ci-cd.md` and the docs-check README updated |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes (two rounds) | 10 |
| security-review | yes | 0 |
| acceptance-review | yes | 3 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A lower-case `<![cdata[` was removed as CDATA and could hide a script; introduced by this ticket | fixed | CDATA matches in upper case only; sample added to the AC-1 test |
| F-2 | code-review | `<s:script>` with a namespace prefix was not seen as a script (older) | fixed | Element names count without their prefix; sample in the "svg rules" test |
| F-3 | code-review | A comment start inside an attribute value could hide a script (older) | fixed | The scan skips quoted attribute values; samples in the AC-1 test |
| F-4 | code-review | The workflow test accepted `permissions: write-all` | fixed | `write-all` counts as no limit; case added to the second AC-6 test |
| F-5 | code-review | `aCookieIsNoLogin` did not prove that a session or remembered basic credentials are no login | fixed | The test also sends a session that holds a login, and a Basic header; both get 401 |
| F-6 | code-review | Second round: a valid DOCTYPE with a comment inside was reported as not well-formed; introduced by this ticket | fixed | A DOCTYPE with an internal subset is refused with a message of its own (design.md, Alternatives & Decisions) |
| F-7 | code-review | Second round: a DOCTYPE with an internal subset could hide an event handler (older) | fixed | The same rule; case in the AC-1 test |
| F-8 | code-review | Second round: a link is not checked when the xlink namespace has another prefix (older) | rejected | Out of scope: which links the SVG rule covers is not what CodeQL reports. See Follow-ups |
| F-9 | code-review | Second round: a link target set by `<set>` or `<animate>` is not checked (older) | rejected | Out of scope, as F-8. See Follow-ups |
| F-10 | code-review | Second round: an `xml-stylesheet` instruction may load an external file (older) | rejected | Out of scope, as F-8. See Follow-ups |
| F-11 | acceptance-review | The docs-check README does not name the DOCTYPE rule | fixed | Added to the `SVG-RULES` row, with the rule on prefixes |
| F-12 | acceptance-review | design.md names the new function `withoutMarkup`, the code `elementsAndText` | fixed | Name corrected |
| F-13 | acceptance-review | docs-check now refuses more than the proposal's "on every other input stay the same" allows | fixed | Stated under Goal Assessment |

## Automated Evidence

`spec verify` on 2026-12-31: pass, policy check without errors or warnings.

| Module | Commands | Result |
|---|---|---|
| oms-core | `./gradlew check` | pass: 1509 unit tests and 736 integration tests, none failed, 5 skipped |
| oms-streaming-service | `./gradlew check` | 0 |
| oms-knowledge-base | okf-check and its tests, check-kb-refs, docs-check and its tests | all 0 |
| spec-tooling | `node --test`, the hook check, the ci-status tests | all 0 |

- **Shared checkout.** The runs also tested the uncommitted work of SPEC-0190. This ticket's two Java test classes
  passed on a copy of the last commit without that work, too.
- **Earlier runs.** The first was ended by a restart of the computer, after `DeadLetterReaderTest`, a test with a
  time limit, had failed. The second failed in one spec-tooling test because of a SPEC-0190 change to
  `specs/config.json`; that session corrected its test, and the module was run again.

## Follow-ups

- docs-check's SVG rule misses three kinds of links to outside the file: an xlink attribute with another
  prefix, a target set by `<set>` or `<animate>`, and an `xml-stylesheet` instruction (F-8 to F-10). The
  risk is small, because only the repository's own SVG files are checked. Not filed yet.

## Verdict

Verdict: GOAL MET
