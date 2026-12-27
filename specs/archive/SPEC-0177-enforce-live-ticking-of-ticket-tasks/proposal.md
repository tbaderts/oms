# Proposal — SPEC-0177: Enforce live ticking of ticket tasks

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The maintainer follows tickets in the developer cockpit, which shows what is on disk: the ticked boxes
of `tasks.md`, the stage and the verify step. Agents often tick the boxes only when all the work is
done, so the ticket stands at 0 tasks for the whole implement stage and then jumps to verify.

The Claude Code session logs on the maintainer's machine, read on 2026-12-27, show how it happens:

- 57 shell lines name `tasks.md` and run `spec advance`. 35 of them also tick boxes in that same line.
- SPEC-0165: T-1 to T-8 of 9 tasks were ticked by one `sed`, in the line that ran `spec advance`.
- SPEC-0167: all 4 tasks were ticked in one line, which then ran `spec advance`.

The rule exists: `spec-implement` says to tick a task only when its verify check passes, and a saved
memory has asked for live ticking since 2026-12-24. Both are text that a long session loses from view.
The pre-tool hook sees every command, whatever the session still remembers. If nothing is done, the
task progress in the cockpit stays unreliable, and the maintainer cannot tell work from a stall.

## What Changes

- The pre-tool hook refuses a shell line that ticks a box in a ticket's `tasks.md` **and** runs
  `spec advance`. Nothing of the line runs.
- The refusal says why, and what to do: tick each task in a call of its own as soon as its verify check
  passes, and run `spec advance` in a later call.
- `spec-implement` and `specs/README.md` state the rule where they describe ticking and the hooks.

No command, exit code or output of the CLI changes for a human in a terminal, and ticking in the
developer cockpit works as before: hooks act on agent tool calls only.

## Scope

### In scope

- The decision of the pre-tool hook for lines of the Bash and PowerShell tools, for every ticket and
  session, with autopilot on or off.
- The rule's text in the `spec-implement` skill and in `specs/README.md`, and the knowledge base page
  on the workflow.
- The installed copies of the engine in developer-cockpit and knowledge-server.

### Out of scope

- **Late ticking in two calls.** An agent can tick every box in one call and run `spec advance` in the
  next. This ticket does not detect that; see Open Questions.
- `spec step` calls that are announced in a burst at the verify stage.
- What a line does not show: a script file that ticks boxes or advances the ticket.
- The rewrite of CLAUDE.md, which states the same rule and is separate work.
- Changes to the developer cockpit.

## Acceptance Criteria

In every criterion "the hook" is the pre-tool hook called with the tool input a Claude Code session
sends. "Ticks a box" means the line writes `[x]` for a task into a file named `tasks.md`. "Denies" means
exit code 2 with a message on stderr, "allows" means exit code 0.

- **AC-1** — Given a line that ticks a box with `sed -i` and runs `node specs/tools/spec.mjs advance <id>`
  after `&&`, `;` or a line break, in either order, when the hook sees it, then it denies it, and the
  message names `tasks.md`, `spec advance` and that each task is ticked in its own call when its verify
  check passes.
- **AC-2** — Given such a line in which the path of `tasks.md` is held in a shell variable, contains a
  wildcard, or is relative after `cd` into the ticket folder, or in which the box is ticked by `perl -i`
  or by a Python script in a here-document, when the hook sees it, then it denies it.
- **AC-3** — Given such a line in which `advance` runs through a shell function or variable that stands for
  the CLI, or inside `bash -c`, and given a PowerShell line that ticks with `Set-Content` and runs
  `spec.mjs advance`, when the hook sees it, then it denies it.
- **AC-4** — Given a line that ticks one or more boxes and does not run `spec advance`, and a line that runs
  `spec advance` and does not name `tasks.md`, when the hook sees them, then it allows each.
- **AC-5** — Given a line that runs `spec advance` and only reads `tasks.md` (`grep -c '\[x\]'`, `cat`), or
  writes a `tasks.md` in which every box is open, when the hook sees it, then it allows it.
- **AC-6** — Given a `git commit` message, an `echo` text or a here-document written to another file that
  mentions ticking `tasks.md` and `spec advance`, when the hook sees the line, then it allows it.
- **AC-7** — Given this repository, when `node --test tools/spec-hooks/check-hooks.test.mjs` runs, then a
  case sends a line of AC-1 through the hook command registered in `.claude/settings.json` and gets exit
  code 2 with that message.
- **AC-8** — Given developer-cockpit and knowledge-server, when the engine has been installed into them
  after this change, then `spec install <repo> --check` reports no drift for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | Claude Code sessions in oms, developer-cockpit and knowledge-server: the combined line is refused and has to be split |
| Knowledge base | `delivery/spec-driven-development.md` (Working with agents), `log.md`. Outside it: `specs/README.md` (Hooks), the `spec-implement` skill |

## Open Questions

- [deferred] Should the hook also refuse one call that ticks many boxes, without `spec advance`? → safe to
  defer: the goal names the combined line, and that was 35 of 57 lines. Ticking several boxes at once is
  right when one check proved them all, and a hook cannot tell that case from a late batch. The session
  logs show after a week or two whether agents only split the line; a stricter rule can then be a ticket.
- [resolved] What if the hook cannot read the line (an open quote)? → assumption: it allows it. Unlike the
  human-only commands this rule guards a habit, and a wrong refusal costs more than a missed case.
- [resolved] Does the rule depend on the stage or on autopilot? → assumption: no. Most tickets of this month
  ran with autopilot off, and a box ticked at the verify stage is progress too.
- [resolved] Does this ticket wait for SPEC-0165? → yes. It builds on the line reader of SPEC-0165, which is
  in its verify stage, so implementation starts after SPEC-0165 is committed.
