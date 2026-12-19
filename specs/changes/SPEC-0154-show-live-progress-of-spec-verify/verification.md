# Verification — SPEC-0154: Show live progress of spec verify

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs` and passed in the latest `spec verify` run
(evidence/spec-tooling-1.log, 81/81).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `verify` field while the second command runs, in status and list `--json` | "status shows the command a running verify is on (SPEC-0154 AC-1)"; "spec step waits for a live run, and a half-written progress file is ignored (SPEC-0154 AC-6, AC-1)" (evidence/spec-tooling-1.log) | PASS |
| AC-2 | One status line with command, module, position, elapsed, expected or "no earlier run" | "the status line names command, position, elapsed and expected time (SPEC-0154 AC-2)" (evidence/spec-tooling-1.log); seen live on this ticket's own run: `running, step 1 of 5 — command 1 of 6: [spec-tooling] node --test, 1m44s of about 31s (evidence/spec-tooling-1.log)` | PASS |
| AC-3 | Expected duration = median of successful runs (20s); `null` without history | "the expected duration is the median of earlier successful runs (SPEC-0154 AC-3)", including a run with malformed `commands` entries (evidence/spec-tooling-1.log) | PASS |
| AC-4 | Finished run: passed/failed, nothing running, last-run.json fields unchanged | "a finished run reports its result and nothing running (SPEC-0154 AC-4)" (evidence/spec-tooling-1.log) | PASS |
| AC-5 | Killed run shows as `interrupted` with its command | "a killed run shows as interrupted (SPEC-0154 AC-5)", which also checks that `spec step` is refused afterwards (evidence/spec-tooling-1.log) | PASS |
| AC-6 | `spec step` shows step, position, note, time; unknown names exit 1 and change nothing | "spec step shows the agent's verify step (SPEC-0154 AC-6)", with `bogus`, `constructor`, `toString`, `__proto__`, `evidence` refused (evidence/spec-tooling-1.log); used for real on this ticket (trace, policy, review "second round", write-up) | PASS |
| AC-7 | Announced step ends on advance, reopen or a new run | "an announced step ends with the verify stage or a new run (SPEC-0154 AC-7)" (evidence/spec-tooling-1.log) | PASS |
| AC-8 | Progress file ignored by git, evidence stays fresh, edit denied, removed at archive | "the progress file is local, protected and removed at archive (SPEC-0154 AC-8)" (evidence/spec-tooling-1.log); `status SPEC-0154 --json` reports the evidence fresh with progress.json present | PASS |
| AC-9 | Full suite passes, siblings without drift and ignoring the file, docs updated | "README, skill and knowledge base describe following a verification (SPEC-0154 AC-9)", "developer-cockpit has the progress-aware engine", "knowledge-server has the progress-aware engine" (evidence/spec-tooling-1.log); `install --check` exit 0 for both siblings | PASS |

## Goal Assessment

The goal asks that, while `spec verify` runs and while the agent works through the later steps, the
current step, the running command, its elapsed time and its expected duration can be read from the
ticket folder and from `spec status`, so the cockpit and a terminal can show them.

- **Met.** `evidence/progress.json` (the ticket folder), the `verify:` line of `spec status` and the
  `verify` field of `status --json` and `list --json` carry all four facts for the five steps. This
  ticket's own verification was followed that way.
- **Not in this ticket.** The cockpit does not show the progress yet. That is DC-0012, filed with
  this ticket, and the README, skill and knowledge base now say so instead of claiming it.
- **Limit.** The expected duration is only as good as the history. Only the latest run per ticket
  is kept, so the estimate can lag when a command gets slower: the 31s median against this
  ticket's 154s suite run. See follow-ups.

## Policy Review

The change touches only the spec engine (`specs/tools`), its tests, the spec-verify skill, the
README, one knowledge-base page, `.gitignore`, and the siblings' installed copies. No service
module, contract, schema or runtime code changed.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or model; the CLI's JSON shape is specified in design.md |
| P-03 | Never edit generated code | N/A | No generated code touched |
| P-04 | Contracts evolve compatibly | PASS | `verify` is a new additive field in `--json`; `last-run.json` keeps exactly its fields (AC-4 test) |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database |
| P-08 | Concurrency and idempotency are explicit | PASS | Writers are the single verify process and the agent's `spec step`, which refuses while a run is alive or interrupted. Readers tolerate half-written files (test). The read-modify-write race in `spec step` is noted as a follow-up. |
| P-09 | Commands and queries stay separate | N/A | No CQRS code |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order transitions |
| P-11 | Layering and conventions | PASS | Follows the engine's existing helpers (readJsonSafe, ticketJson, cmd* functions) |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | CLI errors use the engine's `fail()` with exit 1 |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a named test; the review findings got failing tests before the fixes |
| P-15 | Observability | N/A | No service telemetry; the change itself is progress visibility |
| P-16 | Security | PASS | Local file only, no network; the note is single-lined; step names checked with `Object.hasOwn`, so no prototype names; the hook denies agent edits to `evidence/` |
| P-17 | Simplicity and dependencies | PASS | Zero new dependencies; one JSON file; liveness via `process.kill(pid, 0)` |
| P-18 | Modules build standalone | PASS | Siblings carry the same engine (`install --check` exit 0 for both) |
| P-19 | Documentation follows behaviour | PASS | README "Following a verification", spec-verify skill, KB delivery page; cockpit display marked as DC-0012 |

## Independent Review

The spec-reviewer agent reviewed in two rounds.

**Round 1: NOT MET.** The ticket was reopened at implement and tasks T-12 to T-14 were added.
- *Blocking:* `spec step` and the reader accepted inherited names (`constructor`, `toString`,
  `__proto__`) as steps.
  - Fixed: `isAgentStep` uses `Object.hasOwn`, in both `cmdStep` and `verifyProgress`.
  - The AC-6 test covers the names.
- *Minor:* the docs claimed the developer cockpit shows the progress, but DC-0012 is not done.
  - Fixed: the README, skill and KB now name DC-0012 as future work.
  - The AC-9 test rejects the old claims.
- *Minor:* the README said only `spec verify` and `spec step` write the file, and the hook message
  named only `spec verify`.
  - Fixed: the README now says "the spec CLI", including advance and reopen.
  - The hook message names `spec step`.
  - The SPEC-0086 AC-2 regression test allows exactly that rewording against the HEAD engine.
- *Minor:* `spec step` after an interrupted run succeeded, but the step was never shown.
  - Fixed: it now exits 1 and asks to run `spec verify` again.
  - Tested in AC-5.
- *Minor:* an announced step is hidden while the ticket is blocked, and its elapsed time includes
  the blocked time.
  - Kept as designed and now documented in the README.
- *Minor:* malformed `commands` entries in an earlier `last-run.json` crashed the estimate.
  - Fixed: they are skipped.
  - Tested in AC-3.

**Round 2: MET.** The reviewer re-checked all five findings against the code. It reran the
blocking case and the interrupted-run refusal in a temporary repository: exit 1 and an unchanged
`progress.json` each time. It found nothing new and no goal gap.

## Automated Evidence

`evidence/last-run.json`:
- Ran 2026-12-19T13:22:43Z, result **pass**, fingerprint `b631f65a7fabac30`.
- Policy check passed with no errors or warnings, on changes since main (merge-base 7abc73be).

| Module | Command | Exit | Seconds |
|---|---|---|---|
| spec-tooling | `node --test` | 0 | 154 |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 20 |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 1 |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 |

Also run outside the evidence:
- `node --test tools/spec-hooks/check-hooks.test.mjs`: 7/7.
- `spec install ../developer-cockpit --check` and `../knowledge-server --check`: exit 0.

## Follow-ups

- **Estimate staleness.** Only each ticket's latest `last-run.json` is kept, so the median lags when
  a command gets slower: 31s estimated, 154s actual for the engine suite. A per-command history
  file would fix this. Not filed yet; it is up to the requester.
- **Cockpit display.** DC-0012 (developer-cockpit) reads the `verify` field.
- **`spec step` read-modify-write.** Two concurrent `spec step` calls on one ticket could lose one
  announcement. That is harmless with one agent per ticket.
- **Untested limit.** The "newest 20 samples" limit of the estimate has no test of its own.
- **PID reuse.** A reused pid could make a dead run look alive until its next write. That is rare
  and accepted in the design.

## Verdict

Verdict: GOAL MET
