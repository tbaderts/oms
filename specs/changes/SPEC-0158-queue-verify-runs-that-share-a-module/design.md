# Design — SPEC-0158: Queue verify runs that share a module

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`cmdVerify`** in `specs/tools/spec.mjs` (line 1134) plans a run, writes the progress file,
  runs the policy check and then the commands, and writes `evidence/last-run.json`.
  - `verifyModules(t)` is the ticket's modules plus the modules they impact.
  - `modulesToRun(mods, prev, all)` returns the modules that have to run again; the others are
    reused from the earlier evidence (SPEC-0155).
  - Inside one run, modules run side by side up to `verify.concurrency`, and two modules with the
    same `lock` in `specs/config.json` never run at once. Every Gradle module of oms has
    `"lock": "gradle"`, because they share the `oms-contracts` included build.
- **Nothing orders runs against each other.** Two `spec verify` processes start their commands at
  once, in one checkout or in several.
- **Progress** is `evidence/progress.json` of the ticket (`readProgress`, `writeProgress`,
  `verifyProgress`, `verifyLine`). Its `state` is `running`, `passed` or `failed`; `verifyProgress`
  reports `interrupted` when the state is `running` and the process is gone (`alive(pid)`).
  `spec status`, `status --json` and `list --json` all read it through `ticketJson`.
- **A command's duration** is measured around its own process in `runCommand`. The time estimates
  of SPEC-0154 (`expectedDurations`) read these durations from `last-run.json`.
- **Exit codes in use:** 0 pass, 1 fail, 2 a hook's refusal, 3 awaiting approval.
- **Worktrees** of a repository share one git directory
  (`git rev-parse --git-common-dir`); each has its own files and build output.
- **Tests** (`specs/tools/spec.test.mjs`) run the CLI in throwaway git repositories built by
  `repoWith`, with modules whose verify commands are small node scripts.

Closest example: the `lock` of SPEC-0155, which orders modules inside one run. This ticket orders
runs.

## Approach

### 1. What a run holds

A run holds **resources** from just before its first command until its last command has ended.

| Resource | For | Scope |
|---|---|---|
| `checkout:<root>:<lock or module>` | each module that has to run; the module's `lock` when it has one, its name otherwise | one checkout: `<root>` is the checkout's top folder |
| `heavy:<module>` | each module that has to run and has `"heavy": true` in `specs/config.json` | every worktree of the repository |

- Two runs conflict when they share a resource. In one checkout that is a shared module or a
  shared `lock`: two Gradle modules of oms write the same `oms-contracts/build`, between runs as
  inside one. Across worktrees only a heavy module conflicts.
- Modules whose evidence is reused are not held. A run that reuses everything holds nothing and
  never queues.
- oms sets `"heavy": true` on `oms-core` only. A run of `oms-contracts` holds it too, because it
  runs `oms-core` as an impacted module.

### 2. The queue

One folder per repository: `<git common dir>/spec-verify-queue/`, so the main checkout and all
its worktrees see the same queue and nothing is committed. Without a git directory the folder is
`<os temp>/spec-verify-queue-<hash of the root>`.

Each waiting or running run has one entry file `<time>-<pid>-<random>.json`:

```json
{ "seq": 7, "choosing": false, "pid": 4711, "ticket": "SPEC-0142", "root": "C:/data/workspace/oms-142",
  "modules": ["oms-contracts", "oms-core"], "resources": ["checkout:…:gradle", "heavy:oms-core"],
  "state": "waiting", "enqueuedAt": "2026-12-19T15:02:11.120Z", "beat": "2026-12-19T15:02:16.130Z",
  "children": [] }
```

**Taking a number** (no lock file is needed, so a crashed process leaves nothing to clean up):

1. Write the entry with `"choosing": true` and no `seq`.
2. Read all entries; `seq` is one more than the highest `seq` found.
3. Rewrite the entry with that `seq` and `"choosing": false`.

**Waiting.** Once a second the run reads all entries and:

- removes the entries that no longer count (below);
- waits while any other entry is `choosing`;
- finds its **blockers**: entries that share a resource with it and are ahead of it, where ahead
  means a lower `seq`, or the same `seq` and a lower file name;
- with no blocker, sets its entry to `"state": "running"` and starts;
- otherwise writes into its ticket's progress file that it is queued behind the first blocker,
  and waits on.

A run waits behind every earlier run it conflicts with, whether that run is running or itself
waiting. That is first come, first served (AC-6), a run that conflicts with nobody ahead starts
at once (AC-2, AC-4), and because a run takes all its resources in one step, two runs can never
each hold half of what the other needs (AC-9).

**Entries are written whole:** to a temporary file in the folder, then renamed over the entry. An
entry that cannot be read is treated as `choosing` for that poll.

**When an entry counts.** Every run rewrites its entry's `beat` every 5 seconds, waiting or
running, and records in `children` the process ids of the commands it has started and not yet
seen end.

| The entry's process | Counts while |
|---|---|
| is alive | its `beat` is younger than 2 minutes |
| is gone | one of its `children` is alive and its `beat` is younger than 30 minutes |

Otherwise whoever reads the entry deletes it.

- A killed run whose commands are gone frees its modules at the next poll, within 2 seconds
  (AC-7). A killed waiting run has no children and frees its place the same way (AC-8).
- A killed run whose Gradle process is still writing the build folder keeps its modules until
  that process ends. This protects against the damage the proposal starts from.
- The `beat` is there for a reused process id: without it, an unrelated program that got the id
  of a dead run would hold the queue for as long as it lives.
- A process that was suspended (a laptop that slept) must not judge others by a `beat` it could
  not see refreshed: the age of a `beat` is used only on a poll that follows the same process's
  previous poll by less than 10 seconds.

**Leaving.** The run deletes its entry when it ends, in a handler of the process's `exit` event
and of `SIGINT` and `SIGTERM`, so `fail()` and Ctrl-C leave nothing behind either.

### 3. Where it sits in `cmdVerify`

```
plan the run (modulesToRun)                        ← as today
nothing to run → no queue
take a number with the resources of the modules to run
--no-wait and a blocker → delete the entry, print, exit 4          (AC-11)
wait (progress: state "queued")
plan again: files may have changed while waiting
  the new plan needs a resource the entry does not have → delete the entry, start over
write progress (state "running", startedAt = now) → policy check → commands → evidence
delete the entry
```

- The policy check and `startedAt` come after the wait, so they describe the files the commands
  run on, and no duration includes the wait (AC-10).
- `last-run.json` gains `queuedSeconds`, the whole seconds the run waited (0 when it did not).
- `--no-wait` touches neither the progress file nor the evidence. Its message:
  `SPEC-0143: verify would wait behind SPEC-0142 (oms-core); not started (--no-wait)`.
- Exit code **4**: the run was not started because it would have had to wait.

### 4. What a queued run shows

The progress file while waiting:

```json
{ "pid": 4712, "state": "queued", "queuedAt": "2026-12-19T15:02:11.120Z",
  "queue": { "behind": "SPEC-0142", "module": "oms-core" } }
```

- `module` is the first of this run's modules whose resource the blocker holds.
- `verifyProgress` accepts the state `queued`; with a dead process it reports `interrupted`, as
  for `running`.
- `spec status`: `verify:    queued behind SPEC-0142 (oms-core), 3m12s`.
- `spec verify` itself prints one line when it starts to wait and one when the blocker changes,
  then `started after waiting 3m12s`.
- For an interrupted queued run the line reads
  `interrupted while queued behind SPEC-0142 (oms-core); the run's process is gone`.

### 5. Files that change

- `specs/tools/spec.mjs`: the queue functions (`queueDir`, `runResources`, `enqueue`,
  `readQueue`, `entryCounts`, `blockersOf`, `waitForTurn`, `leaveQueue`), the changes in
  `cmdVerify`, `verifyProgress` and `verifyLine`, the `--no-wait` option and the help text. One
  file, as today, so `spec install` needs no change.
- `specs/config.json`: `"heavy": true` on `oms-core`.
- `specs/tools/queue.test.mjs`: the tests below.
- `.claude/skills/spec-verify/SKILL.md`, `specs/README.md`, the knowledge-base delivery page.
- The installed copies in `../developer-cockpit` and `../knowledge-server` (`spec install`); their
  configurations mark no module as heavy.

Mapping of the proposal's What Changes: waiting in one checkout → parts 1 and 2; heavy modules →
part 1; runs that share nothing → part 2; order of arrival → part 2; a visible queued run →
part 4; a dead run → part 2; `--no-wait` → part 3; waiting time not counted → part 3.

## Contract Changes

No OMS contract changes. The engine's outputs change additively:

- `specs/config.json`, per module: `"heavy": true | false` (default false).
- `spec verify <id> --no-wait`, with exit code 4.
- `status --json` and `list --json`, in `verify`:
  ```json
  { "state": "queued",
    "queue": { "behind": "SPEC-0142", "module": "oms-core", "queuedAt": "2026-12-19T15:02:11.120Z", "waitedSeconds": 192 } }
  ```
  `queue` is `null` in every other state. All existing fields stay; in the state `queued`,
  `step`, `command` and `running` are `null` or empty as they are before a run starts.
- `evidence/last-run.json`: `queuedSeconds`.

## Data & Persistence

None for the OMS. Working state of the workflow:

- The queue folder under the git directory: entry files that live as long as their runs. It is
  outside the working tree, so nothing has to be ignored or committed. An empty or missing folder
  is a valid queue; the folder is created on first use.
- `evidence/progress.json` (already ignored by git) can hold the state `queued`. An engine from
  before this change reads that state as `none`, which is how it shows any unknown state.

## Events & Messaging

None — the spec tooling sends no messages.

## Domain, State & Orchestration

The verify run gets one more state before `running`:

```
(start) → queued → running → passed | failed
              ↘ interrupted (process gone)      running ↘ interrupted
```

Ticket stages are unchanged. A queued run writes no log line into the ticket; `verify run: pass`
or `fail` is logged as today when the run ends.

## Alternatives & Decisions

- **D1 — A run takes all its resources at once and keeps them until it ends.** Alternative: hold
  each module only while its own commands run. Rejected: `--no-wait` and the queued state would
  have to exist per module, a run could stall half-way with evidence for some modules, and the
  acceptance criteria describe whole runs ("B's commands start only after A's have ended"). The
  cost is that a run holds `oms-core` while it still builds `oms-contracts`; in oms those two are
  serial under the `gradle` lock anyway.
- **D2 — In one checkout, a shared `lock` is a conflict, not only a shared module.** The proposal
  says runs that share nothing run at the same time; SPEC-0155 added the `lock` because Gradle
  modules do share something. Without this, a run of `oms-price-service` could start next to a
  run of `oms-core` in the same checkout and both would write `oms-contracts/build`.
- **D3 — Take a number, with entry files, instead of a lock file.** Alternative: one lock file
  per resource, created exclusively. Rejected: it gives no order of arrival (AC-6), and a lock
  file left by a killed process needs the same liveness rules anyway.
- **D4 — The queue lives in the git common directory.** It is the one place every worktree
  shares without configuration. Two separate clones of the repository do not share it; the
  pilot of SPEC-0159 uses worktrees.
- **D5 — A dead run's living commands keep its modules.** Alternative: free them at once.
  Rejected: that is the failure of 2026-11-08 again. Bounded by 30 minutes for a reused id.
- **D6 — Polling once a second.** A handful of small files; no watcher, which behaves
  differently on Windows and Linux (AC-12).
- **D7 — Heavy means exclusive against itself**, the proposal's resolved question. No
  machine-wide limit on the number of runs.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A Gradle run started outside `spec verify` still collides | Out of scope by the proposal; the README says so |
| A process id is reused by another program | The `beat` rule: the entry stops counting after 2 minutes, or 30 for a dead run's commands |
| A reader holds an entry file open on Windows while it is renamed or deleted | The write is retried at the next beat, a failed delete at the next poll; a read error counts as `choosing` for one poll |
| Two runs take the same number | Allowed: the file name breaks the tie, and both see each other because a run reads the queue only after its own entry is written |
| A run waits for hours behind a long run | It shows `queued` with the time waited; `--no-wait` is there for callers that must not block |
| The session's command times out while the run waits | The skill tells the author to start `spec verify` in the background, as it already does for long runs, and to follow it with `spec status` |
| A queued run's plan is out of date when it starts | The run is planned again after the wait; when it needs more than it holds, it queues again |
| An old engine in a sibling repository meets the new state | It shows `none`; the installed copies are refreshed in this ticket |

## Test Strategy

All tests are in `specs/tools/queue.test.mjs` and run the CLI in throwaway repositories, with
modules whose verify command is a node script that appends `start <name>` and `end <name>` lines
with timestamps to a shared file and sleeps in between. "Overlap" below is read from that file.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (CLI) | `queue.test.mjs` › `a second run of the same module waits in one checkout` | B's first `start` is after A's last `end`; each ticket has its own `last-run.json` with its own result (A's command fails, B's passes) |
| AC-1 | integration (CLI) | `queue.test.mjs` › `modules with the same lock wait for each other between runs` | Two runs with different modules that share a `lock` do not overlap |
| AC-2 | integration (CLI) | `queue.test.mjs` › `runs with different modules run at the same time` | The intervals of two runs without a shared module or lock overlap, and neither progress file ever held `queued` |
| AC-3 | integration (CLI) | `queue.test.mjs` › `a heavy module is exclusive across worktrees` | With `git worktree add`, two runs of a heavy module in two worktrees do not overlap |
| AC-4 | integration (CLI) | `queue.test.mjs` › `a module that is not heavy runs in two worktrees at once` | The same set-up without `heavy`: the intervals overlap |
| AC-5 | integration (CLI) | `queue.test.mjs` › `a queued run shows what it waits behind` | While B waits, `spec status` prints `queued behind <A> (<module>)`, and `status --json` and `list --json` give `verify.state` `queued` with `queue.behind` and `queue.module` |
| AC-6 | integration (CLI) | `queue.test.mjs` › `waiting runs start in the order they arrived` | A, B, C started 300 ms apart on one module: the `start` lines are in the order A, B, C |
| AC-7 | integration (CLI) | `queue.test.mjs` › `a killed run frees its module` | A and its command are killed while B waits: B's `start` follows within 10 seconds, and the queue folder has no entry of A |
| AC-7 | integration (CLI) | `queue.test.mjs` › `a killed run's living command keeps the module` | Only A's own process is killed: B starts after A's command has ended, not before |
| AC-8 | integration (CLI) | `queue.test.mjs` › `a killed waiting run does not hold its place` | A runs, B waits and is killed, C waits: after A ends, C starts, and no entry of B is left |
| AC-9 | integration (CLI) | `queue.test.mjs` › `two runs that need the same two modules in opposite order both complete` | Tickets with modules `x,y` and `y,x` started together both exit 0 within the test's time limit, without overlap |
| AC-10 | integration (CLI) | `queue.test.mjs` › `waiting is not part of a duration` | B waited behind a 6-second run: each of B's command `seconds` is below 3, `queuedSeconds` is at least 4, and `startedAt` in the progress file is after A's end |
| AC-11 | integration (CLI) | `queue.test.mjs` › `--no-wait exits 4 without running` | While A runs: exit code 4, the message names A and the module, no `start` line of B, no `last-run.json` and no progress file for B, no entry of B in the queue |
| AC-11 | integration (CLI) | `queue.test.mjs` › `--no-wait runs when nothing is in the way` | With an empty queue it runs and exits 0 |
| AC-12 | integration (CLI) | the whole of `queue.test.mjs` in `node --test` on Windows (the `spec-tooling` module's verify) and on Linux (the `spec-tooling` entry of `.github/workflows/build.yml`, which already runs `node --test` in `specs/tools`) | The same tests pass on both; process trees are killed with `taskkill /T /F` on Windows and a process-group signal on Linux |
| (reuse) | integration (CLI) | `queue.test.mjs` › `a run that reuses all its modules does not queue` | With fresh evidence and a blocker on its module, the run ends at once and reports the module as reused |
| (stale) | integration (CLI) | `queue.test.mjs` › `an entry with an old beat and a living foreign process stops counting` | An entry file written by the test with the test's own pid and a `beat` 3 minutes old is removed after two polls, and the waiting run starts |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OMS contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model of the OMS changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No OMS contract; the engine's JSON, configuration and evidence change additively |
| P-05 | Every state change is recorded in the event log | n/a | No order state involved |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | comply | The ordering rule, the liveness rule and the all-at-once hold are stated in parts 1 and 2 and tested with real concurrent processes |
| P-09 | Commands and queries stay separate | n/a | No OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transition; ticket stages are unchanged |
| P-11 | Layering and conventions | comply | Queue functions next to the run code in the engine; settings read with a default, as `lock` and `verify.concurrency` are |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No OMS error path; `--no-wait` has its own documented exit code |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above, written before the queue |
| P-15 | Observability | n/a | No service code; the queued state is visible in `spec status` |
| P-16 | Security | n/a | Entry files hold process ids, ticket ids and folder paths of the local machine, inside the git directory |
| P-17 | Simplicity and dependencies | comply | No dependency, no lock file, no watcher, one engine file (D3, D6) |
| P-18 | Modules build standalone | comply | `node --test` in `specs/tools` stays the module's verify command |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `specs/README.md` — "Following a verification": the queued state, what a run holds, `heavy`,
  `--no-wait` and exit code 4, the queue folder, and that a Gradle run outside `spec verify` is
  not seen. The paragraph on the manual quiet window is replaced.
- `oms-knowledge-base/delivery/spec-driven-development.md` — the same in short.
- `oms-knowledge-base/log.md` — the entry for this ticket.
- `.claude/skills/spec-verify/SKILL.md` — a queued run is normal: follow it with `spec status`,
  do not start a second one.
- The memory note on parallel sessions and verify (the quiet window) no longer applies once this
  is done; the README is the record.
