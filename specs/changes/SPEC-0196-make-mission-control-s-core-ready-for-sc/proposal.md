# Proposal — SPEC-0196: Make mission-control's core ready for scenario tests

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Mission Control runs load tests well, but the scenario suite (SPEC-0197) needs more from it, and a review on
2026-12-31 found defects that make its results less trustworthy:

- **Watching a run can disturb it.** Every live snapshot sorts all samples again, on the thread that sends the orders.
  With synthetic data on a busy laptop, one snapshot took about 210 ms at 12,000 orders, 320 ms at 24,000 and 2.7 s at
  120,000. The UI asks for one every second. A run counts as generator-limited when the p99 lateness of its sends passes
  50 ms, so a long run can be flagged because someone watched it.
- **A run that cannot be saved disappears.** The failure is only logged. The UI stays on the last live snapshot.
- **An event can be missed at the start.** The Kafka client reports that it has joined the group before it looks up the
  latest offsets. A record published in between is skipped. This was found by reading the code, not observed.
- **The clients serve load runs only.** The Kafka reader keeps about ten fields of an order message and drops the
  quantities, the cancel state and the headers. The OMS client can create an order but not cancel, replace, or act as
  the venue.
- **The code layers import each other**, and `mission-control/docs/` holds 4,600 lines about a design that was abandoned.

Without this ticket the scenario suite would need clients of its own, and would inherit the gap at the start.

## What Changes

- A live snapshot takes a short, bounded time, however many orders the run has. Live percentiles may be approximate;
  the figures of a finished run stay exact.
- A run that fails after it started ends with the new status `FAILED` and a reason, in the API and the UI.
- An event source that has started delivers every record published from then on.
- The Kafka reader returns whole decoded records, with their topic, partition, offset, key and headers.
- The OMS client sends every command type as the client, the venue or an operator, and returns the answer.
- `mission-control/docs/` is deleted. This reverses a decision of SPEC-0117, which kept the content; Git still has it.

## Scope

### In scope

- The changes above in `mission-control`, and the pages that describe them.
- A test that keeps the code layers apart.

### Out of scope

- Scenarios (SPEC-0197), fault injection and producing to Kafka.
- Surviving a broker outage during a run; it belongs to the fault injection ticket.
- Changing the architecture. Mission Control stays a local server with a browser UI: it must run without a display for
  `spec verify`, and Electron would add nothing it needs.
- Replacing the Kafka client library.
- Higher rates or longer runs.

## Acceptance Criteria

- **AC-1** — Given an active run with 120,000 tracked orders, when a live snapshot is taken, then it takes less than
  20 ms, as the median of 7 snapshots.
- **AC-2** — Given a recorded set of order events, when a run over them finishes, then its stored counts, percentiles
  and histograms equal those that the code before this ticket computed.
- **AC-3** — Given a run whose result cannot be stored, when it ends, then the API reports it as `FAILED` with the
  reason, the UI leaves the live view and shows that reason, and a new run can be started.
- **AC-4** — Given topics that already hold records, when an event source has started and a record is published at once,
  then that record is delivered and none of the earlier ones is.
- **AC-5** — Given an order message on Kafka, when it is read, then all its fields are available with its topic,
  partition, offset, key and headers; and given a record that cannot be decoded, then it is counted and reading goes on.
- **AC-6** — Given a command and one of the roles client, venue or operator, when it is sent, then the request carries a
  token of that role's development client, and the caller gets the HTTP status and body, also for a refusal.
- **AC-7** — Given a source file that imports from a higher layer, when the tests run, then they fail and name the file
  and the import.
- **AC-8** — Given the repository after this ticket, when the documentation checks run, then they pass, and
  `mission-control/docs/` does not exist. Today one of these checks requires its two files.

## Impact

| Area | Impact |
|---|---|
| Modules | mission-control, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none in the OMS; runs already stored by Mission Control stay readable |
| Events / Kafka topics | none; Mission Control still only reads |
| Consumers (oms-ui, downstream) | none; Mission Control's own API gains the status `FAILED` |
| Knowledge base | `tools/mission-control.md`; also `mission-control/README.md` and the test in `tools/docs-check` |

## Open Questions

- [resolved] May live percentiles be approximate? → assumption: yes. They are for watching; results are read from the
  finished run, which stays exact.
- [resolved] The goal says the one-run lock serves load runs only. Does it have to change now? → assumption: no. The
  scenario suite runs in a process of its own, which a lock inside the server cannot hold back. The suite asks the
  server whether a run is active instead (SPEC-0197).
- [resolved] SPEC-0117 kept the old design and plan. Delete them now? → assumption: yes. Almost none of it was built, and
  approving this proposal approves the deletion.
- [deferred] Should the unmaintained-looking `kafkajs` be replaced? → safe to defer: it works today, and it stays behind
  one interface.
