# Tasks — SPEC-0086: Support tickets for multiple repositories

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Precondition: autopilot is off for every oms ticket, so the hook allows edits to `specs/tools`, `specs/templates` and `specs/config.json`. Capture the baseline `node specs/tools/spec.mjs list --all --json` into `specs/tools/test/fixtures/oms-list-before.json` (AC-1)
  - files: specs/tools/test/fixtures/oms-list-before.json
  - verify: `node specs/tools/spec.mjs list --json` shows `"autopilot": false` for every active ticket, and the fixture file exists and parses as JSON
- [x] **T-2** Add the `spec-tooling` module (`cwd: specs/tools`, verify `node --test`) to oms `specs/config.json`, with an empty `specs/tools/spec.test.mjs` harness (temporary git repo helper, CLI runner) (AC-1, AC-2, AC-3)
  - files: specs/config.json, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0
- [x] **T-3** `idPrefix`, test first: write "new uses idPrefix" and "oms config keeps SPEC ids and an unchanged list" (against the T-1 fixture), see them fail, then implement PREFIX in `ticketDirs`, `resolveTicket` and `cmdNew` (AC-1)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0
- [x] **T-4** Hook rules from config, test first: write the three AC-2 hook tests, see them fail, then move the three OMS rules into oms `specs/config.json` → `hooks.deny` (identical messages, `early` flag) and read them in `hookPreTool`; keep the process rules in code; neutral help text and module hint (AC-2)
  - files: specs/tools/spec.mjs, specs/config.json, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0
- [x] **T-5** `spec install` and `--check`, test first: write the three AC-3 tests (fresh install, idempotent keeping config/policies/settings keys, drift check), see them fail, then implement install (engine files, starter files only when missing, settings merge, `--prefix`/`--project`, refuses a non-git target) and `--check` (AC-3)
  - files: specs/tools/spec.mjs, specs/tools/install-starters/, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0
- [x] **T-6** Generic skills and oms `specs/project.md`: rewrite the eight `spec-*` skills and the reviewer agent to be project-neutral (point to `specs/project.md`), and move the removed OMS guidance into oms `specs/project.md`; a test checks that no skill names an `oms-` path (AC-3)
  - files: .claude/skills/spec-*/SKILL.md, .claude/agents/spec-reviewer.md, specs/project.md, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0 and `grep -l "oms-" .claude/skills/spec-*/SKILL.md` finds nothing
- [x] **T-7** Install into developer-cockpit: `spec install ../developer-cockpit --prefix DC --project "Developer Cockpit"`, then its own config.json module, cockpit policies (C-NN) and rules.json, project.md and cockpit.yaml; test "developer-cockpit install is current and its config is valid" (AC-4)
  - files: ../developer-cockpit/specs/**, ../developer-cockpit/.claude/**, ../developer-cockpit/cockpit.yaml, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0 and `node specs/tools/spec.mjs install ../developer-cockpit --check` exits 0
- [x] **T-8** Install into knowledge-server: `spec install ../knowledge-server --prefix KS --project "Knowledge Server"`, then its modules (kb-server, kb-explorer), K-NN policies, rules.json, project.md and cockpit.yaml; test "knowledge-server install is current and its config is valid" (AC-5)
  - files: ../knowledge-server/specs/**, ../knowledge-server/.claude/**, ../knowledge-server/cockpit.yaml, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0 and `node specs/tools/spec.mjs install ../knowledge-server --check` exits 0
- [x] **T-9** Real-repo runs for AC-4 and AC-5: in each repo create a throwaway ticket (`DC-0001` / `KS-0001`), run `spec verify` (cockpit: typecheck + test; knowledge-server: kb-explorer `npm test`) and `spec check`, record the output under Notes, then delete the throwaway ticket folders (AC-4, AC-5)
  - files: (none kept)
  - verify: the Notes contain both runs with `verify: PASS` and a `changes since main` policy-check scope for each repo; neither repo has a leftover `specs/changes/DC-0001*` / `KS-0001*`
- [x] **T-10** Cockpit ticket ids with any prefix, test first: "accepts ticket ids with any prefix" (SpecTicketsService) and "picks up the created id of any prefix" (store), then update both patterns and any other `SPEC-\d` assumption in `src/` (AC-8)
  - files: ../developer-cockpit/src/main/services/SpecTicketsService.ts, ../developer-cockpit/src/renderer/stores/specTickets.ts, ../developer-cockpit/test/main/SpecTicketsService.test.ts, ../developer-cockpit/test/renderer/
  - verify: `cd ../developer-cockpit && npx vitest run test/main/SpecTicketsService.test.ts` passes and `grep -rn "SPEC-\\\\d" ../developer-cockpit/src` finds nothing
- [x] **T-11** WorkspacesService, test first: the AC-6 name/repo test (https and ssh remotes) and the AC-7 siblings/unavailable test, then `src/main/services/WorkspacesService.ts` (AC-6, AC-7)
  - files: ../developer-cockpit/src/main/services/WorkspacesService.ts, ../developer-cockpit/test/main/WorkspacesService.test.ts, ../developer-cockpit/src/shared/types/config.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/WorkspacesService.test.ts` passes
- [x] **T-12** `workspaces:list` / `workspaces:select` IPC with validation and relaunch, test first (select saves + relaunches; unknown path refused), then the IPC, preload and types (AC-6)
  - files: ../developer-cockpit/src/main/ipc/workspaces.ipc.ts, ../developer-cockpit/src/main/index.ts, ../developer-cockpit/src/main/preload.ts, ../developer-cockpit/src/shared/types/ipc.ts, ../developer-cockpit/test/main/workspaces.ipc.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/workspaces.ipc.test.ts && npm run typecheck` passes
- [x] **T-13** WorkspaceSwitcher in the StatusBar, test first: the AC-6 "shows each workspace with its repo and switches after confirming" and AC-7 "unavailable workspaces cannot be picked" tests, then the component (AC-6, AC-7)
  - files: ../developer-cockpit/src/renderer/components/layout/WorkspaceSwitcher.tsx, ../developer-cockpit/src/renderer/components/layout/StatusBar.tsx, ../developer-cockpit/test/renderer/WorkspaceSwitcher.test.tsx
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/WorkspaceSwitcher.test.tsx` passes
- [x] **T-14** Docs: oms `specs/README.md` "Tickets in several repositories" section (test "README documents per-repository tickets and install"), oms-knowledge-base/delivery/spec-driven-development.md multi-repo paragraph, tools/developer-cockpit.md workspace selector and ticket ids, cockpit README (AC-9)
  - files: specs/README.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/tools/developer-cockpit.md, ../developer-cockpit/README.md, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test` exits 0 and `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors other than the two pre-existing ADR-006 OMS-SRC errors
- [x] **T-15** oms `developer-cockpit` module: if SPEC-0085 is done, remove the module entry from oms `specs/config.json` (after `spec set SPEC-0086 modules spec-tooling,oms-knowledge-base`); otherwise record the follow-up in verification.md (AC-9)
  - files: specs/config.json
  - verify: `node specs/tools/spec.mjs status SPEC-0085` shows `done` and `grep -c "\"developer-cockpit\"" specs/config.json` prints 0, or the follow-up is recorded
- [x] **T-16** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0086` exits 0

## Notes

- **Order and autopilot.** T-2 to T-6 and T-15 edit `specs/tools`, `specs/templates` or
  `specs/config.json`. The hook denies those edits while any oms ticket is on autopilot (design →
  Risks). This ticket's implement stage therefore runs with autopilot off, interactively. SPEC-0085
  should be finished first.
- **Modules.** Before T-16 the ticket's modules become `spec-tooling,developer-cockpit,oms-knowledge-base`
  (`spec set`), so verify runs the CLI tests and the cockpit suite. The developer-cockpit module
  entry stays until T-15, and the cockpit code is then verified by its own repo's `spec verify`
  (T-9 shows it works).
- The installs in T-7/T-8 write into the other repositories' working trees, uncommitted.
- **Implementation notes (2026-12-01):**
  - **T-1:** instead of a static `list --all --json` fixture, which goes stale as tickets change, the
    AC-1/AC-2 equivalence tests run the committed engine and config (`git show HEAD:`) side by side
    with the new ones on copies of the same `specs/` tree. No fixture file was kept.
  - **Order, honestly recorded:** the `idPrefix` and hook-rule engine changes (T-3, T-4) were
    written before their tests, which came right after in `spec.test.mjs`. `install` (T-5) and the
    skills test (T-6) were red before their code.
  - **Policy ids:** the engine parses only `### P-NN — Title` headings (`policies()`,
    `designPolicyRows`). Each repository numbers its own policies `P-01…` in its own file, rather
    than `C-NN`/`K-NN` as the design said. See design.md → "Changed during implementation".
- **T-9 real-repo runs (2026-12-01):**
  - **developer-cockpit:** `spec new "Probe the installed workflow" --type chore --modules developer-cockpit`
    → `Created DC-0001`. `spec verify DC-0001` → `Policy check (changes since main (merge-base ae647ab0)): PASS`;
    `npm run typecheck` exit 0 (14 s); `npm test` exit 0 (69 s); `verify: PASS`.
    - Its design.md lists the cockpit's P-01 … P-09, not the OMS policies.
    - The hook denies `dist/main/index.js` with the cockpit's own message (exit 2).
    - The DC-0001 folder was then deleted.
  - **knowledge-server:** `spec new … --modules kb-explorer` → `Created KS-0001`.
    `spec verify KS-0001` → `Policy check (changes since main (merge-base df284b3e)): PASS`;
    `npm test` (cwd kb-explorer) exit 0 (17 s); `verify: PASS`. Then `spec set KS-0001 modules kb-server` and
    `spec verify` → `./gradlew check` (cwd kb-server) exit 0, `BUILD SUCCESSFUL` (tasks up to date);
    `verify: PASS`. The KS-0001 folder was then deleted.
- **T-15:** SPEC-0085 is done, but the oms `developer-cockpit` module entry is **kept for now**. It
  can be removed only when no ticket in `specs/changes/` lists that module:
  - `spec ci` re-gates every ticket there, and the proposal gate reports `unknown module "…"`;
  - SPEC-0083, SPEC-0084 and SPEC-0085 are done but not yet archived;
  - SPEC-0086 itself is verified through the module (its cockpit code: ids, workspace selector).
  Removing it now would fail `spec ci` for all four. The removal is recorded as a follow-up in
  verification.md: after SPEC-0083…0086 are archived, delete `modules.developer-cockpit` from
  `specs/config.json`. New cockpit work goes to developer-cockpit (`DC-`) from now on.
- **Verify-stage review fixes, round 2 (implement reopened):**
  - The evidence fingerprint hashed `git ls-files` of module *names*, so `spec-tooling` (`specs/tools`),
    oms's `developer-cockpit` (`../developer-cockpit`) and the cockpit repository's own module
    (`cwd: "."`) were never covered, and stale evidence went undetected.
  - It now hashes each module's folder (its `cwd`, else its name, read by that folder's git when it
    is outside the repository), excluding `specs/changes` and `specs/archive`.
  - Test "evidence goes stale when a module folder changes, inside or outside the repository" was
    red before the fix.
  - The sibling engines and the cockpit's fixture engine were re-installed afterwards.
- **Round 3 (implement reopened again):** hashing only the `cwd` dropped oms-ui's Java backend
  (`cwd: oms-ui/frontend`, whose verify also runs gradle on `oms-ui`). The fingerprint now hashes
  the module's own folder when it exists, plus its `cwd`, each file once. The freshness test gained a
  `ui` module with `cwd: ui/frontend`, where a change in `ui/src` must make the evidence stale; it
  was red before the fix. oms-ui is covered whole again (167 files).
