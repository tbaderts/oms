# Design — SPEC-0154: Show live progress of spec verify

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Everything is in the spec engine, `specs/tools/spec.mjs`.

- **`cmdVerify(t, opts)`** resolves the modules to verify (`verifyModules`), runs `policyCheck`,
  then runs each module's `verify` commands with `spawnSync(shellCmd, { shell: true, stdio:
  ['ignore', fd, fd] })` into `evidence/<module>-<n>.log`. It prints one line before and one after
  each command, writes `evidence/last-run.json` (`ranAt`, `result`, `modules`, `fingerprint`,
  `policy`, `commands[{ module, command, exitCode, seconds, log }]`) when all commands are done,
  logs `verify run: pass|fail` and exits 0 or 1. A failing command does not stop the run.
- **Readers.** `statusJson(t)` reports `evidence: { result, ranAt, modules, fresh, coversModules }`
  from `last-run.json`; `ticketJson(t)` is the object behind `list --json`; `cmdStatus` prints the
  text form. None of them knows that a run is in progress.
- **Evidence folder.** The PreToolUse hook denies agent edits under
  `specs/(changes|archive)/*/evidence/`. `.gitignore` ignores `evidence/*.log`. `moveToArchive`
  deletes the logs and keeps `last-run.json`. The evidence fingerprint excludes ticket folders, so
  a file written there never makes evidence stale.
- **The agent's steps** after the run are defined by the `spec-verify` skill (1 automated
  evidence, 2 trace every acceptance criterion, 3 policy review, 4 independent review, 5 write
  `verification.md`, then the gate). The engine sees none of them.

Closest existing examples: `cmdVerify` itself for the run; the `.autopilot.json` helpers
(`autopilotFile`, `autopilotState`, SPEC-0157) for a small local state file with derived readers;
`changesRequested` in `ticketJson` / `cmdStatus` (SPEC-0153) for an additive JSON field with a
matching text line. Read: `specs/README.md`, the `spec-verify` skill,
`oms-knowledge-base/delivery/spec-driven-development.md`, the cockpit's
`src/main/services/SpecTicketsService.ts` (it copies known fields and ignores the rest).

## Approach

`spec verify` writes its plan and position to `evidence/progress.json` at the few moments they
change. Readers derive everything else at read time: the elapsed time from the start times, and
whether the run is still alive from its process id. The agent's later steps go into the same file
through a new command.

```mermaid
sequenceDiagram
    participant V as spec verify
    participant P as evidence/progress.json
    participant S as spec status / list --json
    V->>P: state running, phase policy-check, commands[] with expectedSeconds, pid
    V->>P: phase commands, current 1
    V->>P: command 1 exit code and seconds, current 2
    S->>P: read
    S-->>S: running, command 2 of 2, elapsed = now - startedAt, pid alive?
    V->>P: state passed|failed, endedAt, current null
    Note over P: agent: spec step <id> review "note"
    S->>P: read → step 4 of 5, independent review, elapsed
```

### 1. The progress file (written by the engine only)

```js
const progressFile = t => path.join(t.dir, 'evidence', 'progress.json');
const readProgress = t => readJsonSafe(progressFile(t));          // null when absent or half-written
/** Best effort: showing progress must never fail the run (a reader may hold the file open on Windows). */
function writeProgress(t, p) {
  try { fs.mkdirSync(path.dirname(progressFile(t)), { recursive: true }); fs.writeFileSync(progressFile(t), JSON.stringify(p, null, 2) + '\n'); } catch { /* not shown, run goes on */ }
}
```

The file is rewritten whole, only when the state, the phase or the command changes: once at the
start, once before each command, once at the end, and once per `spec step`. For a run of n
commands that is n + 2 writes.

### 2. `cmdVerify`

- Build the list of commands first (today's two nested loops, without running anything):
  `plan = [{ index, module, command, cwd, shellCmd, logFile }]`.
- `expected = expectedDurations()` (section 3), then
  `progress = { pid: process.pid, state: 'running', startedAt, endedAt: null, phase: 'policy-check', current: null, commands: plan.map(c => ({ index, module, command, log, expectedSeconds, startedAt: null, exitCode: null, seconds: null })) }`
  and `writeProgress`. A new run replaces the file, so an announced step of an earlier round is
  gone.
- Policy check as today. Then, per command: set `phase: 'commands'`, `current: index`, the
  command's `startedAt`, write; run it with `spawnSync` exactly as today; record `exitCode` and
  `seconds` on the command (written with the next change).
- After the last command and after `last-run.json` is written: `state: result === 'pass' ?
  'passed' : 'failed'`, `endedAt`, `current: null`, write. `last-run.json`, the console output, the
  log line and the exit code are unchanged.

`spawnSync` stays. No heartbeat is needed, because readers compute the elapsed time themselves and
detect a dead run by its pid.

### 3. Expected duration

```js
/** Median seconds of the latest successful runs of each module command, from the tickets' last-run.json files. */
function expectedDurations() {
  const runs = ticketDirs(true).map(d => readJsonSafe(path.join(d, 'evidence', 'last-run.json'))).filter(Boolean)
    .sort((a, b) => String(b.ranAt).localeCompare(String(a.ranAt)));
  const seen = new Map();                                   // "module\0command" → seconds, newest first
  for (const run of runs) for (const c of run.commands || []) {
    if (c.exitCode !== 0 || !Number.isFinite(c.seconds)) continue;
    const key = `${c.module}\0${c.command}`;
    if (!seen.has(key)) seen.set(key, []);
    if (seen.get(key).length < 20) seen.get(key).push(c.seconds);
  }
  return (module, command) => median(seen.get(`${module}\0${command}`));   // null without a sample
}
```

`median` sorts and takes the middle value, or the rounded mean of the two middle values. Each
ticket keeps one `last-run.json`, so a sample is one ticket's latest run; the 20 newest are used,
so that a command that got slower or faster is followed. The files are read once per run (about
200 small files today).

### 4. Reading: `verifyProgress(t)`

One function builds the `verify` object for JSON and text. It returns `null` when there is no
progress file.

- `state`: the file's `running` becomes `interrupted` when the process is gone:
  `alive(pid)` is `process.kill(pid, 0)` in a try/catch, where `EPERM` counts as alive. A finished
  run keeps `passed` / `failed`. A file that only holds an announced step has the state `none`.
- The step shown:
  - while the run is `running` or `interrupted`: its phase, `policy-check` or `commands`, as verify
    step 1 of 5;
  - otherwise the agent's announced step, if there is one **and the ticket is at the verify
    stage**: `trace` 2, `policy` 3, `review` 4, `write-up` 5, with its note and start time;
  - otherwise no step.
- `command`: the entry at `current` while `running` or `interrupted`, with `total` and
  `elapsedSeconds` added; `null` otherwise.
- `commands`: the whole plan with what is known of each (`expectedSeconds`, `exitCode`, `seconds`).

`ticketJson(t)` gains `verify: verifyProgress(t)`, so `list --json` and `status --json` both carry
it. `cmdStatus` prints one more line, after `tasks:`, only when the run is `running` or
`interrupted` or a step is shown:

```
  verify:    running, step 1 of 5 — command 2 of 6: [oms-core] ./gradlew check, 3m12s of about 7m40s (evidence/oms-core-1.log)
  verify:    running, step 1 of 5 — command 1 of 2: [app] npm test, 12s, no earlier run to estimate from (evidence/app-1.log)
  verify:    running, step 1 of 5 — policy check
  verify:    interrupted at command 2 of 6: [oms-core] ./gradlew check, started 14:02 UTC; the run's process is gone
  verify:    step 4 of 5 — independent review: second round, 6m05s (run passed)
```

`fmtDuration(seconds)` gives `45s`, `3m12s`, `1h04m`.

### 5. `spec step <id> <step> ["note"]`

```js
const VERIFY_STEPS = ['evidence', 'trace', 'policy', 'review', 'write-up'];   // 'evidence' is the run itself
const STEP_LABELS = { trace: 'acceptance criteria', policy: 'policy review', review: 'independent review', 'write-up': 'write-up' };
function cmdStep(t, step, note) {
  if (!STEP_LABELS[step]) fail(`usage: ${CLI} step <id> <${Object.keys(STEP_LABELS).join('|')}> ["note"]`);
  if (t.meta.status !== 'verify') fail(`${t.id} is at ${t.meta.status}; verify steps are announced at the verify stage`);
  const p = readProgress(t) || {};
  if (p.state === 'running' && alive(p.pid)) fail(`${t.id}: a verify run is in progress; announce the step when it has finished`);
  p.agentStep = { step, note: note.replace(/[\r\n\u2028\u2029]+/g, ' ').trim(), startedAt: new Date().toISOString() };
  writeProgress(t, p);
  console.log(`${t.id}: verify step ${VERIFY_STEPS.indexOf(step) + 1} of ${VERIFY_STEPS.length} — ${STEP_LABELS[step]}.`);
}
```

`fail` exits 1 and writes nothing, as for every other command. No ticket log line is written:
the log records state changes, and four lines per review round would bury them.

The announced step ends when the ticket leaves the verify stage: `cmdAdvance` (verify → done) and
`cmdReopen` delete `agentStep` from the file (`clearAgentStep(t)`), and `verifyProgress` shows it
only at the verify stage in any case. A new run replaces the file (section 2).

### 6. Local, protected, removed at archive

- `.gitignore` (oms and both sibling repositories): `specs/*/*/evidence/progress.json`.
- The hook's existing `evidence/` rule covers the file; nothing to add.
- `moveToArchive` deletes `evidence/progress.json` next to the logs.
- The evidence fingerprint already excludes ticket folders.

### 7. Documentation and skill

- `.claude/skills/spec-verify/SKILL.md`: step 1 says that `spec status` shows the run's progress;
  steps 2 to 5 each start with the announcement (`spec step <id> trace`, `policy`, `review` with a
  note for a second round, `write-up`).
- `specs/README.md`: `spec step` in the commands block; the `--json` comment names `verify`; a
  short section "Following a verification" (what `spec status` shows, the states, where the
  expected duration comes from, that the file is local).
- `oms-knowledge-base/delivery/spec-driven-development.md`: see Knowledge Base Updates.
- Sibling repositories: `spec install` for both, the ignore rule in each `.gitignore`, and
  `specs/README.md` copied (it is the same file as oms's).

### Mapping of the proposal's What-Changes bullets

| Bullet | Where |
|---|---|
| `spec verify` records where it is | sections 1, 2 |
| Expected duration comes from earlier runs | section 3 |
| `spec status` shows it; `verify` field in JSON | section 4 |
| A run that ended or died is told apart from a running one | section 4 (`state`, `alive`) |
| The agent's verify steps are visible too | sections 5, 7 |
| The progress is local working state | section 6 |

## Contract Changes

None for OpenAPI or Avro — spec tooling only. The CLI gains one command and one JSON field, both
additive; no exit code of an existing command changes.

```
spec step <id> <trace|policy|review|write-up> ["note"]     exit 0; exit 1 for an unknown step, a ticket
                                                           that is not at verify, or a run in progress
```

```jsonc
// list --json (each ticket) and status --json; null when the ticket has no progress file
"verify": {
  "state": "running",                       // running | interrupted | passed | failed | none
  "startedAt": "2026-12-19T08:30:00.000Z",  // of the run; null for "none"
  "endedAt": null,
  "step": "commands",                       // policy-check | commands | trace | policy | review | write-up | null
  "stepIndex": 1, "stepTotal": 5,           // null when step is null
  "stepStartedAt": "2026-12-19T08:30:00.000Z", "stepElapsedSeconds": 49,
  "note": "",
  "command": {                              // the running command, or the one an interrupted run stopped at; else null
    "index": 2, "total": 2, "module": "app", "command": "npm test",
    "startedAt": "2026-12-19T08:30:12.000Z", "elapsedSeconds": 37,
    "expectedSeconds": 20,                  // null without an earlier successful run
    "log": "evidence/app-2.log"
  },
  "commands": [                             // the run's plan
    { "index": 1, "module": "app", "command": "npm run lint", "log": "evidence/app-1.log", "expectedSeconds": 4, "exitCode": 0, "seconds": 5 },
    { "index": 2, "module": "app", "command": "npm test", "log": "evidence/app-2.log", "expectedSeconds": 20, "exitCode": null, "seconds": null }
  ]
}
```

`evidence/last-run.json` keeps exactly its fields.

## Data & Persistence

No database. One new file per ticket, `evidence/progress.json`, local to the checkout:

```json
{
  "pid": 12345, "state": "running", "startedAt": "…", "endedAt": null,
  "phase": "commands", "current": 2,
  "commands": [ { "index": 1, "module": "app", "command": "…", "log": "evidence/app-1.log", "expectedSeconds": 4, "startedAt": "…", "exitCode": 0, "seconds": 5 } ],
  "agentStep": { "step": "review", "note": "second round", "startedAt": "…" }
}
```

Ignored by git, deleted at archive and withdraw, replaced by each run. No migration: a ticket
without the file has `verify: null`.

## Events & Messaging

None — no order events, outbox or Kafka. The ticket log is unchanged (`verify run: pass|fail`).

## Domain, State & Orchestration

No order state machine. The `verify.state` a reader sees:

| On disk | Process `pid` | Shown |
|---|---|---|
| no file | — | `verify: null` |
| `running` | alive | `running` |
| `running` | gone | `interrupted` |
| `passed` / `failed` | — | `passed` / `failed` |
| only `agentStep` | — | `none` |

The step shown (5 verify steps): the run, in either phase, is step 1; `trace` 2; `policy` 3;
`review` 4; `write-up` 5. An announced step is shown only when the run is not running or
interrupted and the ticket is at the verify stage.

`spec step` refusals (exit 1, message on stderr, nothing written): unknown step name (the usage
line lists the valid ones); ticket not at the verify stage; a live run in progress.

## Alternatives & Decisions

- **Decision — readers derive liveness from the run's process id; the run writes no heartbeat.**
  Alternative: run the commands with asynchronous `spawn` and rewrite the file every few seconds.
  Rejected: it changes how commands are run for every module, and it makes the cockpit's watcher on
  `specs/` fire continuously during the longest phase of a ticket. A signal handler that writes
  "interrupted" was also rejected: a killed process on Windows runs no handler, and the pid check
  covers both cases.
- **Decision — the file lives in `evidence/`.** It is the folder `spec verify` owns, agents cannot
  edit it (existing hook rule), and the cockpit already reads the logs there. Alternative: a
  dot-file next to `.autopilot.json`; it would need its own hook rule and separates the progress
  from the logs it points to.
- **Decision — the file holds the whole plan of the run, not only the current command.** A reader
  can show what is done, what runs and what is still to come, with each expected duration, and a
  test can read a command's expected duration after the run. Alternative: only the current
  command; smaller, but the cockpit could not show the remaining work.
- **Decision — expected duration from the tickets' `last-run.json` files, the 20 newest successful
  samples per command.** No new store, and no configuration that someone has to keep current.
  Alternative: an `expectedSeconds` per command in `specs/config.json`; rejected as a number that
  goes stale.
- **Decision — the agent announces its steps with `spec step`; nothing is inferred.** See the
  proposal's open question. The step is shown with the time since it began, so one that was never
  moved on is visible as such.
- **Decision — `spec step` writes no ticket log line.** Alternative: a line per step, which would
  give `spec stats` (SPEC-0160) the step durations; rejected for now because it adds four lines per
  review round to a log that people read. SPEC-0160 can decide where step durations are kept.
- **Decision — progress writes are best effort.** A failed write is swallowed: showing progress
  must not fail a verification. A reader that meets a half-written file gets `null` once.
- **Decision — `spec list` text is unchanged.** `spec status` is the terminal view; the table
  stays as scripts and people know it.
- No new dependency, no build change, no new config key, no change to the hooks.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The run's process is gone but another process got its pid: the run shows as `running` | Rare and self-correcting with the next run. The elapsed time next to an expected duration makes a run that never ends visible. Not solved further here. |
| A reader on Windows holds `progress.json` open while the run writes it | Writes are best effort and never fail the run; the next write succeeds. The file is written whole, not renamed over, because a rename fails while a watcher holds the old file (the EPERM the cockpit causes at archive, DC-0013). |
| The cockpit's watcher refreshes on every write | n + 2 writes per run and one per announced step; no timer. |
| The expected duration misleads: other machine load, a command that changed | Shown as "about"; it is a median of recent runs, and `null` rather than a guess when there is no sample. |
| The agent forgets to announce a step, or announces and never moves on | The skill asks for it at each step; the elapsed time shows a stale step. Not enforced (out of scope). |
| A second `spec verify` for the same ticket overwrites the progress of a running one | As today for the logs; deferred to SPEC-0158. `spec step` refuses while a run is alive. |
| Killing a run leaves its current command running as an orphan | As today. The test that kills a run releases the command and waits for it to end before the fixture is removed. |
| The engine cannot be edited while this ticket is on autopilot | As in SPEC-0153 and SPEC-0157: the maintainer is asked before autopilot is switched off for the implementation. |

## Test Strategy

All tests go into `specs/tools/spec.test.mjs` (run by `node --test` in `specs/tools`, the
`spec-tooling` verify command), as a group "SPEC-0154: live verify progress".

**Fixture.** `verifyRepo(commands)` builds `repoWith({ engine: NEW_ENGINE(), config: baseConfig({
modules: { app: { cwd: '.', verify: commands } } }) })`, writes `wait.mjs` into it, commits, and
creates a ticket with module `app`. `wait.mjs` polls for a file `release` in its directory (up to
60 s), then writes `released` and exits 0; `node wait.mjs` as a verify command holds a run open
until the test writes `release`. Helpers: `startVerify(repo)` spawns `spec verify 1` without
waiting; `verifyOf(repo)` returns `status 1 --json` → `verify`; `until(fn)` polls a condition for
up to 30 s; `release(repo)` writes the file and waits for `released`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (CLI in temp repo) | `spec.test.mjs` → `status shows the command a running verify is on (SPEC-0154 AC-1)` | commands `node -e "process.exit(0)"` and `node wait.mjs`; while the second runs: `verify.state === 'running'`, `step === 'commands'`, `command` has `index 2`, `total 2`, `module 'app'`, the command text, ISO `startedAt`, `log 'evidence/app-2.log'` (the file exists); `verify.startedAt` is an ISO time not after the command's; `commands[0].exitCode === 0`; `list --json` has a deep-equal `verify` apart from the elapsed fields |
| AC-2 | unit (CLI in temp repo) | `spec.test.mjs` → `the status line names command, position, elapsed and expected time (SPEC-0154 AC-2)` | same running fixture, once with a seeded earlier run (expected 20 s) and once without: `status 1` has exactly one line starting `  verify:` that matches `running, step 1 of 5 — command 2 of 2: \[app\] node wait\.mjs, \d+s of about 20s` or `…, \d+s, no earlier run to estimate from`, and names `evidence/app-2.log` |
| AC-3 | unit (CLI in temp repo) | `spec.test.mjs` → `the expected duration is the median of earlier successful runs (SPEC-0154 AC-3)` | three tickets (one moved to `specs/archive`) with seeded `last-run.json` in which `app` / `node -e "process.exit(0)"` succeeded in 10, 20 and 60 s, one with exit 1 after 300 s; after `verify` of a new ticket with that command and a second command without history: `verify.commands[0].expectedSeconds === 20`, `verify.commands[1].expectedSeconds === null` |
| AC-4 | unit (CLI in temp repo) | `spec.test.mjs` → `a finished run reports its result and nothing running (SPEC-0154 AC-4)` | a passing and a failing fixture: `verify.state` `passed` / `failed`, `command === null`, `endedAt` set, every command has an `exitCode`; `status 1` has no line starting `  verify:`; `Object.keys(last-run.json)` is exactly `ranAt, result, modules, fingerprint, policy, commands` and each command's keys are `module, command, exitCode, seconds, log` |
| AC-5 | unit (CLI in temp repo) | `spec.test.mjs` → `a killed run shows as interrupted (SPEC-0154 AC-5)` | running fixture; the verify process is killed while command 2 runs: `verify.state === 'interrupted'`, `command.index === 2`; `status 1` has a line `verify:    interrupted at command 2 of 2: [app] node wait.mjs` and no `running`; then the command is released |
| AC-6 | unit (CLI in temp repo) | `spec.test.mjs` → `spec step shows the agent's verify step (SPEC-0154 AC-6)` | ticket set to `verify` after a passed run: `step 1 review "second round"` → code 0; `verify.step === 'review'`, `stepIndex 4`, `stepTotal 5`, `note 'second round'`, ISO `stepStartedAt`, `state 'passed'`; `status 1` has `verify:    step 4 of 5 — independent review: second round, \d+s`; each of `trace`, `policy`, `write-up` gives index 2, 3, 5. `step 1 bogus` → code 1, stderr lists `trace|policy|review|write-up`, `progress.json` byte-identical; a ticket at `implement` → code 1 |
| AC-7 | unit (CLI in temp repo) | `spec.test.mjs` → `an announced step ends with the verify stage or a new run (SPEC-0154 AC-7)` | with `review` announced: `reopen 1 implement "x"` → `verify.step === null` and no `verify:` line; announced again at verify, then `verify 1` → `step === null` after the run; announced again, ticket moved to `done` through `advance` in a fixture with a filled `verification.md` → `step === null` |
| AC-8 | unit (CLI in temp repo, real checkouts) | `spec.test.mjs` → `the progress file is local, protected and removed at archive (SPEC-0154 AC-8)` | after a passed run: `status --json` → `evidence.fresh === true`; `hook pre-tool` for an edit of `…/evidence/progress.json` → code 2; ticket set to `done`, `archive 1` → no `progress.json` in the archived folder, `last-run.json` still there; `git check-ignore -q specs/changes/X-1-a/evidence/progress.json` exits 0 in the oms checkout |
| AC-9 | unit (file content, sibling checkouts) | `spec.test.mjs` → `README, skill and knowledge base describe following a verification (SPEC-0154 AC-9)` and `<repo> has the progress-aware engine (SPEC-0154 AC-9)`, one per sibling, skipped when it is not checked out | README has `spec.mjs step` in the commands block, `verify` in the `status --json` comment and a `## Following a verification` heading; the `spec-verify` skill has `spec step <id> trace`, `policy`, `review` and `write-up`; the knowledge-base page says a running verification can be followed with `spec status`; `install --check` exits 0, the sibling's `spec.mjs` contains `progress.json`, and `git check-ignore` matches there. The full `node --test` run is the `spec verify` evidence |

Also covered without an AC of their own: `spec step` during a live run exits 1; a half-written
`progress.json` gives `verify: null` and does not fail `status`.

The existing tests stay green: `a failing verify command fails verify and is recorded (SPEC-0126
AC-3)` pins `last-run.json`; `oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)`
strips the new `verify` field like the two before it.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched; spec tooling only |
| P-02 | Specification before code, generated models only | n/a | no OpenAPI or Avro model involved; the proposal ACs are the spec |
| P-03 | Never edit generated code | n/a | no generated code touched |
| P-04 | Contracts evolve compatibly | n/a | no API or Avro contract; the CLI gains a command and a JSON field, `last-run.json` and all exit codes are unchanged |
| P-05 | Every state change is recorded in the event log | n/a | no order state; the ticket log keeps `verify run: pass|fail` |
| P-06 | Kafka only through the transactional outbox | n/a | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database; one new local file that needs no migration |
| P-08 | Concurrency and idempotency are explicit | comply | one writer per run; `spec step` refuses during a live run; readers tolerate a half-written file and derive liveness from the pid; the overwrite by a second run of the same ticket is named under Risks and deferred to SPEC-0158 |
| P-09 | Commands and queries stay separate | n/a | no OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no order state machine; the progress states are tabled in this design |
| P-11 | Layering and conventions | comply | helpers beside the `.autopilot.json` ones, one reader (`verifyProgress`) behind JSON and text, one new command function in the engine's style |
| P-12 | Jackson 3 only | n/a | Node.js tooling, no Java |
| P-13 | Errors and validation follow the framework specs | n/a | no OMS error responses; refusals use the CLI's `fail` (stderr, exit 1) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | one `node --test` test per AC in `specs/tools/spec.test.mjs`, written before the engine change |
| P-15 | Observability | comply | this ticket is observability for the workflow itself: state, step, command, elapsed and expected time in `spec status` and JSON |
| P-16 | Security | comply | no secrets; the file holds command lines from `specs/config.json`, a pid and timestamps, stays local and cannot be edited by agents |
| P-17 | Simplicity and dependencies | comply | about 90 engine lines, no dependency, no config key, commands still run with `spawnSync`; alternatives recorded above |
| P-18 | Modules build standalone | comply | `spec-tooling` verify (`node --test` in `specs/tools`) passes, including the sibling checks after the refresh |
| P-19 | Documentation follows behaviour | comply | `oms-knowledge-base/delivery/spec-driven-development.md`, `specs/README.md` and the `spec-verify` skill are updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/spec-driven-development.md`:
  - after the sentence on what `node specs/tools/spec.mjs` runs: while `spec verify` runs, and
    while the agent works through the review steps, `spec status` shows the step, the running
    command, the elapsed and the expected time, so a running verification can be followed with
    `spec status` or in the developer cockpit.
  - `updated` in the front-matter.
- Not in the knowledge base: `specs/README.md` (commands, the `verify` field, a section "Following
  a verification") and `.claude/skills/spec-verify/SKILL.md`, updated in this ticket.

Checked with the `oms-knowledge-base` verify commands (`okf-check`, `check-kb-refs`, `docs-check`).
