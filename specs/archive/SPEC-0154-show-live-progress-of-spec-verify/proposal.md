# Proposal — SPEC-0154: Show live progress of spec verify

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Verification is the longest stretch of a ticket in which nothing can be seen. `spec verify` runs
each module's verify commands one after the other, each synchronously into a log file, and reports
only when all of them are finished (`cmdVerify` in `specs/tools/spec.mjs`). While it runs, the
ticket folder holds the previous run's `evidence/last-run.json` and a growing log, and `spec status`
and the developer cockpit show the old evidence or none. The agent's steps after the run (tracing
the acceptance criteria, the policy review, the independent review, the write-up) leave no trace at
all until `verification.md` appears.

Evidence from the process analysis of 2026-12-17 and from the last two tickets:

- 371 verify runs for 137 finished tickets. The `oms-core` command `./gradlew check` took 460 s at
  the median and 895 s at the 90th percentile; a ticket that touches `oms-contracts` runs every
  consuming module after it.
- SPEC-0157 on 2026-12-18: three verify runs of about two and a half minutes each, and two review
  rounds of nine and four minutes, during which the ticket showed `verify` with nothing else.

The requester cannot tell a run that is on its fourth of six commands from one that hangs, or a
review that is still working from a session that stopped. The only way to find out is to open the
log files or to ask the session. If we do nothing, each long verification stays a blind wait, and
the cockpit ticket DC-0012 ("Show live verify progress") has nothing to read.

## What Changes

- **`spec verify` records where it is.** While it runs, a progress file in the ticket's `evidence/`
  folder names the run's state, the step, the command that is running with its module and its
  position among the run's commands, when the run and the command started, the command's log file
  and how long the command is expected to take.
- **Expected duration comes from earlier runs.** It is the median duration of the successful
  earlier runs of the same command in the same module, taken from the `evidence/last-run.json`
  files of this repository's tickets. Without an earlier run it is unknown, and shown as such.
- **`spec status` shows it.** The text output gains one line while a run is in progress, with the
  command, its position, the elapsed time and the expected duration. `status --json` and
  `list --json` carry the same facts in a new `verify` field (additive), which is what the cockpit
  reads.
- **A run that ended or died is told apart from a running one.** When the run finishes, the
  progress records the result. A run whose process is gone without having finished is shown as
  interrupted, with the command it stopped at, not as running.
- **The agent's verify steps are visible too.** A new command, `spec step <id> <step> ["note"]`,
  lets the agent say which step of the verify stage it is on: `trace` (acceptance criteria),
  `policy` (policy review), `review` (independent review) or `write-up` (verification.md). `spec
  status` and the JSON show that step, its position among the verify steps, the note and the time
  since it began. The `spec-verify` skill tells the agent to announce each step.
- **The progress is local working state.** It is not committed, does not make the evidence stale,
  cannot be edited by agents (it lies under `evidence/`), and is removed when the ticket is
  archived. `evidence/last-run.json`, the verdict evidence, keeps its format.

## Scope

### In scope

- Writing and reading the progress in the spec engine (`specs/tools/spec.mjs`): `spec verify`, the
  new `spec step`, `spec status`, `status --json`, `list --json`.
- The expected duration per command from earlier runs.
- Detecting a run that did not finish.
- Tests for the above in `specs/tools/spec.test.mjs`.
- The `spec-verify` skill (announce each step), `specs/README.md` (commands, what `spec status`
  shows, the `--json` field), `oms-knowledge-base/delivery/spec-driven-development.md`.
- The ignore rule for the progress file in this repository and in the two sibling repositories,
  and the refreshed engine there (`spec install`).

### Out of scope

- Showing the progress in the developer cockpit (DC-0012). This ticket delivers the facts it reads.
- Queuing runs that share a module, and showing that a run is queued (SPEC-0158). The progress
  states are chosen so that a queued state can be added without changing the others.
- Evidence per module and concurrent module runs (SPEC-0155). The progress describes one command
  at a time, as the run works today.
- Reviewing before the full verify run (SPEC-0156).
- An expected duration for the agent's steps. They show the elapsed time only; `spec stats`
  (SPEC-0160) is where step durations would be measured first.
- Enforcing that the agent announces its steps. The skill asks for it; no gate checks it.
- Streaming a command's output to the terminal, or a `--watch` mode for `spec status`. The log
  file a command writes to is named in the progress and can be followed with any tool.
- Refusing a second `spec verify` for a ticket while one is running (part of SPEC-0158).

## Acceptance Criteria

- **AC-1** — Given a ticket whose module has two verify commands, when `spec verify` is running
  the second one, then `spec status <id> --json` has a `verify` field with the state `running`, the
  step `commands`, the command's text and module, its position (2 of 2), the start times of the run
  and of the command, and the command's log file relative to the ticket folder; and `list --json`
  has the same `verify` field for that ticket.
- **AC-2** — Given the same running verify, when `spec status <id>` is read, then its output has
  one line that names the running command with its module, its position among the run's commands,
  the elapsed time of the command and its expected duration, or says that there is no earlier run
  to estimate from.
- **AC-3** — Given earlier `evidence/last-run.json` files of tickets in `specs/changes` and
  `specs/archive` in which the same command of the same module succeeded in 10, 20 and 60 seconds
  and failed once after 300 seconds, when `spec verify` runs that command, then the progress gives
  its expected duration as 20 seconds; and given no earlier successful run of a command, then its
  expected duration is `null` in the JSON.
- **AC-4** — Given a verify run that has finished, when `spec status <id> --json` is read, then
  `verify.state` is `passed` or `failed` to match the run's result, no command is reported as
  running, the text output shows no in-progress line, and `evidence/last-run.json` has exactly the
  fields it had before this change.
- **AC-5** — Given a verify run whose process was killed while a command was running, when
  `spec status <id>` and `spec status <id> --json` are read, then the state is `interrupted` and
  names the command the run stopped at, and neither output shows the run as running.
- **AC-6** — Given a ticket at the verify stage with a finished run, when the agent runs
  `spec step <id> review "second round"`, then `spec status <id>` shows the independent review as
  the current verify step with its position among the verify steps, the note and the time since it
  began, and `status --json` has the step, the note and the step's start time in `verify`; and when
  `spec step` is run with a step name that does not exist, then it exits 1, names the valid steps
  and changes nothing.
- **AC-7** — Given a ticket with an announced verify step, when the ticket leaves the verify stage
  (it advances to done, or is reopened at an earlier stage) or a new `spec verify` run starts, then
  the announced step is no longer shown.
- **AC-8** — Given a ticket whose verify run has passed and left a progress file, when
  `git status` is read, an agent tries to edit the file, and the ticket is archived, then git does
  not list the file as untracked or changed, `status --json` still reports the evidence as fresh,
  the PreToolUse hook denies the edit, and `spec archive` leaves no progress file in the archived
  folder.
- **AC-9** — Given the repository after this change, when `node --test` runs in `specs/tools` and
  `node specs/tools/spec.mjs install --check` runs for `../developer-cockpit` and
  `../knowledge-server`, then all tests pass and both checks report no drift; git ignores the
  progress file in both sibling repositories; and `specs/README.md` documents `spec step` and the
  `verify` field, the `spec-verify` skill tells the agent to announce each step with `spec step`,
  and `oms-knowledge-base/delivery/spec-driven-development.md` says that a running verification
  can be followed with `spec status`.

## Impact

| Area | Impact |
|---|---|
| Modules | `spec-tooling` (engine, tests, README, `spec-verify` skill), `oms-knowledge-base` (process overview page). The sibling repositories `../developer-cockpit` and `../knowledge-server` receive the refreshed engine and skill through `spec install`, and one ignore rule each. |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none. One new local file per ticket under `evidence/`, ignored by git; `evidence/last-run.json` is unchanged. |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | The developer cockpit reads `list --json` / `status --json`; the new `verify` field is additive and it ignores unknown fields until DC-0012 uses it. Its file watcher sees the progress file change; see Open Questions. |
| Knowledge base | `oms-knowledge-base/delivery/spec-driven-development.md` (one sentence on following a running verification). `specs/README.md` and `.claude/skills/spec-verify/SKILL.md` are process documentation in the `spec-tooling` module. |

## Open Questions

- [resolved] Where does the expected duration come from? → assumption: the median of the
  successful earlier runs of the same command in the same module, read from the `last-run.json`
  files the tickets already keep. No new store. It reflects this machine and this repository's
  recent history, and is shown as "about"; a first run of a command has no estimate.
- [resolved] How does the engine learn which step the agent is on after the run? → assumption: the
  agent says so with `spec step`, because nothing in the ticket folder changes while it traces
  acceptance criteria or waits for the reviewer. The step is only as current as the agent's last
  announcement; the elapsed time next to it makes a stale one visible. Guessing the step from the
  state of `verification.md` was considered and dropped as unreliable.
- [resolved] Does the Goal's "expected duration" also apply to the agent's steps? → assumption: no.
  It applies to the commands of the run, where earlier runs give a figure. The agent's steps show
  the elapsed time. Say so at the approval if you want an estimate there as well; it would need the
  step durations to be kept first (SPEC-0160).
- [resolved] How often may the progress file change? → assumption: only when the state, the step or
  the command changes, not on a timer. The reader computes the elapsed time from the start time, so
  the cockpit's watcher on `specs/` gets a handful of events per run, not one per second.
- [deferred] Should a second `spec verify` for the same ticket be refused while one is running? →
  Safe to defer: it is the queueing question of SPEC-0158. Until then a second run overwrites the
  first one's progress and logs, as it overwrites the logs today.
