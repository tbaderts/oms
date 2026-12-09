# Verification — SPEC-0115: Update deprecated CI actions and vitest config

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Static check of the action versions in both workflows; a reverted @v4 fails naming file and action | `specs/tools/ci-workflow.test.mjs` "build and spec-gates pin the current action majors (SPEC-0115 AC-1)" and "an old action pin is reported (SPEC-0115 AC-1)" (evidence/spec-tooling-1.log, ok 8 and ok 9, 31 pass / 0 fail). The negative test reverts every required action present in each of the two workflows to @v4. | PASS |
| AC-2 | Push run of `build` succeeds, the same 11 module jobs pass | Push run 48281606768 on c59d691: `success`, 11 module jobs `success`, integration `skipped` (evidence/ci-push-run.json) | PASS |
| AC-3 | No Node 20 or deprecation annotation on the push run | evidence/ci-push-annotations.txt: 0 annotations on all 12 jobs. Positive control: pre-change push run 48086523921 on a2ec60f has 18 matching "Node.js 20 is deprecated" warnings (evidence/ci-before-annotations.txt) | PASS |
| AC-4 | Manual run: integration job succeeds with no such annotation | workflow_dispatch run 48292898893 on c59d691: `oms-core integration tests` `success`, all 12 jobs `success`, 0 annotations (evidence/ci-dispatch-run.json, evidence/ci-dispatch-annotations.txt) | PASS |
| AC-5 | spec-gates on a pull request, or the static fallback | No pull request has ever run in the repository (evidence/ci-spec-gates.txt: 0 `pull_request` runs), so this uses the fallback the AC allows: AC-1's static check of `spec-gates.yml`, including its reverted-@v4 cases | PASS |
| AC-6 | Same test files, test/ui in jsdom, the rest in node | evidence/compare-vitest-lists.cjs over evidence/vitest-list-before.json and vitest-list-after.json exits 0: the same 13 files, 3 in project `ui` (jsdom) and 10 in `node` | PASS |
| AC-7 | typecheck and test pass with the same counts and no deprecation warning | evidence/mission-control-1.log (typecheck exit 0) and mission-control-2.log (12 files / 41 tests, then 1 file / 3 tests, the same as evidence/npm-test-before.txt); 0 `deprecat` or `environmentMatchGlobs` matches, while npm-test-before.txt has the deprecation warning twice | PASS |


## Goal Assessment

The Goal is to remove the deprecation warnings from the `build` workflow (actions on Node 20) and from mission-control's vitest config (`environmentMatchGlobs`). Both the push run and the manual run on c59d691 have zero annotations. The last run before the change had 18 Node 20 warnings, so the check does detect them. vitest no longer prints its warning and runs the same tests.

Gaps, stated openly:
- `upload-artifact@v7` only runs on failure, so neither green run exercised it. It is covered by the static check only.
- The `node` vitest project lists its folders (`test/server`, `test/repo`) instead of "everything except `test/ui`". A project-level exclude overrides the `--exclude` that `npm test` uses to run LoadGenerator separately. As a result, a new top-level test folder must be added to a project list or it won't run. This is recorded in design.md, in a config comment and in `delivery/ci-cd.md`.
- `.github/workflows/openwiki-update.yml` still pins checkout@v4 and setup-node@v4, so OpenWiki runs keep their Node 20 warnings. It was out of scope by the proposal's resolved open question and is listed under Follow-ups.

None of these is material to the Goal.


## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-02 | Specification before code, generated models only | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-03 | Never edit generated code | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-04 | Contracts evolve compatibly | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-05 | Every state change is recorded in the event log | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-06 | Kafka only through the transactional outbox | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-07 | Schema changes through new Liquibase changesets | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-08 | Concurrency and idempotency are explicit | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-09 | Commands and queries stay separate | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-11 | Layering and conventions | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-12 | Jackson 3 only | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-13 | Errors and validation follow the framework specs | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The static check was written first and failed against @v4. Each AC has an automated test or a saved GitHub API record. |
| P-15 | Observability | N/A | N/A: CI configuration and test tooling only; no runtime, contract or data change |
| P-16 | Security | PASS | `permissions` is unchanged; only first-party and gradle actions moved to their new major tags. |
| P-17 | Simplicity and dependencies | PASS | Only version bumps and a config migration; no new dependency. |
| P-18 | Modules build standalone | PASS | Every module job passed on its own in both GitHub runs. |
| P-19 | Documentation follows behaviour | PASS | `delivery/ci-cd.md` describes the version check and the two vitest projects; okf-check reports 0 errors. |

## Independent Review

spec-reviewer verdict: MET, with no blocking or major findings.

1. Minor: the reverted-pin test covered only 2 actions in build.yml. **Fixed:** it now reverts every required action present in each of the two workflows, and asserts there are more cases than actions. verify re-ran.
2. Minor: the CI evidence named in the plan was not saved. **Fixed:** saved the run, job and annotation records as `evidence/ci-*.json` and `ci-*.txt`.
3. Minor: there was no comparison run showing the annotation check can detect the warnings, and upload-artifact is not exercised. **Fixed:** `ci-before-annotations.txt` (18 matches on a2ec60f). The upload-artifact gap is stated in the Goal Assessment.
4. Process: `verification.md` was still the template. Resolved by this document.
5. Minor: `ci-cd.md` said "below the major". **Fixed:** it now says "at any ref other than the major it expects", which matches `pinViolations`.
6. Accepted trade-off: the node project lists its folders. This is recorded in design.md and the KB, and is listed under Follow-ups.

Also found: the pre-change run on a2ec60f failed its `oms-knowledge-base` job, because of the ADR-007 link broken by the archive commit. a61f849 fixed it, and the runs on c59d691 are green.


## Automated Evidence

`spec verify SPEC-0115` at 2026-12-09T12:32:14Z, result pass, fingerprint 8d288c032b4f2155. The run covered three modules:

- spec-tooling: `node --test` exit 0, 31 pass (evidence/spec-tooling-1.log).
- mission-control: `npm run typecheck` exit 0 (mission-control-1.log) and `npm test` exit 0 (mission-control-2.log).
- oms-knowledge-base: okf-check reports 0 errors. This run includes SPEC-0116's uncommitted `infrastructure/observability.md` edit, which is part of this module; the earlier run at 11:50:22Z (848df831d82984fe) passed without it.

Policy check: PASS. Evidence from GitHub, read through the REST API on 2026-12-09: the push run 48281606768, the manual run 48292898893 and the pre-change run 48086523921 (`evidence/ci-*`).


## Follow-ups

- `openwiki-update.yml` still pins checkout@v4 and setup-node@v4, so it keeps its Node 20 warnings.
- Optional: a check that every `mission-control/test/**/*.test.*` file belongs to a vitest project.


## Verdict

Verdict: GOAL MET
