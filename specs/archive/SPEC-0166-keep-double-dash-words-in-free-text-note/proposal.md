# Proposal — SPEC-0166: Keep double-dash words in free-text notes

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The spec engine reads every word that starts with `--` as an option, in every command, and takes
the word after it as the option's value (`parseArgs` in `specs/tools/spec.mjs`). Commands that
take free text build the text from what is left. So text that mentions an option loses words
without any message:

| Command line | Text that is stored today |
|---|---|
| `spec note SPEC-0001 use --no-wait for callers` | `use callers` |
| `spec note SPEC-0001 run it with --all` | `run it with` |
| `spec note SPEC-0001 "--all is the only answer"` | nothing: the command fails with its usage message |

The same holds for the reason of `spec block`, `spec reopen` and `spec withdraw`, the feedback of
`spec request-changes`, the note of `spec step` and the value of `spec set`. These texts go into
the ticket's log and front matter, which are the record of why a ticket was blocked, reopened or
sent back. Notes about the tooling itself name options often. The developer cockpit already
refuses a note that starts with `--`, because the CLI would misread it.

Who is affected: agents and the maintainer writing ticket notes, and whoever reads the log later.
If nothing is done, some log lines keep saying something other than what was written.

## What Changes

- In the commands that take free text, a word that starts with `--` is part of the text and is
  stored as written, with the words after it: `note`, `block`, `request-changes`, `reopen`,
  `withdraw`, `step` and `set`.
- An option that a command declares is still an option. Of these commands only `request-changes`
  has one, `--by <name>`.
- Commands without free text read their options as today.

## Scope

### In scope

- The seven commands above.
- Tests in the engine's test suite, and the installed copies of the engine in developer-cockpit
  and knowledge-server.

### Out of scope

- `spec new`: its title is one quoted argument and its other inputs are options.
- Reporting an unknown option on a command without free text (`spec list --jsno` is accepted
  silently today).
- Removing the cockpit's own refusal of a note that starts with `--` (a cockpit ticket, once this
  one is installed there).
- Line breaks in the text. They are replaced by a space, as today.

## Acceptance Criteria

- **AC-1** — Given an active ticket, when `spec note <id> use --no-wait for callers` runs with
  the text as separate arguments, then the new log line ends with `use --no-wait for callers`.
- **AC-2** — Given an active ticket, when `spec note <id> "--all is the only answer"` and
  `spec note <id> run it with --all` run, then the two new log lines end with
  `--all is the only answer` and `run it with --all`.
- **AC-3** — Given an active ticket, when `spec block <id> waiting for --base support` runs, then
  the log line and the front-matter `blocked_reason` both hold `waiting for --base support`.
- **AC-4** — Given a ticket that awaits approval, when
  `spec request-changes <id> drop the --force flag --by Ada` runs, then the stored feedback is
  `drop the --force flag` and the log line names `Ada` as the requester.
- **AC-5** — Given a ticket that awaits approval, when
  `spec request-changes <id> drop the --force flag` runs without `--by`, then the stored feedback
  is `drop the --force flag` and the requester is the git user, as today.
- **AC-6** — Given tickets in the stages that allow it, when `spec reopen <id> <stage>`,
  `spec withdraw <id>` and `spec step <id> <step>` run with the text `see --all in the notes`,
  then the reopen's log line, the withdrawal's log line and `withdrawn_reason`, and the step's
  note in `spec status --json` each hold that text.
- **AC-7** — Given an active ticket, when `spec set <id> title Use --all for a full run` runs,
  then the ticket's title is `Use --all for a full run`.
- **AC-8** — Given an active ticket, when `spec note <id>` runs without text, then it exits
  non-zero with its usage message and the log is unchanged.
- **AC-9** — Given commands without free text, when `spec list --all --json`,
  `spec status <id> --json` and `spec check --base <ref>` run, then each reads its options as
  before this change.
- **AC-10** — Given the sibling repositories developer-cockpit and knowledge-server, when the
  engine has been installed into them after this change, then `spec install <repo> --check`
  reports no drift for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none. Ticket logs written from now on hold the full text; earlier lines are not repaired |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none in the OMS. The developer cockpit passes note, block, reopen and withdraw texts as one argument; they are stored as before, and a text that starts with `--` becomes possible |
| Knowledge base | none. `specs/README.md` gets a line that free text is stored as written |

## Open Questions

- [resolved] The goal names `request-changes`, `block` and `note`. Do `reopen`, `withdraw`, `step`
  and `set` change too? → assumption: yes. They build their text the same way and lose the same
  words; fixing three of seven would leave the defect in place. The approver can strike them.
- [resolved] What if the feedback of `request-changes` itself contains the word `--by`? →
  assumption: `--by` followed by a word is read as the option wherever it stands, as today. Text
  given as one quoted argument is never split, so a feedback that must contain `--by` is quoted.
