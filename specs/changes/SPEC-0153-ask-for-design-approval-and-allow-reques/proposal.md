# Proposal — SPEC-0153: Ask for design approval and allow requesting changes

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The requester reviews every design before planning, but the workflow does not know that.
`specs/config.json` has `approvals.design: false`, so the design gate advances straight to the plan
stage. Agents therefore hold the ticket with `spec block "design ready for review"`. Since
1 December 2026 that happened on 56 of 57 finished tickets, and in 56 of the 61 holds on record the
agent had already advanced, so the ticket showed as **blocked at plan**: red in the cockpit, counted
under Blocked and not under Awaiting approval, with an Unblock button where Approve belongs. A block
is meant for "something is wrong and a human must resolve it"; a design that is ready for review is
the opposite.

The second gap is on the requester's side. A stage that awaits approval can only be approved. To
ask for changes the requester writes a `spec note` and unblocks (for the block workaround), or
explains in chat; neither wakes an agent that is waiting in `spec wait`, and nothing in the ticket
state says that feedback is outstanding. `spec reopen` does not fit either: it only moves to an
earlier stage and clears that stage's approval.

If nothing changes, every ticket keeps showing a false "blocked" for a median of 7 minutes (48 at
the 90th percentile), the Blocked count stays useless as a signal, and review feedback keeps
travelling outside the workflow.

## What Changes

- The design stage asks for approval. In oms, `approvals.design` is `true`: after the design gate
  passes, `spec advance` exits 3, the ticket stays at `design` with `awaiting: design`, and it moves
  to `plan` when the requester approves. Repositories installed from this engine from now on start
  with the same setting, because `spec install` copies the approvals of the source configuration.
- A new command, `spec request-changes <id> "<feedback>"`, for a stage that awaits approval. It
  records the feedback with the requester's name in the ticket log, clears the wait and leaves the
  ticket at the same stage, not approved. A running `spec wait` returns with that feedback.
- `spec status` (text and `--json`) and `spec list --json` show the outstanding feedback until the
  stage is submitted again with `spec advance`.
- Requesting changes is a human action, like approving and withdrawing: the PreToolUse hook denies
  it to agents.
- The `spec-design`, `spec-propose` and `spec-run` skills describe the approval stop as the normal
  end of the design stage and say how to continue after changes were requested. `specs/README.md`
  documents the command, the setting and the hook rule.
- A design that is reopened after its approval needs approval again, as a reopened proposal does
  today.
- developer-cockpit and knowledge-server get the refreshed engine (`spec install`), and
  `approvals.design: true` in their own `specs/config.json`.

No change is breaking: `--json` output gains a field, and no existing command changes its exit code
or output.

## Scope

### In scope

- `approvals.design: true` in oms, developer-cockpit and knowledge-server.
- `spec request-changes` in `specs/tools/spec.mjs`, its help text, its effect on `spec wait`,
  `spec status`, `spec list --json` and the Stop hook, and the PreToolUse rule that reserves it for
  humans.
- The skill and README texts named above.
- Refreshing the engine in the two sibling repositories so that `install <repo> --check` passes.

### Out of scope

- The cockpit's Request changes button and its display of the awaiting stage: DC-0011.
- Approvals that depend on the ticket type or module (for example no design approval for a `chore`).
- Requesting changes on a stage that is not awaiting approval; `spec reopen` stays the way to go
  back to an approved stage.
- A limit on the number of review rounds, and any structure for the feedback beyond one line of text.
- Changing how `spec block` works or migrating tickets that are blocked for a design review today;
  they are unblocked as before.

## Acceptance Criteria

- **AC-1** — Given a repository that uses the `approvals` of oms's `specs/config.json`, and a ticket
  at `design` whose design gate passes with no policy exception, when `spec advance <id>` runs, then
  it exits 3, the ticket's status is still `design`, `awaiting` is `design`, and the log has a line
  `design gate passed; awaiting human approval`; when `spec approve <id>` then runs, the ticket is at
  `plan`.
- **AC-2** — Given a ticket that awaits approval of its proposal or of its design, when
  `spec request-changes <id> "<feedback>"` runs, then it exits 0, `awaiting` is empty, the status is
  unchanged, the stage is not in `approvals`, and the log has a line
  `changes requested on <stage> by <git user>: <feedback>`.
- **AC-3** — Given changes were requested on a stage, when `spec status <id>` runs, then its output
  names the stage and the feedback, and `spec status <id> --json` and `spec list --json` carry
  `changesRequested` with `stage`, `feedback` and `by`; and when `spec advance <id>` afterwards
  passes the gate and exits 3 again, then `changesRequested` is `null` in both and the text output
  no longer shows the feedback.
- **AC-4** — Given `spec wait <id>` is running on a ticket that awaits approval, when
  `spec request-changes <id> "<feedback>"` runs, then the wait exits 0 and its output contains the
  ticket's stage and the `changes requested` log line with the feedback.
- **AC-5** — Given a ticket that is not awaiting approval (in progress at a stage, blocked, or
  done), or a call without feedback text, when `spec request-changes` runs, then it exits 1 with a
  message that says why (and names `spec reopen` for a ticket past the stage), and `ticket.md` is
  byte for byte unchanged.
- **AC-6** — Given the PreToolUse hook receives a Bash or PowerShell command that runs
  `spec.mjs request-changes`, when the hook runs, then it exits 2 with a message that requesting
  changes is the requester's action; a command that runs `spec.mjs note`, `status` or `advance` is
  still allowed.
- **AC-7** — Given an autopilot ticket on which changes were requested, when the Stop hook runs,
  then it exits 2 and names the ticket and its stage; given the same ticket awaiting approval again,
  then the Stop hook exits 0.
- **AC-8** — Given `specs/README.md` and the `spec-design`, `spec-propose` and `spec-run` skills,
  when they are read, then the README lists `spec request-changes` among the human-only commands and
  in the hook table and states that the design stage asks for approval, and `spec-run` and
  `spec-design` say that after `changes requested` the agent revises that stage's document and
  advances again.
- **AC-9** — Given developer-cockpit and knowledge-server are checked out next to oms, when
  `spec install <repo> --check` runs, then it exits 0, and each repository's `specs/config.json` has
  `approvals.design: true`; the check is skipped for a repository that is not checked out.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling (`specs/tools/spec.mjs`, its tests, `specs/config.json`, `specs/README.md`, the `spec-*` skills); oms-knowledge-base (one page, see below); the installed engine copies and `specs/config.json` in developer-cockpit and knowledge-server |
| Contracts (OpenAPI / Avro) | none. The CLI's `--json` output gains `changesRequested` (additive); the cockpit reads it in DC-0011 |
| Data (tables, migrations) | none. `ticket.md` front-matter gains optional keys for the outstanding feedback; tickets without them are read as before |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | developer-cockpit: unaffected until DC-0011 adds the button. It already shows `awaiting` for any stage with an Approve button |
| Knowledge base | `oms-knowledge-base/delivery/spec-driven-development.md`: the design gate asks for approval, and a stage can be sent back with feedback (corrected at the design stage; the row first said none). The full process documentation is `specs/README.md` |

## Open Questions

- [resolved] What is the command called? → assumption: `spec request-changes`, matching the cockpit
  button "Request changes" in DC-0011. A rename later touches the engine, the hook rule and two
  skills.
- [resolved] May an agent request changes on its own ticket? → assumption: no. The log line is read
  as the requester's decision, so the hook reserves the command for humans, as it does for approve
  and withdraw.
- [resolved] Does a design reopened after approval need approval again? → assumption: yes, the same
  rule as for the proposal (`spec reopen` clears approvals from that stage on). A design was
  reopened eleven times so far; each of those would have waited for approval once more.
- [resolved] Should developer-cockpit and knowledge-server ask for design approval too? →
  assumption: yes, the hold for design review was applied to every ticket whatever the repository.
  It is one line in each repository's own `specs/config.json` and can be set back there.
- [deferred] Should approvals depend on the ticket type, so that a `chore` skips the design
  approval? → safe to defer: the approval costs a median of 7 minutes, and `spec stats` (SPEC-0160)
  will show whether it is worth a rule.
