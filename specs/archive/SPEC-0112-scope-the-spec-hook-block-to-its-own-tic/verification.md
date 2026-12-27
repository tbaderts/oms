# Verification — SPEC-0112: Scope the spec hook block to its own ticket

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Early rule spares another ticket's module | `specs/tools/spec.test.mjs` "early rule spares other modules (SPEC-0112 AC-1)" (evidence/spec-tooling-1.log, ok 23) | PASS |
| AC-2 | Early rule still blocks the ticket's own module | `specs/tools/spec.test.mjs` "early rule still blocks the ticket's own module (SPEC-0112 AC-2)" (evidence/spec-tooling-1.log, ok 24) | PASS |
| AC-3 | All of the ticket's modules blocked at design and plan | `specs/tools/spec.test.mjs` "early rule covers every module of the ticket at design and plan (SPEC-0112 AC-3)" (evidence/spec-tooling-1.log, ok 25) | PASS |
| AC-4 | Module name and cwd folders both covered (oms-ui) | `specs/tools/spec.test.mjs` "early rule covers a module's name and cwd folders (SPEC-0112 AC-4)" (evidence/spec-tooling-1.log, ok 26) | PASS |
| AC-5 | Message names the owning ticket; unowned module passes | `specs/tools/spec.test.mjs` "the message names the ticket that owns the module (SPEC-0112 AC-5)" (evidence/spec-tooling-1.log, ok 27) | PASS |
| AC-6 | Ticket without modules blocks every early path | `specs/tools/spec.test.mjs` "an early ticket without modules blocks every early path (SPEC-0112 AC-6)" (evidence/spec-tooling-1.log, ok 28) | PASS |
| AC-7 | Block ends at plan gate; P-03, tooling and KB rules unchanged | `specs/tools/spec.test.mjs` "other rules are unchanged and the block ends at the plan gate (SPEC-0112 AC-7)" (evidence/spec-tooling-1.log, ok 29) | PASS |


## Goal Assessment

The Goal asks that one autopilot ticket's pre-plan block stop applying to every module, so parallel sessions on different tickets don't block each other. `hookPreTool` now applies the `early` rules only inside the folders (the name plus the `cwd`) of the early ticket that owns the edited path. It still applies them everywhere while an early ticket has no modules, which is the safe fallback. AC-1 and AC-5 prove that another ticket's module is no longer blocked. AC-2 to AC-4 and AC-6 prove that the ticket's own modules stay protected. AC-7 proves the other rules are unchanged.

Out of scope on purpose, as the proposal says: scoping by session, and the autopilot tooling block (`specs/tools`, `specs/policies`, …), which still applies to the whole repository. An agent could narrow its own block by declaring other modules; the proposal accepts this. No material gap.


## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | N/A: change is to Node spec tooling only |
| P-02 | Specification before code, generated models only | N/A | N/A: change is to Node spec tooling only |
| P-03 | Never edit generated code | N/A | N/A: change is to Node spec tooling only |
| P-04 | Contracts evolve compatibly | N/A | N/A: change is to Node spec tooling only |
| P-05 | Every state change is recorded in the event log | N/A | N/A: change is to Node spec tooling only |
| P-06 | Kafka only through the transactional outbox | N/A | N/A: change is to Node spec tooling only |
| P-07 | Schema changes through new Liquibase changesets | N/A | N/A: change is to Node spec tooling only |
| P-08 | Concurrency and idempotency are explicit | N/A | N/A: change is to Node spec tooling only |
| P-09 | Commands and queries stay separate | N/A | N/A: change is to Node spec tooling only |
| P-10 | State transitions go through the state machine and task pipeline | N/A | N/A: change is to Node spec tooling only |
| P-11 | Layering and conventions | PASS | `moduleFolders(m)` is shared with `fingerprint`, so the folder rule exists once; the fingerprint behaviour is unchanged (existence filter kept). |
| P-12 | Jackson 3 only | N/A | N/A: change is to Node spec tooling only |
| P-13 | Errors and validation follow the framework specs | N/A | N/A: change is to Node spec tooling only |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were written red first (the AC-1 and AC-5 tests failed before the engine change). Each AC has one named test, and all of them passed in the latest verify. |
| P-15 | Observability | N/A | N/A: change is to Node spec tooling only |
| P-16 | Security | PASS | No security surface. The hook is a guard and still fails closed: a ticket without modules blocks everything. |
| P-17 | Simplicity and dependencies | PASS | About 10 changed engine lines; no new config key or dependency. |
| P-18 | Modules build standalone | PASS | `node --test` passes 29 of 29, including the sibling install-current checks. `spec install --check` exits 0 for developer-cockpit and knowledge-server. |
| P-19 | Documentation follows behaviour | PASS | The `specs/README.md` Hooks table row and the 'New hook rule' bullet are updated. The generated OpenWiki page goes stale until the next refresh (see Follow-ups). |

## Independent Review

spec-reviewer verdict: MET. It proved all 7 ACs, including a rerun, and found no blocking or major findings.

1. Minor: the AC-7 test compared against `HEAD`'s engine, which becomes the new engine once committed. **Fixed:** the test now also pins the P-03 and tooling deny-message prefixes and the empty KB result; verify re-ran.
2. Minor: the OpenWiki page `openwiki/workflows/spec-driven-development.md` still describes the repository-wide early block. It is generated content and is fixed by the next OpenWiki refresh, so it goes under Follow-ups.
3. Minor: the refreshed engine copies in developer-cockpit and knowledge-server are uncommitted. This is intended by the design and accepted by the requester; they are committed in those repositories.
4. Process: `verification.md` was still the template while the review ran. Resolved by this document.


## Automated Evidence

`spec verify SPEC-0112` at 2026-12-09T08:11:32Z, result pass, fingerprint d2dc812d02a79790. The run covered module spec-tooling: `node --test` exit 0 after 28 s, 29 tests ok, 0 not ok (`evidence/spec-tooling-1.log`). Policy check: PASS, scope "changes since main (merge-base a2ec60f3)". The earlier run at 08:09:00Z also passed and predates the reviewer fix to the AC-7 test.


## Follow-ups

- Refresh OpenWiki so `workflows/spec-driven-development.md` describes the module-scoped early block (already on the OpenWiki refresh follow-up).


## Verdict

Verdict: GOAL MET
