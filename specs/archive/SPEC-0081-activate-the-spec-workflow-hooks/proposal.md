# Proposal — SPEC-0081: Activate the spec workflow hooks

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The spec workflow depends on two Claude Code hooks implemented in `specs/tools/spec.mjs`:

- **PreToolUse** (`hook pre-tool`) blocks the following:
  - edits to generated code (P-03), stray contract folders (P-01), `ticket.md` and `evidence/`;
  - agent runs of `spec approve` and `spec withdraw`;
  - on autopilot, code edits before the plan gate and edits to policies, templates, tools and gate
    config.
- **Stop** (`hook stop`) keeps an autopilot agent working until its ticket is done, awaiting
  approval or blocked.

`specs/README.md`, `.claude/skills/spec-run/SKILL.md` and
`oms-knowledge-base/delivery/spec-driven-development.md` all describe these guardrails as active.
They are not. The reference registration exists only in `specs/tools/settings-hooks.json`. The
checked-in `.claude/settings.json` contains a single permission (`Bash(curl:*)`) and no `hooks` key,
and `.claude/settings.local.json` has none either. The OpenWiki run of 2026-11-28 found this gap
(`openwiki/workflows/spec-driven-development.md`).

As a result:

- nothing stops an agent from approving its own proposal, editing `ticket.md` or evidence, or
  writing code before its plan is approved;
- an autopilot run can end its turn mid-stage without being prompted to continue;
- the human approval gate, which the workflow relies on, is enforced only by the agent's goodwill.

This affects every agent session in the repository. Doing nothing leaves the documented process
unenforced while the docs claim otherwise.

## What Changes

- `.claude/settings.json` registers the two hooks exactly as in `specs/tools/settings-hooks.json`:
  - PreToolUse with matcher `Edit|Write|MultiEdit|NotebookEdit|Bash|PowerShell`, running
    `node "$CLAUDE_PROJECT_DIR/specs/tools/spec.mjs" hook pre-tool`;
  - Stop, running `… hook stop`.
- It also gains the reference's permission `Bash(node specs/tools/spec.mjs:*)`, so the CLI runs
  without prompts.
- The existing `Bash(curl:*)` permission is kept. No other setting changes.
- From the next Claude Code session in this repository, the guardrails are enforced. For example, an
  agent's `Edit` of a `ticket.md` is refused with the hook's message, and so is an agent's
  `node specs/tools/spec.mjs approve …`.
- `specs/README.md` → *Hooks* no longer tells readers to copy the reference file to enable the hooks.
  It states that they are registered in `.claude/settings.json` and that the reference file must be
  kept in step with it.
- `oms-knowledge-base/delivery/spec-driven-development.md` names where the hooks are registered.

No behaviour of any OMS service changes. **Not breaking** for any service or consumer. Agent sessions
become stricter, which is the intent.

## Scope

### In scope

- Merging the hook registration and the CLI permission from `specs/tools/settings-hooks.json` into
  `.claude/settings.json`, keeping existing settings.
- Proving, on this Windows workstation, that the registered command lines run and behave as the hooks
  intend:
  - deny with exit code 2 and a message where they should;
  - allow with exit code 0 elsewhere;
  - Stop blocks an unfinished autopilot ticket.
- Updating the two documents above so they match (P-19).

### Out of scope

- Changing what the hooks check, or `spec.mjs` itself. `specs/tools/` is frozen while this ticket is
  on autopilot, and the hook logic is not the problem.
- Hardening the hooks against shell-command file edits (`sed`, redirects). The README already says
  the hooks are guardrails, not a security boundary.
- `.claude/settings.local.json` and user-level settings.
- The spec-gates CI trigger (pull requests only) and the OpenWiki workflow. Those are separate
  findings for separate tickets.
- Editing the generated `openwiki/` pages. They will be refreshed by the next OpenWiki update.
- A permanent automated drift check between `settings-hooks.json` and `settings.json`. That would
  need a change to `specs/tools` or `rules.json`, which is frozen here. It can be a follow-up.

## Acceptance Criteria

- **AC-1** — Given the merged `.claude/settings.json`, when it is parsed as JSON and compared with
  `specs/tools/settings-hooks.json`, then it is valid JSON. Its `hooks` value equals the reference's
  `hooks` value exactly. Its `permissions.allow` contains every entry of the reference plus the
  previously present `Bash(curl:*)`, with no other keys removed or changed.
- **AC-2** — Given the PreToolUse command line exactly as registered in `.claude/settings.json`, run
  through bash with `CLAUDE_PROJECT_DIR` set to the repository root, when it receives a PreToolUse
  payload for an `Edit` of `specs/changes/SPEC-0081-activate-the-spec-workflow-hooks/ticket.md`, then
  it exits with code 2 and its stderr contains `ticket.md belongs to the requester`.
- **AC-3** — Given the same registered PreToolUse command, when it receives a `Bash` payload whose
  command is `node specs/tools/spec.mjs approve SPEC-0081` (and, separately, `… withdraw SPEC-0081
  x`), then each exits with code 2 and its stderr names the human gate (`Approvals are a human gate`,
  respectively `Withdrawing a ticket is the requester's decision`).
- **AC-4** — Given the same registered PreToolUse command, when it receives a payload for an `Edit`
  of a file outside every guarded path (for example `README.md`), then it exits with code 0 and
  writes nothing to stderr.
- **AC-5** — Given the same registered PreToolUse command and an active ticket on autopilot in the
  proposal, design or plan stage, when it receives an `Edit` payload for a file under `oms-core/`,
  then it exits with code 2 and its stderr says implementation edits are blocked until the plan gate
  passes.
- **AC-6** — Given the Stop command line exactly as registered and an active ticket on autopilot that
  is neither done, blocked nor awaiting approval, when it receives a Stop payload with
  `stop_hook_active: false`, then it exits with code 2 and its stderr contains `Autopilot:` and the
  ticket id. Given no such ticket, it exits with code 0.
- **AC-7** — Given the updated `specs/README.md` and
  `oms-knowledge-base/delivery/spec-driven-development.md`, when they are read, then neither
  instructs the reader to copy `settings-hooks.json` to enable the hooks. Both state that the hooks
  are registered in `.claude/settings.json`. `node tools/okf-check/okf-check.mjs oms-knowledge-base`
  exits 0.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base (one page). The main change is in `.claude/settings.json` and `specs/README.md`, which belong to no module |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. Every Claude Code session in this repository is subject to the guardrails once it picks up the settings |
| Knowledge base | `oms-knowledge-base/delivery/spec-driven-development.md` (where the hooks are registered). `specs/README.md` → Hooks. `openwiki/workflows/spec-driven-development.md` is generated and will be refreshed by OpenWiki, not edited |

## Open Questions

- [resolved] Should the hooks go into the shared `.claude/settings.json` or into the git-ignored
  `.claude/settings.local.json`? → `.claude/settings.json`, as the ticket's Goal says. The guardrails
  are a property of the repository's process, so every clone and session should get them.
- [resolved] How is verification evidence produced, given that no module in `specs/config.json`
  covers `.claude/`? → assumption: AC-1 to AC-6 are proven by a scripted check, a small Node script.
  It reads the command lines from `.claude/settings.json`, runs them through bash with crafted hook
  payloads, and asserts exit codes and messages. It is run at verify and its output is cited in
  `verification.md`. `spec verify`'s machine evidence covers the oms-knowledge-base module and the
  policy rules. The design chooses where the script lives. A drift guard inside `spec ci` is a
  follow-up (see Out of scope).
- [resolved] Do the registered command lines work on Windows, where `$CLAUDE_PROJECT_DIR` must be
  expanded by a POSIX shell? → assumption: yes. Claude Code runs hook commands through Git Bash on
  Windows, and AC-2 to AC-6 run them through bash for that reason. If verification shows otherwise,
  the ticket is blocked rather than the command rewritten. Changing the reference command would touch
  `specs/tools/`.
- [resolved] Does activating the Stop hook risk trapping sessions? → No, by design. It only acts
  while a ticket is on autopilot and not done, blocked or awaiting. It switches autopilot off after
  `autopilot.maxIdleStops` (2) idle continuations. A broken hook is reported and allowed, because
  `spec.mjs` catches and ignores hook errors.
- [resolved] When do running sessions pick up the change? → Claude Code reads hook settings at
  session start and asks for review of changed hooks in `/hooks`. Enforcement is guaranteed from the
  next session. This session may or may not pick it up, and that does not affect the ACs.
