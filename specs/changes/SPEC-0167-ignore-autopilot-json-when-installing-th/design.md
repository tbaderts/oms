# Design — SPEC-0167: Ignore .autopilot.json when installing the engine

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `cmdInstall` in `specs/tools/spec.mjs` copies `engineFiles()` into the target, writes starter files once, merges the
  hooks into `.claude/settings.json` (`mergeSettings`) and stamps `specs/tools/.spec-tooling`. With `--check` it
  compares the engine files only, and exits 1 when one differs.
- Nothing in it reads or writes the target's `.gitignore`.
- `specs/README.md` tells the reader twice to add a line by hand: for `evidence/progress.json` (verify progress) and
  for `.autopilot.json` (hooks).
- State on 2026-12-26: both siblings have the lines for `.autopilot.json` and `progress.json`, neither has the one for
  `evidence/*.log`. knowledge-server has 25 run logs committed.

**Closest example:** `mergeSettings`, which adds what the engine needs to a file the target owns and keeps the rest.

## Approach

All of it is in `specs/tools/spec.mjs`.

1. **The list.** A constant next to `engineFiles()`:

   ```js
   /** What the engine writes into ticket folders for this checkout only: every repository with it ignores these. */
   const IGNORE_LINES = ['specs/*/*/.autopilot.json', 'specs/*/*/evidence/progress.json', 'specs/*/*/evidence/*.log'];
   ```

2. **`missingIgnoreLines(text)`** returns the lines of the list that `text` lacks. It splits at `\n`, removes a trailing
   `\r` and trailing blanks from each line (git ignores those) and compares whole lines. So a comment
   (`# specs/…`), a negation (`!specs/…`) and an indented line are not matches (AC-7).

3. **`withIgnoreLines(text)`** returns `text` unchanged when nothing is missing. Otherwise it appends the missing lines
   in list order, each with a line break:
   - the line break is `\r\n` when the first line break of the file is, else `\n`;
   - when the file is not empty and does not end in a line break, one is added first.

   The file is read and written as `latin1`, as `normalised` does, so every earlier byte survives whatever its encoding
   (AC-2, AC-4).

4. **`spec install <repo>`** writes `.gitignore` only when the text changes, through the existing `write` helper, so
   the file appears in the list of written files. A missing file counts as empty (AC-1).

5. **`spec install <repo> --check`** computes both the differing engine files and the missing lines, prints each group
   that is not empty, then exits 1 if either is. Nothing is written.

   ```
   1 line(s) of the engine missing in .gitignore — run `node specs/tools/spec.mjs install ../knowledge-server`:
     specs/*/*/evidence/*.log
   ```

   With neither, the output is as today.

Then the install runs for developer-cockpit and knowledge-server. Each gets its one missing line; the commit there is the
maintainer's.

## Contract Changes

None — no OpenAPI, Avro or service API is involved.

## Data & Persistence

None — no database. The only file format touched is the target's `.gitignore`; lines are appended, never changed or removed.

## Events & Messaging

None — nothing publishes or consumes.

## Domain, State & Orchestration

None — no ticket stage, gate or application state changes.

## Alternatives & Decisions

- **D1 — No comment line above the added lines.** AC-3 allows only the missing line to be added, and a comment would
  need rules of its own for when some lines are already there. Rejected: a marked block (`# spec workflow … end`), which
  a person would have to keep intact.
- **D2 — Compare text, do not ask git.** `git check-ignore` would also accept a line in a global ignore file or
  `.git/info/exclude`, which another clone does not have. The proposal decided this; the cost is a redundant line in a
  repository with a wider pattern of its own.
- **D3 — A negation after the engine's line is not detected.** `specs/*/*/.autopilot.json` followed by
  `!specs/*/*/.autopilot.json` passes the check. It takes a deliberate edit, and finding it means evaluating the file.
- **D4 — Committed run logs are not reported.** An ignore line does not untrack a file. The README names the command
  (`git rm --cached`), because knowledge-server has such logs today.

No dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The install damages a file the target owns | Append only; the tests compare the earlier content byte for byte, with CRLF and without a final line break |
| `--check` now fails for a repository that passed before | Intended. The message names the line and the command; both siblings get the line in this ticket, and the engine suite checks them |
| 25 committed logs in knowledge-server change on every verify there | Already so today. Named in the README and in the hand-over to the maintainer |

## Test Strategy

All in `specs/tools/spec.test.mjs`, with temporary git repositories as in the existing install tests.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (temporary repository) | "install ignores the engine's local files" | without a `.gitignore`: the three lines are there, and `git status --porcelain -uall` lists none of the three files in a ticket folder |
| AC-2 | integration | "install keeps what .gitignore holds" | the earlier bytes are a prefix of the new file, the three lines follow |
| AC-3 | integration | "install adds only the missing ignore line" | for each of the three lines missing in turn: one line added, each present once |
| AC-4 | integration | "a second install leaves .gitignore alone" | same bytes after both runs, for LF, CRLF and no final line break; with CRLF an added line ends in CRLF |
| AC-5 | integration | "install --check names a missing ignore line" | exit 1, the line and the command in the output, no file of the target changed; with an engine file differing too, both are named |
| AC-6 | integration | "install --check reports drift (SPEC-0086 AC-3)" (existing) | exit 0 and "up to date" after an install |
| AC-7 | integration | "a commented or negated ignore line does not count" | exit 1 for `# …` and for `!…` |
| AC-8 | integration (siblings, skipped where absent) | "developer-cockpit install is current …" and "knowledge-server install is current …" (existing, extended) | `--check` exits 0 and each `.gitignore` holds the three lines; that the earlier lines are unchanged is shown by `git diff` of the two files in `verification.md` |

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is involved |
| P-02 | Specification before code, generated models only | n/a | Tooling; no service code or model |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract |
| P-05 | Every state change is recorded in the event log | n/a | No application behaviour |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | n/a | No command handling |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No application behaviour; ticket stages are unchanged |
| P-11 | Layering and conventions | comply | Changes stay in `specs/tools/spec.mjs` and its test files, in their style |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No service error; exit codes of the CLI are stated above |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the table; tests are written first |
| P-15 | Observability | n/a | No service |
| P-16 | Security | n/a | No secret and no access rule |
| P-17 | Simplicity and dependencies | comply | Node built-ins only, no new dependency |
| P-18 | Modules build standalone | comply | No module build changes |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

None in `oms-knowledge-base/` — no page describes the install. `specs/README.md` changes in three places, and its copies in
the siblings with it:

- the two sentences that ask the reader to add a line now say that `spec install` does;
- "Tickets in several repositories" says that `install` adds the engine's ignore lines, that `--check` reports a missing
  one, and how to untrack a run log that was committed before.
