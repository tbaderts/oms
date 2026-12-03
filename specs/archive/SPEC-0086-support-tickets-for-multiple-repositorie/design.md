# Design — SPEC-0086: Support tickets for multiple repositories

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Three repositories are checked out side by side under `c:\data\workspace\`: `oms`
(`tbaderts/oms`), `developer-cockpit` (`tbaderts/developer-cockpit`) and `knowledge-server`
(`tbaderts/knowledge-server`). Only oms has the spec workflow.

- **`oms/specs/tools/spec.mjs`** (≈1,060 lines, zero dependencies):
  - `ROOT` is the parent of `specs/`. Every git command, `spec check`'s diff and each module's `cwd`
    resolve against `ROOT`. So a copy installed into another repository already checks **that**
    repository's diff, with no change needed.
  - **OMS-specific code:**
    - the id format: `ticketDirs` matches `/^SPEC-\d{4}/` (l.191), `resolveTicket` matches
      `/^(?:SPEC-)?(\d+)$/` (l.244), and `cmdNew` builds `` `SPEC-${…}` `` with `slice(5, 9)`
      (l.567–568);
    - the PreToolUse rules in `hookPreTool` (l.952–969): generated `build/generated*` (P-03),
      contracts outside `oms-contracts` (P-01), and early edits to `oms-*` modules;
    - the Windows `./gradlew` → `.\gradlew.bat` rewrite (l.824), which is generic enough to keep;
    - the help text "OMS spec workflow" (l.1000) and a module example `oms-core` (l.338).
  - Generic parts that are already file-driven: `config.json` (types, approvals, autopilot, git,
    modules), `policies/architecture-policies.md` (parsed `### P-NN — Title`), `policies/rules.json`,
    and `templates/*.md`.
  - There are no automated tests for spec.mjs today.
- **`oms/.claude/`:**
  - eight `spec-*` skills, which together mention OMS paths 28 times (which framework pages to
    read, `oms-contracts` regeneration, gradle examples);
  - `agents/spec-reviewer.md`;
  - `settings.json` with the hooks (`node "$CLAUDE_PROJECT_DIR/specs/tools/spec.mjs" hook pre-tool|stop`)
    and the `Bash(node specs/tools/spec.mjs:*)` permission; `specs/tools/settings-hooks.json` holds
    the hook block for other setups.
- **The PreToolUse hook denies edits to `specs/(policies|tools|templates)/` and `specs/config.json`
  while any ticket is on autopilot.** This ticket changes exactly those files (see Risks).
- **developer-cockpit:**
  - It works on one `general.workspaceRoot` (Settings, or `COCKPIT_WORKSPACE_ROOT`), and
    `detectWorkspaceRoot` falls back to the repository it runs from.
  - Services bind to the root when they are created: the file watcher, KbService, the
    SpecTickets service and storyboards. The `config:save` callback reconfigures only the watcher's
    extra paths, storyboards and KB prefixes, not the root.
  - Ticket ids are hard-coded as `SPEC-nnnn` in `src/main/services/SpecTicketsService.ts:50`
    (`ID_PATTERN`) and `src/renderer/stores/specTickets.ts:152` (`/Created (SPEC-\d{4})/`).
  - `cockpit.yaml` (SPEC-0076) supplies `project.name` and `specs.cli`.
- **knowledge-server:** `kb-server` (Spring Boot, Gradle, `./gradlew check`) and `kb-explorer`
  (React/Vite, `npm test`). It has no `specs/`, `.claude/` or `cockpit.yaml`.
- Read: proposal.md (approved, with the per-repository decision), `specs/README.md`, spec.mjs,
  the skills, the cockpit's ConfigService and SpecTickets code.

## Approach

### 1. Project-neutral engine (`oms/specs/tools/spec.mjs`)

- **`idPrefix`:** `const PREFIX = CONFIG.idPrefix ?? 'SPEC'`, validated `/^[A-Z][A-Z0-9]{0,7}$/`.
  - `ticketDirs`: `new RegExp(`^${PREFIX}-\\d{4}`)`.
  - `resolveTicket`: `^(?:${PREFIX}-)?(\d+)$`.
  - `cmdNew`: parses the number after `${PREFIX}-`, so it no longer relies on `slice(5, 9)`.
  oms has no `idPrefix`, so it behaves exactly as today (AC-1).
- **Hook rules from config:** a new `config.json` section, `"hooks": { "deny": [ { "pattern", "unless"?, "message", "early"? } ] }`.
  - Each rule is checked against the repository-relative path of the edited file.
  - A rule with `"early": true` applies only while an autopilot ticket is in
    proposal/design/plan; that is how the "implementation edits are blocked …" rule becomes
    data.
  - oms's `config.json` gets today's three OMS rules (generated code, contracts outside
    `oms-contracts`, early `oms-*` edits) with their exact messages (AC-2).
  - The **generic rules stay in code**, because they protect the process itself in every
    repository: `ticket.md`, `evidence/`, no tooling or policy edits under autopilot, and no
    `approve`/`withdraw`.
- **Neutral wording:**
  - Help: `Spec workflow — …`, with the project name from `config.json` → `project` when set.
  - The modules hint uses the first configured module rather than `oms-core`.
- **New command `install <target> [--check]`:**
  - **Engine files**, copied and overwritten:
    - `specs/tools/spec.mjs`, `specs/tools/settings-hooks.json`;
    - `specs/templates/*.md`;
    - `.claude/skills/spec-*/SKILL.md`, `.claude/agents/spec-reviewer.md`.
  - **Starter files**, written only if missing:
    - `specs/config.json`, from a template with `idPrefix`, `project`, `modules: {}` and the oms
      defaults for types, approvals, autopilot and git;
    - `specs/policies/architecture-policies.md` (a heading skeleton) and `rules.json`
      (`{ "rules": [] }`);
    - `specs/README.md` (copied from oms, with a note that it was installed);
    - `specs/project.md` (see section 2);
    - `.claude/settings.json`: when one already exists, the hooks are merged into it, replacing
      only the spec hook commands and keeping all other keys.
  - Options `--prefix XX` and `--project "Name"` fill the starter `config.json`.
  - `--check`: compares every engine file by sha256 and exits 1, listing the files that differ or
    are missing (AC-3).
  - A `.spec-tooling` stamp (oms commit + date) is written in the target's `specs/tools/`.
- **Tests:** a new `oms/specs/tools/spec.test.mjs` (`node:test`, zero dependencies). It creates
  temporary git repositories, copies the tools in, and runs the CLI as a child process. It covers
  the id prefix, the hook rules, and install/check.

### 2. Generic skills and a per-repository project file

The skills are rewritten to be project-neutral:
- "read the relevant specs" → "read `specs/project.md`: the documentation, patterns, closest
  examples and code-generation steps of this repository";
- the gradle/`oms-contracts` examples become neutral examples.

oms gets `specs/project.md`, holding exactly the OMS guidance removed from the skills:
- the `oms-knowledge-base/framework/` and `domain` pages;
- `oms-contracts` regeneration and the `oms-core` Liquibase changelog naming;
- `AbstractKafkaPostgresIntegrationTest`;
- the closest example, `OrderAcceptCommandProcessor`.

So for oms the guidance stays the same, but moves into data. The cockpit and knowledge-server get
their own `project.md`.

### 3. developer-cockpit and knowledge-server set up

- Run `spec install ../developer-cockpit --prefix DC --project "Developer Cockpit"`, then write its
  own files:
  - `specs/config.json` modules: `{ "developer-cockpit": { "cwd": ".", "verify": ["npm run typecheck", "npm test"] } }`;
  - `specs/policies/architecture-policies.md`, with the cockpit's own policies (C-01…):
    - project-neutral source: no project-specific names in `src/`, guarded by
      `noProjectSpecifics.test.ts`;
    - main-process services return typed results and never throw over IPC;
    - the renderer reaches the system only through preload IPC;
    - external commands run without a shell, with validated arguments;
    - infrastructure views are read-only unless a decision records otherwise;
    - test first, every AC proven by vitest;
    - no new dependency without a recorded decision;
    - docs follow behaviour (README).
  - `rules.json`: a `forbid-pattern` rule for `child_process.exec(` / `shell: true` in `src/main/**`.
  - `specs/project.md` (structure, closest examples: DockerService/DockerView, test conventions);
  - `cockpit.yaml` (project name, `specs.cli`, no knowledge base of its own beyond its `spec/`
    folder);
  - `.claude/settings.json` hooks.
- Run `spec install ../knowledge-server --prefix KS --project "Knowledge Server"`, with:
  - modules `kb-server` (`cwd: kb-server`, `./gradlew check`) and `kb-explorer`
    (`cwd: kb-explorer`, `npm test`);
  - its own policies (K-01…):
    - knowledge repositories are read-only for the server;
    - paths are confined to configured repositories (no traversal);
    - MCP tool names and parameters evolve compatibly;
    - retrieval changes are checked against the golden queries;
    - test first;
    - dependencies need a decision;
    - docs follow behaviour (README, the oms page `tools/knowledge-server.md`).
  - `project.md` and `cockpit.yaml`.
- The changes land in those repositories' working trees, uncommitted, as with SPEC-0083 to
  SPEC-0085.

### 4. Cockpit: ticket ids with any prefix (AC-8)

- `SpecTicketsService.ts`: `ID_PATTERN = /^[A-Z][A-Z0-9]{0,7}-\d{4}$/`.
- `stores/specTickets.ts`: `/Created ([A-Z][A-Z0-9]{0,7}-\d{4})/`.
- Grep `src/` for any other `SPEC-\d` assumption and fix it in the same task (the plan lists the
  grep as its verify).

### 5. Cockpit: workspace selector (AC-6, AC-7)

- **Config:** `general.workspaces?: string[]` (saved paths, newest first).
- **Main:** a new `src/main/services/WorkspacesService.ts`. Its `list(current, saved)` returns
  `WorkspaceEntry[] = { path, name, repo, available, saved, current }`, built from:
  - the saved workspaces;
  - the siblings of `current` (direct subfolders of its parent) that contain `cockpit.yaml`;
  - the current workspace itself.
  For each entry:
  - `name`: `cockpit.yaml` `project.name` (parsed with the existing project-config parser), else
    the folder name;
  - `repo`: from `git -C <path> remote get-url origin`, parsed into `owner/name` for
    `github.com` (https or ssh), else `''`;
  - `available`: `fs.existsSync(path)`.
  It uses the injected execFile, with no shell.
- **IPC:**
  - `workspaces:list`.
  - `workspaces:select(path)`: validates that the path is one of the listed, available entries;
    saves `workspaceRoot` and adds it to `workspaces`; then calls `app.relaunch(); app.exit(0)`.
- **Renderer:** a `WorkspaceSwitcher` in the StatusBar, where the workspace path is already shown.
  - A button with the current name and repo opens a list.
  - Each item shows its name, `owner/name`, and its path as a tooltip.
  - Unavailable entries are disabled and labelled "unavailable".
  - Choosing one asks "Switch to <name>? The cockpit restarts." and then calls `select`.

```mermaid
flowchart LR
  subgraph oms
    E[specs/tools/spec.mjs<br/>templates, skills, agent] -->|spec install| DC
    E -->|spec install| KS
    O[specs/config.json SPEC<br/>OMS policies, hooks, project.md]
  end
  subgraph developer-cockpit
    DC[specs/ DC-nnnn<br/>cockpit policies, project.md, cockpit.yaml]
    W[Workspace selector] -->|relaunch on| O & DC & KS
  end
  subgraph knowledge-server
    KS[specs/ KS-nnnn<br/>kb policies, project.md, cockpit.yaml]
  end
```

| What Changes bullet | Where |
|---|---|
| Project-neutral engine | spec.mjs `idPrefix`, `hooks.deny`, neutral help (section 1) |
| One source, installed, drift check | `spec install` / `--check` (section 1) |
| Own `specs/` in the two repos | `install` + own config, policies, project.md, cockpit.yaml (section 3) |
| Cockpit switches repositories | WorkspacesService + IPC + WorkspaceSwitcher + relaunch (section 5) |
| Any `<PREFIX>-nnnn` id | cockpit id patterns (section 4) |
| oms stops hosting cockpit tickets | `specs/README.md` multi-repo section; oms `developer-cockpit` module removed once SPEC-0085 closes (AC-9) |

## Contract Changes

None to OMS contracts. Tooling configuration and cockpit IPC change, additively:
- **`specs/config.json`** gains `idPrefix` and `hooks`. When they are absent, today's behaviour
  holds.
- **Cockpit IPC** gains `workspaces:list` and `workspaces:select`.
- **`config.general`** gains the optional `workspaces`.

## Data & Persistence

None in OMS. The cockpit's personal settings file gains `general.workspaces`, which is optional.

## Events & Messaging

None. Nothing touches `order_events`, the outbox or Kafka.

## Domain, State & Orchestration

None for orders. The spec workflow's stages, gates and approvals are unchanged. Only ticket ids,
hook rules and installation become configurable.

## Alternatives & Decisions

- **Decision: tickets live in each repository** (approved in the proposal). Rejected: a central
  store in oms with repository-aware modules. It splits every change across two repositories and
  keeps OMS policies on non-OMS code.
- **Decision: copy the engine with `spec install`, with a sha256 drift check.** Rejected:
  - a git submodule, which is heavy for three files;
  - an npm package, which needs publishing and versioning (a possible follow-up);
  - symlinks, which break on Windows without developer mode and in clones.
- **Decision: OMS hook rules become data in `config.json`; process-protecting rules stay in code.**
  Rejected: everything in code behind `if (project === 'oms')`, which is not project-neutral.
  Also rejected: everything in data, because then a repository could drop the rule that protects
  `ticket.md` and `evidence/`.
- **Decision: generic skills plus `specs/project.md` per repository.** Rejected:
  - per-repository forks of the skills, which drift and defeat `install --check`;
  - leaving the OMS text in the skills, which misleads agents in the other repositories.
- **Decision: relaunch the cockpit on a workspace switch.** Rejected: rebinding every service at
  runtime. The watcher, the KB, spec tickets, storyboards and AI KB all bind to the root, and
  Electron's `ipcMain.handle` can't be registered twice. That would be a broad refactor with many
  edge cases, while a relaunch is correct by construction and takes a few seconds.
- **Decision: the GitHub repository comes from the `origin` remote URL only.** No API, network or
  credentials.
- **Decision: a `spec-tooling` module in oms's config, with `cwd: "specs/tools"` and verify
  `node --test`,** so `spec verify` runs the new CLI tests (P-14, P-18).
- **Dependencies:** none added in any repository. `node:test` is built in.
- **Changed during implementation:**
  - **Policy ids are `P-NN` in every repository**, not `C-NN`/`K-NN`. The engine's `policies()` and
    the design/verify policy tables parse only `P-\d+`. Numbering within each repository's own file
    keeps the engine unchanged and the policies unambiguous per repository.
  - **No static baseline fixture (T-1).** The AC-1/AC-2 equivalence tests run the committed engine
    and config (`git show HEAD:`) next to the new ones on copies of the same `specs/` tree.
  - **`ConfigService.saveWorkspace(root, workspaces)`** was added. `getConfig()` applies the
    project file's overrides, so saving its result would have written `cockpit.yaml` values into
    the personal settings. The new method changes only the two `general` fields of the user's own
    config, and a test asserts nothing else leaks.
  - **The cockpit's test fixture engine** (`test/fixtures/spec-toolkit/tools/spec.mjs`, previously
    byte-equal to oms `HEAD`) was refreshed to the new engine. `createWorkspace({ config })` gained
    overrides, for the `DC` prefix test.
  - **Hook rules for the other repositories.** developer-cockpit denies edits to `dist/` and the
    copied excalidraw assets, and early `src/` edits; knowledge-server denies `build/`/`dist/` and
    early module edits.
  - **The oms `developer-cockpit` module entry stays until SPEC-0083…0086 are archived** (T-15).
    `spec ci` re-gates every unarchived ticket and reports unknown modules, so removing it now would
    fail CI for four tickets.
  - **Evidence fingerprint by module folder (review).** `fingerprint()` used to hash module
    *names* as paths. It now hashes each module's own folder when the repository has one, plus its `cwd`
    (read by that folder's own git when it is outside the repository), each file once and leaves out `specs/changes` and `specs/archive`. Without this,
    modules whose name is not their folder (`spec-tooling`, `developer-cockpit` in oms, and the
    cockpit's `cwd: "."`) could never go stale. Older evidence of other tickets has a different
    fingerprint now and shows as not fresh in `status`; `spec ci` does not check freshness.
  - **`examples/cockpit.yaml`** in the cockpit had a stale "shown as `<name>/`" comment from before
    SPEC-0083; it was corrected in passing.

## Risks & Mitigations

- **The hook blocks this ticket's own implementation.** Edits to `specs/tools`, `specs/templates`
  and `specs/config.json` are denied while any oms ticket is on autopilot (currently SPEC-0085 and
  SPEC-0086). Mitigation: the implement stage runs with autopilot **off** for every oms ticket,
  turned off by the human or with `spec autopilot <id> off`. The guard is not weakened, and the
  plan's first task states this. If it is still blocked, the ticket blocks and asks.
- **Breaking the OMS workflow while changing the engine.** Mitigation: oms-equivalence tests run
  the new CLI against oms's real `specs/`:
  - `list --all --json` is byte-identical before and after;
  - the hook denies the same three OMS paths with the same messages;
  - `new` still yields `SPEC-nnnn`.
- **Drift between the copies.** `install --check` reports it. `specs/README.md` says to re-run
  `install` after changing the engine in oms.
- **A merge into an existing `.claude/settings.json` loses keys.** It is a JSON-level merge that
  replaces only the two spec hook entries and the spec permission. A test covers keeping other
  keys.
- **A relaunch while unsaved work is open** (for example a storyboard draft). The switcher asks
  for confirmation first, and the existing unsaved-changes guards are unchanged.
- **SPEC-0085 is still in flight in oms with module `developer-cockpit`.** The oms module entry
  stays until SPEC-0085 is done (AC-9), and it is removed afterwards or recorded as a follow-up.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (CLI) | `oms/specs/tools/spec.test.mjs` › "new uses idPrefix (SPEC-0086 AC-1)", "oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)" | A temporary repo with `idPrefix: "DC"` → `Created DC-0001`, and `list`/`status DC-0001`/`1` resolve. oms's real `specs/` gives `list --all --json` byte-equal to the pre-change output captured in the test fixture, and the next id is `SPEC-`. |
| AC-2 | integration (CLI) | `spec.test.mjs` › "OMS hook rules come from config and deny as before (SPEC-0086 AC-2)", "a repo without hook rules allows those edits (SPEC-0086 AC-2)", "process rules hold everywhere (SPEC-0086 AC-2)" | `hook pre-tool` with JSON stdin: exit 2 and the exact P-01/P-03/early messages under oms config; exit 0 under an empty `hooks`; `ticket.md`/`evidence/` denied in both. |
| AC-3 | integration (CLI) | `spec.test.mjs` › "install copies the engine and starter files once (SPEC-0086 AC-3)", "install keeps an existing config, policies and settings keys (SPEC-0086 AC-3)", "install --check reports drift (SPEC-0086 AC-3)" | The files exist; a second run doesn't change the edited config, policies or extra settings keys; `--check` exits 0, then 1 naming `specs/tools/spec.mjs` after one byte changes. |
| AC-4 | integration (CLI, real repo) | `spec.test.mjs` › "developer-cockpit install is current and its config is valid (SPEC-0086 AC-4)" plus a recorded manual run in tasks.md | `install --check ../developer-cockpit` exits 0; its config parses with prefix `DC` and verify `npm run typecheck`/`npm test`; its policies parse as `C-NN` headings; and `new`/`gate design` in a temporary copy lists the C-policies in Policy Compliance. Manual: a throwaway `DC-0001` in the real repo runs `spec verify` (both commands) and `spec check` reports `changes since main` of that repo; then it is deleted. |
| AC-5 | integration (CLI, real repo) | `spec.test.mjs` › "knowledge-server install is current and its config is valid (SPEC-0086 AC-5)" plus a recorded manual run | Same as AC-4 with `KS`, modules `kb-server` (`./gradlew check`, cwd `kb-server`) and `kb-explorer` (`npm test`). Manual: a throwaway `KS-0001` with `spec verify` for `kb-explorer`. |
| AC-6 | unit (main) | `developer-cockpit/test/main/WorkspacesService.test.ts` › "lists saved workspaces with project name and GitHub repo (SPEC-0086 AC-6)" | `https://github.com/tbaderts/oms.git` and `git@github.com:tbaderts/oms.git` → `tbaderts/oms`; name from `cockpit.yaml`, else the folder. |
| AC-6 | unit (main) | `test/main/workspaces.ipc.test.ts` › "select saves the workspace and relaunches (SPEC-0086 AC-6)", "select refuses a path that is not listed (SPEC-0086 AC-6)" | `saveConfig` with `workspaceRoot` + `workspaces`, then the injected `relaunch` is called. An unknown or unavailable path → `ok:false`, with no save and no relaunch. |
| AC-6 | unit (renderer) | `test/renderer/WorkspaceSwitcher.test.tsx` › "shows each workspace with its repo and switches after confirming (SPEC-0086 AC-6)" | Items show name + `owner/name`; confirming calls `select(path)`. |
| AC-7 | unit (main) | `WorkspacesService.test.ts` › "offers siblings with cockpit.yaml and marks missing folders unavailable (SPEC-0086 AC-7)" | Temporary dirs: a sibling with `cockpit.yaml` is offered, one without is not, and a saved but missing folder → `available:false`. |
| AC-7 | unit (renderer) | `WorkspaceSwitcher.test.tsx` › "unavailable workspaces cannot be picked (SPEC-0086 AC-7)" | A disabled item labelled "unavailable". |
| AC-8 | unit (main + renderer) | `test/main/SpecTicketsService.test.ts` › "accepts ticket ids with any prefix (SPEC-0086 AC-8)"; `test/renderer/specTicketsStore.test.ts` (or the existing store test file) › "picks up the created id of any prefix (SPEC-0086 AC-8)" | `DC-0001` is listed and resolved like `SPEC-0001`; "Created KS-0012" → `KS-0012`. |
| AC-9 | review + CLI | `spec.test.mjs` › "README documents per-repository tickets and install (SPEC-0086 AC-9)" | `specs/README.md` has the "Tickets in several repositories" section naming the three repos, `install` and `install --check`. The verify stage checks whether SPEC-0085 is done and the oms module entry was removed, or the follow-up is recorded. |

Verify runs the `spec-tooling` module (`node --test` in `specs/tools`) and developer-cockpit
(`npm run typecheck`, `npm test`). The AC-4 and AC-5 manual runs are recorded in tasks.md with
their output.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract changes. The P-01 hook rule keeps its exact behaviour in oms, moved into `config.json` (AC-2 test). |
| P-02 | Specification before code, generated models only | n/a | No OMS models are involved. |
| P-03 | Never edit generated code | comply | No generated files are touched. The P-03 hook rule is preserved in oms config (AC-2 test). |
| P-04 | Contracts evolve compatibly | comply | `config.json` keys and cockpit IPC are additive. Without `idPrefix`/`hooks`, oms behaves as today (AC-1/AC-2 equivalence tests). |
| P-05 | Every state change is recorded in the event log | n/a | No order state. |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database. |
| P-08 | Concurrency and idempotency are explicit | comply | `install` is idempotent: engine files are overwritten, starter files only created. `select` validates before it saves. |
| P-09 | Commands and queries stay separate | n/a | No OMS APIs. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state. The ticket stage machine is unchanged. |
| P-11 | Layering and conventions | comply | The CLI stays zero-dependency, one file. The cockpit follows service → IPC → preload → store/view with injected execFile, as Docker/KB do. |
| P-12 | Jackson 3 only | n/a | No Java changes (knowledge-server only gets config and docs files). |
| P-13 | Errors and validation follow the framework specs | comply | The CLI fails with clear messages and exit codes as today, and `install --check` exits 1 with the list. Cockpit IPC returns typed `ok/code/message`, and `select` validates its input. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The new `spec.test.mjs` (none existed) and vitest tests are mapped per AC above. The AC-4/AC-5 real-repo runs are recorded in addition to the automated checks. |
| P-15 | Observability | n/a | CLI and desktop tooling, with no OMS runtime flow. |
| P-16 | Security | comply | No secrets. `install` writes only inside the given target and refuses a target that is not a git repository. No shell in the cockpit. `select` accepts only listed paths. The process-protecting hook rules stay in code in every repository. |
| P-17 | Simplicity and dependencies | comply | No new dependencies. Copy-install over submodule/package, and relaunch over runtime rebinding (Alternatives & Decisions). |
| P-18 | Modules build standalone | comply | The new `spec-tooling` module is verified on its own, and developer-cockpit by its own commands. Each other repository verifies its own modules. |
| P-19 | Documentation follows behaviour | comply | `specs/README.md`, the cockpit README, `oms-knowledge-base/tools/developer-cockpit.md` (workspace selector) and the delivery page on the spec workflow. |

## Knowledge Base Updates

- `specs/README.md` (oms): a new "Tickets in several repositories" section covering:
  - where tickets live (oms `SPEC`, developer-cockpit `DC`, knowledge-server `KS`);
  - `spec install` / `--check`;
  - `specs/project.md`;
  - the `hooks.deny` and `idPrefix` config keys.
- `oms-knowledge-base/tools/developer-cockpit.md`: the workspace selector (repositories, GitHub
  `owner/name`, relaunch) and ticket ids with any prefix.
- `oms-knowledge-base/delivery/`: the page that describes the spec-driven workflow (found during
  the plan by grepping for `spec.mjs`) gets a short multi-repository paragraph.
- Outside oms: the developer-cockpit README (workspace selector), and the `specs/README.md` that
  `install` puts in developer-cockpit and knowledge-server.
