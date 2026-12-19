# Proposal — SPEC-0157: Bind autopilot hooks to the owning session

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Several Claude Code sessions share this working tree, and the autopilot hooks cannot tell them
apart. A ticket on autopilot is a flag in `ticket.md`, and the hooks act on every session that
happens to run in the repository:

- **The Stop hook holds the wrong session.** It picks the first unfinished autopilot ticket and
  refuses to let *any* session end its turn, with a prompt about a ticket that session does not
  drive. The session can only stop again, and each such stop counts as a strike on the ticket.
  After `autopilot.maxIdleStops` (2) strikes the hook switches the ticket's autopilot off, so the
  session that does drive it loses its guardrails without notice.
- **The early edit block holds the wrong session.** Since SPEC-0112 it applies only inside the
  autopilot ticket's module folders, but still to every session. A second session that implements
  another, already planned ticket in the same module is refused until the first ticket passes its
  plan gate.

Evidence from the ticket logs: 30 tickets carry at least one line
`autopilot switched off: no progress` (38 lines in total). Two of them on 2026-12-17 were watched
as they happened: SPEC-0135 at 10:11, and SPEC-0139 at 21:59, where the idle stops of a session
that was only analysing the process switched off the autopilot of a ticket another session was
implementing. The maintainer works around this by running tickets one after the other, which is the
bottleneck the Goal names. This ticket is the precondition for the verify queue (SPEC-0158) and the
worktree pilot to pay off: both assume that two sessions can each run a ticket undisturbed.

If we do nothing, every additional parallel session makes autopilot less reliable, and the cheapest
safe way to work stays sequential.

## What Changes

- **A ticket on autopilot has an owning session.** The session whose agent runs
  `spec autopilot <id> on` (the first step of `/spec-run`) becomes the owner. The owner is kept in
  the ticket's local, git-ignored autopilot state, not in `ticket.md`.
- **The Stop hook acts only on the owner.** A session is held to the tickets it owns; of several, the
  first unfinished one. A stop in any other session passes at once and changes nothing: no strike,
  no log line, autopilot stays on.
- **The early edit block acts only on the owner.** Before the plan gate, the `early` rules of
  `hooks.deny` refuse edits inside the ticket's module folders for the owning session only. Other
  sessions edit those folders as if the ticket were not on autopilot.
- **A subagent counts as its session.** Tool calls of the owner's subagents carry the owner's
  session id and are held to the same rules.
- **Taking over is explicit.** Running `spec autopilot <id> on` in another session moves the
  ownership there and resets the strikes. `spec autopilot <id> off`, reaching `done`, a withdrawal
  and the archive release it.
- **A ticket without an owner behaves as today.** Autopilot switched on outside a Claude Code
  session (the developer cockpit's toggle, a terminal) or before this change has no owner: both
  hooks act on every session, as they do now. `/spec-run` in a session binds it.
- **The owner is visible.** `spec status <id>` shows the owning session next to `autopilot: on`,
  or that no session is bound, and `status --json` / `list --json` carry it as a new field
  (additive). The ticket log names the session when autopilot is switched on from one.
- **Unchanged:** the rules that hold for every session regardless of autopilot (generated code,
  stray contract folders, `ticket.md`, `evidence/`, the human-only commands), and the block on
  `specs/policies`, `specs/tools`, `specs/templates` and `specs/config.json`, which stays in force
  for every session while any ticket is on autopilot (see Open Questions).

## Scope

### In scope

- Recording, moving and releasing the owning session in the spec engine (`specs/tools/spec.mjs`).
- The Stop hook and the `early` rules of the PreToolUse hook acting on the owner only.
- Showing the owner in `spec status`, `--json` output and the ticket log.
- Tests for the above in `specs/tools/spec.test.mjs`.
- Documentation: `specs/README.md` (hooks table and autopilot text), the `spec-run` skill, and
  `oms-knowledge-base/delivery/spec-driven-development.md`.
- Refreshing the installed engine in `../developer-cockpit` and `../knowledge-server`
  (`spec install`), which the existing sibling-drift tests require.

### Out of scope

- Narrowing the block on policies, templates, tooling and gate config to the owner. It protects the
  gates of every running autopilot ticket; see Open Questions.
- Letting an autopilot ticket of module `spec-tooling` edit the engine it runs on. That still needs
  a human to switch its autopilot off for the implementation.
- Binding a session implicitly, for example on its first edit of a ticket document or its first
  `spec advance`. Ownership comes from `spec autopilot <id> on` only.
- Showing the owning session in the developer cockpit, or starting a session from it. The cockpit
  keeps working unchanged because the new JSON field is additive.
- The verify queue (SPEC-0158) and one worktree per ticket; they build on this ticket.
- That the PreToolUse hook matches the human-only commands anywhere in a command's text (noted in
  the SPEC-0153 review).
- Detecting that an owning session has ended. A ticket whose owner is gone holds nobody until a
  session takes it over with `/spec-run`; `spec status` shows which session it is bound to.

## Acceptance Criteria

Sessions are identified by the `session_id` that Claude Code passes to every hook. "Session A" and
"session B" below are two different ids; the hooks are exercised as `spec hook stop` and
`spec hook pre-tool` with the hook input on stdin, as Claude Code calls them.

- **AC-1** — Given a ticket at `proposal` with autopilot off, when session A's agent runs
  `spec autopilot <id> on` through the Bash or PowerShell tool, then `spec status <id> --json`
  reports autopilot on with session A as the owning session, `spec status <id>` shows that session
  next to `autopilot: on`, and the ticket log line for `autopilot on` names it.
- **AC-2** — Given a ticket on autopilot owned by session A and not finished, when the Stop hook
  runs for session A, then it refuses the stop (exit code 2) with the prompt that names the ticket
  and its next step, as today; and after `autopilot.maxIdleStops` further stops of session A without
  any change, autopilot is switched off with the log line `autopilot switched off: no progress …`.
- **AC-3** — Given the same ticket, when the Stop hook runs for session B any number of times, with
  and without `stop_hook_active`, then every run exits 0 without output, the ticket's autopilot
  stays on, its log is unchanged, and a following idle stop of session A is counted as session A's
  first, not as a later one.
- **AC-4** — Given an autopilot ticket before its plan gate, owned by session A, with a module whose
  folder an `early` rule of `hooks.deny` covers, when session A edits a file in that folder, then
  the PreToolUse hook denies the edit with the rule's message; when session B edits the same file,
  then the hook allows it.
- **AC-5** — Given two unfinished autopilot tickets, the first in ticket order owned by session A
  and the second by session B, when the Stop hook runs for session B, then it refuses the stop with
  a prompt that names the second ticket only, and the first ticket's strikes and autopilot flag are
  unchanged.
- **AC-6** — Given a ticket on autopilot with no owning session (switched on with
  `spec autopilot <id> on` outside a hook-observed tool call), when the Stop hook or an edit covered
  by an `early` rule runs for any session, then the hooks act as before this change (stop refused,
  strikes counted, edit denied), and `spec status <id>` states that no session is bound.
- **AC-7** — Given a ticket on autopilot owned by session A with one strike counted, when session
  B's agent runs `spec autopilot <id> on`, then session B is the owning session, the strike count is
  reset, the Stop hook refuses session B's stop and lets session A's stop pass.
- **AC-8** — Given a ticket on autopilot owned by session A, when `spec autopilot <id> off` is run,
  or the ticket reaches `done`, then the Stop hook lets session A stop, session A's edits covered by
  an `early` rule are allowed, and `spec status <id> --json` reports no owning session.
- **AC-9** — Given an autopilot ticket before its plan gate owned by session A, when a hook input
  carries session A's `session_id` together with an `agent_id` (a tool call of one of its
  subagents), then the PreToolUse hook denies an edit covered by an `early` rule exactly as for
  session A itself.
- **AC-10** — Given a ticket on autopilot owned by session A, when the Stop hook or the PreToolUse
  hook receives an input without a `session_id`, then the hooks act as before this change (stop
  refused, edit covered by an `early` rule denied), so a client that does not identify its session
  loses no guardrail.
- **AC-11** — Given any ticket on autopilot, owned or not, when session B, which owns no ticket,
  edits a file under `specs/policies/`, `specs/tools/`, `specs/templates/` or `specs/config.json`,
  then the PreToolUse hook denies the edit as today.
- **AC-12** — Given the repository after this change, when `node --test` runs in `specs/tools` and
  `node specs/tools/spec.mjs install --check` runs for `../developer-cockpit` and
  `../knowledge-server`, then all tests pass and both checks report no drift; and
  `specs/README.md`, the `spec-run` skill and
  `oms-knowledge-base/delivery/spec-driven-development.md` each state that the Stop hook and the
  early edit block act on the owning session only, and how a session takes a ticket over.

## Impact

| Area | Impact |
|---|---|
| Modules | `spec-tooling` (engine, tests, README, `spec-run` skill), `oms-knowledge-base` (process overview page). The sibling repositories `../developer-cockpit` and `../knowledge-server` receive the refreshed engine and skill through `spec install`. |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none. The owner is kept in the ticket's `.autopilot.json`, which is already git-ignored; no migration, tickets in flight start without an owner. |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | The developer cockpit reads `list --json` / `status --json`; the new field is additive and it ignores unknown fields. Its autopilot toggle keeps working and produces a ticket without an owner. |
| Knowledge base | `oms-knowledge-base/delivery/spec-driven-development.md` (hooks paragraph). `specs/README.md` and `.claude/skills/spec-run/SKILL.md` are process documentation in the `spec-tooling` module. |

## Open Questions

- [resolved] How does the engine learn which session switches autopilot on? → The hook input
  carries `session_id`, and the PreToolUse hook already sees every Bash and PowerShell command
  before it runs, including `spec autopilot <id> on`. Claude Code documents no environment variable
  with the session id for tool commands, so the binding goes through the hook. The mechanism is a
  design decision.
- [resolved] Should the block on policies, templates, tooling and gate config also become
  owner-only? → assumption: no. The Goal names the Stop hook and the early edit block. That block
  protects the gates every running autopilot ticket is judged by, whoever edits them, so narrowing
  it would loosen a guardrail the Goal does not ask to loosen. It stays as it is (AC-11) and can be
  revisited in a ticket of its own; say so at the approval if you want it in this one.
- [resolved] What should a ticket without an owner do: hold every session as today, or hold nobody?
  → assumption: as today. It keeps tickets in flight and the cockpit toggle working without a
  migration, and no guardrail disappears silently. The cost is that the cross-session prompts remain
  for tickets that were never started with `/spec-run`; `spec status` shows that case.
- [resolved] Do a session's subagents share its `session_id`? → assumption: yes. The hooks
  reference lists `session_id` among the common input fields and adds `agent_id` / `agent_type` for
  subagent calls, without stating it outright. The implementation checks it against a real
  subagent call and records the result in verification.md; if it does not hold, the ticket goes
  back to design.
- [deferred] Does `session_id` survive `--resume`, `/clear` and context compaction? → Not
  documented. Safe to defer: if the id changes, the ticket is bound to a session that no longer
  exists and holds nobody, and `/spec-run <id>` in the new session rebinds it (AC-7). The design
  records what is observed.
