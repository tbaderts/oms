# Design — SPEC-0177: Enforce live ticking of ticket tasks

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `hookPreTool` in `specs/tools/spec.mjs` gets every Bash and PowerShell line. Since SPEC-0165 it calls
  `readLine(line, dialect)`, which returns the simple commands of the line: `words` (`text`, `expands`), `values`
  (leading assignments), `docs` (here-documents), `writes` (targets of redirections) and more. `commands` is `null`
  when the line cannot be read. A line without `spec.mjs` in it returns at once.
- `HUMAN_COMMANDS` are denied from that reading. The helpers `programOf`, `lastPart`, `isCli`, `isScript`,
  `onlyTakesText` and `shellText` answer the questions this ticket has too.
- `spec advance` at the implement stage checks only that every box is ticked, not when that happened.
- The `spec-implement` skill says "Only when it passes, tick it", in step 3 of its loop.

**Closest example:** the human-only rule of SPEC-0165, in the same function and on the same commands.
**SPEC-0165 is not committed yet** and its reader still changes in review (the field `files` became `writes` on
2026-12-27). Implementation starts after its commit, and the names above are checked against that commit first.

## Approach

One exported function, `ticksAndAdvances(line, commands)`, about 90 lines with its helpers (45 were planned, see D6) next to `autopilotIds`. `hookPreTool` calls it
after the human-only rule and before an autopilot claim is noted, so a refused line claims nothing.

```
line ─▶ readLine ─▶ human-only? ─▶ deny
                 └▶ ticksAndAdvances? ─▶ deny (new)
                 └▶ autopilot claim, allow
```

1. **Quick answer.** False when `commands` is `null`, or when the line has no `[x]` or no `tasks.md`. `[x]` is matched as
   `/\[x\\?\]/i`, so the escaped form of a `sed` expression counts.
2. **All commands.** The text given to a shell (`bash -c`, `eval`, `powershell -Command`) is read too, with `shellText`.
3. **Does one command run `advance`?** A command that does not only take text, with the word `advance`
   - after the CLI (`node specs/tools/spec.mjs advance`),
   - after a word with an expansion (`$S advance`, `node $CLI advance`), or
   - as its first argument (`s advance`, where `s` is a shell function of the line).
4. **Does one command write a ticked box to `tasks.md`?** It contains `[x]` and
   - it redirects into `tasks.md`, or is `tee` with that file;
   - it is `sed` or `perl` with an in-place option (`-i`, `-pi`, `-Ei`, `--in-place`) and has that file as an argument;
   - it is `python`, `node`, `perl` or `ruby` with a script that writes (`write`, or a mode `'w'` or `'a'`) and names the file
     or gets it as an argument;
   - or, in PowerShell, `Set-Content`, `Add-Content` or `Out-File` writes the file and another command of the line has the `[x]`.

   A word is the file when its last path part is `tasks.md`, or when it is a variable whose value in this line names
   `tasks.md`. A variable that the line does not assign counts as the file, since the line does name `tasks.md`.
5. **Deny** when 3 and 4 both hold, in any order. The message:

   > This line ticks a box in tasks.md and runs `spec advance`; nothing of it ran. The requester follows the boxes live. Tick
   > each task in a call of its own as soon as its verify check passes, and run `spec advance` in a later call.

**Measured with a prototype on 2026-12-27**, on the shell lines of past sessions in the three repositories: of the 57 lines
of the proposal it refuses the 35 that tick and none of the other 22. Of all 610 lines that name the CLI it refuses 36:
those, and one with the CLI in a variable. Reading all 610 took 0.3 s.

The skill, `specs/README.md` and the knowledge base page state the rule (Knowledge Base Updates). The engine is then
installed into the two siblings, and `specs/README.md` is copied there, since `spec install` leaves an existing one alone.

## Contract Changes

None — no API or schema. The hook's contract with Claude Code (JSON on stdin, exit code 2 with a message on stderr) is
unchanged.

## Data & Persistence

None — the rule judges one line and stores nothing.

## Events & Messaging

None — nothing is published or consumed.

## Domain, State & Orchestration

None — stages, gates and the CLI's commands and exit codes stay as they are. The refusal happens before the line runs, so
neither the tick nor the advance has taken place.

## Alternatives & Decisions

- **D1 — Read the commands, do not search the text.** The reader exists since SPEC-0165. Rejected: a regular expression for
  `tasks.md`, `[x]` and `advance`. It would refuse a verification document or a commit message that mentions them (AC-6).
- **D2 — A line that cannot be read is allowed.** The human-only rule denies in doubt because it guards an approval. This one
  guards a habit, and a wrong refusal costs a retry. 2 of the 610 lines were unreadable.
- **D3 — The hook refuses, the CLI does not.** Rejected: `spec advance` refusing when `tasks.md` changed seconds ago. It would
  hit a human who ticks the last box in the cockpit and advances, and an agent would only learn to sleep.
- **D4 — No state across calls.** Rejected: recording when each box was ticked and refusing a late batch. By the time it is seen
  the work is done and cannot be ticked earlier. The proposal defers this.
- **D5 — Not limited to a stage or to autopilot,** as the proposal says. Looking up the ticket would add a way to be wrong and
  no benefit: no line that does both is right at any stage.

- **D6 — Changed during verification (code and acceptance reviews, 2026-12-27).** The first version decided some points by words that
  merely stand in the line. It refused harmless lines (a script that only counts boxes, a path derived from `tasks.md`) and missed
  some ticks. The rule now knows the plain ways to tick a box, and allows what it does not recognise (D2). Where this differs from
  step 3 or 4 of the approach, this holds:
  - **file:** the word's path ends in `tasks.md`, or it is a variable whose last value before the command is such a path. A variable
    that the line does not set no longer counts. A path that starts at the root or the home folder counts only below a `specs` folder;
  - **`sed`, `perl`:** in place, with an `s` expression that puts `[x]` where there was none;
  - **`python`, `node`:** the script writes, names the file or gets it as an argument, and has a `[ ]` followed by a `[x]`, or writes a
    text with a ticked task (`- [x] **T-`). An `[x]` that it only asks about (`count`, `==`, `in`), prints or has in a comment is set
    aside. The other order is unticking and is allowed;
  - **`Set-Content`, `Add-Content`, `Out-File`:** the line has a `replace` and a `[ ]` followed by a `[x]`, in the pipe, in an argument or
    in a variable. The path may come from a cmdlet whose last argument it is (`Join-Path $d 'tasks.md'`);
  - **any redirection, `tee` and those three:** the text comes from the command itself or the one before it in the pipe, and has the
    box of a list item (`- [x]`);
  - **`advance`:** after a one-word name only when the line defines a function of that name, with `()` or `function`.

  Not covered: `sed` behind `xargs` or `find -exec`, `sed` with its expression in a variable or with `c`, `i` or `a` instead of `s`,
  perl's `s{…}{…}` with braces inside, `ruby`, a script that puts the box together from parts, PowerShell aliases and .NET calls, a new text
  that is assigned before the old one, a PowerShell path that is not the last word of its value (`Get-ChildItem … | Select-Object …`), a variable that holds the whole `advance`
  command, and a redirected group. None of the lines of past sessions uses one. The result on those lines is unchanged: 36 refused.

## Risks & Mitigations

- **Agents split the line into two calls at the end.** The rule cannot prevent it. The message and the skill say what is wanted,
  and the logs will show whether it happens. This is the known limit of the ticket.
- **A wrong refusal.** Splitting the line resolves it. Known cases, none of them in a past line: a script or a PowerShell line that
  ticks boxes in another file, or only mentions `[ ]` and then `[x]`, and also names and writes `tasks.md` or another file; a copy of `tasks.md` in a temporary folder that is reached by `cd` or
  a variable; a PowerShell variable that held `tasks.md` and then another file. The harmless forms are pinned by tests (AC-4 to AC-6),
  with those that the code review found.
- **A missed form:** those listed in D6, a rewrite through a temporary file (`sed … > t && mv t tasks.md`), or `advance` from a loop variable. None of
  the 610 lines does either with a tick. The rule is a guardrail, like the other hooks.
- **SPEC-0165 changes the reader again before its commit.** The first task re-checks the names, and the tests cover every form.
- **An error in the new rule would block all shell calls that name the CLI.** Text inside a shell that cannot be read counts as
  unreadable (D2) and is not an exception. The suite sends harmless lines through the whole hook.

## Test Strategy

Tests are in `specs/tools/spec.test.mjs`, next to those of SPEC-0165, unless named otherwise. They call the hook with
`shellHook`, as Claude Code does.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | unit (hook process) | `a line that ticks a box and advances is refused (SPEC-0177 AC-1)` | Exit 2 for `&&`, `;`, a line break and the reverse order; the message names `tasks.md`, `spec advance`, "a call of its own" and "verify check passes" |
| AC-2 | unit (hook process) | `… with the file in a variable, a wildcard or after cd, and by perl or Python (SPEC-0177 AC-2)` | Exit 2 for each form |
| AC-3 | unit (hook process) | `… through a function, a variable, bash -c and in PowerShell (SPEC-0177 AC-3)` | Exit 2 for each form |
| AC-4 | unit (hook process) | `ticking alone and advancing alone are allowed (SPEC-0177 AC-4)` | Exit 0 for one and several boxes without `advance`, and for `advance` without `tasks.md` |
| AC-5 | unit (hook process) | `reading tasks.md or writing open boxes before advance is allowed (SPEC-0177 AC-5)` | Exit 0 for `grep -c`, `cat` and a new `tasks.md` with open boxes |
| AC-6 | unit (hook process) | `text that mentions ticking and advancing is allowed (SPEC-0177 AC-6)` | Exit 0 for `git commit -m`, `echo` and a here-document into `verification.md`, by name and by variable; also for a line with an open quote (D2) |
| AC-7 | integration | `tools/spec-hooks/check-hooks.test.mjs`: `the registered hook refuses ticking and advancing in one line` | The command registered in `.claude/settings.json` exits 2 with the message |
| AC-8 | unit + check | the existing `install` tests; `spec install ../developer-cockpit --check` and `../knowledge-server --check` | Exit 0 for both after the installation; the output is quoted in `verification.md` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is involved |
| P-02 | Specification before code, generated models only | n/a | Tooling; no service code or model |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract |
| P-05 | Every state change is recorded in the event log | n/a | No application behaviour |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | n/a | No command handling; the rule keeps no state |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No application behaviour; ticket stages are unchanged |
| P-11 | Layering and conventions | comply | The change stays in `specs/tools/spec.mjs`, its tests and `tools/spec-hooks/`, in their style |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No service error; the hook keeps its exit code 2 with a message |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the table; tests are written first |
| P-15 | Observability | n/a | No service |
| P-16 | Security | n/a | No secret, input boundary or entitlement; the rule guards a habit, not access |
| P-17 | Simplicity and dependencies | comply | No dependency, no state, no new configuration (D1, D4) |
| P-18 | Modules build standalone | comply | No module build changes |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/spec-driven-development.md`, "Working with agents": the hooks also refuse ticking and advancing
  in one line, and why.
- `oms-knowledge-base/log.md`: one entry.
- Outside the knowledge base: `specs/README.md`, "Hooks" (the table row and a line under what the hook reads), with its copies
  in the siblings; `.claude/skills/spec-implement/SKILL.md`, step 3: tick in a call of its own, before the next task, and never
  together with `spec advance`.
