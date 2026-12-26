# Tasks — SPEC-0160: Report process metrics with spec stats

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

- [x] **T-1** Add the test file `stats.test.mjs` with a helper that writes tickets with a chosen log (and `evidence/last-run.json` where needed) into a throwaway repository and runs that repository's copy of the CLI. Write `stage and ticket lead times are the differences of the log times` failing. Then add `spec stats [id…] [--json]` to `spec.mjs`: `cmdStats` with the `case` in `main()` and the `HELP` line, `parseLog(body)` (the message patterns of the design's table, date and optional time read as UTC, anything else a note), `ticketStats` with the work clock only (the ticket's start is its first line with a time; stage minutes and entries; `leadMinutes` up to the last `verify → done`; the outcome), and the JSON form with `filter`, `tickets` and an empty `totals`. It reads with `tryLoadTicket` and `fs.readFileSync` only; an unknown id fails with a usage message and exit 1 (AC-1)
  - files: specs/tools/spec.mjs, specs/tools/stats.test.mjs
  - verify: `cd specs/tools && node --test stats.test.mjs` passes
- [x] **T-2** Write `time awaiting approval is the human wait, apart from the stages`, `blocked time and the block's class` and `withdrawn and unfinished tickets are not done` failing. Then add the awaiting and blocked clocks to `ticketStats` (exactly one clock runs at a time; an interval still open at the end of the log is not counted; the current time is never read), `waitMinutes` and `waits` per stage, `blockedMinutes` and `blocks` with reason, class and minutes, and the block classes with their patterns as constants (AC-2, AC-3, AC-10)
  - files: specs/tools/spec.mjs, specs/tools/stats.test.mjs
  - verify: `cd specs/tools && node --test stats.test.mjs` passes
- [x] **T-3** Write `verify runs and failed runs`, `reopens by cause` and `a log it cannot time is left out and counted` failing. Then count verify runs and failed runs, reopens by cause (`review`, `failed-verify`, `requested-changes`, `other`, the first that applies), changes requested and autopilot switch-offs by stage; mark a ticket `timed: false` with null minute fields when a line that moves a clock has no time or a time is earlier than the one before it, keeping its counts (AC-4, AC-5, AC-9)
  - files: specs/tools/spec.mjs, specs/tools/stats.test.mjs
  - verify: `cd specs/tools && node --test stats.test.mjs` passes
- [x] **T-4** Write `verify command durations per module`, `since and until select by created date` and `median and p90 are nearest-rank` failing. Then read each ticket's `evidence/last-run.json` (entries that are not `reused` and have numeric `seconds`), add `totalStats` (tickets by outcome; `count`, `median`, `p90` and `leftOut` for the lead time, each stage, the wait and the blocked time, nearest-rank; the sums of the counts; the two shares as whole percent; runs, median and longest per `(module, command)`; tickets without evidence), and the options `--since` and `--until` on the front-matter `created` date, both ends included; a date that is not `YYYY-MM-DD` fails with a usage message and exit 1 (AC-6, AC-7)
  - files: specs/tools/spec.mjs, specs/tools/stats.test.mjs
  - verify: `cd specs/tools && node --test stats.test.mjs` passes
- [x] **T-5** Write `every number of the text form is in the JSON` failing. Then add the text form of the design (whole minutes, seconds and percent, no rounding of its own) and the option `--tickets`; one line per ticket is also printed when ids are given (AC-8)
  - files: specs/tools/spec.mjs, specs/tools/stats.test.mjs
  - verify: `cd specs/tools && node --test stats.test.mjs` passes
- [x] **T-6** Add `reads this repository's tickets within 5 seconds and changes nothing` (in `repoWith({ copyTickets: true })` committed to git: exit 0 in under 5 seconds, `git status --porcelain` empty afterwards) and `reads every line the engine writes` (a ticket driven through `advance`, `block`, `unblock`, `reopen`, `note` and `autopilot`: no line of its log is a note except the one written with `spec note`). Add `copyTickets` to the test helper if `repoWith` does not have it. Fix what the two tests find (AC-11)
  - files: specs/tools/stats.test.mjs, specs/tools/spec.mjs
  - verify: `cd specs/tools && node --test stats.test.mjs` passes
- [x] **T-7** Run the engine's whole test suite, and refresh the installed copies of the engine in the sibling repositories (AC-11)
  - files: specs/tools/spec.mjs
  - verify: `cd specs/tools && node --test` passes, and `node specs/tools/spec.mjs install ../developer-cockpit --check` and `node specs/tools/spec.mjs install ../knowledge-server --check` report no drift after `spec install` to each
- [x] **T-8** Update the documentation: `specs/README.md`, a section "Process metrics" (the command and its options, each figure's definition with the three clocks, the start of a ticket and what is left out, the reopen causes and block classes with their patterns, the note that design-review blocks before SPEC-0153 are blocks of class `review`), `oms-knowledge-base/delivery/spec-driven-development.md` (the command and its use: comparing two periods before and after a process change), `oms-knowledge-base/log.md` (AC-1)
  - files: specs/README.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `node specs/tools/spec.mjs stats --since 2026-12-01` prints the totals for this repository
- [x] **T-9** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- The helpers `parseLog`, `ticketStats` and `totalStats` are not exported; every test runs the CLI.
- T-7 writes to the sibling repositories `../developer-cockpit` and `../knowledge-server`. The
  change there is committed by the maintainer in those repositories.
- SPEC-0156 and SPEC-0158 change `spec.mjs` too. This ticket adds one function group, one `case`
  and one `HELP` line, and is implemented in the tooling lane, one ticket at a time.
- Follow-up named by the design (D3), not part of this ticket: write the time on the `created`
  log line.
- T-9 was `Run spec verify`; rewritten to the policy check (SPEC-0156).
- Beyond the design: the JSON also has the sums `reopenCount`, `blockCount` and `autopilotStallCount`, because
  the text form prints them and AC-8 wants each number in both, and `unreadable`, the ticket folders without a
  readable `ticket.md`.
- A ticket whose log has no time at all is also "not timed"; it would otherwise count as one that never waited.
- The reviews at the verify stage changed these rules of the design, each with a test:
  - `failed-verify`: a failed run counts until the next reopen, not until the next stage change. The full run used
    to be the last task of implement, so the design's rule never counted one in the whole archive.
  - A block during an approval wait interrupts the wait, and the wait goes on after `unblocked`. An approval that
    answers no running wait moves no clock.
  - The lead time is the sum of the clocks, so the time between `done` and a later reopen is not in it.
  - The class of a block is that of the word that comes first in the reason, not of the first class in the list;
    words for people (requester, maintainer, human) decide only when no other word matches.
  - The log is read to the end of the file, since the engine writes the line breaks of a reason as they are.
