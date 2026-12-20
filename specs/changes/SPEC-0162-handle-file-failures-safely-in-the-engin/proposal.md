# Proposal — SPEC-0162: Handle file failures safely in the engine

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Two places in the spec engine (`specs/tools/spec.mjs`) do not clean up when a file operation
fails.

- **`spec archive`.** `cmdArchive` adds the log line `archived` and switches autopilot off, and
  `moveToArchive` then deletes the run logs, the autopilot state and the progress file, saves
  `ticket.md` and only then renames the folder. On Windows the rename fails with `EPERM` while
  another program holds the folder open; the developer cockpit does (the ticket Goal). The ticket
  then stays in `specs/changes` with an `archived` line, without its run logs, and every further
  attempt adds another `archived` line. The log is the ticket's history, and SPEC-0160 will read
  it for process metrics, so a line that says something that did not happen is a wrong fact.
- **`spec verify`.** `runCommand` opens a command's log file and writes a header into it before
  it starts the command. If that write throws, the engine handles the error correctly: the module
  is recorded as failed, its commands that did not end get no exit code, the other modules run
  and the evidence is written. But the log file is never closed. The run's process holds it until
  it exits, which with modules running side by side can be many minutes later. The effect is
  small; it is the one path in the engine that opens a file and can leave it open. No test covers
  the path today.

Who is affected: the maintainer who archives tickets with the cockpit open, and anyone who reads a
ticket's log afterwards. If nothing is done, each blocked archive leaves a ticket that has to be
repaired by hand in a file agents may not edit.

## What Changes

- A `spec archive` that cannot move the ticket's folder changes nothing: `ticket.md`, the run
  logs, the autopilot state and the progress file are as before the command. It exits non-zero
  and says which folder could not be moved and why.
- A ticket is logged as `archived` once, by the attempt that moved it.
- A verify run closes every log file it opened, also when it could not write to it. What the
  run records in that case stays as it is today.
- A successful `spec archive` and a successful `spec withdraw` give the result they give today.

## Scope

### In scope

- `spec archive` when the move fails, and the engine's handling of a log file it cannot write.
- Tests for both in the engine's test suite.
- The installed copies of the engine in developer-cockpit and knowledge-server.

### Out of scope

- Making the cockpit release the folder (a cockpit ticket), or retrying the move.
- What `spec withdraw` does when its move fails. It leaves a withdrawn ticket in `specs/changes`
  and says so on the next attempt; that stays.
- Other file failures in the engine (a ticket that cannot be saved, an evidence file that cannot
  be written). They end the command with an error today and are not reported as a problem.

## Acceptance Criteria

- **AC-1** — Given a done ticket whose folder cannot be moved to `specs/archive`, when
  `spec archive <id>` runs, then it exits non-zero, its message names the folder and the cause,
  and every file of the ticket folder, `ticket.md` included, is byte for byte what it was before.
- **AC-2** — Given a done ticket whose archive failed twice because its folder could not be
  moved, when the obstacle is gone and `spec archive <id>` runs again, then the folder is in
  `specs/archive` and its log has exactly one `archived` line.
- **AC-3** — Given a done ticket on autopilot with run logs, an autopilot state file and a
  progress file, when `spec archive <id>` runs without an obstacle, then the folder is in
  `specs/archive` with `autopilot: false`, one `archived` line, `evidence/last-run.json` kept, and
  no `.log` file, `.autopilot.json` or `progress.json`.
- **AC-4** — Given a ticket that is not done, when `spec archive <id>` runs, then it exits
  non-zero and nothing is changed, as today.
- **AC-5** — Given a verify run of two modules where the log file of the first module's command
  can be opened but not written, when `spec verify <id>` runs, then `evidence/last-run.json`
  records the first module as `fail` with that command's exit code `null`, the second module's
  command runs and is recorded with its exit code, the run's result is `fail`, the process exits
  1 without a stack trace, and the progress state is `failed`. This is today's behaviour, now
  under test.
- **AC-6** — Given the run of AC-5, when the first module has failed, then the engine has closed
  the log file it opened for that command: every log file the run opened is closed once, counted
  in the engine's process.
- **AC-7** — Given a ticket in `specs/changes`, when `spec withdraw <id> "<reason>"` runs without
  an obstacle, then the ticket is in `specs/archive` with status `withdrawn` and one
  `withdrawn: <reason>` line, as today.
- **AC-8** — Given the sibling repositories developer-cockpit and knowledge-server, when the
  engine has been installed into them after this change, then `spec install <repo> --check`
  reports no drift for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none in the OMS. The developer cockpit calls `spec archive`; it gets a non-zero exit and a message, as today, and a ticket that is unchanged |
| Knowledge base | none. `specs/README.md` gets a sentence where it describes the archive: a failed move changes nothing |

## Open Questions

- [resolved] What should a verify run record when a command's log cannot be written? → what it
  records today (AC-5). The first version of this proposal said the run crashes in that case and
  asked for a different record. That was wrong: reading `runModule` for the design showed the
  case is handled, and only the open file is left over. The proposal was reopened for this.
- [resolved] Should a failed archive also keep the run logs and the state files, which the goal
  does not name? → assumption: yes. They are deleted by the same step that runs before the move,
  and "nothing changed" is the only state a retry can start from safely.
- [deferred] How a test makes a log file writable to open and not to write, and counts opens and
  closes in the engine's process, on Windows and Linux → design. A closed file cannot be told
  from an open one from outside the process on Windows, so AC-6 is counted inside it.
