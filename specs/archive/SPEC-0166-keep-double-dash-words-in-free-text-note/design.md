# Design — SPEC-0166: Keep double-dash words in free-text notes

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

`specs/tools/spec.mjs` reads its command line in two steps.

- `main()` (line 1654) takes the first word as the command and passes the rest to `parseArgs`.
- `parseArgs(argv)` (line 115) turns every word that starts with `--` into an option. The next
  word becomes its value unless that word starts with `--` too. Everything else is an argument.

Seven commands then build a free text from the arguments that are left:

| Command | Text | Built in `main()` as | Options the command reads |
|---|---|---|---|
| `request-changes <id> <feedback>` | feedback | `args.slice(1).join(' ')` | `--by <name>` |
| `reopen <id> <stage> <reason>` | reason | `args.slice(2).join(' ')` | none |
| `block <id> <reason>` | reason | `args.slice(1).join(' ')` | none |
| `withdraw <id> <reason>` | reason | `args.slice(1).join(' ')` | none |
| `set <id> <key> <value>` | value | `args.slice(2).join(' ')` | none |
| `note <id> <text>` | text | `args.slice(1).join(' ')` | none |
| `step <id> <step> [note]` | note | `args.slice(2).join(' ')` | none |

So a `--word` in the text never reaches the command: it sits in `opts` under a key nobody reads,
with the word after it as its value. The proposal's table shows the three cases.

Callers checked: the developer cockpit (`src/main/services/SpecTicketsService.ts`, lines 196 to
211) passes each text as one argument and no option to `reopen`, `block`, `withdraw` and `note`.
The skills pass texts in quotes. No caller passes an option other than `--by` to one of the seven.

Closest existing example: the tests of `request-changes` with `--by` from SPEC-0153
(`specs/tools/spec.test.mjs`, lines 614 to 632), which run the CLI of a throwaway repository and
read the ticket's front matter and log. The new tests are their siblings.

Read for this design: `specs/README.md` (command reference), `specs/project.md`.

## Approach

`parseArgs` learns which options a command declares. For a command that ends in free text, only
a declared option is an option; any other word is an argument, in its place.

```js
/** Commands that end in free text, with the options each one reads itself. In these, a `--word`
 *  that is not one of the command's options is part of the text (SPEC-0166). */
const TEXT_COMMANDS = new Map([
  ['request-changes', ['by']], ['reopen', []], ['block', []], ['withdraw', []],
  ['set', []], ['note', []], ['step', []],
]);

/** `declared`: the only options to recognise; without it every `--word` is an option. */
function parseArgs(argv, declared) {
  const args = [], opts = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (!a.startsWith('--') || (declared && !declared.includes(a.slice(2)))) { args.push(a); continue; }
    const key = a.slice(2);
    if (i + 1 < argv.length && !argv[i + 1].startsWith('--')) opts[key] = argv[++i];
    else opts[key] = true;
  }
  return { args, opts };
}
```

`main()` changes one line: `parseArgs(rest, TEXT_COMMANDS.get(cmd))`. The seven `case` lines and
the seven command functions stay as they are, because the text is still what is left in `args`.

| What Changes (proposal) | Where |
|---|---|
| A `--word` in the text of the seven commands is stored as written | `parseArgs` with `declared`; `TEXT_COMMANDS` |
| A declared option is still an option (`--by` of `request-changes`) | the `['by']` entry |
| Commands without free text read their options as today | `TEXT_COMMANDS.get(cmd)` is `undefined` for them, and `parseArgs` then takes its old path |

What follows from the rule:

- `note 1 use --no-wait for callers` → args `1 use --no-wait for callers`, text `use --no-wait for callers`.
- `note 1 "--all is the only answer"` → one argument that is not a declared option → text.
- `request-changes 1 drop the --force flag --by Ada` → text `drop the --force flag`, `opts.by = 'Ada'`.
- `request-changes 1 "Rename it" --by` (no name) → `opts.by = true`, and `cmdRequestChanges` falls
  back to the git user, as the SPEC-0153 test expects today.
- A text given as one quoted argument is compared as a whole, so `"keep --by Ada in the text"` is
  text. Only a separate word `--by` is the option.
- `--by=Ada` was never an option form (it was dropped as an unknown key); it is text now.
- A `--word` before the ticket id (`note --all 1 text`) is not a call anyone makes. It failed
  before, because the option took the id as its value, and it fails now, because the word is
  read as the id.

## Contract Changes

None — no OpenAPI or Avro contract is involved.

The CLI's own interface changes in the way the proposal states. `HELP` gets one line below the
command list:

```text
Free text (a reason, feedback, a note, a set value) is stored as written: a --word in it is text.
```

## Data & Persistence

None — no database. The format of `ticket.md` does not change; log lines and front-matter values
written from now on hold the full text. Lines written before are not repaired, since the lost
words are not recorded anywhere.

## Events & Messaging

None — no order events or Kafka messages are involved.

## Domain, State & Orchestration

None for the OMS. In the workflow engine no state transition changes. Each command's own checks
stay: an empty text still fails with the usage message and exit 1, and line breaks in a text are
still replaced by a space before it is written to the front matter or the log.

## Alternatives & Decisions

- **D1 — Recognise only declared options in text commands.** Alternatives:
  - *A `--` separator that ends the options* (`note 1 -- use --all`). It is the convention of many
    tools, but the caller has to know it, and everyone who does not keeps losing words silently.
    Rejected: the defect is the silent loss.
  - *Fail on an unknown `--word`*, as the cockpit does for notes. Loud, but it refuses a
    legitimate note, and the goal asks to keep the text as written. Rejected.
  - *Take everything after the fixed arguments as text, by position.* It would make
    `request-changes 1 --by Ada "text"` store `--by Ada text`. Rejected: `--by` works in any
    position today.
- **D2 — All seven text commands, not only the three in the goal.** They share the code path and
  the defect; the approved proposal lists them (AC-6, AC-7).
- **D3 — `set` is in the list for every key.** Only `title` and `owner` take free text, but a
  `--word` in a `modules` or `type` value is now rejected by that key's own check ("unknown
  module", "type must be one of") instead of being dropped. No per-key rule is needed.
- **D4 — The table is a `Map`.** A plain object would answer `constructor` or `toString` typed as
  a command with an inherited value.
- **D5 — Commands without free text are not touched.** An unknown option there is still ignored
  (`list --jsno`); reporting it is out of scope by the proposal.
- **D6 — Tests go into `spec.test.mjs`.** The helpers they need (`repoWith`, `spec`,
  `awaitingTicket`, `setStatus`) live there and are not exported.
- No new dependency and no build change (P-17).

## Risks & Mitigations

- *A caller relies on an option being swallowed by a text command.* Checked: the cockpit and the
  skills pass none. A caller that did would now see the option's words in the stored text, which
  is visible at once.
- *The installed copies drift.* developer-cockpit and knowledge-server run their own copy of
  `spec.mjs`. The plan ends with `spec install` for both, and the existing tests
  "… install is current" fail until then.
- *The cockpit still refuses a note that starts with `--`.* That is its own guard
  (`assertNoFlag`); it can go in a cockpit ticket once this engine is installed there. Until then
  the cockpit behaves as today.

## Test Strategy

All tests are new and in `specs/tools/spec.test.mjs`, in a section `SPEC-0166`, run by
`node --test` in `specs/tools`. Each runs the CLI of a throwaway repository and reads `ticket.md`
or `status --json`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (CLI) | `spec.test.mjs` › `a note keeps a --word and the words after it (SPEC-0166 AC-1)` | After `note 1 use --no-wait for callers`, the last log line ends with `use --no-wait for callers` |
| AC-2 | integration (CLI) | `spec.test.mjs` › `a note may start or end with a --word (SPEC-0166 AC-2)` | The log lines of `note 1 "--all is the only answer"` and `note 1 run it with --all` end with those texts |
| AC-3 | integration (CLI) | `spec.test.mjs` › `a block reason keeps its --words (SPEC-0166 AC-3)` | `blocked_reason` and the log line hold `waiting for --base support` |
| AC-4 | integration (CLI) | `spec.test.mjs` › `request-changes keeps --words and reads --by (SPEC-0166 AC-4)` | `changes_requested` is `drop the --force flag`, `changes_requested_by` is `Ada`, the log line names `Ada` |
| AC-5 | integration (CLI) | `spec.test.mjs` › `request-changes without --by keeps --words (SPEC-0166 AC-5)` | `changes_requested` is `drop the --force flag`, `changes_requested_by` is the repository's git user |
| AC-6 | integration (CLI) | `spec.test.mjs` › `reopen, withdraw and step keep --words (SPEC-0166 AC-6)` | The reopen's log line, the withdrawal's log line and `withdrawn_reason`, and the step note in `status --json` hold `see --all in the notes` |
| AC-7 | integration (CLI) | `spec.test.mjs` › `set title keeps --words (SPEC-0166 AC-7)` | `title` in the front matter is `Use --all for a full run` |
| AC-8 | integration (CLI) | `spec.test.mjs` › `a note without text still fails with its usage (SPEC-0166 AC-8)` | `note 1` exits 1, prints the usage, and `ticket.md` is unchanged |
| AC-9 | integration (CLI) | `spec.test.mjs` › `commands without free text read their options as before (SPEC-0166 AC-9)` | `list --all --json` prints JSON that includes an archived ticket; `status 1 --json` prints JSON; `check --base HEAD` exits 0 and reports the changes since `HEAD` |
| AC-10 | integration (CLI) | `spec.test.mjs` › `developer-cockpit install is current and its config is valid`, `knowledge-server install is current and its config is valid` (existing) | `install <repo> --check` exits 0 for both siblings after the plan's install step |

The existing test `request-changes clears the wait and keeps the stage (SPEC-0153 AC-2)` covers
`--by` with and without a name and must stay green unchanged.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OMS contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model of the OMS changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No OMS contract. For the CLI: every call that works today stores the same or more text |
| P-05 | Every state change is recorded in the event log | n/a | No order state involved |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | n/a | Argument parsing only; how a ticket is saved is unchanged |
| P-09 | Commands and queries stay separate | n/a | No OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transition; no ticket transition changes |
| P-11 | Layering and conventions | comply | One table and one parameter on the existing `parseArgs`; the commands are untouched |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No OMS error path; the CLI's usage failures stay (AC-8) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above, written before the change |
| P-15 | Observability | n/a | No service code |
| P-16 | Security | n/a | The text goes where it went before; line breaks are still replaced, so a text cannot add front-matter lines |
| P-17 | Simplicity and dependencies | comply | No dependency; one table and a three-line change to the parser (D1) |
| P-18 | Modules build standalone | comply | `node --test` in `specs/tools` stays the module's verify command |
| P-19 | Documentation follows behaviour | comply | `HELP` and `specs/README.md`, see below |

## Knowledge Base Updates

- None in `oms-knowledge-base/` — no page there describes how the CLI reads free text.
- `specs/README.md` — one sentence in the command reference: free text is stored as written, and
  in the seven text commands only the command's own option (`--by`) is read as an option.
- `HELP` in `spec.mjs` — the line shown under Contract Changes.
- The installed engine in `../developer-cockpit` and `../knowledge-server`, refreshed with
  `spec install`.
