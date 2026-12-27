# Proposal — SPEC-0167: Ignore .autopilot.json when installing the engine

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The spec engine writes three kinds of files into a ticket folder that are local to one checkout
and must not be committed:

| File | Written by | Ignore line in oms |
|---|---|---|
| `.autopilot.json` | the hooks: which session holds the ticket (SPEC-0157) | `specs/*/*/.autopilot.json` |
| `evidence/progress.json` | `spec verify` and `spec step`: live progress (SPEC-0154) | `specs/*/*/evidence/progress.json` |
| `evidence/*.log` | `spec verify`: each command's output | `specs/*/*/evidence/*.log` |

`spec install` copies the engine into another repository and merges the hooks into its settings.
It does not touch that repository's `.gitignore`, and `spec install --check` compares engine
files only. `specs/README.md` says a repository that installs the engine needs the first line,
and leaves adding it to the reader.

State on 2026-12-19: developer-cockpit and knowledge-server have the first two lines, added by
hand, and neither has the third. Nothing checks any of them. A repository without the first line
shows a session's claim in `git status`, and a commit of it hands every other checkout a claim by
a session that does not exist there. Run logs in `git status` invite the same mistake.

Who is affected: the maintainer of each repository that installs the engine, now two, and every
repository that installs it later. If nothing is done, the lines depend on someone remembering
the README.

## What Changes

- `spec install <repo>` makes sure the target's `.gitignore` has the engine's ignore lines. It
  adds the missing ones and leaves everything else in the file as it is.
- `spec install <repo> --check` also reports a missing ignore line, and exits 1 as it does for a
  differing engine file.
- The engine's ignore lines are the three in the table.
- `specs/README.md` says that `spec install` adds the lines.

## Scope

### In scope

- `spec install` and `spec install --check` for the target's `.gitignore`.
- The README passage, tests in the engine's suite, and running the install for developer-cockpit
  and knowledge-server, which gives each its missing line.

### Out of scope

- This repository's own `.gitignore`. It has the three lines, and the engine does not install
  into the repository it comes from.
- Removing files from a target's git index that were committed before the line existed. The
  install reports nothing about them.
- Ignore lines for files of later tickets (the duration history of SPEC-0164). That ticket adds
  its line to the engine's list.
- Other git exclude mechanisms (`.git/info/exclude`, a global ignore file).

## Acceptance Criteria

- **AC-1** — Given a target repository without a `.gitignore`, when `spec install <repo>` runs,
  then the target has a `.gitignore` with the three lines, and `git status --porcelain` in the
  target lists no `.autopilot.json`, `evidence/progress.json` or `evidence/*.log` file of a ticket
  folder that contains all three.
- **AC-2** — Given a target whose `.gitignore` has other content and none of the three lines,
  when `spec install <repo>` runs, then the earlier content is unchanged, byte for byte and in
  its order, and the three lines follow it.
- **AC-3** — Given a target whose `.gitignore` has two of the three lines, when
  `spec install <repo>` runs, then only the missing line is added, and each of the three lines
  is in the file once.
- **AC-4** — Given a target that has the three lines, when `spec install <repo>` runs twice,
  then the `.gitignore` is byte for byte the same after each run, also when the file uses CRLF
  line endings or has no line break at its end.
- **AC-5** — Given a target whose engine files are current and whose `.gitignore` lacks one of
  the three lines, when `spec install <repo> --check` runs, then it exits 1, names the missing
  line and tells the reader to run `spec install <repo>`; it changes no file.
- **AC-6** — Given a target whose engine files are current and whose `.gitignore` has the three
  lines, when `spec install <repo> --check` runs, then it exits 0 and reports the engine as up to
  date, as today.
- **AC-7** — Given a target whose `.gitignore` has a line that is commented out
  (`# specs/*/*/.autopilot.json`) or negated (`!specs/*/*/.autopilot.json`), when
  `spec install <repo> --check` runs, then that line does not count as present.
- **AC-8** — Given the sibling repositories developer-cockpit and knowledge-server, when the
  engine has been installed into them after this change, then each `.gitignore` has the three
  lines, its earlier lines are unchanged, and `spec install <repo> --check` exits 0 for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none in the OMS. developer-cockpit and knowledge-server each get one new `.gitignore` line (`specs/*/*/evidence/*.log`); if either has committed run logs, they stay tracked until removed by hand. The engine suite's test that the siblings' installed engine is current now also fails on a missing ignore line |
| Knowledge base | none. `specs/README.md` changes its sentence about the `.gitignore` line |

## Open Questions

- [resolved] The goal offers two ways: `install` adds the line, or `--check` reports its absence.
  Which? → assumption: both. Adding alone leaves a line that someone removes later undetected;
  reporting alone keeps the hand step.
- [resolved] The goal names `.autopilot.json`. Are the progress file and the run logs handled the
  same way? → assumption: yes, all three. They are written by the same engine, are local for the
  same reason, and one list is simpler to check than a line with exceptions. The approver can
  cut it back to the first line; AC-1 to AC-8 then read "the line" for "the three lines".
- [resolved] Does a target count as fine when it ignores the files by another pattern, such as
  `specs/**/.autopilot.json`? → assumption: no; the engine looks for its own lines. A repository
  with its own pattern gets the engine's line as well, which is harmless and keeps the check a
  comparison of text.
- [deferred] Whether the lines are added under a comment that names the engine → design.
