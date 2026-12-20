# Design — SPEC-0155: Keep verify evidence per module

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Everything lives in `specs/tools/spec.mjs`, a zero-dependency Node CLI.

- **Which modules run.** `verifyModules(t)` returns the ticket's modules, followed by every module
  their `impacts` list names in `specs/config.json`.
- **`cmdVerify(t, opts)`**
  - Plans every command of those modules, then writes the SPEC-0154 progress.
  - Runs the policy check, then each command one at a time with `spawnSync` into
    `evidence/<module>-<n>.log`.
  - Writes `evidence/last-run.json` as `{ranAt, result, modules, fingerprint, policy, commands}`,
    where `fingerprint = fingerprint(mods)`.
- **`fingerprint(mods)`** is one sha256 over the content of every tracked or untracked,
  non-ignored file in each module's folders (`moduleFolders`). Each module is prefixed with
  `module <name>\0` in sorted order. Ticket folders are excluded.
  - `fingerprint([m])` is therefore a well-defined hash of one module.
- **Freshness is checked in two places:**
  - `GATES.verify` errors with "evidence is stale…" when `ev.fingerprint !== fingerprint(ev.modules)`;
  - `statusJson` → `evidence.fresh` uses the same comparison.
  - `cmdCi` runs the gates with `freshness: false`, so CI is not affected.
- **Who reads the evidence.**
  - The developer cockpit reads only `status --json` → `evidence {result, ranAt, modules, fresh,
    coversModules}` (`developer-cockpit/src/renderer/views/spec-tickets/TicketDetail.tsx`).
  - `expectedDurations()` (SPEC-0154) reads `commands[]` from every ticket's `last-run.json`.
- **Progress (SPEC-0154).**
  - `progress.current` is a single command index.
  - `verifyProgress()` derives `command` (the running one) and `commands[]` from it.
  - `verifyLine()` prints one `verify:` line for status.
- `main()` is already `async`, so `cmdVerify` can become `async` without changing the CLI's shape.

The closest example to follow is SPEC-0154's change to the same function. Plan first, then run,
writing progress at each step, with the console output and exit codes kept stable.

## Approach

### 1. Per-module records in `last-run.json`

New file shape (additive, `moduleRuns` marks the new format):

```json
{
  "ranAt": "2026-12-19T14:00:00.000Z",
  "result": "pass",
  "modules": ["oms-knowledge-base", "spec-tooling"],
  "policy": { "errors": [], "warnings": [], "scope": "…" },
  "commands": [
    { "module": "spec-tooling", "command": "node --test", "exitCode": 0, "seconds": 150,
      "log": "evidence/spec-tooling-1.log", "ranAt": "2026-12-19T13:20:00.000Z", "reused": true },
    { "module": "oms-knowledge-base", "command": "node ../tools/okf-check/okf-check.mjs .",
      "exitCode": 0, "seconds": 2, "log": "evidence/oms-knowledge-base-1.log",
      "ranAt": "2026-12-19T14:00:00.000Z" }
  ],
  "moduleRuns": {
    "spec-tooling": { "fingerprint": "…", "commands": ["node --test"], "result": "pass",
                      "ranAt": "2026-12-19T13:20:00.000Z", "reused": true },
    "oms-knowledge-base": { "fingerprint": "…", "commands": ["node ../tools/…", "…"],
                            "result": "pass", "ranAt": "2026-12-19T14:00:00.000Z", "reused": false }
  }
}
```

- The top-level `fingerprint` is no longer written. A file with `moduleRuns` is "per-module", and a
  file without it is "legacy".
- `commands[]` lists every command of every module in plan order, the reused ones included, with
  `reused: true` and their original `ranAt`.
  - `expectedDurations` keeps working unchanged. A reused entry is the only remaining copy of that
    earlier sample, because the earlier file was overwritten, so nothing is counted twice.
- A module's `ranAt` is when its commands started, and `result` is `pass` when all its commands
  exited 0.
- The module's `fingerprint` is `fingerprint([m])`, taken after the run ends, as today's whole-run
  fingerprint is. Files a build writes during the run are therefore included rather than making
  the evidence stale at once.
- The logs of a reused module are left as they were, since the same file names are not rewritten.

### 2. Which modules run — `planVerify(t, prev, opts)`

`prev` is the earlier `last-run.json` when it is per-module, else `null`.

Producers of `m` = the modules in this run whose `impacts` list contains `m`. For each module `m`
in `verifyModules(t)` order, compute `rerun(m)`. It is true when any of these holds:

- `opts.all` (`--all`);
- `prev?.moduleRuns?.[m]` is missing, or its `result !== 'pass'`;
- its `fingerprint !== fingerprint([m])`;
- its `commands` differ from the commands configured for `m` today (same strings, same order);
- `rerun(p)` is true for any producer `p` of `m`.

The rule is evaluated to a fixpoint, so chains (A→B→C) propagate. `impacts` has no cycles today; a
cycle simply re-runs every module on it.

- A module that does not re-run copies its `prev.moduleRuns[m]` record and its `commands[]` entries,
  marked `reused: true`.
- Its fingerprint is not recomputed at the end, because the pre-run comparison proved it equal.
- The console prints one line per reused module, for example:
  `[spec-tooling] reused: passed at 2026-12-19 13:20 UTC, unchanged`.

### 3. Freshness — `evidenceFreshness(t, ev)`

One function, used by both `GATES.verify` and `statusJson`, returns `{fresh, staleModules}`.

- **Per-module file.** `staleModules` lists each `m` in `ev.modules` where either:
  - `moduleRuns[m]` is missing, or its `fingerprint !== fingerprint([m])`;
  - or its `commands` differ from today's config.

  `fresh` is `staleModules.length === 0`.
- **Legacy file.** `fresh` is `ev.fingerprint === fingerprint(ev.modules)`, exactly as today. When
  stale, `staleModules` is all of `ev.modules`, because no finer answer exists.
- **Gate error.**
  - Per-module: `evidence is stale for module(s) B: they changed after the last \`spec verify\`;
    re-run it`.
  - Legacy keeps today's message.
- **`status --json` `evidence`** keeps `result`, `ranAt`, `modules`, `fresh` and `coversModules`,
  and adds:
  - `staleModules: string[]`;
  - `moduleRuns: [{module, result, ranAt, reused}]`, which is `[]` for a legacy file.
- **Text status** adds `stale: B` to its evidence line when there are stale modules.

### 4. Concurrent runs

`cmdVerify` becomes `async`. Commands are started with `child_process.spawn(shellCmd, {cwd, shell:
true, stdio: ['ignore', fd, fd]})` and awaited on `close`. A module's own commands still run one
after another, so the unit of scheduling is the module.

A scheduler loop starts the first waiting module, in plan order, for which all of these hold:
- fewer than `limit` modules are running;
- every producer of the module in this run has finished, whether it passed or failed, as today
  where every command runs whatever happened before;
- no running module has the same `lock`.

Configuration (`specs/config.json`):
```json
"verify": { "concurrency": 2 },
"modules": { "oms-core": { "verify": ["./gradlew check"], "lock": "gradle" }, … }
```
- `verify.concurrency` is an integer ≥ 1 and defaults to 2. Values below 1, or not integers, count
  as 1.
- `lock` is an optional string. In oms, `oms-contracts`, `oms-kafka-errors`, `oms-core`,
  `oms-streaming-service`, `oms-exchange-simulator`, `oms-price-service` and `oms-ui` get
  `"lock": "gradle"`. They share the `oms-contracts` included build and the Gradle daemon. oms-ui
  is included because its third command runs Gradle.
- Repositories without these keys get concurrency 2 and no locks. In the siblings, developer-cockpit
  has one module and knowledge-server's modules are independent.

Console output:
- `[m] <cmd>` when a command starts.
- `[m] exit <code> after <s>s, log: …` when it ends, with the 40-line tail on failure as today.
- Lines from different modules can interleave. Each line is complete and carries its module, and
  the command's own output goes only to its log.

### 5. Progress with several running commands (SPEC-0154)

- **`progress.json`**
  - Adds `running: [index…]`. `current` stays as the lowest running index, so older readers still
    see a command.
  - Adds `reusedModules: [m…]`.
  - Its `commands[]` holds only the commands that run in this pass, and `total` counts only those.
- **`verifyProgress()`**
  - Adds `running: [{index, total, module, command, startedAt, elapsedSeconds, expectedSeconds,
    log}]` and `reusedModules`.
  - `command` stays the first entry of `running`, or `null`.
  - An interrupted run lists in `running` the commands that were running when it stopped.
- **`verifyLine()`**
  - With one running command, the line is unchanged.
  - With several, it gives `commands 1 and 3 of 6:`, each command's
    `[module] cmd, 12s of about 30s (log)` in turn, and joins them with `; `.
  - The interrupted line names all of them in the same way.

### Mapping proposal → code

| What changes | Where |
|---|---|
| Evidence per module | `cmdVerify` writes `moduleRuns`; §1 |
| Freshness per module, stale modules named | `evidenceFreshness`, `GATES.verify`, `statusJson`, `cmdStatus`; §3 |
| Re-run only what changed, `--all` | `planVerify`; §2 |
| Independent modules concurrently, locks, limit | async `cmdVerify` scheduler; `verify.concurrency`, `modules.*.lock`; §4 |
| Progress shows every running command | `progress.running`, `verifyProgress`, `verifyLine`; §5 |
| Policy check every run | unchanged call before the commands |
| Legacy evidence | `evidenceFreshness` legacy branch; `prev = null` → all run |
| Docs and siblings | README, spec-verify skill, KB page; `spec install` for both siblings |

## Contract Changes

None for the OMS APIs or Avro schemas. The CLI's JSON outputs change only by adding fields:
- `last-run.json`: `moduleRuns`, plus `ranAt` and `reused` on `commands[]` entries. It loses the
  top-level `fingerprint` in new files; nothing outside the engine reads it.
- `status --json` / `list --json` `evidence`: adds `staleModules` and `moduleRuns`.
- `verify` (progress): adds `running` and `reusedModules`.
- `specs/config.json`: adds `verify.concurrency` and `modules.<m>.lock`, both optional.

All of this is additive for the developer cockpit, which reads only the existing `evidence` fields.

## Data & Persistence

None in the database. The file format is described in §1.
- An older `last-run.json` is read through the legacy branch and is never rewritten in place.
- The next `spec verify` replaces it with a per-module file and runs every module, because a
  legacy file gives `prev = null`.
- Archived tickets keep their legacy files, and `status` on them behaves as before.

## Events & Messaging

None — no events or messages; this is a local CLI.

## Domain, State & Orchestration

None — the ticket stages and gates are unchanged. Only the verify gate's freshness rule becomes
per-module, and its error message names the stale modules.

## Alternatives & Decisions

- **Decision: unit of reuse and concurrency is the module.** Alternative: per command. Rejected:
  a module's commands often depend on each other's outputs (oms-ui lint after test), and the
  fingerprint is per module anyway.
- **Decision: reuse only the ticket's own last record.** Alternatives: a repository-wide cache keyed
  by fingerprint, or reuse across tickets. Rejected for now (out of scope): who ran what and where
  becomes hard to trace in `verification.md`, and a cache needs eviction.
- **Decision: a stale or reused-module decision uses the fingerprint plus the configured commands.**
  Alternative: the fingerprint only. Rejected: a module whose commands were added in config but
  never run would count as verified.
- **Decision: a consumer re-runs when a module it consumes re-runs, not when that module was
  reused.** This matches the meaning of `impacts`: a consumer depends on its producer's code, so if
  the producer did not change, the consumer's earlier result still holds.
- **Decision: a `lock` key in config rather than inferring shared builds.** Alternatives:
  inferring Gradle composite inclusion from `settings.gradle`, or serialising by command prefix.
  Rejected: both are Gradle-specific magic in a generic engine. A declared lock is explicit and
  works for any shared resource.
- **Decision: default concurrency 2.** Alternatives: 1 (no change), or the CPU count. 2 gives the
  benefit (a Gradle module alongside the Node modules) without loading the machine much. In oms the
  Gradle lock already limits the heavy work to one build at a time.
- **Decision: drop the top-level `fingerprint` from new files.** Alternative: keep writing it. That
  would cost a second full pass over every module's files for a value only the legacy branch reads.
  Its absence is also what marks the new format.
- **Added during implementation: an `evidence:` line in `spec status`.** §3 said the text status
  adds `stale: B` to "its evidence line", but the text status had no evidence line. It now prints
  `  evidence:  <result>, <date time> UTC[, stale: <modules>]` whenever `last-run.json` exists,
  after `tasks:`. It is additive: no existing line changes.
- **Changed after the independent review (round 1):**
  - A module's fingerprint is taken when its own commands end, not when the whole run ends (§1).
    With modules side by side, a short module can end minutes before the run does, and an edit in
    that window would otherwise be recorded as tested.
  - The scheduler starts any ready module first. The start-anyway fallback applies only when
    nothing runs and nothing is ready (a cycle). Before this, a consumer listed first in the
    ticket could start before its producer.
  - An exception in a module's run fails that module. Its commands that did not end are recorded
    with `exitCode: null`, instead of the module passing with the commands left out.
  - A module is reused only when its earlier command entries match its recorded commands.
- **Decision: `spawn` (async) instead of `spawnSync` in worker threads.** It is plain Node, and
  `main` is already async. No new dependency (P-17).

## Risks & Mitigations

- **A wrongly reused module hides a failure.**
  - Reuse needs the module's own content hash and its command list to match, and an earlier pass.
  - Any changed producer forces its consumers to re-run.
  - `--all` is there when in doubt, and AC-1 to AC-4 test the rules.
- **Concurrent Gradle builds corrupt each other.** All Gradle modules in oms share one lock, so at
  most one Gradle build runs at a time (AC-6 tests that locked modules never overlap).
- **Interleaved console output is hard to read.** Every line carries its module, the command output
  goes to per-command logs as before, and failure tails are printed whole.
- **A machine under load slows each module down.** The default limit is 2, and it can be set to 1.
- **Progress readers expect one command.** `current` and `command` stay, holding the first running
  command, and a single running command prints the same line as today.
- **Timing-based tests are flaky.** AC-6 asserts overlap from timestamps the commands record
  themselves (start and end markers), using 2-second sleeps, not wall-clock limits on the whole
  run.
- **A legacy file gets misread.** The branch is chosen by the presence of `moduleRuns`. The AC-8
  test seeds a legacy file written in the old format and compares it with the HEAD engine's answer.

## Test Strategy

All tests go into `specs/tools/spec.test.mjs` as a new `SPEC-0155` group. They use a temporary
repository (the existing `repoWith` / `verifyRepo` helpers) whose module commands are small Node
scripts that append `start <module> <ms>` and `end <module> <ms>` to a log under `tmp/`. They can
also sleep, or fail when a flag file exists.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | spec.test.mjs#"only the changed module runs again (SPEC-0155 AC-1)" | A unchanged, B changed: only B's start marker appears; output says A reused; `last-run.json` A `reused:true` with its first `ranAt`; result pass; `status --json` fresh |
| AC-2 | integration | spec.test.mjs#"a changed module re-runs its consumers (SPEC-0155 AC-2)" | A impacts B: change A, both run; then change B only, only B runs |
| AC-3 | integration | spec.test.mjs#"changed commands or a failed result re-run a module (SPEC-0155 AC-3)" | Config command changed: the module runs; a module that failed, with no file change: it runs again |
| AC-4 | integration | spec.test.mjs#"--all runs every module (SPEC-0155 AC-4)" | After a pass, `verify --all`: every module's start marker appears again; no `reused` |
| AC-5 | integration | spec.test.mjs#"stale modules are named (SPEC-0155 AC-5)" | Change B: `evidence.fresh` false, `staleModules` ['B']; `advance` fails, naming B; after verify, fresh |
| AC-6 | integration | spec.test.mjs#"independent modules run at the same time, locked or related ones do not (SPEC-0155 AC-6)" | Limit 2, independent modules sleeping 2s: their intervals overlap. Same lock: no overlap. A impacts B: B starts after A ends. Limit 1: no overlap |
| AC-7 | integration | spec.test.mjs#"status shows every running command (SPEC-0155 AC-7)" | Two sleeping modules held by a release file: `status --json` `verify.running` has 2 entries with module, elapsed and log; the text line names both; after release, none running |
| AC-8 | integration | spec.test.mjs#"evidence from before the change still counts (SPEC-0155 AC-8)" | A legacy `last-run.json`, written by the HEAD engine, reads fresh and passes the gate; after a change it is stale as under HEAD; the next verify runs every module |
| AC-9 | integration | spec.test.mjs#"README, skill and knowledge base describe module reuse (SPEC-0155 AC-9)" plus the existing sibling tests | Doc phrases present; the full suite passes; `install --check` exit 0 for both siblings |

The existing SPEC-0154 AC-4 assertion pins the `last-run.json` keys and changes with this ticket to
the new key set. That is the documented format change in §1.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No API or schema contract touched |
| P-02 | Specification before code, generated models only | n/a | No generated models; the file and JSON shapes are specified in this design |
| P-03 | Never edit generated code | n/a | No generated code |
| P-04 | Contracts evolve compatibly | comply | All JSON output changes are additive; legacy evidence is still read; the developer cockpit's fields keep their meaning |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | comply | The concurrency limit and `lock` rules are explicit in config. Producers finish before their consumers start. One process writes `last-run.json` and the progress file. Reuse is decided by content hash, so a re-run is idempotent |
| P-09 | Commands and queries stay separate | n/a | No CQRS code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transitions; ticket stages unchanged |
| P-11 | Layering and conventions | comply | Follows the engine's structure: small helpers (`planVerify`, `evidenceFreshness`) next to `fingerprint` and `cmdVerify` |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | CLI errors through `fail()` and gate errors, as elsewhere in the engine |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | One test per AC, written before the code, in `spec.test.mjs` |
| P-15 | Observability | n/a | No service; the run output and progress name reused and running modules |
| P-16 | Security | comply | Commands still come only from `specs/config.json`; no new input reaches a shell; the evidence stays agent-read-only through the existing hook |
| P-17 | Simplicity and dependencies | comply | No dependency; `child_process.spawn` from Node's standard library |
| P-18 | Modules build standalone | comply | The siblings get the same engine through `spec install`; the new config keys are optional |
| P-19 | Documentation follows behaviour | comply | README, spec-verify skill and the KB delivery page are updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/spec-driven-development.md`: say that `spec verify` re-runs only the
  modules that changed (and their consumers), and runs independent modules at the same time.
- Outside the knowledge base:
  - `specs/README.md`: a "Re-running a verification" passage covering reuse, `--all`, stale
    modules, `verify.concurrency` and `lock`;
  - the spec-verify skill: say that a re-run after a fix runs only the changed modules, and when to
    use `--all`.
