# Verification — SPEC-0177: Enforce live ticking of ticket tasks

## Acceptance Criteria Results

The tests of `specs/tools/spec.test.mjs` send each line through the hook's process, as Claude Code does. They were read against the
criteria and passed in the run below.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `sed -i` and `advance` in one line are denied, with the message | `spec.test.mjs`: `a line that ticks a box and advances is refused (SPEC-0177 AC-1)` | PASS |
| AC-2 | Also with a variable, a wildcard, `cd`, `perl -i`, a Python here-document | `spec.test.mjs`: `it is refused with the file in a variable, …(SPEC-0177 AC-2)`, and the tests of the review rounds | PASS |
| AC-3 | Also with a function, a variable or `bash -c` for `advance`, and `Set-Content` | `spec.test.mjs`: `it is refused with advance in a function, …(SPEC-0177 AC-3)`, and the tests of the review rounds | PASS |
| AC-4 | Ticking alone and advancing alone are allowed | `spec.test.mjs`: `ticking alone and advancing alone are allowed (SPEC-0177 AC-4)` | PASS |
| AC-5 | Reading `tasks.md` or writing open boxes is allowed | `spec.test.mjs`: `reading tasks.md or writing open boxes before advance is allowed (SPEC-0177 AC-5)` | PASS |
| AC-6 | Text that mentions both is allowed | `spec.test.mjs`: `text that mentions ticking and advancing is allowed (SPEC-0177 AC-6)` | PASS |
| AC-7 | The registered hook denies it | `tools/spec-hooks/check-hooks.test.mjs`: `pre-tool denies ticking a box and advancing in one line` | PASS |
| AC-8 | No drift in the siblings | `spec install ../developer-cockpit --check` and `../knowledge-server --check` exit 0: "the spec workflow engine is up to date (16 files)" | PASS |

## Goal Assessment

The goal asks that the hook refuse a command that both ticks boxes in `tasks.md` and runs `spec advance`. It does, in the ways an agent
ordinarily ticks a box. Measured on the shell lines of past sessions up to this ticket: of the 57 lines that name `tasks.md` and
`advance`, it refuses the 35 that tick and allows the other 22. Of all 630 lines that name the CLI it refuses 36, each of which ticks
and advances.

What it does not do:
- It is a heuristic, not a proof. AC-1 to AC-3 are met for ordinary forms; unusual ones pass. Design D6 lists them, and Risks lists the
  few harmless lines that are refused. Both sections changed after the design was approved, so the requester should read them.
- An agent can still tick everything in one call and advance in the next. The proposal leaves that out on purpose. The skill now says to
  tick each task when its check passes.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract |
| P-02 | Specification before code, generated models only | N/A | Tooling, no service code or model |
| P-03 | Never edit generated code | N/A | No generated file is touched |
| P-04 | Contracts evolve compatibly | N/A | No contract |
| P-05 | Every state change is recorded in the event log | N/A | No application behaviour |
| P-06 | Kafka only through the transactional outbox | N/A | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling; the rule keeps no state |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No application behaviour; ticket stages are unchanged |
| P-11 | Layering and conventions | PASS | One block in `specs/tools/spec.mjs` on the reader of SPEC-0165, its tests next to that ticket's |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No service error; the hook keeps exit code 2 with a message |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were seen failing first, also for the review findings. AC-8 is proven by the check command and the suite's comparison of the copies |
| P-15 | Observability | N/A | No service |
| P-16 | Security | PASS | The human-only rule is judged first and is unchanged; nothing from the line is run or written |
| P-17 | Simplicity and dependencies | PASS | No dependency, state or configuration. The block has 87 lines instead of the planned 45 (D6) |
| P-18 | Modules build standalone | PASS | No module build changes |
| P-19 | Documentation follows behaviour | PASS | `specs/README.md` and its copies, the `spec-implement` skill, `delivery/spec-driven-development.md`, `log.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 50 |
| security-review | yes | 0 |
| acceptance-review | yes | 11 |

The code review ran five times (11, 15, 14, 7 and 3 findings), since each round's fixes were more than a few lines. The fixes of the
fifth round were not reviewed again by it; the third round of the acceptance review covered them. The security review was required
because `SecurityConfig.java` is changed in the working tree by SPEC-0168; it covered this ticket's files only. The acceptance review
ran three times: twice NOT MET, then MET. A finding that it repeated in a later round has one row.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | A script that only reads `tasks.md` is refused | fixed | Round 1. A script must write; pinned by a test |
| F-2 | code-review | A PowerShell variable for another file counts as `tasks.md` | fixed | Round 1. A variable counts by its value |
| F-3 | code-review | An unrelated `[x]` in a pipe counts | fixed | Round 1. Only the command that writes and the one before it in the pipe count |
| F-4 | code-review | `perl -0pi` is missed | fixed | Round 1. Tested |
| F-5 | code-review | `$(ls …/tasks.md)` as the file is missed | fixed | Round 1. Tested |
| F-6 | code-review | A variable that is assigned twice is judged by the wrong value | fixed | Round 1. The last value before the command decides |
| F-7 | code-review | A `for` loop over other files is refused | fixed | Round 1. Tested |
| F-8 | code-review | `sed -i` behind `xargs` or `find -exec` is missed | rejected | Round 1. First covered, then left out: covering it refused lines that edit another file (round 2). Named in D6 |
| F-9 | code-review | A plan with open boxes whose text quotes `[x]` is refused | fixed | Round 1. Only the box of a list item counts |
| F-10 | code-review | A variable that holds the whole `advance` command is missed | rejected | Round 1. No past line has it. Named in D6 |
| F-11 | code-review | A box written through a redirected group or a Bash variable is missed | rejected | Round 1. No past line has it. The group is named in D6 |
| F-12 | code-review | Text that mentions `tasks.md` in a `sed` expression or a value counts as the file | fixed | Round 2. A path has no spaces and ends in `tasks.md` |
| F-13 | code-review | A path derived from `tasks.md` (`dirname`, `${T%tasks.md}…`) counts as the file | fixed | Round 2. The path itself must end in `tasks.md` |
| F-14 | code-review | A nested command counts as the source of a pipe | fixed | Round 2. Only the direct source counts |
| F-15 | code-review | A long run of words takes 24 s | fixed | Round 2. That pattern is gone; a speed test covers the patterns |
| F-16 | code-review | `sed -i` with `[x]` only in its address or search side is refused | fixed | Round 2. The replacement must have `[x]` and the search must not |
| F-17 | code-review | A script that counts `[x]` and writes something else is refused | fixed | Round 2. An `[x]` that is only asked about is set aside |
| F-18 | code-review | Names inside the text of a write target count as variables | fixed | Round 2. Write targets are no longer read |
| F-19 | code-review | `/tmp/tasks.md` counts as the file of a ticket | fixed | Round 2. An absolute path counts only below `specs` |
| F-20 | code-review | `mkdir advance` and `note "$ID" advance` count as `spec advance` | fixed | Round 2. `advance` must follow the script or a function of the line |
| F-21 | code-review | `perl -Mstrict` counts as `-i` | fixed | Round 2. Only the known option letters may stand before `i` |
| F-22 | code-review | `xargs` fed from `tasks.md` that edits another file is refused | fixed | Round 2. `xargs` is not judged |
| F-23 | code-review | `$1` of a function and a PowerShell variable in another case count as `tasks.md` | fixed | Round 2. A variable without a value does not count |
| F-24 | code-review | A box after `\n` in a `printf` text is missed | fixed | Round 2. Tested |
| F-25 | code-review | Python's `p.open('w')` and `r+` are missed | fixed | Round 2. How the file is opened no longer matters |
| F-26 | code-review | The PowerShell aliases `sc`, `ac` and `[IO.File]::WriteAllText` are missed | rejected | Round 2. No criterion or past line has them. Named in D6 |
| F-27 | code-review | `-replace` without a leading dash in the text is missed | fixed | Round 3. The order of `[ ]` and `[x]` decides |
| F-28 | code-review | A Python or Node regex with a capture group is missed | fixed | Round 3. Same |
| F-29 | code-review | A function declared with `function` is missed | fixed | Round 3. Tested, also with a hyphen in the name |
| F-30 | code-review | `$(ls …/tasks.md \| head -1)` is missed | fixed | Round 3. Tested |
| F-31 | code-review | A script that ticks boxes in another file and names `tasks.md` is refused | rejected | Round 3. Telling the files apart needs a reader for Python. Splitting the line resolves it. Named under Risks |
| F-32 | code-review | Two assignments in one command are read as one value | fixed | Round 3. The reader's own values are used |
| F-33 | code-review | A Bash variable that is reused for another file still counts | fixed | Round 3. The last value before the command decides |
| F-34 | code-review | An option before the file of `Set-Content` hides the file | fixed | Round 3. Tested |
| F-35 | code-review | Rewording a ticked task with `-replace` is refused | fixed | Round 3. Tested |
| F-36 | code-review | The copies in the siblings are out of date | fixed | Round 3. Installed again after the last change; both checks exit 0 |
| F-37 | code-review | A shell variable in the text of a Python script is missed | fixed | Round 3. Tested |
| F-38 | code-review | `sed` with another delimiter is missed | fixed | Round 3. Any punctuation counts |
| F-39 | code-review | `perl -lpi` is missed | fixed | Round 3. Tested |
| F-40 | code-review | `ForEach-Object { … -replace … }` is missed | fixed | Round 3. Tested |
| F-41 | code-review | A script that prints the counts of open and ticked boxes is refused | fixed | Round 4. Tested |
| F-42 | code-review | A plan that quotes a `sed` expression is refused | fixed | Round 4. Expressions count only in `sed` and `perl` |
| F-43 | code-review | A loop variable that held `tasks.md` before still counts | fixed | Round 4. Tested |
| F-44 | code-review | A PowerShell variable that held `tasks.md` and then another file still counts | rejected | Round 4. The reader does not give the names of PowerShell assignments. Rare, and splitting the line resolves it. Named under Risks |
| F-45 | code-review | A copy in a temporary folder that is reached by a variable or `cd` counts | rejected | Round 4. Needs a record of the working folder. Rare, and splitting the line resolves it. Named under Risks |
| F-46 | code-review | A `sed` expression that ends in `tasks.md` counts as the file | fixed | Round 4. A path has no spaces |
| F-47 | code-review | `Set-Content … ((Get-Content …) -replace …)` is missed | fixed | Round 4. Tested |
| F-48 | code-review | A script that unticks through variables or pairs is refused | fixed | Round 5. The order of `[ ]` and `[x]` decides |
| F-49 | code-review | A script with `[x]` in a comment, a printed text or a comparison is refused | fixed | Round 5. These are set aside |
| F-50 | code-review | `stdout.write` counts as writing the file | fixed | Round 5. Tested |
| F-51 | acceptance-review | Blocking: ordinary Python ticks are missed (AC-2) | fixed | Round 1. The four scripts and `s{}{}` of perl are tests now |
| F-52 | acceptance-review | Blocking: ordinary `Set-Content` ticks are missed (AC-3) | fixed | Round 1. The three lines are tests now |
| F-53 | acceptance-review | `sed -i` with `c`, with its expression in a variable, or behind `find -exec` is missed | rejected | Round 1, again in 2. No past line has it. Named in D6 |
| F-54 | acceptance-review | A plan with open boxes and a quoted `> - [x]` is refused | fixed | Round 1. Tested |
| F-55 | acceptance-review | A script that ticks boxes in `verification.md` and reads `tasks.md` is refused | rejected | Round 1, again in 2 and 3. As in round 3 of the code review; named under Risks |
| F-56 | acceptance-review | D6 changed the design after its approval | fixed | Round 1, again in 2. The hand-over points the requester to D6 and Risks |
| F-57 | acceptance-review | Blocking: PowerShell paths from `Join-Path` and other cmdlets are missed (AC-3) | fixed | Round 2. The four lines and `$old`/`$new` are tests now |
| F-58 | acceptance-review | `re.compile(…).sub`, a loop over lines, and `s{…}{…}` with braces inside are missed | fixed | Round 2. The first two are tests now, the third is named in D6 |
| F-59 | acceptance-review | A script that counts boxes with `re.compile` or `==` is refused | fixed | Round 2. Tested |
| F-60 | acceptance-review | A new text assigned before the old one, and `Get-ChildItem … \| Select-Object`, are missed | fixed | Round 3. Both added to D6, as the reviewer asked |
| F-61 | acceptance-review | Time grows with the square of the number of blank lines in a row | rejected | Round 3. 40,000 blank lines take 2.9 s, 2,000 take 7 ms; no `tasks.md` comes near that. The reviewer advises against a change for this alone |

## Automated Evidence

`evidence/last-run.json`, 2026-12-27 09:50 UTC, result pass, both modules run in full. Policy check: 0 errors, 6 warnings, all about build
files that SPEC-0168 changes in the same working tree.

| Module | Command | Exit | Result |
|---|---|---|---|
| spec-tooling | `node --test` (specs/tools) | 0 | 295 of 295 tests pass, 215 s |
| spec-tooling | `node --test ../../tools/spec-hooks/check-hooks.test.mjs` | 0 | 9 of 9 tests pass |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 0 errors |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | pass |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | pass |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 0 errors |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | pass |

## Follow-ups

- The proposal's deferred idea, refusing a batch of ticks without `advance`, is only worth a ticket if the logs show that agents now split
  the line into two calls.

## Verdict

Verdict: GOAL MET
