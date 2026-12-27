# Verification — SPEC-0165: Tighten the spec hooks' command and file matching

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The tests are in `specs/tools/spec.test.mjs`, AC-12's first half in `tools/spec-hooks/check-hooks.test.mjs`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Denied in every spelling, with the message of the command | "a human-only command is denied in every spelling"; "the holes and false alarms that the code review found stay closed"; "what the acceptance review found stays closed" (evidence/spec-tooling-1.log) | PASS |
| AC-2 | Denied anywhere in a line | "a human-only command is found anywhere in a line"; "text is allowed only where nothing in the line can run it"; "a mention is judged by where its text goes, not by what else the line does"; "text in a variable, a loop or a function is judged by what runs it"; "what the acceptance review found stays closed" (evidence/spec-tooling-1.log) | PASS |
| AC-3 | Denied in the text for a shell | "a human-only command is found in the text given to a shell"; "text is allowed only where nothing in the line can run it"; "what the acceptance review found stays closed" (evidence/spec-tooling-1.log) | PASS |
| AC-4 | Denied in PowerShell | "a human-only command is denied in PowerShell"; "what the acceptance review found stays closed" (evidence/spec-tooling-1.log) | PASS |
| AC-5 | A mention is allowed | "text that mentions a human-only command is allowed"; "a mention is judged by where its text goes, not by what else the line does"; "text in a variable, a loop or a function is judged by what runs it"; "what the acceptance review found stays closed" (evidence/spec-tooling-1.log) | PASS |
| AC-6 | An unreadable line that names such a command is denied | "a line that cannot be read is denied when it names a human-only command" (evidence/spec-tooling-1.log) | PASS |
| AC-7 | `autopilot <id> on` claims the session | "a session claims with autopilot on as its own command" (evidence/spec-tooling-1.log) | PASS |
| AC-8 | A mention or a wrapped form claims nothing | "a mention or a wrapped autopilot on claims nothing" (evidence/spec-tooling-1.log) | PASS |
| AC-9 | The ticket's own files are protected in any case | "the ticket's own files are protected in any case" (evidence/spec-tooling-1.log) | PASS |
| AC-10 | Policies, tools, templates and config, too, on autopilot | "policies, tools, templates and config are protected in any case on autopilot" (evidence/spec-tooling-1.log) | PASS |
| AC-11 | No new denial for ordinary work | "ordinary commands and edits are allowed"; "a long line is read quickly" (evidence/spec-tooling-1.log) | PASS |
| AC-12 | The registered hook is checked, and `spec verify` runs that check (see the second command below) | "pre-tool denies spec request-changes"; "this repository declares the inputs of spec-tooling and oms-knowledge-base" (evidence/spec-tooling-2.log, spec-tooling-1.log) | PASS |
| AC-13 | `CLAUDE.md` names all three commands; `docs-check` reports 0 errors | "CLAUDE.md names every human-only command" (evidence/spec-tooling-1.log) | PASS |
| AC-14 | Both siblings have the engine | "developer-cockpit install is current and its config is valid"; "knowledge-server install is current and its config is valid" (evidence/spec-tooling-1.log) | PASS |

## Goal Assessment

The hook reads a shell line before it judges it. It finds the three commands that only a human may run wherever the line
runs them, and lets a line pass that only mentions them: a commit message, a search, a document written to a file. A session
claims a ticket only with a command it really runs, and the file rules hold in any spelling of the path.

On about 1,820 shell lines of past sessions, 7 are denied that the old pattern allowed. All are Python scripts that quote the
command, which the design denies on purpose. Every line could be read.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract |
| P-02 | Specification before code, generated models only | N/A | Tooling, no service code or model |
| P-03 | Never edit generated code | N/A | No generated file is touched |
| P-04 | Contracts evolve compatibly | N/A | No contract |
| P-05 | Every state change is recorded in the event log | N/A | No application behaviour |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No application behaviour; ticket stages are unchanged |
| P-11 | Layering and conventions | PASS | The change is in `specs/tools/spec.mjs` and its test file, in their style |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No service error; the exit codes of the CLI are as designed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were written first and seen failing, also for the review findings |
| P-15 | Observability | N/A | No service |
| P-16 | Security | PASS | The human gates hold against more spellings; the hook stays a guard, no security boundary (design D7) |
| P-17 | Simplicity and dependencies | PASS | Node built-ins only; the reader is written here because no shell parser comes with Node (design D1) |
| P-18 | Modules build standalone | PASS | No module build changed; the build job runs one more test file |
| P-19 | Documentation follows behaviour | PASS | `CLAUDE.md`, `specs/README.md`, its copies in the siblings, `delivery/ci-cd.md` and `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 49 |
| security-review | yes | 0 |
| acceptance-review | yes | 11 |

The code review ran five times (14, 10, 14, 9 and 2 findings), because each round's fixes changed more than a few lines. The first two
rounds found commands that got through, the last two only false alarms; the fixes of the fifth are three lines. The findings with
"also at HEAD" existed before this ticket.

The security review covered this ticket's files and found nothing. It ran 171 lines that really start the CLI's stub, and the
hook denied all of them.

The acceptance review first said NOT MET, with seven findings. After the fixes its second verdict is MET for the goal and all
criteria, with minor findings; their fixes are a few lines. Its fuzzer builds random lines and runs them in real bash against a
stub: after the last change, 1,132 of 1,500 new lines ran the command, and the hook denied every one.

For the requester: `echo "<command>" | python3` is denied. AC-5 read literally would allow it, but the program could run the
text, and the proposal says to deny when in doubt. The reader is about 485 lines, not the 150 that the design expected.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | An endless loop on `>(` in PowerShell and on `&>(` | fixed | A word that reads nothing is unreadable |
| F-2 | code-review | `find -exec` and `env X=…/spec.mjs` hid the command | fixed | Every word with the CLI is looked at |
| F-3 | code-review | The CLI in a variable, used in the text of `bash -c` or `eval` | fixed | The text for a shell is always read |
| F-4 | code-review | Arguments and here-documents of `bash -c` were not looked at | fixed | They count as part of its text |
| F-5 | code-review | Text piped into `sudo bash`, `ssh` or a loop with `eval` | fixed | See F-15 |
| F-6 | code-review | A script written and run in the same line | fixed | Written files are followed |
| F-7 | code-review | `bash < <(…)` | fixed | Counts as a pipe |
| F-8 | code-review | `#` and `'` hid the rest of a `cmd /c` text | fixed | cmd is a dialect of its own |
| F-9 | code-review | `git -c core.editor=…` runs its value | fixed | No text command then |
| F-10 | code-review | A program that the hook does not know is denied when it names the CLI and, at any distance, such a command | rejected | The approved design's rule. The word must now stand alone, not in a path, file name or `/pattern/`. In about 1,750 past lines 7 are newly denied, all Python scripts that quote the command |
| F-11 | code-review | A loop over harmless commands was denied for unrelated text | fixed | Only what can reach the variable counts |
| F-12 | code-review | `CLAUDE.md` was missing from the inputs of spec-tooling | fixed | Added, with the pinned list |
| F-13 | code-review | `echo approve 1 \| xargs … spec.mjs` (also at HEAD) | fixed | Rule for `xargs` |
| F-14 | code-review | PowerShell list with spaces after commas (also at HEAD) | fixed | `,` separates words |
| F-15 | code-review | Text piped into `python3`, `node` or `at` | fixed | Behind a pipe only known filters are harmless |
| F-16 | code-review | A written script started by `node`, `timeout` or `sudo` | fixed | Fixed test-first |
| F-17 | code-review | The command in a variable: PowerShell `$c=…`, `while read c` | fixed | Fixed test-first |
| F-18 | code-review | The CLI's name split by a line continuation or `$'…'` | fixed | Fixed test-first |
| F-19 | code-review | `git grep -O…` and `rg --pre` run their value | fixed | Fixed test-first |
| F-20 | code-review | Text printed inside `bash -c` and run by the line around it | fixed | Fixed test-first |
| F-21 | code-review | Text run as `$l`, `$x` or `$SHELL` | fixed | Fixed test-first |
| F-22 | code-review | A second `-exec` of `find` | fixed | Fixed test-first |
| F-23 | code-review | A shell behind `timeout` or `sudo` | fixed | Such prefixes are taken off |
| F-24 | code-review | `xargs -I{} … spec.mjs {}` | fixed | Fixed test-first |
| F-25 | code-review | PowerShell's `node (Join-Path …) approve` | fixed | Fixed test-first |
| F-26 | code-review | `printf 'approve\\n' \| xargs` | fixed | Fixed test-first |
| F-27 | code-review | A command in a variable next to `case` or `$(( ))` | fixed | Both are read now |
| F-28 | code-review | A written wrapper script started with the command as its argument | fixed | Fixed test-first |
| F-29 | code-review | An escaped `\$c` in a here-document for a shell | fixed | Fixed test-first |
| F-30 | code-review | A harmless loop denied because of a pipe elsewhere | fixed | Fixed test-first |
| F-31 | code-review | Read-only Python one-liners with the word at a distance | rejected | As F-10; `ls`, `find … -exec grep` and the like are allowed now |
| F-32 | code-review | A commit message denied because of `source .env` or `xargs` in the line | fixed | Text is followed to where it goes |
| F-33 | code-review | A search piped into `sed`, `awk` or `xargs wc` | fixed | Filters, unless told to run commands |
| F-34 | code-review | A written document given to a checker | fixed | Fixed test-first |
| F-35 | code-review | `timeout 5 grep`, `[[ $(grep …) ]]` | fixed | Fixed test-first |
| F-36 | code-review | `case` and shifts made a line unreadable, and a claim was lost | fixed | Fixed test-first |
| F-37 | code-review | `cat … \| spec.mjs gate --draft` | fixed | The CLI only reads its input |
| F-38 | code-review | Evasion: a copied or globbed CLI, `--%`, `${X:-approve}` | fixed | The last one. The others stay open: the hook is no security boundary, as README says |
| F-39 | code-review | `function f { … }` could not be read | fixed | Fixed test-first |
| F-40 | code-review | A search denied because of an unrelated pipe | fixed | Fixed test-first |
| F-41 | code-review | `x=$(grep …)` denied | fixed | Fixed test-first |
| F-42 | code-review | A search piped into a `while read` loop that prints | fixed | Fixed test-first |
| F-43 | code-review | `xargs sed`, `xargs git add` | fixed | Fixed test-first |
| F-44 | code-review | `awk -F'\|'` | fixed | Fixed test-first |
| F-45 | code-review | `cp x ../dir && cd ../dir` | fixed | Fixed test-first |
| F-46 | code-review | `export X=$(… status \| grep approve)` | fixed | Fixed test-first |
| F-47 | code-review | PowerShell `$m = Select-String …` | fixed | Fixed test-first |
| F-48 | code-review | `xargs … spec.mjs status` denied for a word elsewhere | fixed | Fixed test-first |
| F-49 | code-review | `${line%%'"'*}` could not be read | fixed | Fixed test-first |
| F-50 | acceptance-review | `\|&` was read as `\|` followed by `&`, so the pipe was lost | fixed | Fixed test-first |
| F-51 | acceptance-review | `sed` and `awk` that execute text of their arguments or input passed, against design D3 | fixed | Fixed test-first |
| F-52 | acceptance-review | A search piped into an unknown program was denied, against AC-5 | fixed | What a search found counts only behind a shell, `xargs`, `source` or `ssh` |
| F-53 | acceptance-review | Prefix options with a value (`sudo -u x`, `timeout -s KILL`) hid the command | fixed | Fixed test-first |
| F-54 | acceptance-review | Typographic quotes in PowerShell, `$'\\x..'` and braces hid the word | fixed | Fixed test-first |
| F-55 | acceptance-review | `Set-Content` and `Out-File` were not seen as writers of a script | fixed | Fixed test-first |
| F-56 | acceptance-review | The Notes gave a wrong time for a line of 1 MB | fixed | Measured again |
| F-57 | acceptance-review | Second round: `sed` flags after the `e`, `sed -f`, `awk -f`, a division in `awk`, long and joined prefix options | fixed | Fixed test-first |
| F-58 | acceptance-review | Second round: an escape in the script's own name, and escapes or braces in text piped to a shell or held for `eval` | rejected | Contrived; listed in the Notes under "Left open on purpose". The hook is no security boundary (D7) |
| F-59 | acceptance-review | Second round: no test pinned the rule for `sed` and `awk` arguments | fixed | Two rows added |
| F-60 | acceptance-review | Second round: `specs/README.md` did not describe the rules for searches, `sed` and `awk` | fixed | Corrected, and copied to both siblings |

## Automated Evidence

`evidence/last-run.json`: 2026-12-27 09:05 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| spec-tooling | `node --test` | 0 | 227 s |
| spec-tooling | `node --test ../../tools/spec-hooks/check-hooks.test.mjs` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 9 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 3 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 3 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 12 s |

The working tree also held uncommitted changes of SPEC-0168; the policy warnings about Gradle files and `docker-compose.yml` are theirs.

## Follow-ups

- The maintainer commits the engine and README in developer-cockpit and knowledge-server.
- Option: narrow the rule for unknown programs (F-10) to a command right behind the CLI's name, if Python scripts that quote
  it get in the way.

## Verdict

Verdict: GOAL MET
