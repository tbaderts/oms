# Design — SPEC-0164: Keep a duration history per verify command

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `expectedDurations()` in `specs/tools/spec.mjs` reads every ticket's `evidence/last-run.json`, newest first, and returns
  the median of up to 20 successful samples per module and command. `cmdVerify` calls it once, when it plans the run, and
  stores the result as `expectedSeconds` in `evidence/progress.json`; `spec status` and the developer cockpit show it.
- `last-run.json` is overwritten by each run, so a ticket is one sample. Since SPEC-0155 a reused module's entries are
  copied into it with `reused: true`, and the function counts them again.
- `runCommand` inside `cmdVerify` is the one place where a command ends and its `seconds` and `exitCode` are known.

**Closest example:** the queue of SPEC-0158. `queueDir()` keeps one small file per run in `spec-verify-queue/` inside
git's common folder, shared by all worktrees of a repository, without a lock file.

## Approach

All of it is in `specs/tools/spec.mjs`.

1. **Where.** `queueDir()` becomes `sharedDir(name)` with its body unchanged except for the name:
   `<git common dir>/<name>`, or a folder under the temp directory without git. The queue uses
   `sharedDir('spec-verify-queue')`, the history `sharedDir('spec-verify-durations')`.

2. **One folder per command, one file per execution.**

   ```
   .git/spec-verify-durations/<sha of module and command>/<endedAt in ms>-<pid>-<random>.json
   { "module": "spec-tooling", "command": "node --test", "seconds": 154, "exitCode": 0, "endedAt": "2026-12-26T18:10:02.113Z" }
   ```

   The file name sorts by end time: milliseconds since 1970 have 13 digits until the year 2286.

3. **`recordDuration(entry)`**, called in `runCommand` right after `seconds` is computed:
   - creates the folder, writes the file, then lists the folder and deletes all but the 50 newest files;
   - catches every error. History must never fail a verification.

   A reused module never reaches `runCommand`, so it adds nothing (AC-3). A command that was killed with its run never
   ended, and is not recorded.

4. **`expectedDurations()`** returns, for a module and command:
   - the median of the 5 newest entries with `exitCode` 0 and a finite `seconds` in the history. It reads file by file from
     the newest and stops at the fifth, and skips a file it cannot read;
   - without any such entry, the median from the `last-run.json` files as today, now leaving out entries with
     `reused: true`;
   - without either, `null`.

   The `last-run.json` files are read only when a command needs the fallback.

`spec status`, `spec stats`, `last-run.json` and `progress.json` keep their formats.

```mermaid
flowchart LR
  run[runCommand ends] -->|recordDuration| h[(.git/spec-verify-durations)]
  h -->|5 newest that passed| e[expectedDurations]
  l[last-run.json of the tickets, not reused] -->|only without history| e
  e --> p[progress.json: expectedSeconds] --> s[spec status, cockpit]
```

## Contract Changes

None — no OpenAPI, Avro or service API is involved.

## Data & Persistence

No database. A new local folder inside git's common folder, format above. It needs no migration: it starts empty, and
until a command has run once the estimate comes from the tickets as before. Deleting the folder is safe at any time.

Size: at most 50 files of about 150 bytes for each command. This repository has about 20 commands.

## Events & Messaging

None — nothing publishes or consumes.

## Domain, State & Orchestration

None — no ticket stage, gate or application state changes.

## Alternatives & Decisions

- **D1 — The history lives in git's common folder, not under `specs/`. This differs from the proposal**, whose Impact
  table expects a file under `specs/` with a line in `.gitignore`, and which left the place to this design. Since then
  SPEC-0158 has put the queue there. What it gives:
  - git never shows it and it is no part of a fingerprint, so AC-10 needs no ignore rule, here or in the siblings;
  - every worktree of the repository shares it, so a new worktree has estimates at once;
  - `git clean` does not delete it.

  The cost: it is less visible than a file next to the tickets. The README names the folder. Rejected: `specs/.durations.json`
  with an ignore line, which every installed repository would need too.
- **D2 — One file per execution instead of one history file.** Two runs that end together write different files, so
  neither can lose the other's entry and no lock is needed (AC-8). Two runs that trim at once delete the same old files.
  Rejected: one JSON file (read, change, write loses entries), and appending lines (the trimming has the same race).
- **D3 — 5 for the estimate, 50 kept**, as the proposal assumes. Both are constants.
- **D4 — Failed executions are recorded, not used.** They explain a gap when someone looks at the folder.

No dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Writing the history fails (read-only folder, full disk, a file in its place) | Every error is caught; the run and its result are unaffected, and the estimate falls back |
| A file is read while it is written | It does not parse and is skipped; the next run reads it |
| The machine's clock was ahead once, so an entry stays the newest until that time is reached | It is one of five samples in a median. Deleting the folder repairs it |
| A command's meaning changes but not its text (the engine suite grows) | The purpose of this ticket: after three runs the median follows |
| Tests of the engine write into a real history | They run in temporary repositories, each with its own git folder |

## Test Strategy

All in `specs/tools/spec.test.mjs`, in temporary repositories (`verifyRepo`, `seedRun`), with a helper that writes history
entries.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (temporary repository) | "the expected time follows the latest executions" | `expectedSeconds` is 153 for the eight durations of the AC |
| AC-2 | integration | "every executed command is added to the history" | after three `verify --all`: three entries per command with the five fields, `endedAt` in UTC |
| AC-3 | integration | "a reused module adds no history" | only the executed module's folder gained entries |
| AC-4 | integration | "failed executions are recorded and not used" | 40 with two newer failures; a failing run adds an entry with its exit code |
| AC-5 | integration | "without history the estimate comes from the tickets, without reused entries" | 40 from 20 and 60; the reused 10 is left out |
| AC-6 | integration | "the expected duration is the median of earlier successful runs (SPEC-0154 AC-3)" (existing) and "a first run has no estimate" | null, and the status line says there is no earlier run |
| AC-7 | integration | "the history keeps the 50 latest executions of a command" | 1,000 seeded, one run: 50 files, the newest among them, the oldest gone |
| AC-8 | integration | "two runs that end together both reach the history" | two tickets with the same command in two worktrees, started together: both entries are there; repeated five times |
| AC-9 | integration | "a damaged history does not stop a run" | folder missing, entry empty, entry garbage, entry of another shape, and a file in place of the folder: `verify` and `status` exit 0 and the estimate falls back; in all but the last the run is recorded |
| AC-10 | integration | "the history is invisible to git and to the evidence" | `git status --porcelain` names no history, and a second `verify` reports every module as reused |
| AC-11 | integration (siblings, skipped where absent) | "developer-cockpit install is current …", "knowledge-server install is current …" (existing) | `install --check` exits 0 |

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is involved |
| P-02 | Specification before code, generated models only | n/a | Tooling; no service code or model |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract |
| P-05 | Every state change is recorded in the event log | n/a | No application behaviour |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | comply | Concurrent runs write separate files (D2); trimming is idempotent |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No application behaviour; ticket stages are unchanged |
| P-11 | Layering and conventions | comply | Changes stay in `specs/tools/spec.mjs` and its test files, in their style |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No service error; exit codes of the CLI are stated above |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the table; tests are written first |
| P-15 | Observability | n/a | No service |
| P-16 | Security | n/a | No secret and no access rule |
| P-17 | Simplicity and dependencies | comply | Node built-ins only, no new dependency |
| P-18 | Modules build standalone | comply | No module build changes |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `specs/README.md`, where it describes the progress of a verification: what *About* is (the median of the 5 latest passing
  executions, whatever the ticket; the tickets' evidence only without history), where the history lives and that it can be
  deleted. Its copies in the siblings follow.
- `oms-knowledge-base/log.md`: one entry. No other page states the rule for the estimate.
