# Tasks — SPEC-0158: Queue verify runs that share a module

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the test file `queue.test.mjs` with its helpers: a throwaway repository (as `repoWith` builds in `spec.test.mjs`) with modules whose verify command is a node script that appends `start <name>` and `end <name>` lines with timestamps to a shared file and sleeps in between; starting the CLI as a child process; reading the intervals of a run from the shared file; killing a process tree (`taskkill /T /F` on Windows, a process-group signal elsewhere). Prove the helpers with `two runs started alone do not see each other` (two runs one after the other give two intervals that do not overlap) (AC-12)
  - files: specs/tools/queue.test.mjs
  - verify: `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-2** Write `a second run of the same module waits in one checkout`, `modules with the same lock wait for each other between runs`, `runs with different modules run at the same time` and `waiting runs start in the order they arrived` failing. Then add to `spec.mjs` the queue functions `queueDir` (the git common directory, or the temp folder without git), `runResources` (the `checkout:` resources only), `enqueue` (taking a number), `readQueue`, `blockersOf`, `waitForTurn` (one poll a second) and `leaveQueue` (also on `exit`, `SIGINT` and `SIGTERM`), with entries written to a temporary file and renamed. In `cmdVerify`: no queue when nothing has to run; take a number, wait, plan again and start over when the new plan needs a resource the entry does not have; write the entry's `state` `running`; delete the entry at the end (AC-1, AC-2, AC-6)
  - files: specs/tools/spec.mjs, specs/tools/queue.test.mjs
  - verify: `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-3** Write `a queued run shows what it waits behind` and `waiting is not part of a duration` failing. Then write the progress file with the state `queued`, `queuedAt` and `queue {behind, module}` while waiting; accept the state in `verifyProgress` (with `queue` and `waitedSeconds` in `status --json` and `list --json`, `null` in every other state) and in `verifyLine` (`queued behind <ticket> (<module>), <time>`); print one line when the wait starts, one when the blocker changes and `started after waiting <time>`; move the policy check and `startedAt` after the wait; write `queuedSeconds` into `last-run.json` (AC-5, AC-10)
  - files: specs/tools/spec.mjs, specs/tools/queue.test.mjs
  - verify: `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-4** Write `a killed run frees its module`, `a killed run's living command keeps the module`, `a killed waiting run does not hold its place`, `an entry with an old beat and a living foreign process stops counting` and the interrupted line of a queued run failing. Then add `entryCounts`: every run rewrites its `beat` every 5 seconds and records the process ids of its running commands in `children`; an entry counts while its process is alive and its `beat` is younger than 2 minutes, or while a child is alive and the `beat` is younger than 30 minutes; whoever reads an entry that no longer counts deletes it; the age of a `beat` is judged only on a poll that follows the same process's previous poll by less than 10 seconds; an unreadable entry counts as `choosing` for that poll (AC-7, AC-8)
  - files: specs/tools/spec.mjs, specs/tools/queue.test.mjs
  - verify: `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-5** Write `a heavy module is exclusive across worktrees` and `a module that is not heavy runs in two worktrees at once` (with `git worktree add`) failing. Then read `"heavy": true` per module, add the `heavy:<module>` resource for each heavy module that has to run, and set `"heavy": true` on `oms-core` in `specs/config.json` (AC-3, AC-4)
  - files: specs/tools/spec.mjs, specs/tools/queue.test.mjs, specs/config.json
  - verify: `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-6** Write `--no-wait exits 4 without running`, `--no-wait runs when nothing is in the way`, `two runs that need the same two modules in opposite order both complete` and `a run that reuses all its modules does not queue` failing. Then add the option `--no-wait` to `spec verify` (with a blocker: delete the entry, print `<id>: verify would wait behind <ticket> (<module>); not started (--no-wait)`, exit 4, no progress file and no evidence touched) and the help text (AC-9, AC-11)
  - files: specs/tools/spec.mjs, specs/tools/queue.test.mjs
  - verify: `cd specs/tools && node --test queue.test.mjs` passes
- [x] **T-7** Run the engine's whole test suite, and refresh the installed copies of the engine in the sibling repositories (AC-12)
  - files: specs/tools/spec.mjs
  - verify: `cd specs/tools && node --test` passes, and `node specs/tools/spec.mjs install ../developer-cockpit --check` and `node specs/tools/spec.mjs install ../knowledge-server --check` report no drift after `spec install` to each
- [x] **T-8** Update the documentation: `specs/README.md` "Following a verification" (the queued state, what a run holds, `heavy`, `--no-wait` and exit code 4, the queue folder, that a Gradle run outside `spec verify` is not seen; the paragraph on the manual quiet window is replaced), `oms-knowledge-base/delivery/spec-driven-development.md` (the same in short), `oms-knowledge-base/log.md`, and `.claude/skills/spec-verify/SKILL.md` (a queued run is normal: follow it with `spec status`, start a long run in the background, do not start a second one) (AC-5, AC-11)
  - files: specs/README.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/log.md, .claude/skills/spec-verify/SKILL.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `node specs/tools/spec.mjs install ../developer-cockpit --check` reports no drift
- [x] **T-9** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-9 was `Run spec verify` with a look at CI. Rewritten to the policy check (SPEC-0156); the CI half is
  checked after the push.
- A beat's age is judged only after more than 6 seconds of steady polling, not on the second poll as the design says:
  after a sleep of the machine, a waiting run would otherwise judge the running one before its next beat.
- An entry stays when its run ends by a signal while a command is still going, and an entry that cannot be read stops
  counting after 2 minutes. Both close a gap in the design's rules.
- `queue` in the JSON is also set for a run that was interrupted while queued, so that status can say so.
- A second run of a ticket that is already running waits without touching the ticket's progress file.
- AC-12 has a Linux half that only CI can show. T-9 checks it after the maintainer has pushed the
  change; until then the Linux half is recorded as open in `verification.md`.
- T-7 writes to the sibling repositories `../developer-cockpit` and `../knowledge-server`. The
  change there is committed by the maintainer in those repositories.
- The tests start real processes and wait on real time. Keep each script's sleep at one or two
  seconds so the whole file stays under four minutes (212 s for 39 tests), and give every test a time limit.
- The engine files are the workflow's own tooling: no other ticket's verify run should be going
  while T-2 to T-6 change `spec.mjs` in the shared checkout.
- Reviews at the verify stage changed the design in these points (tests in `queue.test.mjs`):
  - A running run blocks whatever its number is, and a waiting run whose entry others removed takes a new number.
  - A living command keeps its module also when the run's own process is silent. The limit for that is 60
    minutes instead of 30 (oms-core's check takes up to 31), counted from what the waiting run itself has
    observed, so a sleep of the machine does not use it up.
  - After a run died in the middle of a command, the next one waits 6 seconds: the Gradle daemon outlives its
    client. Measured on 2026-12-26: 0 to 0.3 s for a normal task, 10 s for one that ignores the interrupt.
    The second case is not covered, since AC-7 asks for a start within 10 seconds.
- `verify.queue` in the JSON is `{behind, module}` with `waitedSeconds` beside it; `design.md` had `queuedAt`
  and `waitedSeconds` inside `queue`. `queuedAt` is only in `progress.json`.
