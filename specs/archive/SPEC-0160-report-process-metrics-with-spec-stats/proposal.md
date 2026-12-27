# Proposal — SPEC-0160: Report process metrics with spec stats

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The spec workflow cannot say how well it works, so a change to a skill or to the engine cannot be
judged by its effect.

- **The numbers exist only as a one-off.** The spec process analysis of 2026-12-17 computed them
  by hand from the ticket logs: 60 of 137 tickets were sent back to implement by the reviewer
  after a verify run, and 30 tickets had their autopilot switched off for no progress. Those two
  numbers led to SPEC-0156 and SPEC-0157.
- **The data is already recorded.** Every ticket's `ticket.md` ends with a log of dated lines:
  stage changes, gates, approvals, blocks, reopens with their reason, verify runs with their
  result, autopilot switches. Each ticket's `evidence/last-run.json` holds the duration of every
  verify command.
- **Nothing reads it.** After a change such as SPEC-0156 there is no way to see whether fewer
  tickets are sent back, short of repeating the analysis by hand.

The Goal asks whether the skills need evals. Measurement comes first: it shows where the workflow
loses time, and it is what an eval's effect would be judged by.

If nothing is done, process changes keep being made on impressions.

## What Changes

- **A new command `spec stats`** reports, for the tickets it covers:
  - the lead time of each stage (proposal, design, plan, implement, verify) and of the whole
    ticket;
  - the human wait: the time a ticket spent awaiting approval;
  - the time a ticket spent blocked;
  - verify runs and failed verify runs per ticket;
  - reopens by cause: after a failed verify run, after a review finding, after requested changes,
    other;
  - blocks by reason;
  - autopilot switch-offs for no progress;
  - the duration of each verify command, per module.
- **It covers active and archived tickets.** `--since` and `--until` limit it to tickets created
  in a period, so that two periods can be compared. Ticket ids as arguments limit it to those
  tickets.
- **It prints text, and JSON with `--json`**, with the same numbers.
- **Per ticket and in total.** The totals give the count, the median and the 90th percentile of
  each time, and the share of tickets with at least one failed verify run or reopen.
- **It only reads.** It changes no ticket and writes no file.
- **It says what it could not read.** A ticket whose log lacks the times a figure needs is left
  out of that figure and counted as left out.

## Scope

### In scope

- The `spec stats` command in `specs/tools/spec.mjs` and its tests.
- `specs/README.md`, the knowledge-base delivery page, and the installed engine in the sibling
  repositories.

### Out of scope

- **Evals of the skills.** SPEC-0161 builds the first one, for the reviewer.
- **Tokens and cost per ticket.** The ticket logs do not record them.
- **New log lines.** The command reads what the engine writes today. If a figure needs a fact the
  log lacks, the report says so and a follow-up ticket adds the line.
- **Charts, a dashboard or a cockpit view.** The JSON is there for them.
- **Stats across repositories in one call.** The command runs in one repository, as every `spec`
  command does.
- **Judging the numbers.** The command reports; it sets no thresholds.

## Acceptance Criteria

- **AC-1** — Given a ticket whose log has the stage changes of a complete run at known times, when
  `spec stats <id>` runs, then the lead time of each stage and of the whole ticket equals the
  difference of those times.
- **AC-2** — Given a ticket that awaited proposal approval for 17 minutes and design approval for
  5 minutes, when the stats are read, then its human wait is 22 minutes and is reported apart from
  the stage lead times.
- **AC-3** — Given a ticket that was blocked for 4 minutes and then unblocked, when the stats are
  read, then its blocked time is 4 minutes and its block is counted under its reason.
- **AC-4** — Given a ticket with three verify runs of which one failed, when the stats are read,
  then it reports 3 runs and 1 failed run.
- **AC-5** — Given a ticket reopened once after a failed verify run, once with a reason that names
  review findings and once after requested changes, when the stats are read, then it reports one
  reopen under each of those causes.
- **AC-6** — Given tickets with `evidence/last-run.json`, when the stats are read, then each
  verify command is listed per module with its number of runs, its median and its longest
  duration.
- **AC-7** — Given `--since` and `--until`, when the stats run, then only tickets created in that
  period are counted, and the totals give the count, median and 90th percentile of each time over
  them.
- **AC-8** — Given `--json`, when the stats run, then the output is valid JSON, and every number of
  the text output is in it with the same value.
- **AC-9** — Given a ticket whose log has only dates for some lines, an unknown line, or no
  evidence file, when the stats run, then the command does not fail, the ticket is left out of
  the figures it cannot support, and the output names how many tickets each figure left out.
- **AC-10** — Given a withdrawn ticket and an unfinished ticket, when the stats run, then both are
  counted with the stages they completed, and neither is counted as done.
- **AC-11** — Given the archive of this repository, when `spec stats` runs over all of it, then it
  completes within 5 seconds, and no file in the repository has changed.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. It reads `ticket.md` and `evidence/last-run.json` |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | developer-cockpit and knowledge-server get the command with the refreshed engine. Nothing depends on it yet |
| Knowledge base | `specs/README.md`, `oms-knowledge-base/delivery/spec-driven-development.md` |

## Open Questions

- [resolved] How is the cause of a reopen known? → from the log: a reopen that follows a failed
  verify run, a reopen whose reason names a review, a reopen that follows requested changes, and
  the rest as other. The design lists the exact patterns. A cause field on `spec reopen` would be
  more exact and is a follow-up if the patterns prove too loose.
- [resolved] Which time is the lead time of a stage that was entered twice? → assumption: the sum
  of the time spent in it, with the number of entries reported next to it.
- [resolved] Are the times comparable across the whole archive? → no. Early logs have dates
  without a time. AC-9 covers them: they are left out and counted.
- [resolved] Does human wait count nights? → assumption: yes, it is wall-clock time. It is what
  the ticket actually waited; the report is a median over many tickets.
- [deferred] The duration of a verify command over time, not only the last run of each ticket. →
  `last-run.json` keeps the last run. A history of runs is a follow-up of SPEC-0154 and
  SPEC-0155.
