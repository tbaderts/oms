# Design — SPEC-0160: Report process metrics with spec stats

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The engine** is one file, `specs/tools/spec.mjs`. Commands are functions `cmd<Name>` reached
  from the `switch` in `main()` and listed in `HELP`. `spec install <repo>` copies the engine to
  the sibling repositories, and `spec install <repo> --check` reports drift.
- **Tickets.** `ticketDirs(true)` lists the folders of `specs/changes` and `specs/archive`;
  `tryLoadTicket(dir)` reads a `ticket.md` (front matter and body) without failing on a broken
  one. A withdrawn ticket has `status: withdrawn` and sits in the archive.
- **The log.** Every state change appends one line to the `## Log` section through `logTo`:
  `- <YYYY-MM-DD HH:MM> — <message>`, in UTC, to the minute. The template writes the first line
  as `- <YYYY-MM-DD> created`, without a time. The messages the engine writes:

  | Message | Written by |
  |---|---|
  | `<stage> gate passed; awaiting human approval[ (policy exceptions: …)]` | `advance` |
  | `<stage> approved by <name>` | `approve` |
  | `changes requested on <stage> by <name>: <text>` | `request-changes` |
  | `<stage> → <next>` | `advance` |
  | `reopened at <stage>: <reason>` | `reopen` |
  | `blocked: <reason>` and `unblocked → <stage>` | `block`, `unblock` |
  | `verify run: pass` or `verify run: fail` | `verify` |
  | `autopilot on[ (session …)]`, `autopilot off` | `autopilot` |
  | `autopilot switched off: no progress after <n> continuation prompts at stage <stage>` | the Stop hook |
  | `set <key> = <value>`, `archived`, `withdrawn: <reason>` | `set`, `archive`, `withdraw` |
  | anything else | `note` |

- **What the archive holds today** (161 tickets, 2,708 log lines): every line except `created` has
  a time. 381 verify runs, 110 reopens, 112 blocks, 38 switch-offs for no progress. Many early
  blocks are designs held for review, from before the design approval existed (SPEC-0153).
- **Evidence.** `evidence/last-run.json` has `commands`: one entry per verify command with
  `module`, `command`, `exitCode` and `seconds`. Since SPEC-0155 an entry carried over from an
  earlier run has `reused: true`.
- **Tests.** `specs/tools/*.test.mjs` run with `node --test` (the `spec-tooling` module's verify
  command). `spec.test.mjs` builds throwaway repositories with `repoWith({ engine, config })` and
  runs their own copy of the CLI.

Closest example: `spec list --json` (`cmdList`), a read-only command over all tickets with a text
and a JSON form.

## Approach

### 1. The command

```
spec stats [id…] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--tickets] [--json]
```

- It reads every ticket of `specs/changes` and `specs/archive`.
- Ids limit it to those tickets. `--since` and `--until` limit it to tickets whose front-matter
  `created` date is in the period, both ends included.
- The text form prints the totals. It prints one line per ticket too when ids are given or with
  `--tickets`. The JSON form always has both.
- An unknown id, or a date that is not `YYYY-MM-DD`, fails with a usage message and exit 1.
- It never writes: it uses `tryLoadTicket` and `fs.readFileSync` only, and never `saveTicket`.

`cmdStats(args, opts)` goes into `spec.mjs` with three pure helpers, so they can be tested without
a repository: `parseLog(body)`, `ticketStats(ticket, events, evidence)` and `totalStats(perTicket)`.
`spec.mjs` exports nothing today and stays that way: the tests run the CLI.

### 2. Reading a log

`parseLog` turns each `- ` line of the Log section into
`{ at: <epoch minutes or null>, kind, … }`. A line whose message matches none of the patterns in
the table above is a `note` and is ignored. The date and the optional time are read as UTC.

### 3. One ticket's figures

The log is replayed in order with three clocks, of which exactly one runs at any time:

| Clock | Starts | Stops |
|---|---|---|
| **work in a stage** | at the ticket's start (stage `proposal`); at `<a> → <b>` (stage `b`); at `reopened at <s>`; at `unblocked → <s>`; when a wait ends | when another clock starts, at `verify → done`, at `withdrawn` |
| **awaiting approval** of a stage | at `<stage> gate passed; awaiting human approval` | at `<stage> approved by`, `changes requested on <stage>`, a reopen, a block, a withdrawal |
| **blocked** | at `blocked: <reason>` | at `unblocked → <stage>`, a reopen, a withdrawal |

- **The ticket's start** is its first log line with a time. The `created` line has only a date, so
  the time before the first logged action is not counted (see D3).
- **Stage lead time** is the work time summed over every entry of the stage, with the number of
  entries next to it. Time awaiting approval and blocked time are not in it.
- **Human wait** is the awaiting time, in total and per stage.
- **Blocked time** is the blocked time in total; each block is kept with its reason, its class and
  its length.
- **Ticket lead time** is the time from the start to the last `verify → done`, for tickets that
  reached done. It equals work + wait + blocked.
- **An interval that is still open** at the end of the log (an unfinished ticket) is not counted.
  The command never uses the current time, so the same logs always give the same numbers.
- **Counts:** verify runs and failed runs; reopens by cause; changes requested; switch-offs for no
  progress, by the stage in the line.
- **Outcome:** `done` (the log reached `verify → done` and no later reopen), `withdrawn`, else
  `open`. Only `done` tickets count as done (AC-10).
- **A ticket is not timed** when a line that moves a clock has no time, or when a time is earlier
  than the one before it. Such a ticket is left out of every time figure and keeps its counts.

**Reopen causes**, the first that applies:

1. `review`: the reason matches `/\breview|spec-reviewer/i`;
2. `failed-verify`: the latest verify run before the reopen, since the stage was last entered,
   failed;
3. `requested-changes`: a `changes requested` line came since the stage was last entered;
4. `other`.

**Block classes**, the first that applies to the reason:

1. `review`: `/\breview\b/i` (a document held for a human review);
2. `session`: `/\bsession\b|\bhook (denies|blocks)\b|quiet window/i`;
3. `environment`: `/\b(disk|free space|docker|port|testcontainers|network)\b/i`;
4. `decision`: `/\bdecision|\bplease\b|\b(requester|maintainer|human)\b/i`;
5. `other`.

The patterns are constants at the top of the stats code, next to each other.

### 4. Verify commands

For each ticket with a readable `evidence/last-run.json`, each entry of `commands` that is not
`reused` and has a numeric `seconds` counts as one run of `(module, command)`. The totals list per
`(module, command)` the runs, the median and the longest duration in seconds. Tickets without a
readable evidence file are counted as such.

### 5. Totals

- Tickets by outcome.
- For the ticket lead time, each stage, the human wait and the blocked time: `count` (tickets that
  have the figure), `median`, `p90` and `leftOut` (tickets that are not timed). Wait and blocked
  time count every timed ticket, with 0 for a ticket that had none; a stage counts the timed
  tickets that left it at least once.
- Median and 90th percentile are nearest-rank: the value at position `ceil(p × n)` of the sorted
  values.
- Sums of the counts, and the share of tickets with at least one failed verify run and with at
  least one reopen, as whole percent.

### 6. Units and the two forms

- Times from logs are **whole minutes** (the log's precision); command durations are **whole
  seconds**; shares are **whole percent**. The JSON field names end in `Minutes`, `Seconds` and
  `Percent`.
- The text form prints exactly those numbers, with no second unit and no rounding of its own, so
  every number in it is in the JSON (AC-8).

```
spec stats: 161 tickets (150 done, 2 withdrawn, 9 open)

Times (minutes)        tickets  median   p90  left out
  ticket lead time         150      95   410         0
  proposal                 159       4    12         0
  design                   158       3     9         0
  plan                     157       1     3         0
  implement                155      31   120         0
  verify                   150       6    25         0
  awaiting approval        161       9   540         0
  blocked                  161       0    35         0

Verify runs: 381, failed 40. Tickets with a failed run: 22%
Reopens: 110. Tickets with a reopen: 41%
  review 78, failed-verify 12, requested-changes 0, other 20
Changes requested: 0
Blocks: 112
  review 40, session 10, environment 5, decision 8, other 49
Autopilot switched off for no progress: 38
  implement 30, verify 8

Verify commands (seconds)                    runs  median  longest
  oms-core              ./gradlew check        60     900     1100
  oms-knowledge-base    node ../tools/…         90       2        4
Tickets without evidence: 12
```

(The figures in this example are made up.)

Mapping of the proposal's What Changes: the command and its figures → parts 1 to 5; active and
archived tickets, `--since`, `--until`, ids → part 1; text and JSON → part 6; per ticket and in
total → parts 3 and 5; read-only → part 1; what it could not read → `leftOut`, the tickets without
evidence, and "not timed" in part 3.

## Contract Changes

The JSON of `spec stats --json` is new; nothing reads it yet. Additive: no existing output changes.

```json
{
  "filter": { "since": null, "until": null, "ids": [] },
  "tickets": [
    {
      "id": "SPEC-0139", "title": "…", "type": "fix", "created": "2026-12-17",
      "outcome": "done", "timed": true,
      "leadMinutes": 75,
      "stages": {
        "proposal":  { "entries": 1, "minutes": 2 },
        "design":    { "entries": 2, "minutes": 3 },
        "plan":      { "entries": 2, "minutes": 0 },
        "implement": { "entries": 2, "minutes": 47 },
        "verify":    { "entries": 1, "minutes": 0 }
      },
      "waitMinutes": 17, "waits": { "proposal": 17 },
      "blockedMinutes": 4,
      "blocks": [ { "class": "review", "minutes": 4, "reason": "Design ready for review …" } ],
      "verifyRuns": 1, "failedVerifyRuns": 0,
      "reopens": { "review": 1, "failed-verify": 0, "requested-changes": 0, "other": 0 },
      "changesRequested": 0,
      "autopilotStalls": { "implement": 1 },
      "evidence": true
    }
  ],
  "totals": {
    "tickets": 1, "done": 1, "withdrawn": 0, "open": 0,
    "times": {
      "lead":      { "count": 1, "medianMinutes": 75, "p90Minutes": 75, "leftOut": 0 },
      "proposal":  { "count": 1, "medianMinutes": 2,  "p90Minutes": 2,  "leftOut": 0 },
      "wait":      { "count": 1, "medianMinutes": 17, "p90Minutes": 17, "leftOut": 0 },
      "blocked":   { "count": 1, "medianMinutes": 4,  "p90Minutes": 4,  "leftOut": 0 }
    },
    "verifyRuns": 1, "failedVerifyRuns": 0, "withFailedVerifyPercent": 0,
    "reopens": { "review": 1, "failed-verify": 0, "requested-changes": 0, "other": 0 },
    "withReopenPercent": 100,
    "changesRequested": 0,
    "blocks": { "review": 1, "session": 0, "environment": 0, "decision": 0, "other": 0 },
    "autopilotStalls": { "implement": 1 },
    "commands": [
      { "module": "oms-core", "command": "./gradlew check", "runs": 1, "medianSeconds": 966, "maxSeconds": 966 }
    ],
    "withoutEvidence": 0
  }
}
```

`times` has a key for `lead`, each of the five stages, `wait` and `blocked`. A ticket that is not
timed has `timed: false` and null for its minute fields.

## Data & Persistence

None — the command reads `ticket.md` and `evidence/last-run.json` and writes nothing. No file
format changes.

## Events & Messaging

None — the spec tooling sends no messages.

## Domain, State & Orchestration

None — no ticket state changes. `spec stats` is outside the stage machine: it needs no ticket at a
given stage, the hooks do not reserve it, and an agent may run it.

## Alternatives & Decisions

- **D1 — Derive the figures from the log, and add no log lines.** Alternative: write a structured
  event file per ticket and read that. Rejected by the proposal's scope: the log already holds the
  facts, and 161 tickets of history would be lost to a new file.
- **D2 — Stage lead time leaves out the time awaiting approval and the blocked time.**
  Alternative: the wall-clock time in the stage. Rejected: a proposal that waited a night for its
  approval would count as a twelve-hour proposal, and the agent's time and the human's time, which
  the report is there to tell apart, would be one number.
- **D3 — The clock starts at the first timed line.** The `created` line has no time. Alternatives:
  the file's first commit time from git (slow over 161 tickets and wrong for tickets committed in
  batches), or changing the template to write the time (a change to what the engine writes, which
  the proposal leaves to a follow-up). The README states the rule. Follow-up: write the time on
  `created`; the parser already reads a time there when one is present.
- **D4 — Open intervals are not counted and the current time is never read.** Alternative: count
  an unfinished ticket's running stage up to now. Rejected: the output would change every minute,
  and AC-10 asks for completed stages.
- **D5 — Fixed patterns for reopen causes and block classes.** Alternative: a cause argument on
  `spec reopen` and `spec block`. More exact, but it changes two commands and says nothing about
  the history. The proposal names it as the follow-up if the patterns prove too loose; `other` is
  the measure of that.
- **D6 — Early design-review blocks stay blocks.** They are human wait in substance, but the log
  says `blocked`. They are reported under the block class `review`, and the README says that
  periods before and after SPEC-0153 differ in this.
- **D7 — Minutes, seconds and percent as whole numbers in both forms** (part 6), so the two forms
  cannot disagree. Alternative: `1h 35m` in the text. Rejected for AC-8.
- **D8 — In `spec.mjs`, not a second file.** The engine is installed as one file, and
  `engineFiles()` would need the new one. About 200 lines.
- **D9 — A new test file `specs/tools/stats.test.mjs`.** `spec.test.mjs` has 1,866 lines and other
  tickets edit it; `node --test` runs every `*.test.mjs` in the folder.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A log line that a person edited by hand breaks the replay | Unknown lines are notes; a line without a time, or out of order, makes the ticket "not timed" and it is counted in `leftOut` (AC-9) |
| The patterns sort a reopen or a block into the wrong class | The classes and patterns are in the README; `other` shows how much they miss; D5 names the follow-up |
| A later ticket changes a log message and the stats silently lose it | `stats.test.mjs` drives a real ticket through `advance`, `block`, `unblock`, `reopen`, `note` and `autopilot` in a throwaway repository and checks that `stats` reads every line the engine wrote |
| The command gets slow as the archive grows | It reads two small files per ticket; AC-11's test runs it over a copy of this repository's tickets with a 5-second limit |
| SPEC-0155, SPEC-0156 or SPEC-0158 change `spec.mjs` at the same time | The command is a new function, a new `case` and a `HELP` line; the tests are in their own file. The implement stage starts after SPEC-0155 has landed |

## Test Strategy

All in the new `specs/tools/stats.test.mjs`, run by `node --test` in `specs/tools`. Each test
writes tickets with a chosen log into a throwaway repository (`specs/changes/<id>-x/ticket.md`,
and `evidence/last-run.json` where needed) and runs that repository's copy of the CLI.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (CLI) | `stats.test.mjs` › `stage and ticket lead times are the differences of the log times` | For a log of a complete run without waits, each stage's minutes and `leadMinutes` equal the differences of the written times |
| AC-2 | integration (CLI) | `stats.test.mjs` › `time awaiting approval is the human wait, apart from the stages` | 17 and 5 minutes awaiting give `waitMinutes` 22 and `waits` per stage; the proposal and design minutes do not contain them; lead = work + wait + blocked |
| AC-3 | integration (CLI) | `stats.test.mjs` › `blocked time and the block's class` | A 4-minute block gives `blockedMinutes` 4, one entry in `blocks` with its reason and class, and 1 under that class in the totals |
| AC-4 | integration (CLI) | `stats.test.mjs` › `verify runs and failed runs` | Three `verify run` lines with one `fail` give 3 and 1 |
| AC-5 | integration (CLI) | `stats.test.mjs` › `reopens by cause` | One reopen after a failed run, one whose reason names review findings and one after requested changes give 1 under each of the three causes and 0 under `other` |
| AC-6 | integration (CLI) | `stats.test.mjs` › `verify command durations per module` | Over three tickets' evidence, each `(module, command)` has its runs, median and longest; a `reused` entry is not counted; a ticket without evidence raises `withoutEvidence` |
| AC-7 | integration (CLI) | `stats.test.mjs` › `since and until select by created date` and `median and p90 are nearest-rank` | Only tickets created in the period are in `tickets`; for ten tickets with known lead times the median and p90 are the 5th and 9th values |
| AC-8 | integration (CLI) | `stats.test.mjs` › `every number of the text form is in the JSON` | `--json` parses; every number in the text output (ticket ids and dates removed) is among the numbers of the JSON, for the totals and with `--tickets` |
| AC-9 | integration (CLI) | `stats.test.mjs` › `a log it cannot time is left out and counted` | A ticket with a date-only stage line, one with an unknown line and one without evidence: exit 0; the first is `timed: false` and raises `leftOut` of each time figure while its verify runs still count; the unknown line changes nothing |
| AC-10 | integration (CLI) | `stats.test.mjs` › `withdrawn and unfinished tickets are not done` | A ticket withdrawn at design and one open at implement have their completed stages' minutes, outcome `withdrawn` and `open`, no `leadMinutes`, and `totals.done` does not count them |
| AC-11 | integration (CLI) | `stats.test.mjs` › `reads this repository's tickets within 5 seconds and changes nothing` | In `repoWith({ copyTickets: true })` committed to git, `spec stats --json` exits 0 in under 5 seconds and `git status --porcelain` is empty afterwards |
| (risk) | integration (CLI) | `stats.test.mjs` › `reads every line the engine writes` | After a ticket is driven through the real commands, no line of its log is a `note` except the one written with `spec note` |
| (install) | integration | `spec.test.mjs` › the existing check of the installed copies in the sibling repositories | The engine in developer-cockpit and knowledge-server equals this one after `spec install` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OMS contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model of the OMS changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No OMS contract; the new JSON output is additive |
| P-05 | Every state change is recorded in the event log | n/a | No order state involved |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | n/a | A read-only command; it takes no lock and writes nothing |
| P-09 | Commands and queries stay separate | n/a | No OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transition; ticket state is not changed |
| P-11 | Layering and conventions | comply | A `cmdStats` function with pure helpers in the engine, like the other commands |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No OMS error path; the CLI fails with a usage message and exit 1, as its other commands do |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above, written before the command |
| P-15 | Observability | n/a | No service code |
| P-16 | Security | n/a | It reads files of the repository and prints numbers and block reasons that are already in it |
| P-17 | Simplicity and dependencies | comply | No dependency, no new file in the engine, no new log line (D1, D8) |
| P-18 | Modules build standalone | comply | `node --test` in `specs/tools` stays the module's verify command |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `specs/README.md` — a section "Process metrics": the command, each figure's definition (the three
  clocks, the start of a ticket, what is left out), the reopen causes and block classes with their
  patterns, and the note on design-review blocks before SPEC-0153.
- `oms-knowledge-base/delivery/spec-driven-development.md` — the command and what it is for:
  comparing two periods before and after a process change.
- `oms-knowledge-base/log.md` — the entry for this ticket.
- The installed engine in `../developer-cockpit` and `../knowledge-server`, refreshed with
  `spec install`.
