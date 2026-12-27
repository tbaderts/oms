# Verification — SPEC-0122: Add an MIT license to the repository

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | LICENSE is the MIT text with the holder line | `repo.test.mjs#the repository is MIT licensed` (`mitDifference` = 0, no LICENSE finding), in `npm --prefix ../tools/docs-check test` in evidence/last-run.json | PASS |
| AC-2 | README has `## License` linking LICENSE; docs-check exits 0 | `repo.test.mjs#the repository is MIT licensed` and `#the repository passes docs-check`; `node ../tools/docs-check/docs-check.mjs --root ..` exit 0 in last-run.json | PASS |
| AC-3 | Every tracked package.json declares MIT | `repo.test.mjs#every package.json declares MIT`: all five files from `git ls-files` are covered by `license.packages` and parse with `license: "MIT"` (the test fixtures excluded) and an unmatched glob is reported | PASS |
| AC-4 | Fixture defects are reported | `docs-check.test.mjs#licence: missing, altered, unlinked or undeclared`: no file, an altered line (line 5), a CRLF copy passes, an unlinked section (`SECTIONS`), a missing, other or unparseable package licence (`LICENSE` naming the file); the CLI exits 1 | PASS |
| AC-5 | Non-MIT spdx is a configuration error | `docs-check.test.mjs#licence: only MIT is supported`: `Apache-2.0` gives exit 2, and stderr names `license.spdx` | PASS |

## Goal Assessment

The goal asks for licensing information in oms, knowledge-server and developer-cockpit under a permissive licence such as MIT. For oms it is met:
- an MIT `LICENSE` that GitHub detects (the SPDX text);
- a README License section, linked from the header navigation;
- `"license": "MIT"` in every package.json;
- a docs-check rule that keeps all three in place in `spec verify` and CI.

knowledge-server and developer-cockpit were licensed by their own tickets, KS-0006 and DC-0005, with the same holder line and README wording, so all three repositories now match. Left out on purpose: per-file headers, a third-party NOTICE, and licence metadata in the Gradle builds and images.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contracts |
| P-02 | Specification before code, generated models only | PASS | Proposal and design came first; no models |
| P-03 | Never edit generated code | PASS | No generated files changed |
| P-04 | Contracts evolve compatibly | N/A | No contracts |
| P-05 | Every state change is recorded in the event log | N/A | No domain state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | A read-only check |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state |
| P-11 | Layering and conventions | PASS | Same structure as the existing rules and the KS-0006 port |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | CLI exit codes follow the existing 0/1/2 convention |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Both test files were red first (11/13 and 4/6). All 23 docs-check tests pass, including the review additions |
| P-15 | Observability | N/A | Tooling and files only |
| P-16 | Security | PASS | No secrets or network access |
| P-17 | Simplicity and dependencies | PASS | No dependency or build change. The P-17 warnings in the policy check are build files from SPEC-0119/0120 |
| P-18 | Modules build standalone | PASS | mission-control and oms-ui verify (typecheck, tests, Gradle check) pass with the license field |
| P-19 | Documentation follows behaviour | PASS | README License section, docs-check README rules table, log.md |

## Independent Review

The spec-reviewer's first verdict was **NOT MET**, because of one blocking finding. It is fixed, along with the minor ones:

1. **[blocking] The AC-3 test would have failed once committed. Fixed.** A git pathspec `*/package.json` matches at any depth, so the committed fixture `tools/docs-check/test/fixtures/valid/pkg/package.json` would join the tracked list. It matches no `license.packages` glob, so the test would fail.
   - `repo.test.mjs#every package.json declares MIT` now leaves out `/test/fixtures/` paths.
   - The new fixture files are marked intent-to-add (`git add -N`), so the re-run treated them as tracked. It passes.
2. **[minor] Only one lockfile got the `license` field. Fixed for consistency.** The oms-ui install had added it to that lockfile's root entry. npm writes it there on every install, so all five `package-lock.json` root entries now carry it, rather than reverting a line npm would put back. The design records the decision.
3. **[minor] A `license.packages` glob that matches nothing passed silently. Fixed.** It is now a `LICENSE` finding, with a fixture test ("gone/package.json matches no file"). Writing that test also showed that the fixture config listed a root `package.json` the fixture doesn't have, so the fixture config was corrected.
4. **[minor] The missing-`copyright` configuration error had no test. Fixed:** `licence: only MIT is supported` now also asserts exit 2 for it.
5. **[minor] verification.md was unfilled.** Expected before the review; it is now complete.

The reviewer confirmed that the port of KS-0006 is faithful, and that oms's `LICENSE` matches knowledge-server's and developer-cockpit's after CRLF normalisation.

## Automated Evidence

evidence/last-run.json, run 2026-12-11T14:26:03Z, result **pass**:

| Module | Command | Exit |
|---|---|---|
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 |
| mission-control | `npm run typecheck` | 0 |
| mission-control | `npm test` | 0 |
| oms-ui | `npm test` | 0 |
| oms-ui | `..\\gradlew.bat -p .. check` | 0 |

Policy check: no errors. The only warnings are P-17 on build files that SPEC-0119/0120 changed, which are not part of this ticket.

## Follow-ups

<!-- Optional: work discovered but out of scope, filed as new tickets. -->

## Verdict

Verdict: GOAL MET
