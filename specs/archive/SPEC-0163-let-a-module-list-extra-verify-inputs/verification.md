# Verification — SPEC-0163: Let a module list extra verify inputs

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests are in `specs/tools/spec.test.mjs`; the log is `evidence/spec-tooling-1.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | An input change re-runs its module | `an input change re-runs its module` (ok 118) | PASS |
| AC-2 | Other modules stay reused | `an input change leaves other modules reused` (ok 119) | PASS |
| AC-3 | The gate and `status --json` name the stale module | `an input change makes the evidence stale` (ok 120) | PASS |
| AC-4 | Folder input: changed, added, deleted; not ignored | `a folder input counts changes, additions and deletions, not ignored files` (ok 121) | PASS |
| AC-5 | Reused across a commit and CRLF | `unchanged inputs are reused across commits and line endings` (ok 122) | PASS |
| AC-6 | Older evidence stays valid without inputs | `evidence from before inputs is still valid without inputs` (ok 123) | PASS |
| AC-7 | A missing input is no error, counts once it appears | `a missing input is no error and counts once it appears` (ok 124) | PASS |
| AC-8 | Unusable entries fail before any command | `an unusable input fails before any command` (ok 125) | PASS |
| AC-9 | Ticket folders stay outside | `ticket folders stay outside an input` (ok 126) | PASS |
| AC-10 | This repository declares its inputs | `this repository declares the inputs of spec-tooling and oms-knowledge-base` (ok 127) pins both lists; the reviewer changed one file per input in a clone and saw the right module go stale | PASS |
| AC-11 | Both siblings have the engine | `developer-cockpit has the inputs-aware engine`, `knowledge-server has the inputs-aware engine` (ok 129, 130) | PASS |

## Goal Assessment

The goal is met. A module can list `inputs` in `specs/config.json`, and a change to one re-runs the
module and makes its evidence stale. The goal's own example, `specs/config.json` for spec-tooling,
is declared.

Left out on purpose: the scans that docs-check and check-kb-refs make over the whole repository,
sibling checkouts and the environment. `--all` stays the answer for those, and the README says so.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | Spec engine only; no OMS service, contract or database code |
| P-02 | Specification before code, generated models only | N/A | Spec engine only; no OMS service, contract or database code |
| P-03 | Never edit generated code | N/A | Spec engine only; no OMS service, contract or database code |
| P-04 | Contracts evolve compatibly | PASS | `inputs` is optional; modules without it hash as before (AC-6) |
| P-05 | Every state change is recorded in the event log | N/A | Spec engine only; no OMS service, contract or database code |
| P-06 | Kafka only through the transactional outbox | N/A | Spec engine only; no OMS service, contract or database code |
| P-07 | Schema changes through new Liquibase changesets | N/A | Spec engine only; no OMS service, contract or database code |
| P-08 | Concurrency and idempotency are explicit | PASS | Fingerprints stay content hashes (AC-5) |
| P-09 | Commands and queries stay separate | N/A | Spec engine only; no OMS service, contract or database code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | Spec engine only; no OMS service, contract or database code |
| P-11 | Layering and conventions | PASS | Three helpers next to `moduleFolders`; errors through `fail()` |
| P-12 | Jackson 3 only | N/A | Spec engine only; no OMS service, contract or database code |
| P-13 | Errors and validation follow the framework specs | N/A | Spec engine only; no OMS service, contract or database code |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | One test per AC, seen failing before the change; AC-5 and AC-6 guard unchanged behaviour |
| P-15 | Observability | N/A | Spec engine only; no OMS service, contract or database code |
| P-16 | Security | PASS | Paths outside the repository are refused; git gets `:(literal)` arguments, no shell |
| P-17 | Simplicity and dependencies | PASS | No dependency; one config key |
| P-18 | Modules build standalone | PASS | Siblings carry the same engine; the key is optional |
| P-19 | Documentation follows behaviour | PASS | `specs/README.md`; no knowledge base page describes fingerprints. `openwiki/` was restored, not edited |

## Independent Review

spec-reviewer, two rounds, 2026-12-24. Final verdict: **MET**.

Round 1:
1. *[major] The verify run in progress used Node 18 and could not pass.* Fixed: stopped and re-run on
   Node 22.24, after `npm ci` in `tools/okf-check` and `tools/docs-check`.
2. *[major] oms-knowledge-base's inputs missed files its commands read.* Fixed: seven inputs added.
3. *[major] spec-tooling's inputs missed `oms-ui/frontend/src` and two files.* Fixed: added.
4. *[minor] A file with a non-ASCII name was skipped.* Fixed with `ls-files -z` and a test case.
5. *[minor] Symbolic links are not followed.* Documented in the README.
6. *[minor] The AC-10 test pinned only the minimum.* Fixed: it pins both lists.

Round 2 confirmed all six and found two minor points:
1. *The design's Approach still showed the first lists.* Fixed: it points to D5 and D7.
2. *The README's description of what is undeclared omits `LICENSE` and the `package.json` files.*
   Not changed here; see Follow-ups.

## Automated Evidence

`evidence/last-run.json`, run on 2026-12-24 (11:58 UTC) with Node 22.24, result pass:

- Policy check: no errors. 45 warnings, all R11 on `openwiki/` (see below).
- `[spec-tooling] node --test`: exit 0, 140 s; 130 tests passed, none skipped.
- `[oms-knowledge-base]`: all five commands exit 0; okf-check tests 66 of 66, docs-check tests 34 of 34.

The run depends on a change that is not part of this ticket: `openwiki/` was restored to its state
before commit `5174520`, at the maintainer's request, because that commit held an interrupted
OpenWiki run with links to pages that do not exist. Commit the restore with or before this ticket.

## Follow-ups

- README, "Re-running a verification": name `LICENSE` and the `package.json` files among what
  docs-check reads without being declared, or declare `LICENSE`.
- Run the interrupted OpenWiki update again.

## Verdict

Verdict: GOAL MET
