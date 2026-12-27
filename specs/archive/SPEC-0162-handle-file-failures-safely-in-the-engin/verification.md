# Verification — SPEC-0162: Handle file failures safely in the engine

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs`. Each ran and passed in the latest run, recorded in
`evidence/spec-tooling-1.log` (108/108, none skipped).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A failed move: non-zero exit, folder and cause named, ticket folder byte for byte unchanged | `an archive that cannot move the folder changes nothing (SPEC-0162 AC-1)`: a non-empty folder already at the target; `filesOf` compares every file, dotfiles included. `a move refused with EPERM changes nothing, for archive and withdraw (SPEC-0162 AC-1, AC-7)`: the rename itself is refused with `EPERM`, the cockpit case. Both fail on the engine before the change. `README describes archiving (SPEC-0162 AC-1)` | PASS |
| AC-2 | Two failed archives, then a successful one: exactly one `archived` line | `a retried archive logs archived once (SPEC-0162 AC-2)`; fails on the engine before the change | PASS |
| AC-3 | A successful archive: `autopilot: false`, one `archived`, `last-run.json` kept, no logs or state files | `a successful archive keeps the evidence and drops logs and state (SPEC-0162 AC-3)`; also the existing `SPEC-0154 AC-8` and `SPEC-0157 AC-8` archive tests | PASS |
| AC-4 | Archiving a ticket that is not done: non-zero exit, nothing changed | `archiving a ticket that is not done changes nothing (SPEC-0162 AC-4)` | PASS |
| AC-5 | An unwritable verify log fails only its module; the other module runs; `fail`, exit 1, no stack trace, progress `failed` | `a verify log that cannot be written fails only its module (SPEC-0162 AC-5)`. The engine is run with `--import ./fault.mjs`, which makes the header write of `a-1.log` throw `EIO`. The test asserts every part of the then-clause. It passes before and after the change, as the AC says ("today's behaviour") | PASS |
| AC-6 | Every log the run opened is closed once, counted inside the engine's process | `every verify log the run opened is closed once (SPEC-0162 AC-6)`. `fault.mjs` records each open of a `.log` file and its closes. A control run without the fault and a run with it both show `a-1.log` and `b-1.log` closed exactly once. The fault case fails on the engine before the change | PASS |
| AC-7 | A successful withdraw: in `specs/archive`, `withdrawn`, one `withdrawn: <reason>` line | `a successful withdraw is unchanged, a blocked one changes nothing (SPEC-0162 AC-7)`; the refused-move test above covers the withdraw path that changed | PASS |
| AC-8 | Siblings report no drift after the install | `developer-cockpit has the archive-safe engine (SPEC-0162 AC-8)` and `knowledge-server has the archive-safe engine (SPEC-0162 AC-8)`. Run by hand, `install ../developer-cockpit --check` and `install ../knowledge-server --check` both exit 0, and both siblings' README is identical to oms's | PASS |

## Goal Assessment

The goal names two defects, and both are fixed.

- **Archive.** `spec archive` no longer writes the `archived` line, or anything else, before the
  folder has moved.
  - `moveToArchive` now renames first and only then writes `ticket.md` and removes the logs and
    state files.
  - A refused move ends with one line, for example
    `could not move specs/changes/<dir> to specs/archive: EPERM; nothing was changed`, and leaves
    the folder as it was.
  - Retrying after the cockpit is closed archives the ticket with one `archived` line. This is the
    situation that produced the stray lines in SPEC-0153 to 0157.
- **Verify log.** The verify log is closed in a `finally`, including when its header cannot be
  written. AC-6 shows this, counted inside the engine.

What the tests do not reproduce, and why that is acceptable:

- **The cockpit's real lock.** A folder watcher does not block the rename on Windows (checked
  during design). The tests refuse the rename with an injected `EPERM`, or with an existing
  target, which fails with a real `EPERM` on Windows. The engine handles every rename error on the
  same path.
- **Withdraw, a deliberate deviation.** The proposal's out-of-scope note said the failed-withdraw
  behaviour "stays". Because withdraw shares `moveToArchive`, a withdraw whose move fails now also
  changes nothing, instead of leaving a `withdrawn` ticket in `specs/changes`.
  - The design recorded this ("Decision: withdraw gets the same safety"), and the design was
    approved with it.
  - The reviewer judged it acceptable.
  - The guard for half-withdrawn tickets that older engines left is kept, and its comment now says
    so.

## Policy Review

Checked against `git diff -- specs/tools specs/README.md` and the sibling installs.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No API or schema contract touched |
| P-02 | Specification before code, generated models only | N/A | No generated models |
| P-03 | Never edit generated code | N/A | No generated code |
| P-04 | Contracts evolve compatibly | PASS | CLI arguments, exit codes, JSON output and file formats unchanged; a failed move's uncaught stack trace becomes one `fail` line with exit 1 |
| P-05 | Every state change is recorded in the event log | N/A | No order state; the ticket log now records only an archive that happened |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database |
| P-08 | Concurrency and idempotency are explicit | PASS | A failed archive or withdraw changes nothing, so a retry is safe. Only the successful attempt writes. The rename is the single atomic step |
| P-09 | Commands and queries stay separate | N/A | No CQRS code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | Ticket stages unchanged |
| P-11 | Layering and conventions | PASS | Changes stay inside `moveToArchive` and `runCommand`. Errors go through `fail()`. Tests follow the existing temp-repo helpers |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | CLI errors through `fail()`, as elsewhere in the engine |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test. The tests for AC-1, AC-2, AC-6 and the refused move were run red on the engine before the change. The first test batch was appended before autopilot was switched off (tasks.md Notes) |
| P-15 | Observability | N/A | No service |
| P-16 | Security | PASS | No new input reaches a shell or a path. The `--import` fault modules exist only in temp test repositories |
| P-17 | Simplicity and dependencies | PASS | No dependency; a reorder and a `try … finally` |
| P-18 | Modules build standalone | PASS | Both siblings have the same engine through `spec install` (`--check` exits 0) |
| P-19 | Documentation follows behaviour | PASS | `specs/README.md` "Archiving a ticket", copied to both siblings. No knowledge-base page describes these internals |

## Independent Review

The spec-reviewer agent gave verdict **MET**, with every AC proven. It confirmed by its own run
that the tests for AC-1, AC-2 and AC-6 fail against main's engine. Its findings:

1. **[minor] The "blocked withdraw" half of the AC-7 test hit withdraw's own pre-check, not the
   changed move.** Fixed in T-8: a new test refuses the rename itself with `EPERM`, through an
   `--import` module, for both archive and withdraw. It fails on the engine before the change and
   passes now.
2. **[minor] The comment on the guard for half-withdrawn tickets described a state the engine no
   longer produces.** Fixed: it now says the guard is for tickets left by engines from before
   SPEC-0162.
3. **[minor] The proposal says the failed-withdraw behaviour "stays", but the code changes it.**
   Accepted as a deliberate deviation. It was recorded in the approved design and is reconciled in
   the Goal Assessment above. The reviewer judged it acceptable.
4. **[minor] verification.md was still the template.** It was expected at that step, and is
   written now.

## Automated Evidence

`evidence/last-run.json` was written at 2026-12-20T07:06:56Z with result **pass**. This run came
after the last code change (T-8).

- Policy check (changes since main, merge-base 14b6592d): PASS, no errors.
- spec-tooling: `node --test` exited 0 after 224s, 108/108 tests (`evidence/spec-tooling-1.log`).

Also run during implementation (T-6): `node --test tools/spec-hooks/check-hooks.test.mjs` passed
7/7. The only engine change after that run is a comment.

## Follow-ups

- **A failure after the move.** If saving `ticket.md` or removing a log fails after the folder has
  moved, the ticket is archived without its last log line. This is accepted in the design as
  rarer than today's case, and is not ticketed.
- **The four tickets archived earlier.** SPEC-0153, 0154, 0155 and 0157 carry stray `archived`
  lines from before this fix. They are harmless history, and only a human can edit `ticket.md`.

## Verdict

Verdict: GOAL MET
