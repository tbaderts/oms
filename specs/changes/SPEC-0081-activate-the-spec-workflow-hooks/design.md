# Design — SPEC-0081: Activate the spec workflow hooks

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

The two hooks are implemented in `specs/tools/spec.mjs`:

- `hook pre-tool` → `hookPreTool()`, around lines 934–975.
- `hook stop` → `hookStop()`, around lines 977–997.
- They are dispatched from `case 'hook'` around line 1048. A thrown error is caught, printed as
  `spec hook error (ignored)` and allowed.

Both read the Claude Code hook payload as JSON on stdin and deny by writing to stderr and exiting
with **code 2**. `spec.mjs` derives `ROOT` from its own location (`SPECS = <dir of spec.mjs>/..`,
`ROOT = dirname(SPECS)`) and reads `specs/config.json` and `specs/changes/*/ticket.md` relative to it.

`hookPreTool`:

- For a `tool_input.command` (Bash/PowerShell), it denies `spec.mjs approve|withdraw` and allows
  everything else.
- For a `tool_input.file_path` or `notebook_path`, it denies the following:
  - `build/generated*` (P-03);
  - `*/src/main/{openapi,avro}` outside oms-contracts (P-01);
  - `specs/{changes,archive}/*/ticket.md`;
  - `specs/{changes,archive}/*/evidence/`;
  - while any ticket is on autopilot: `specs/{policies,tools,templates}/` and `specs/config.json`;
  - while an autopilot ticket is in proposal, design or plan: `oms-*/` except `oms-knowledge-base/`.

`hookStop` finds the first active ticket with `autopilot: true` that is not done, blocked or
awaiting. If there is none it returns (exit 0). Otherwise it records a progress fingerprint in
`<ticket>/.autopilot.json`. It denies with an `Autopilot: <id> "<title>" is at stage …` message,
unless the agent has stopped `autopilot.maxIdleStops` times without progress, in which case it
switches autopilot off.

The reference registration is `specs/tools/settings-hooks.json`. It holds `permissions.allow`
(`Bash(curl:*)`, `Bash(node specs/tools/spec.mjs:*)`) and `hooks` (PreToolUse with matcher
`Edit|Write|MultiEdit|NotebookEdit|Bash|PowerShell`, and Stop). Both commands have the form
`node "$CLAUDE_PROJECT_DIR/specs/tools/spec.mjs" hook <kind>`.

The live `.claude/settings.json` holds only `permissions.allow: ["Bash(curl:*)"]`.
`.claude/settings.local.json` holds permissions and `enabledMcpjsonServers` and no hooks, and stays
untouched.

On this workstation, `bash` on PATH is Git Bash (`C:\Apps\Git\usr\bin\bash.exe`), but
`C:\Windows\System32\bash.exe` (WSL) also exists. A feasibility run of the registered PreToolUse
command through Git Bash, with `CLAUDE_PROJECT_DIR=C:\data\workspace\oms`, denied a `ticket.md` edit
with exit 2 and allowed a `README.md` edit with exit 0.

There is no existing automated test of `spec.mjs` in the repository. The closest pattern is
`tools/okf-check`, a small Node tool with tests under `tools/okf-check/test`, run from the repository
root with Node 22.

Read for this design:

- `specs/README.md` (Hooks, Policies).
- `oms-knowledge-base/delivery/spec-driven-development.md`.
- `oms-knowledge-base/delivery/testing.md`.
- `specs/policies/architecture-policies.md`.

## Approach

Three changes, none of them inside an `oms-*` code module or `specs/tools/`.

1. **Settings merge.** `.claude/settings.json` becomes the union of its current content and
   `specs/tools/settings-hooks.json`:

   ```json
   {
     "permissions": {
       "allow": [
         "Bash(curl:*)",
         "Bash(node specs/tools/spec.mjs:*)"
       ]
     },
     "hooks": { …copied verbatim from specs/tools/settings-hooks.json… }
   }
   ```

   The existing `Bash(curl:*)` stays first. Because the reference already contains it, the result is
   content-equal to the reference file. It is written by hand, as a reviewed diff, and not
   generated.

2. **Scripted check**, `tools/spec-hooks/check-hooks.test.mjs`, using `node:test` and
   `node:assert/strict` with no dependencies. Run it with `node --test tools/spec-hooks/check-hooks.test.mjs` from the
   repository root.

   - It reads `.claude/settings.json` and `specs/tools/settings-hooks.json`, asserts AC-1, and takes
     the two **registered** command strings from `.claude/settings.json`. It never hard-codes them,
     so the test proves what Claude Code will actually run.
   - It runs a command with `spawnSync(bash, ['-c', command])`, passing env
     `CLAUDE_PROJECT_DIR=<root>`, stdin set to the JSON payload, and capturing exit status and
     stderr.
   - **Choosing bash.** It uses `CLAUDE_CODE_GIT_BASH_PATH` if set. On Windows it otherwise derives
     Git for Windows' bash from `git --exec-path`, as `<git root>/bin/bash.exe`, falling back to
     `<git root>/usr/bin/bash.exe`. Elsewhere it uses `bash`. This avoids WSL's `bash.exe`, which
     Claude Code does not use.
   - **Read-only cases (AC-2, AC-3, AC-4)** run against the **real repository root**.
     `hookPreTool` never writes, so this is safe. Payloads use absolute `file_path` values, as the
     Edit tool sends them.
   - **Stateful cases (AC-5, AC-6)** run against a **fixture root** in `os.tmpdir()`. The fixture
     contains `specs/tools/spec.mjs`, copied byte for byte from the repository; `specs/config.json`,
     copied; and `specs/changes/SPEC-9999-fixture/ticket.md` with frontmatter `status`, `autopilot`,
     `awaiting` and `title`. `CLAUDE_PROJECT_DIR` points at the fixture. The real SPEC-0081 ticket
     and its `.autopilot.json` are never touched, and the result does not depend on SPEC-0081's
     current stage. The fixture is removed after the test. Git calls in `progressFingerprint` use
     `allowFail`, so a non-git fixture is fine.

3. **Docs (P-19):**
   - In `specs/README.md` → *Hooks*, replace "`specs/tools/settings-hooks.json` is the reference
     registration … Copy it to `.claude/settings.json` to enable the hooks, merging with any settings
     already there." with text saying that the hooks are registered in `.claude/settings.json` (from
     SPEC-0081), that `settings-hooks.json` is the reference copy kept in step with it, and that
     `node --test tools/spec-hooks/check-hooks.test.mjs` checks both.
   - In `oms-knowledge-base/delivery/spec-driven-development.md` → *Working with agents*, extend the
     hooks bullet with "registered in `.claude/settings.json`".

What-Changes mapping:

| What Changes bullet | Where |
|---|---|
| Hooks and permission registered | `.claude/settings.json` |
| Guardrails enforced from the next session | Same file. Proven by `tools/spec-hooks/check-hooks.test.mjs` |
| README no longer says "copy to enable" | `specs/README.md` |
| KB names the registration | `oms-knowledge-base/delivery/spec-driven-development.md` |

## Contract Changes

None. No OpenAPI or Avro contract is involved.

## Data & Persistence

None. No entity, table or changelog is involved.

## Events & Messaging

None. No order event, outbox message or topic is involved.

## Domain, State & Orchestration

None. No OMS state machine, task pipeline or validation rule is involved. The spec workflow's own
stage rules in `spec.mjs` are unchanged.

## Alternatives & Decisions

- **Decision: register in `.claude/settings.json`, the shared, committed file.** Rejected:
  `.claude/settings.local.json`, which is git-ignored and per developer, so other clones would get no
  guardrails. Rejected: user-level `~/.claude/settings.json`, which would apply to every repository
  and is invisible to the project. The Goal asks for `.claude/settings.json`, and the proposal
  resolved this.
- **Decision: copy the reference `hooks` verbatim.** Rejected: rewriting the commands for Windows,
  for example as a PowerShell `& node "$env:CLAUDE_PROJECT_DIR\…"`. Claude Code runs hook commands
  through Git Bash on Windows, the feasibility run shows the POSIX form works, and changing the
  reference would touch `specs/tools/`, which is frozen and out of scope.
- **Decision: the check lives in `tools/spec-hooks/` as a `node:test` file.** Rejected: putting it in
  the ticket folder, because it would be archived with the ticket and stop being repeatable.
  Rejected: putting it under `specs/tools/`, which is frozen during autopilot and part of the
  workflow's own tooling. Rejected: adding a drift rule to `rules.json` or `spec ci`, which is
  frozen, and proposed as a follow-up. `node:test` is built into Node 22, which the repository
  already requires for `tools/okf-check`. **No new dependency, no build change** (P-17).
- **Decision: test stateful hooks against a fixture copy of `spec.mjs`.** Rejected: driving the real
  SPEC-0081 into specific stages, which is impossible without skipping gates. Rejected: mocking
  `activeTickets`, which would not exercise the registered command line. The copy is byte-identical,
  so it is the code under test. AC-2 to AC-4 still run the real file.
- **Changed during implementation: name the test file in the run command.** The design said
  `node --test tools/spec-hooks/`. Node 22's `--test` does not take a directory (it reports
  `Cannot find module …\tools\spec-hooks`), so the command is now
  `node --test tools/spec-hooks/check-hooks.test.mjs`. Nothing else changes.

## Risks & Mitigations

- **The hook blocks legitimate work.** A false deny could stall a session. Mitigation: the hook logic
  is unchanged, already used where registered by hand, and AC-4 asserts that unrelated edits pass. A
  thrown error is allowed, not denied.
- **The Stop hook traps a session.** It only acts on an autopilot ticket that is not finished, and
  gives up after `maxIdleStops` (2). AC-6 covers both the deny and the no-ticket allow.
- **Latency.** Every Bash, PowerShell and Edit call now spawns `node spec.mjs`, which is about
  0.1–0.3 s. This is accepted: the guardrails are the point, and the matcher already limits the hook
  to mutating tools and shells.
- **Wrong bash on Windows.** WSL's `bash.exe` would not see `C:\…` paths the same way. The test
  resolves Git Bash explicitly. Claude Code itself uses Git Bash, configurable with
  `CLAUDE_CODE_GIT_BASH_PATH`.
- **Drift between the reference and the live settings.** AC-1 is asserted by the check, so drift
  fails `node --test tools/spec-hooks/check-hooks.test.mjs`. A CI-enforced guard is a follow-up.
- **Running sessions.** Changes may need review in `/hooks` or a new session. This is documented in
  the proposal and has no effect on the ACs.

## Test Strategy

All tests are in `tools/spec-hooks/check-hooks.test.mjs` (`node --test tools/spec-hooks/check-hooks.test.mjs`). They are
written before the settings merge, so AC-1 and the registered-command cases fail first.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | check-hooks.test.mjs#"settings.json registers the reference hooks and keeps existing permissions" | Valid JSON. `hooks` deep-equals the reference's `hooks`. `permissions.allow` ⊇ reference ∪ {`Bash(curl:*)`}. Top-level keys = previous keys ∪ {`hooks`} |
| AC-2 | integration (process) | check-hooks.test.mjs#"pre-tool denies editing a ticket.md" | Registered PreToolUse command via Git Bash, real root, Edit of `<root>/specs/changes/SPEC-0081-…/ticket.md` → status 2, stderr contains `ticket.md belongs to the requester` |
| AC-3 | integration (process) | check-hooks.test.mjs#"pre-tool denies spec approve and spec withdraw" | Bash payloads `node specs/tools/spec.mjs approve SPEC-0081` and `… withdraw SPEC-0081 x` → status 2 each. stderr contains `Approvals are a human gate` and `Withdrawing a ticket is the requester's decision` respectively |
| AC-4 | integration (process) | check-hooks.test.mjs#"pre-tool allows an unguarded edit" | Edit of `<root>/README.md` → status 0, empty stderr |
| AC-5 | integration (process) | check-hooks.test.mjs#"pre-tool blocks code edits before the plan gate on autopilot" | Fixture with an autopilot ticket at `design`. Edit of `<fixture>/oms-core/x.java` → status 2, stderr contains `implementation edits are blocked until the plan gate passes` |
| AC-6 | integration (process) | check-hooks.test.mjs#"stop blocks an unfinished autopilot ticket and allows otherwise" | Fixture with autopilot ticket SPEC-9999 at `implement`, payload `{"stop_hook_active":false}` → status 2, stderr contains `Autopilot:` and `SPEC-9999`. Fixture with `autopilot: false` → status 0 |
| AC-7 | review + tool | verification.md (doc review) + `node tools/okf-check/okf-check.mjs oms-knowledge-base` | Neither doc says to copy `settings-hooks.json` to enable the hooks. Both say they are registered in `.claude/settings.json`. okf-check exits 0 |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contracts touched |
| P-02 | Specification before code, generated models only | n/a | No models or APIs. The "spec" here is the reference `settings-hooks.json`, which is copied verbatim |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contracts touched |
| P-05 | Every state change is recorded in the event log | n/a | No order state involved |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka involved |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema involved |
| P-08 | Concurrency and idempotency are explicit | n/a | No OMS data paths. The test fixture is a private temp dir, so concurrent test runs do not share state |
| P-09 | Commands and queries stay separate | n/a | No APIs involved |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No OMS state transitions involved |
| P-11 | Layering and conventions | comply | The check follows the `tools/okf-check` convention: a Node tool under `tools/<name>/`, run from the repository root |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No OMS API errors involved |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | AC-1 to AC-6 have `node:test` cases written before the merge. AC-7 is a document AC, proven by review plus okf-check |
| P-15 | Observability | n/a | No runtime service behaviour changes |
| P-16 | Security | comply | No secrets added. The new permission only allows the repository's own CLI. The hooks strengthen the human approval boundary |
| P-17 | Simplicity and dependencies | comply | One settings merge, one dependency-free test file, two doc edits. No new library or build change (see Alternatives) |
| P-18 | Modules build standalone | n/a | No module build touched |
| P-19 | Documentation follows behaviour | comply | `specs/README.md` → Hooks and `oms-knowledge-base/delivery/spec-driven-development.md` are updated. Generated `openwiki/` pages are not hand-edited |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/spec-driven-development.md`: the "Working with agents" hooks bullet
  names `.claude/settings.json` as where the hooks are registered.
- Outside the KB: `specs/README.md` → *Hooks* drops the "copy to enable" instruction and points to
  the live registration and the check.
- Not edited: `openwiki/workflows/spec-driven-development.md`, which is generated. The next OpenWiki
  update will refresh its "hooks are not active" note.
