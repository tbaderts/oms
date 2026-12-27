# Design — SPEC-0112: Scope the spec hook block to its own ticket

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `specs/tools/spec.mjs` → `hookPreTool()` (around line 1122) runs for every Edit/Write/… tool
  call (registered in `.claude/settings.json`, mirrored in `specs/tools/settings-hooks.json`). For a
  file path it:
  1. collects `autopilot` = active tickets with `autopilot: true` and status not `done`/`blocked`;
  2. picks `early = autopilot.find(t => ['proposal','design','plan'].includes(t.meta.status))`,
     the **first** early ticket, whatever its modules;
  3. applies the non-early `hooks.deny` rules, the process rules (`ticket.md`, `evidence/`, the
     autopilot block on `specs/policies|tools|templates/` and `specs/config.json`);
  4. `if (early) applyRules(projectRules.filter(r => r.early))`. `applyRules` fills `{ticket}` and
     `{stage}` from that one `early` ticket.
- In oms the only `early` rule is `^oms-(?!knowledge-base/)[^/]+/` (`specs/config.json` →
  `hooks.deny`), so step 4 blocks code in every `oms-*` module repository-wide.
- A module's folders are already defined once, in `fingerprint(mods)` (around line 300): the
  module's own folder (`ROOT/<name>`) plus its `cwd` when configured
  (`oms-ui` → `oms-ui` and `oms-ui/frontend`; `spec-tooling` → `specs/tools`).
- Closest example: `fingerprint`'s folder resolution (reused) and the hook tests in
  `specs/tools/spec.test.mjs` (`OMS hook rules come from config and deny as before (SPEC-0086 AC-2)`),
  which build a temp git repository with `repoWith(...)`, create a ticket with `spec new`, switch
  `spec autopilot … on` and pipe a `{ tool_input: { file_path } }` JSON into `spec hook pre-tool`.
- Read: `specs/README.md` (Hooks section, "New hook rule"), the SPEC-0088/0089 follow-ups.

## Approach

All changes are in `specs/tools/spec.mjs`; no new file.

1. **Extract `moduleFolders(m)`**, returning the repository-relative, `/`-separated folders of
   module `m`: `unique([m, CONFIG.modules[m]?.cwd ?? m])` normalised through
   `path.relative(ROOT, path.resolve(ROOT, x))`. `fingerprint` uses it for its candidate folders (it
   keeps its own "exists and is a directory" filter); the hook uses it without the existence
   filter, because the edited file or folder may not exist yet. A folder outside the repository
   (`..`-prefixed) can never contain a repository-relative path, so it simply never matches.
2. **Find the owning early ticket per path** in `hookPreTool`:

   ```js
   const EARLY = ['proposal', 'design', 'plan'];
   const earlyTickets = autopilot.filter(t => EARLY.includes(t.meta.status));
   const within = (rel, dir) => dir === '' || dir === '.' || rel === dir || rel.startsWith(dir + '/');
   const owns = t => t.meta.modules.some(m => moduleFolders(m).some(d => within(rel, d)));
   const early = earlyTickets.find(owns) ?? earlyTickets.find(t => !t.meta.modules.length);
   ```

   - A ticket whose module folder contains the path wins (AC-1, AC-2, AC-3, AC-4, AC-5).
   - Otherwise an early ticket with **no modules** applies, so behaviour is unchanged for it (AC-6).
   - Otherwise `early` is `undefined` and the `early` rules are skipped (AC-1, AC-5 second half).
3. `applyRules` keeps filling `{ticket}`/`{stage}` from `early`, which is now the owning ticket, so
   the message names the right ticket (AC-5). The final line stays
   `if (early) applyRules(projectRules.filter(r => r.early));`.
4. Everything else in `hookPreTool` is untouched: non-early rules, `ticket.md`/`evidence/` blocks,
   the `spec approve|withdraw` block and the repository-wide autopilot block on
   `specs/policies|tools|templates/` + `config.json` (still keyed on `autopilot.length`) (AC-7).
5. `specs/README.md`: Hooks table row and "New hook rule" text say the `early` rules apply only to
   paths inside an early autopilot ticket's module folders (or everywhere if it has no modules yet).
6. Refresh the installed engine copies in the sibling repositories (`node specs/tools/spec.mjs
   install ../developer-cockpit` and `../knowledge-server`), because the existing
   `siblingRepoChecks` tests run `install --check` and fail when a sibling's `specs/tools/spec.mjs`
   differs from oms's. Those copies are left uncommitted in their repositories for the requester.

What Changes → where:

| Proposal bullet | Where |
|---|---|
| early rule only inside the early ticket's module folders | `hookPreTool` owner lookup (step 2), `moduleFolders` (step 1) |
| edits outside are allowed by the early rules | `early` undefined → early rules skipped |
| message names the owning ticket | `{ticket}`/`{stage}` from the owning ticket (step 3) |
| no-modules ticket fails closed | fallback in step 2 |
| README text | step 5 |

## Contract Changes

None — the hook's input (Claude Code PreToolUse JSON), its exit codes (0 allow, 2 deny) and the
`hooks.deny` config schema are unchanged. The `early` flag keeps its name; only its reach narrows.

## Data & Persistence

None — no ticket front-matter field, config key or file format changes.

## Events & Messaging

None — the spec tooling has no events or Kafka.

## Domain, State & Orchestration

None — ticket stages and transitions are unchanged; the hook only reads `status`, `autopilot` and
`modules`. Deny output stays one line on stderr with exit 2.

## Alternatives & Decisions

- **Decision — scope by the early ticket's declared modules.** Alternative: scope by session, using
  the hook input's `session_id` and recording the owning session on the ticket. Rejected: tickets
  have no session field, sessions restart and resume, and the Goal and approved proposal ask for
  module scoping.
- **Decision — declared modules only, not `impacts`.** Alternative: `verifyModules(t)` (modules +
  impacts). Rejected in the proposal: impacts say what verify re-checks, not what the ticket edits;
  it would make an `oms-contracts` ticket block almost every module again.
- **Decision — reuse `fingerprint`'s folder rule via a shared `moduleFolders`.** Alternative: a new
  per-module `paths` config key. Rejected: extra config that must be kept in step; the name + `cwd`
  rule already defines a module's folders for verify.
- **Decision — a no-modules early ticket fails closed** (repository-wide, today's behaviour).
  Alternative: it blocks nothing. Rejected: an agent could implement before its plan gate simply by
  not setting modules; the proposal gate requires modules, so the window is short.
- **Decision — refresh the sibling installs in this ticket.** Alternative: leave them stale.
  Rejected: `spec verify` for `spec-tooling` runs `node --test`, whose `siblingRepoChecks` fail on
  drift.
- No new dependency or build change.

## Risks & Mitigations

- **Implementing this ticket edits `specs/tools/spec.mjs`**, which the hook denies while *any*
  ticket is on autopilot (repository-wide, kept out of scope). Mitigation: implement with no
  ticket on autopilot (SPEC-0112's autopilot is off); if another session's ticket is on autopilot,
  block SPEC-0112 rather than work around the hook. The tests never go through the hook: they run a
  copy of the engine in a temp repository (below), so they are unaffected by the live tickets.
- **A path matches a module only by prefix** (`oms-core` vs `oms-core-x`): `within` requires an
  exact folder or a `/` boundary.
- **Windows separators / case**: `rel` and module folders are both built with `path.relative` and
  `\`→`/`; case is compared exactly, as the existing regex rules do.
- **A module with `cwd: "."`** would own the whole repository; `within` treats `''`/`.` as
  everything, which is the honest reading of that config (no such early-rule module in oms).
- **An agent on an early ticket can edit another ticket's module.** Accepted in the proposal
  (out of scope).

## Test Strategy

All tests go into `specs/tools/spec.test.mjs` (run by `node --test` in `specs/tools`, the
`spec-tooling` verify command), as a new group "SPEC-0112: early rule scoped to the ticket's modules".

**How they drive `hookPreTool`:** each test builds a fixture repository with the existing
`repoWith({ engine: NEW_ENGINE(), config: NEW_CONFIG() })` (a temp git repository holding the working
copy of `spec.mjs` and oms's real `specs/config.json`), creates fixture tickets with
`spec new "<title>" --modules …` and `spec autopilot <n> on`, and moves a ticket to another stage
with a small test helper `setStatus(repo, n, status)` that rewrites the `status:` line of that
ticket's `ticket.md` in the temp folder (the fixture is outside the hooked tree, and stages beyond
proposal cannot be reached without approvals). Each check pipes `hookInput(path)` into
`spec(repo, ['hook', 'pre-tool'], …)` and asserts the exit code and stderr. Paths need not exist.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (CLI in temp repo) | `spec.test.mjs` → `early rule spares other modules (SPEC-0112 AC-1)` | ticket SPEC-0001 at proposal, modules `oms-core`, autopilot on; `oms-price-service/src/main/java/A.java` → code 0, empty stderr |
| AC-2 | unit (CLI in temp repo) | `spec.test.mjs` → `early rule still blocks the ticket's own module (SPEC-0112 AC-2)` | same fixture; `oms-core/src/main/java/A.java` → code 2, stderr matches `^SPEC-0001 is in the proposal stage on autopilot, so implementation edits are blocked` |
| AC-3 | unit (CLI in temp repo) | `spec.test.mjs` → `early rule covers every module of the ticket at design and plan (SPEC-0112 AC-3)` | modules `oms-contracts,oms-core`, `setStatus` design: both `oms-contracts/src/main/avro/X.avsc` and `oms-core/src/main/java/A.java` → 2, message names SPEC-0001 and `design`; `setStatus` plan: `oms-core/...` → 2 with `plan` |
| AC-4 | unit (CLI in temp repo) | `spec.test.mjs` → `early rule covers a module's name and cwd folders (SPEC-0112 AC-4)` | modules `oms-ui` at proposal: `oms-ui/frontend/src/App.tsx` and `oms-ui/src/main/java/A.java` → 2 |
| AC-5 | unit (CLI in temp repo) | `spec.test.mjs` → `the message names the ticket that owns the module (SPEC-0112 AC-5)` | SPEC-0001 proposal `oms-core`, SPEC-0002 design `oms-streaming-service`, both autopilot: `oms-streaming-service/...` → 2, stderr starts `SPEC-0002 is in the design stage`; `oms-exchange-simulator/src/main/java/A.java` → 0 |
| AC-6 | unit (CLI in temp repo) | `spec.test.mjs` → `an early ticket without modules blocks every early path (SPEC-0112 AC-6)` | `spec new` without `--modules`, autopilot on: `oms-price-service/src/main/java/A.java` → 2 naming SPEC-0001 |
| AC-7 | unit (CLI in temp repo) | `spec.test.mjs` → `other rules are unchanged and the block ends at the plan gate (SPEC-0112 AC-7)` | `setStatus` implement, modules `oms-core`: `oms-core/src/main/java/A.java` → 0. With an early `oms-core` ticket, `oms-core/build/generated/X.java`, `specs/tools/spec.mjs`, `oms-knowledge-base/index.md` give the same code and stderr in a repo with `OLD_ENGINE()` (HEAD) as with `NEW_ENGINE()` (2/P-03, 2/autopilot tooling, 0) |

The existing tests stay green, in particular `OMS hook rules come from config and deny as before
(SPEC-0086 AC-2)` (its early ticket is in `oms-core` and it checks an `oms-core` path) and the
`siblingRepoChecks` (after the sibling installs are refreshed).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched; spec tooling only |
| P-02 | Specification before code, generated models only | n/a | no OpenAPI/Avro model involved; the proposal ACs are the spec |
| P-03 | Never edit generated code | n/a | no generated code touched; the P-03 hook rule itself is unchanged (AC-7) |
| P-04 | Contracts evolve compatibly | n/a | no API/Avro contract; the hook's input/exit-code interface and config schema are unchanged |
| P-05 | Every state change is recorded in the event log | n/a | no order state |
| P-06 | Kafka only through the transactional outbox | n/a | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | the hook is a stateless read of ticket files per call |
| P-09 | Commands and queries stay separate | n/a | no OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no order state machine; ticket stages unchanged |
| P-11 | Layering and conventions | comply | change stays in `spec.mjs` in its existing style; one shared helper (`moduleFolders`) instead of duplicating fingerprint's folder rule |
| P-12 | Jackson 3 only | n/a | Node.js tooling, no Java |
| P-13 | Errors and validation follow the framework specs | n/a | no OMS error responses; hook keeps exit 2 + one-line stderr |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | one `node --test` test per AC in `specs/tools/spec.test.mjs`, written before the hook change |
| P-15 | Observability | n/a | CLI hook, no service logging or metrics |
| P-16 | Security | comply | no secrets; hook input is parsed as before, paths stay repository-relative (outside paths are ignored as today) |
| P-17 | Simplicity and dependencies | comply | ~10 changed lines, no new dependency or config key; alternatives recorded above |
| P-18 | Modules build standalone | comply | `spec-tooling` verify (`node --test` in `specs/tools`) passes, including the sibling install checks after refreshing them |
| P-19 | Documentation follows behaviour | comply | `specs/README.md` Hooks section updated; no `oms-knowledge-base` page describes the hook |

## Knowledge Base Updates

None in `oms-knowledge-base/` — no page describes the spec hook. The hook's documentation is
`specs/README.md` (Hooks table row "Only while a ticket is on autopilot" and the "New hook rule"
bullet), updated in this ticket to say `early` rules apply only inside the early ticket's module
folders, or everywhere while it has no modules.
