# Proposal — SPEC-0158: Queue verify runs that share a module

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Two `spec verify` runs cannot share a module or a loaded machine, so the maintainer runs tickets
one after the other.

- **Two runs in one module destroy each other.** `spec verify` runs `./gradlew check` for 5 to 16
  minutes. Another session's Gradle run in the same checkout deletes `oms-core/build` mid-run, and
  the first run fails with `NoSuchFileException`. This happened on 2026-11-08 with SPEC-0048 and
  SPEC-0024.
- **Heavy runs slow each other until tests time out.** The oms-core integration tests start
  Testcontainers. With several heavy runs on the machine they time out (SPEC-0113; five test
  classes are known for it).
- **Today's answer is a manual quiet window.** Sessions ask each other to pause before a final
  verify.

The maintainer decided on 2026-12-19 to move to one branch per ticket, and SPEC-0159 pilots one
worktree per ticket. A worktree gives each ticket its own build output, which removes the first
problem between worktrees. It does not remove the second: several oms-core runs still share one
machine. The queue therefore has to work across the worktrees of a repository, not only inside
one checkout.

If nothing is done, running tickets in parallel keeps producing failed verify runs, each of which
costs a full re-run.

## What Changes

- **`spec verify` waits for a module that another run is using in the same checkout.** It starts
  when that run has released the module.
- **A module can be marked as heavy in `specs/config.json`.** Only one run on the machine uses a
  heavy module at a time, across all checkouts and worktrees of the repository. In oms, oms-core
  is heavy.
- **Runs that share nothing run at the same time.** So do runs of the same module in different
  worktrees, when the module is not heavy.
- **Waiting runs are served in the order they arrived.**
- **A queued run is visible.** `spec status` shows `queued behind SPEC-0142 (oms-core)`, and
  `status --json` and `list --json` carry the state `queued` with the ticket and the module it
  waits behind.
- **A run that died does not block the queue.** When the process that holds a module is gone, the
  next run takes over without a manual step.
- **`spec verify --no-wait`** exits at once with its own exit code when it would have to wait, for
  callers that prefer to do something else.
- Waiting time is not counted in a command's duration or in the time estimates of SPEC-0154.

## Scope

### In scope

- The queue in `specs/tools/spec.mjs`, across sessions, checkouts and worktrees of one repository
  on one machine.
- The `heavy` marking in `specs/config.json`.
- The queued state in the status output and the JSON.
- The engine's tests, `specs/README.md`, the `spec-verify` skill, the knowledge-base delivery page
  and the installed engine in the sibling repositories.

### Out of scope

- **Runs of a module's commands outside `spec verify`** (a Gradle run in a terminal or an IDE).
  The queue sees only `spec verify`.
- **A queue across repositories or machines.**
- **Priorities.** First come, first served.
- **Running several modules of one run at the same time.** That is SPEC-0155.
- **Showing the queue in the developer cockpit.** The JSON is additive; a cockpit ticket can use
  it.
- **Deciding which tickets to start.** That is a later runner's job; this ticket makes `spec
  verify` safe to start at any time.

## Acceptance Criteria

- **AC-1** — Given a verify run of ticket A that is using a module, when a verify run of ticket B
  with the same module starts in the same checkout, then B's commands start only after A's have
  ended, and both runs write their own evidence with their own result.
- **AC-2** — Given two runs in one checkout whose modules do not overlap and are not heavy, when
  both start, then their commands run at the same time.
- **AC-3** — Given a module marked heavy, when two runs that include it start in two worktrees of
  the repository, then their commands for it do not overlap.
- **AC-4** — Given a module that is not heavy, when two runs that include it start in two
  worktrees, then they run at the same time.
- **AC-5** — Given a queued run, when `spec status` and `status --json` are read, then they show
  the state `queued`, the ticket it waits behind and the module.
- **AC-6** — Given three runs that need the same module and arrive as A, B, C, when A ends, then B
  runs before C.
- **AC-7** — Given a run that holds a module and whose process is killed, when another run waits
  for that module, then the waiting run starts within 10 seconds, and no file has to be removed by
  hand.
- **AC-8** — Given a queued run that is interrupted, when the run ahead of it ends, then the run
  behind it starts, and the interrupted run holds nothing.
- **AC-9** — Given a run that needs modules X and Y and another that needs Y and X, when both
  start at the same time, then both complete.
- **AC-10** — Given a run that waited 60 seconds in the queue, when its evidence is read, then no
  command's duration includes the wait.
- **AC-11** — Given a module in use, when `spec verify --no-wait` is run for a ticket that needs
  it, then it exits at once with the documented exit code, runs no command and writes no evidence.
- **AC-12** — Given the engine's tests, when they run on Windows and on Linux, then the queue
  tests pass on both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. `specs/config.json` gains `heavy` on a module; the queue's working state is local and not committed |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | `status --json` and `list --json` gain the state `queued` and its fields (additive). The developer cockpit shows an unknown verify state as it does today until a cockpit ticket uses it. developer-cockpit and knowledge-server get the refreshed engine |
| Knowledge base | `specs/README.md` (Following a verification), `oms-knowledge-base/delivery/spec-driven-development.md` |

## Open Questions

- [resolved] Is the queue still needed once each ticket has its own worktree? → yes, for the heavy
  modules. Worktrees separate the build output, not the machine. The queue is designed to work
  across worktrees for that reason.
- [resolved] Does a consumer of a changed contract module queue too? → yes. A run holds every
  module its commands run in, the `impacts` modules included.
- [resolved] How does this fit SPEC-0155, which runs independent modules of one run at the same
  time? → SPEC-0155 orders the modules inside one run; this ticket orders runs against each
  other. A module is held while any of its commands runs. SPEC-0155 lands first, as it is in
  progress.
- [resolved] Is a heavy module exclusive against every other run, or only against itself? →
  assumption: only against itself. Two light runs next to one oms-core run are fine on the
  current machine. A machine-wide limit can follow if the pilot of SPEC-0159 shows the need.
- [deferred] A run that waits very long. → It waits until it is interrupted. `--no-wait` is there
  for callers that must not block.
