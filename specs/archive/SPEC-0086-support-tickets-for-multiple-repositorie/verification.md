# Verification — SPEC-0086: Support tickets for multiple repositories

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Evidence comes from two modules:
- `spec-tooling`: `node --test` in `specs/tools`, the 15 tests in `spec.test.mjs`.
- `developer-cockpit`: `npm run typecheck` and `npm test`.

Additional checks:
- `node --test tools/spec-hooks/check-hooks.test.mjs`: 7/7, the existing hook registration test.
- `spec ci`: every passed gate of SPEC-0083 … 0086 re-checked with the new engine.
- The real-repo runs recorded in tasks.md (T-9).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `idPrefix: DC` gives `DC-0001`; oms (no idPrefix) keeps `SPEC-` and an unchanged `list --all --json` | `spec.test.mjs` › "new uses idPrefix" (`Created DC-0001`, then `DC-0002`; `status 1` / `status DC-0002`; neutral help), "an invalid idPrefix is refused", "oms config keeps SPEC ids and an unchanged list" (HEAD engine and config vs new ones on copies of the real changes and archive: deep-equal JSON; oms config has no `idPrefix`, so the default applies; the next id is `SPEC-`) | PASS |
| AC-2 | OMS hook rules from config deny exactly as before; a repo without them allows those edits; the process rules hold everywhere | `spec.test.mjs` › "OMS hook rules come from config and deny as before" (8 paths plus the early autopilot rule: identical exit codes and messages, old engine vs new), "a repo without hook rules allows those edits", "process rules hold everywhere" (`ticket.md`, `evidence/`, tooling under autopilot, `approve`). `check-hooks.test.mjs` 7/7 | PASS |
| AC-3 | `install` copies the engine plus starters once, keeps the repo's own files, merges settings; `--check` exit 0 / 1 naming the file | `spec.test.mjs` › "install copies the engine and starter files once" (incl. the `-dirty` stamp), "install keeps an existing config, policies and settings keys", "install --check reports drift" (CRLF is not drift; one changed byte → exit 1 naming `specs/tools/spec.mjs`), "install refuses a target that is not a git repository", "the installed skills and reviewer name no OMS paths" | PASS |
| AC-4 | developer-cockpit: `DC-` ids, its own policies in the design, `spec verify` runs typecheck + test there, `spec check` reports its diff | `spec.test.mjs` › "developer-cockpit install is current and its config is valid": `install --check` exit 0; config `DC` with verify `npm run typecheck`, `npm test`; in a copy of its `specs/`, a new ticket is `DC-0001`, its design lists **every** cockpit policy row (P-01 … P-09 by title), `spec check` reports `changes since main (merge-base …)` of that repository, and `spec verify` runs the module's verify in its folder. Real run (tasks.md T-9): `DC-0001` in the real repository, `Policy check (changes since main (merge-base ae647ab0)): PASS`, `npm run typecheck` exit 0, `npm test` exit 0, `verify: PASS` | PASS |
| AC-5 | knowledge-server: `KS-` ids, verify runs `npm test` in kb-explorer and `./gradlew check` in kb-server there | `spec.test.mjs` › "knowledge-server install is current and its config is valid": the same assertions, including verify running in `kb-server/` and `kb-explorer/`. Real run (T-9): `KS-0001` with `npm test` (cwd kb-explorer) exit 0, then `./gradlew check` (cwd kb-server) exit 0 (`BUILD SUCCESSFUL`, tasks up to date, so nothing changed since its last build), `verify: PASS`, policy check scoped to knowledge-server's `main` | PASS |
| AC-6 | Selector lists name + GitHub `owner/name`; picking switches the root, Spec Tickets shows that repo's tickets; the choice survives a restart | `WorkspacesService.test.ts` › "lists saved workspaces with project name and GitHub repo" (https/ssh/ssh:// remotes, name from cockpit.yaml or the folder). `workspaces.ipc.test.ts` › "select saves the workspace and relaunches" (real ConfigService in a temp dir: `general.workspaceRoot` and `workspaces` written; no project-file values leak; relaunch called), "select refuses a path that is not listed", "a failed save is reported, not thrown, and does not relaunch", "refuses to switch while COCKPIT_WORKSPACE_ROOT pins the workspace". `WorkspaceSwitcher.test.tsx` › "shows each workspace with its repo and switches after confirming", "cancelling …", "shows an error when the switch call itself fails". After the relaunch, ConfigService reads the saved root (`ConfigService.test.ts` covers loading `general.workspaceRoot`), and Spec Tickets then runs that repository's CLI (AC-8) | PASS |
| AC-7 | Siblings with cockpit.yaml offered, without it not; a missing folder unavailable and not pickable | `WorkspacesService.test.ts` › "offers siblings with cockpit.yaml and marks missing folders unavailable". `workspaces.ipc.test.ts` › "select refuses a saved workspace whose folder is gone". `WorkspaceSwitcher.test.tsx` › "unavailable workspaces cannot be picked" | PASS |
| AC-8 | Spec Tickets lists, opens and drives `DC-` tickets; the created id is picked up from "Created DC-0001" | `SpecTicketsService.test.ts` › "accepts ticket ids with any prefix" (a real CLI with `idPrefix: DC` in a temp workspace: list, getTicket, `new` → `Created DC-0002`; `../DC-0001` and lower case refused). `specTickets-store.test.ts` › "picks up the created id of any prefix" (`KS-0012` selected). Stage commands validate ids through the same `ID_PATTERN` | PASS |
| AC-9 | README per-repo section; new cockpit work in its repo; `spec ci` passes; module entry removed or kept with a follow-up | `spec.test.mjs` › "README documents per-repository tickets and install". `spec ci` in oms: SPEC-0083 … 0086 gates re-checked, exit 0. The entry is kept, with the follow-up under Follow-ups (reworded AC-9, re-approved) | PASS |

## Goal Assessment

Goal: "…so that we have oms, developer-cockpit & knowledge-server tickets. maybe we have to do
something in developer-cockpit as well that let's us select which github repo we are targeting".

- **Each repository runs the spec workflow itself:**
  - oms `SPEC-`, developer-cockpit `DC-`, knowledge-server `KS-`;
  - each has its own policies (OMS P-01…P-19, cockpit P-01…P-09, knowledge-server P-01…P-08),
    its own `specs/project.md`, its own hook rules, and gates scoped to its own diff;
  - all of it was proven against the real checkouts.
- **One engine.** It lives in oms, is installed with `spec install`, and drift is caught by
  `install --check`, as happened during this ticket.
- **Selecting the GitHub repository.** The cockpit's status bar now has a workspace selector that
  shows each repository with its GitHub `owner/name` and switches to it.
- **Remaining:**
  - Until SPEC-0083 … 0086 are archived, oms still has the `developer-cockpit` module, so an oms
    ticket could still name it. The docs say not to, and the follow-up removes it.
  - A combined ticket list across repositories was out of scope (deferred in the proposal).

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract changes. The P-01 hook rule behaves identically from config (AC-2 equivalence test). |
| P-02 | Specification before code, generated models only | N/A | No OMS models involved. |
| P-03 | Never edit generated code | PASS | No generated files in any diff. The P-03 hook rule is unchanged in behaviour. The cockpit's `dist/` is protected by its own rule. |
| P-04 | Contracts evolve compatibly | PASS | `idPrefix`, `hooks`, `project` and `general.workspaces` are additive, and the `workspaces:*` IPC is new. oms behaves as before (AC-1/AC-2 equivalence; `spec ci`). |
| P-05 | Every state change is recorded in the event log | N/A | No order state. |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database. |
| P-08 | Concurrency and idempotency are explicit | PASS | `install` is idempotent (test). `select` validates before it saves, and a failed save neither throws nor relaunches. |
| P-09 | Commands and queries stay separate | N/A | No OMS APIs. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state; the ticket stage machine is unchanged. |
| P-11 | Layering and conventions | PASS | The CLI stays one zero-dependency file. The cockpit follows service → IPC → preload → component with injected execFile. |
| P-12 | Jackson 3 only | N/A | No Java changes. |
| P-13 | Errors and validation follow the framework specs | PASS | CLI errors with exit codes, as before. Cockpit IPC returns typed results, including `save_failed` and `pinned` after review, and the renderer catches failures. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC is proven by automated tests (AC-4/AC-5 strengthened after review). tasks.md records honestly that the T-3/T-4 engine edits preceded their tests. The T-9 real-repo runs are in addition. |
| P-15 | Observability | N/A | CLI and desktop tooling, with no OMS runtime flow. Cockpit warnings use `[workspaces]`. |
| P-16 | Security | PASS | No secrets. `install` writes only into a given git repository and refuses anything else. No shell. `select` accepts only listed, available paths. The process rules stay in code in every repository. |
| P-17 | Simplicity and dependencies | PASS | No new dependencies. Copy-install over submodule or package; relaunch over runtime rebinding. |
| P-18 | Modules build standalone | PASS | The `spec-tooling` and `developer-cockpit` verify commands pass (evidence). Each sibling repository verifies its own modules (T-9). |
| P-19 | Documentation follows behaviour | PASS | `specs/README.md` (neutral, plus the multi-repo section), `oms-knowledge-base/delivery/spec-driven-development.md`, `oms-knowledge-base/tools/developer-cockpit.md`, and the cockpit README. Each sibling has its own `project.md` and policies. |

## Independent Review

**Round 1: MET**, with findings:
1. **[major] AC-9 not met as worded.** The module entry can't be removed while SPEC-0083…0086 are
   unarchived, because `spec ci` reports unknown modules. **Resolved:** the proposal was reopened,
   AC-9 reworded, and the human re-approved it (12:02). The follow-up is recorded below.
2. **[major] AC-4/AC-5 rested on manual runs.** **Fixed:** the sibling-repo tests now assert every
   own policy row in the generated design, the `spec check` scope, and `spec verify` running in
   each module's folder.
3. **[major] verification.md unfilled.** Resolved by this document.
4. **[minor] A failed save rejected over IPC.** **Fixed:** `save_failed` result, renderer catch, tests.
5. **[minor] A switch was silently undone under `COCKPIT_WORKSPACE_ROOT`.** **Fixed:** a `pinned`
   refusal, with a test.
6. **[minor] The default prefix was untested.** **Fixed:** `idPrefix` removed from oms config, and the
   test asserts the default.
7. **[minor] The stamp named a commit that didn't contain the copy.** **Fixed:** `-dirty`, tested.
   Checking the settings hooks in `--check` is under Follow-ups.

**Round 2: MET.** All seven were resolved. One new **[major]** finding:
- The evidence fingerprint hashed module *names*, so modules whose name is not their folder
  (`spec-tooling`, `developer-cockpit` with `cwd: ../developer-cockpit`, and the cockpit repo's
  `cwd: "."`) were never covered. Stale evidence would go undetected, including for every future
  `DC-` ticket.
- **Fixed** after reopening implement: the fingerprint hashes each module's folder, read by that
  folder's own git when it is outside the repository, and excludes the ticket folders.
- New test "evidence goes stale when a module folder changes, inside or outside the repository",
  red before the fix.

**Round 3: MET.** Finding 1 (module folders) is resolved. One new **[major]** finding:
- Hashing only the `cwd` dropped oms-ui's Java backend. oms-ui's `cwd` is `oms-ui/frontend`, but
  its verify also runs gradle on `oms-ui`, so 32 tracked files under `oms-ui/` (controllers,
  tests, `build.gradle`, `application*.yml`) were no longer covered. That contradicted "the OMS
  behaviour does not change".
- **Fixed** after reopening implement: the fingerprint hashes the module's own folder when it
  exists, plus its `cwd`. The freshness test gained a `ui`/`ui/frontend` case, red before the
  fix. For modules without a `cwd` (oms-core etc.) it covers the same files as before.

**Round 4 (re-check of round 3): MET.** Finding A is resolved: oms-ui is covered whole again, and
every module this ticket verifies is covered. `node --test` 15/15, `spec ci` green, evidence fresh,
both sibling installs current, and the cockpit fixture engine is identical to the oms engine. No
open findings.

## Automated Evidence

`evidence/last-run.json`, ran 2026-12-01T12:13:46Z after all fixes (review rounds 1–3), result **pass**:
- Modules: spec-tooling, developer-cockpit, oms-knowledge-base. The fingerprint `391fe475e401d78f`
  now covers `specs/tools`, `../developer-cockpit` and `oms-knowledge-base` (each module's own folder plus
  its `cwd`).
- Policy check (changes since main, merge-base e8f56ea2): no errors, no warnings.
- `node --test` (spec-tooling): 15 pass, 0 fail (evidence/spec-tooling-1.log).
- `npm run typecheck` (developer-cockpit): exit 0 (evidence/developer-cockpit-1.log).
- `npm test` (developer-cockpit): exit 0, 810 passed, 16 skipped (evidence/developer-cockpit-2.log).

Also: `status --json` gives `evidence.fresh = true`; `spec ci` exit 0; `check-hooks.test.mjs` 7/7;
`install --check` passes for both siblings.

## Follow-ups

- **Evidence of other tickets.** Since the fingerprint changed, the stored evidence of SPEC-0083…0085
  reads as not fresh in `status`. It is still valid for them as recorded, and `spec ci` does not
  check freshness. Re-running `spec verify` for them is optional before archiving.
- **Remove the oms `developer-cockpit` module.** Once SPEC-0083, SPEC-0084, SPEC-0085 and SPEC-0086
  are archived (`/spec-archive`), delete `modules.developer-cockpit` from oms `specs/config.json`
  and run `spec ci`. Until then, new cockpit work goes to developer-cockpit (`DC-`).
- **Optional:** let `install --check` also confirm that the spec hooks are present in the target's
  `.claude/settings.json` (review finding 7). Today `install` merges them, but `--check` compares
  only the engine files.
- **Optional:** a combined ticket list across repositories in the cockpit (deferred in the
  proposal).
- `spec install` refreshes engine files only. A repository's own `specs/README.md` is a starter, so
  later README improvements in oms must be copied by hand, or by deleting it and re-running
  install.

## Verdict

Verdict: GOAL MET
