# Proposal — SPEC-0164: Keep a duration history per verify command

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

While a verification runs, `spec status` and the developer cockpit show how long each command is
expected to take (`expectedSeconds`, shown as "of about 2m30s"). A person deciding whether a run
hangs reads that number.

The engine computes it as the median of up to 20 earlier successful runs of the command, and it
finds those runs in each ticket's `evidence/last-run.json`. That file is overwritten by every
run, so the samples are one per ticket: the latest run of every ticket that still has evidence.

- A command that got slower stays underestimated until most of those tickets have been verified
  again. The ticket Goal gives the case: the engine's test suite was estimated at 31 s and took
  154 s, because the estimate still came from tickets verified when the suite was small.
- Ten runs of one ticket count as one sample; the nine before the last are lost.
- A module reused from an earlier run (SPEC-0155) is copied into the new `last-run.json`, so one
  execution is found again under a newer run.

Who is affected: the maintainer, and an agent, watching a run. If nothing is done, estimates stay
wrong for weeks after a suite grows, and a healthy run looks stuck.

## What Changes

- The engine keeps a history of command executions: every command that `spec verify` executes
  adds its module, command, duration and exit code.
- The expected time of a command is the median of its 5 most recent successful executions in
  that history, whatever ticket they ran for.
- A command without history is estimated from the tickets' `last-run.json` files as today, but a
  reused entry no longer counts as an execution.
- The history is local to the checkout, like the run logs: git does not see it, and it does not
  make any evidence stale.

## Scope

### In scope

- Recording executions, computing `expectedSeconds` from them, and the fallback.
- A bound on the history's size.
- The ignore rule for the history file in this repository, the description in `specs/README.md`,
  tests in the engine's suite, and the installed copies in developer-cockpit and knowledge-server.

### Out of scope

- Showing the history (a chart, a `spec` command). SPEC-0160's `spec stats` reports durations
  from evidence and is not changed.
- Estimating the policy check or the agent steps, which have no expected time today.
- Sharing the history between checkouts or machines.
- The queue and the liveness signs of SPEC-0158. They do not use the expected time.

## Acceptance Criteria

- **AC-1** — Given a command whose history holds successful executions of 30, 31, 30, 150, 152,
  155, 154 and 153 seconds, oldest first, when `spec verify` starts a run with that command, then
  its `expectedSeconds` in `spec status --json` is 153.
- **AC-2** — Given a ticket verified three times with `--all`, when the third run has ended, then
  the history holds three executions of each of its commands, with module, command, seconds, exit
  code and end time.
- **AC-3** — Given a run in which one module is reused and one is executed, when it has ended,
  then the history gained entries for the executed module's commands only.
- **AC-4** — Given a command whose two most recent executions failed and whose earlier ones took
  40 seconds, when a run starts, then its `expectedSeconds` is 40: failed executions are recorded
  and not used.
- **AC-5** — Given a command without history and three tickets whose `last-run.json` hold a
  successful entry for it of 10, 20 and 60 seconds, the 10-second one marked `reused`, when a run
  starts, then its `expectedSeconds` is the median of the two entries that are not reused, 40 by
  the existing rounding of an even count.
- **AC-6** — Given a command with neither history nor an earlier `last-run.json` entry, when a
  run starts, then its `expectedSeconds` is null and `spec status` says there is no earlier run
  to estimate from, as today.
- **AC-7** — Given a history of 1,000 executions of one command, when another execution is
  recorded, then the history holds at most 50 executions of that command, the most recent ones.
- **AC-8** — Given two `spec verify` runs of different tickets that end within the same second,
  when both have ended, then the history holds the executions of both.
- **AC-9** — Given a history file that is missing, empty or not readable as history, when
  `spec verify` and `spec status` run, then both work, the estimate falls back as in AC-5, and
  the run's executions are recorded.
- **AC-10** — Given a clean checkout of this repository, when `spec verify` has run and written
  history, then `git status --porcelain` shows no entry for the history, and a second
  `spec verify` reuses every module.
- **AC-11** — Given the sibling repositories developer-cockpit and knowledge-server, when the
  engine has been installed into them after this change, then `spec install <repo> --check`
  reports no drift for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none in the OMS. A new local file under `specs/` holds the history; `.gitignore` gets its line |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none in the OMS. The developer cockpit reads `expectedSeconds` from `spec status --json`; the field keeps its name and meaning and gets better values |
| Knowledge base | none in `oms-knowledge-base` is certain; `specs/README.md` describes the history where it describes verify progress. If design finds a knowledge-base page that states the estimate rule, it is updated |

## Open Questions

- [resolved] How many executions does the estimate use? → assumption: the 5 most recent
  successful ones. With 5, a command that got slower is estimated correctly after its third slow
  run, and one outlier does not move the median. Cheap to change; it is one number.
- [resolved] How much history is kept? → assumption: the 50 most recent executions per command.
  Enough to look back when an estimate seems wrong, and small.
- [resolved] Does a failed execution count? → assumption: it is recorded and not used for the
  estimate, as today's rule uses successful entries only. A failure often ends early.
- [deferred] Where the file lives and whether worktrees of one repository share it (SPEC-0159
  runs tickets in worktrees) → design. A worktree without history falls back as in AC-5.
- [deferred] How the sibling repositories get the ignore line for the history file → SPEC-0167
  decides how `spec install` handles ignore lines; design of this ticket follows it or, if this
  ticket is first, names the line in `specs/README.md` as the README does today.
