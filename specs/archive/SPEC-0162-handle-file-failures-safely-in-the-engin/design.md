# Design — SPEC-0162: Handle file failures safely in the engine

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Both paths are in `specs/tools/spec.mjs`.

- **Archive.** `cmdArchive(t)` sets `t.meta.autopilot = false`, appends `archived` with
  `logTo(t, …)` and calls `moveToArchive(t)`. `moveToArchive` then:
  1. deletes `evidence/*.log`, `.autopilot.json` (`autopilotFile(t)`) and
     `evidence/progress.json` (`progressFile(t)`);
  2. writes `ticket.md` (`saveTicket(t)`, which writes `t.file`);
  3. creates `specs/archive`;
  4. renames `t.dir` to `specs/archive/<basename>`.

  Step 4 is the only one that can fail for an outside reason. When it does (`EPERM` on Windows
  while another program holds the folder), the first three steps have already happened.
  `cmdWithdraw` sets its metadata and log line the same way and calls the same `moveToArchive`. It
  checks beforehand that the target does not exist. `cmdArchive` does not check.
- **Verify log.** `runCommand(i)` (inside `cmdVerify`) runs:
  `fd = fs.openSync(logFile, 'w')`, then `fs.writeSync(fd, header)`, then `await` the child (spawned
  with `stdio: ['ignore', fd, fd]`), then `fs.closeSync(fd)`. If `writeSync` throws, the exception
  leaves `runCommand`, and `runModule`'s `catch` fails the module (SPEC-0155). `closeSync` is never
  reached.
- **Existing tests to follow** (`specs/tools/spec.test.mjs`):
  - `the progress file is local, protected and removed at archive (SPEC-0154 AC-8)` archives with
    `verifyRepo([ZERO])`, `setStatus(…, 'done')` and `spec(repo, ['archive', '1'])`;
  - `withdraw and archive release the session (SPEC-0157 AC-8)`;
  - the SPEC-0155 group, which runs modules with `modulesRepo` and a script written into the temp
    repository (`MARK_MJS`).
- **Read:** `specs/README.md` ("Withdrawing a ticket", "Re-running a verification") and
  `specs/project.md`. No knowledge-base page describes the archive's internals.

## Approach

**1. Move first, then write.** `moveToArchive(t)` is reordered:

```js
/** Moves the ticket to specs/archive, then saves it there without its run logs and autopilot state.
 *  The move comes first: if it fails, nothing of the ticket was changed (SPEC-0162). */
function moveToArchive(t) {
  const target = path.join(ARCHIVE, path.basename(t.dir));
  try {
    fs.mkdirSync(ARCHIVE, { recursive: true });
    fs.renameSync(t.dir, target);
  } catch (e) {
    fail(`could not move ${relDir(t.dir)} to ${relDir(ARCHIVE)}: ${e.code || e.message}; nothing was changed`);
  }
  Object.assign(t, { dir: target, file: path.join(target, 'ticket.md'), archived: true });
  saveTicket(t);
  const evDir = path.join(target, 'evidence');
  if (fs.existsSync(evDir)) fs.readdirSync(evDir).filter(f => f.endsWith('.log')).forEach(f => fs.rmSync(path.join(evDir, f)));
  fs.rmSync(autopilotFile(t), { force: true });
  fs.rmSync(progressFile(t), { force: true });
  return target;
}
```

- The callers change nothing they write to disk before the call. They change only `t.meta` and
  `t.body` in memory, so a failed rename leaves `ticket.md` and every other file as it was (AC-1).
  `fail()` exits 1. Its message names the folder, the archive folder, and the cause (the error code,
  e.g. `EPERM`, `ENOTEMPTY`).
- Each failed attempt writes nothing, so the attempt that succeeds adds the only `archived` line
  (AC-2).
- On success, the archived folder holds the same files as today (AC-3):
  - `ticket.md` with `autopilot: false` and the new line;
  - `evidence/last-run.json`;
  - no `.log` files, `.autopilot.json` or `progress.json`.
- `cmdArchive` keeps its "not done" check before anything else (AC-4). `cmdWithdraw` keeps its
  checks (AC-7).
- The order inside `moveToArchive` after the move is: `ticket.md` first, then deletions. The
  ticket's record of the archive is then written before the clean-up that could still fail.

**2. Close the log in every case.** In `runCommand` the header write and the run move into a
`try … finally` that closes the descriptor:

```js
const fd = fs.openSync(logFile, 'w');
let exitCode, start;
try {
  fs.writeSync(fd, `$ ${shellCmd}\n# cwd: …\n# started: …\n\n`);
  start = Date.now();
  exitCode = await new Promise(resolve => { /* unchanged spawn */ });
} finally {
  fs.closeSync(fd);
}
```

- A throwing `writeSync` still leaves `runCommand`, and `runModule` still records the failure, so
  `last-run.json`, the progress state and the exit code are what they are today (AC-5). The
  descriptor is closed on the way out (AC-6).
- When the run succeeds, the descriptor is closed exactly where it is closed today, before the
  result line and the tail of the log are read.

**3. Documentation.** `specs/README.md` gets a short section "Archiving a ticket" before
"Withdrawing a ticket". It says what `spec archive` keeps and drops, and that a move that fails
(for example because another program holds the folder open on Windows) changes nothing, so the
command can be repeated.

**4. Siblings.** `node specs/tools/spec.mjs install ../developer-cockpit` and
`… install ../knowledge-server` copy the engine, and the README is copied to both. Then
`install --check` reports no drift (AC-8).

Mapping of the proposal's What Changes:

| What Changes | Where |
|---|---|
| A failed archive move changes nothing, exits non-zero, names the folder and cause | `moveToArchive` move-first + `fail` |
| `archived` logged once | `moveToArchive` saves only after the move |
| Verify closes every log it opened | `runCommand` `try … finally` |
| Successful archive and withdraw unchanged | same files in the same end state |

## Contract Changes

None. The CLI arguments, exit codes, JSON output and files are unchanged. The only difference is
the error message of an archive that cannot move (before: Node's uncaught `EPERM` stack trace;
after: one `fail` line, exit 1).

## Data & Persistence

None. `ticket.md`, `last-run.json` and the progress file keep their formats.

## Events & Messaging

None. There is no messaging in the spec engine.

## Domain, State & Orchestration

- Ticket states are unchanged. An archive that fails leaves the ticket `done` in `specs/changes`
  with its log as before, so `spec archive` can simply be repeated.
- A withdraw whose move fails now also leaves the ticket as it was. It is no longer `withdrawn`
  while still in `specs/changes`. The guard in `cmdWithdraw` for that state ("already withdrawn but
  still in specs/changes") stays for tickets an earlier engine left that way. See the decision
  below.

## Alternatives & Decisions

- **Decision: move first, write after.** Alternatives considered:
  - Undo on failure: write as today, and on a failed rename restore the old `ticket.md` and the
    deleted files. Rejected, because the deleted run logs cannot be restored without copying them
    first, and a restore can itself fail.
  - Write to a temporary copy, then swap. Rejected as more file operations for the same result.

  The rename is atomic and is the only step an outside program can block, so doing it first makes
  "failed" mean "nothing happened".
- **Decision: no pre-check of the target in `cmdArchive`.** A target folder that already exists
  is one of the ways the rename fails, and the `fail` message reports it with its code. A separate
  check would only cover that one cause. `cmdWithdraw` keeps its existing check, because its
  message is already documented.
- **Decision: withdraw gets the same safety.** It shares `moveToArchive`. The proposal leaves the
  failed-withdraw behaviour out of scope, meaning "not worked on". Keeping the old order only for
  withdraw would need a second code path to preserve a worse result. The proposal's statement
  "that stays" is therefore not kept literally: a failed withdraw now changes nothing, and the
  next attempt withdraws normally. The guard for old half-withdrawn tickets is kept. AC-7 (a
  successful withdraw) is unaffected. This is called out here so the design review sees it.
- **Decision: how the tests make a move fail.** A non-empty folder with the ticket's folder name
  is put in `specs/archive`. A rename onto it fails on Windows (`EPERM`, checked on this machine)
  and on Linux (`ENOTEMPTY`), without timing or special permissions. A folder watcher in another
  process does *not* block the rename on Windows (also checked), so the cockpit's lock is not
  reproduced directly. The engine handles every rename error the same way, so the cause does not
  matter.
- **Decision: how the tests make a log unwritable and count descriptors (AC-5, AC-6).** The test
  writes a small module, `fault.mjs`, into the temp repository and runs the engine with
  `node --import ./fault.mjs specs/tools/spec.mjs verify 1`. The module:
  - wraps `fs.openSync`, `fs.writeSync` and `fs.closeSync` on the `node:fs` default export, which
    the engine calls through `fs.…` at call time;
  - records each descriptor opened for a path ending in `.log`;
  - makes `writeSync` throw `EIO` for the log whose path contains `SPEC_FAULT_LOG`;
  - counts the closes per descriptor;
  - writes `{ opened, closed }` to `SPEC_FAULT_OUT` in a `process.on('exit')` handler.

  This counts inside the engine's process, as the proposal requires, on any OS. There is no test
  hook in the engine. Rejected alternatives:
  - an environment switch inside `spec.mjs`, which is test code in the product;
  - `/dev/full`, which is Linux-only.
- No new dependency, no build change.

## Risks & Mitigations

- **A failure after the move**, such as `ticket.md` failing to save or a log failing to delete,
  leaves an archived ticket without its last line, or with a leftover log. The process then
  ends with Node's error. This needs a disk failure inside a folder that was just moved, which is
  rarer than today's case. Today's case was the move itself failing.
- **Other code using `t.dir` after `moveToArchive`.** Only the callers' `console.log` use the
  returned target. `t` is updated to the new location, so `autopilotFile(t)` and
  `progressFile(t)` point at the moved folder. Covered by AC-3 and AC-7.
- **The wrapped `fs` in tests could change the engine's behaviour elsewhere.** The wrappers pass
  every call through. They throw only for the one named log and only record `.log` paths.
- **Descriptor closed before a child has its copy.** `spawn` duplicates the descriptor into the
  child when it starts, and the close happens only after `close`, as today.

## Test Strategy

All tests are new, in `specs/tools/spec.test.mjs`, in a group `SPEC-0162`. They are written
before the code. Helper: `filesOf(dir)` returns `{ relativePath: Buffer }` for every file under a
folder, for byte-for-byte comparison. `blockArchive(repo, n)` creates
`specs/archive/<ticket folder name>/keep.txt`.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | CLI (temp repo) | `an archive that cannot move the folder changes nothing (SPEC-0162 AC-1)` | Setup: a done ticket with a verify run (logs, `progress.json`) and `autopilot 1 on` (`.autopilot.json`), plus a blocked target. Asserts: exit ≠ 0; stderr names the ticket folder and matches `EPERM\|ENOTEMPTY\|EEXIST`; no `    at ` stack line; `filesOf(ticket dir)` is deep-equal before and after |
| AC-2 | CLI | `a retried archive logs archived once (SPEC-0162 AC-2)` | Two failed attempts, then the obstacle is removed and the third succeeds. The folder is in `specs/archive`, and its `ticket.md` has exactly one line matching `— archived$` |
| AC-3 | CLI | `a successful archive keeps the evidence and drops logs and state (SPEC-0162 AC-3)` | Setup as AC-1 without an obstacle. Asserts: exit 0; the folder has left `specs/changes`; `autopilot: false`; one `archived` line; `evidence/last-run.json` exists; no `.log`, `.autopilot.json` or `progress.json` |
| AC-4 | CLI | `archiving a ticket that is not done changes nothing (SPEC-0162 AC-4)` | The ticket is at `verify`. Asserts: exit ≠ 0, message `only done tickets can be archived`, `filesOf` unchanged, no `specs/archive/<dir>` |
| AC-5 | CLI with `--import ./fault.mjs` | `a verify log that cannot be written fails only its module (SPEC-0162 AC-5)` | `modulesRepo({ a: {}, b: {} })` with `SPEC_FAULT_LOG=a-1`. Asserts: exit 1; stderr has no `    at `; `last-run.json` has `moduleRuns.a.result === 'fail'`, a's command `exitCode === null`, b's command `exitCode === 0` with `moduleRuns.b.result === 'pass'`, `result === 'fail'`; `progress.json` `state === 'failed'` |
| AC-6 | CLI with `--import ./fault.mjs` | `every verify log the run opened is closed once (SPEC-0162 AC-6)` | Same run as AC-5, from `SPEC_FAULT_OUT`. Asserts: `opened` has a descriptor for a's and for b's log, and each descriptor in `opened` is closed exactly once (`closed[fd] === 1`). A control run without the fault gives the same, so the counting works |
| AC-7 | CLI | `a successful withdraw is unchanged (SPEC-0162 AC-7)` | Asserts: exit 0; the folder is in `specs/archive` with `status: withdrawn` and one `withdrawn: Dropped` line. Plus, a withdraw blocked like AC-1 exits ≠ 0 and leaves `filesOf` unchanged (the decision above) |
| AC-8 | CLI on the siblings | `developer-cockpit and knowledge-server have the archive-safe engine (SPEC-0162 AC-8)` | For each sibling present: `omsSpec(['install', repo, '--check'])` exits 0, and its `spec.mjs` contains `nothing was changed` within `moveToArchive`. Skipped when the sibling is not checked out, as the existing sibling tests are |

The whole suite (`node --test` in `specs/tools`) and `tools/spec-hooks/check-hooks` stay green.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No API or schema contract touched |
| P-02 | Specification before code, generated models only | n/a | No generated models; the behaviour is specified by the proposal's ACs |
| P-03 | Never edit generated code | n/a | No generated code |
| P-04 | Contracts evolve compatibly | comply | CLI arguments, exit codes, output and file formats unchanged; only an uncaught stack trace becomes a one-line error |
| P-05 | Every state change is recorded in the event log | n/a | No order state. The ticket log is now written only for an archive that happened |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | comply | The archive is now safe to repeat: a failed attempt changes nothing, and only the successful one writes. The rename is the single atomic step |
| P-09 | Commands and queries stay separate | n/a | No CQRS code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transitions; ticket stages unchanged |
| P-11 | Layering and conventions | comply | Changes stay inside `moveToArchive` and `runCommand`; errors through `fail()` as elsewhere in the engine |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | CLI errors through `fail()`, as elsewhere in the engine |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | One test per AC in `spec.test.mjs`, written before the code |
| P-15 | Observability | n/a | No service |
| P-16 | Security | comply | No new input reaches a shell or a path; the test's `--import` module exists only in the temp repository |
| P-17 | Simplicity and dependencies | comply | No dependency; a reorder and a `try … finally` |
| P-18 | Modules build standalone | comply | The siblings get the same engine through `spec install` |
| P-19 | Documentation follows behaviour | comply | `specs/README.md` gains "Archiving a ticket" in this ticket |

## Knowledge Base Updates

None. No page under `oms-knowledge-base/` describes how the archive or the verify log work; the
process page links to `specs/README.md`, which is updated in this ticket (section "Archiving a
ticket").
