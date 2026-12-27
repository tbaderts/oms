# Spec-Driven Development

A lightweight, dependency-free workflow, modelled on OpenSpec, for taking a change from intent to
verified result. It is built from Markdown documents, one Node script (`specs/tools/spec.mjs`, no
npm packages), Claude Code skills and two hooks.

What is specific to this repository lives in two files: `specs/config.json` (project name, ticket id
prefix, modules and their verify commands, hook rules) and `specs/project.md` (what to read, the
closest examples, code generation and test conventions). The same engine runs in oms,
developer-cockpit and knowledge-server; see [Tickets in several repositories](#tickets-in-several-repositories).

```
 ticket (goal)
     │
     ▼
 ┌──────────┐ gate ┌──────────┐ gate ┌──────────┐ gate ┌───────────┐ gate ┌──────────┐ gate
 │ proposal │─────▶│  design  │─────▶│   plan   │─────▶│ implement │─────▶│  verify  │─────▶ done ─▶ archive
 └──────────┘  ▲   └──────────┘      └──────────┘      └───────────┘      └──────────┘
   why & what  │    how + policy      ordered,          test-first,        evidence: tests,
   + ACs       │    compliance        traceable tasks   tick on verify     policies, review,
               │                                                           verdict
        human approval (default: proposal and design)
```

## Layout

```
specs/
├── README.md                     this file
├── config.json                   project, idPrefix, approvals, autopilot limits, git behaviour,
│                                 per-module verify commands, hook rules (hooks.deny)
├── project.md                    this repository's guide for the skills and the reviewer
├── policies/
│   ├── architecture-policies.md  P-01…P-NN, the rules every design and verification is judged by
│   └── rules.json                machine-checkable rules behind those policies
├── templates/                    ticket, proposal, design, tasks, verification
├── tools/spec.mjs                CLI, gates and hooks
├── tools/reviewer-eval.mjs       oms only: how many seeded defects the reviewer finds (cases in evals/)
├── changes/<PREFIX>-NNNN-slug/   active tickets (oms: SPEC-, developer-cockpit: DC-, knowledge-server: KS-)
└── archive/<PREFIX>-NNNN-slug/   finished tickets (the decision record)

.claude/skills/spec-*/SKILL.md    the agent's playbook for each stage
.claude/agents/spec-reviewer.md   independent read-only reviewer used at verify
.claude/settings.json             hook registration
.github/workflows/spec-gates.yml  the same checks on every pull request
```

## Quick start

In Claude Code:

| Command | What happens |
|---|---|
| `/spec-new <what you want>` | creates `specs/changes/SPEC-NNNN-…/` with your goal in `ticket.md` |
| `/spec-run SPEC-NNNN` | autopilot: drafts the proposal and stops for your approval, designs and stops again, then plans, implements and verifies to done |
| `/spec-propose`, `/spec-design`, `/spec-plan`, `/spec-implement`, `/spec-verify` | run one stage at a time, reviewing as you go |
| `/spec-archive SPEC-NNNN` | close out, update the knowledge base, draft the PR text |

From any terminal:

```bash
node specs/tools/spec.mjs list
node specs/tools/spec.mjs status SPEC-0003
node specs/tools/spec.mjs approve SPEC-0003        # humans only, the hook blocks agents
node specs/tools/spec.mjs request-changes SPEC-0003 "Split AC-2"         # humans only: send it back
node specs/tools/spec.mjs withdraw SPEC-0028 "Superseded by SPEC-0039"   # humans only
node specs/tools/spec.mjs check --all              # audit the whole repo against rules.json
node specs/tools/spec.mjs step SPEC-0003 acceptance-review "second round"   # agent: the verify step it is on
node specs/tools/spec.mjs verify SPEC-0003 --all   # run every module again, reusing none
```

`node specs/tools/spec.mjs help` lists every command.

Free text (a note, a reason, feedback, a `set` value) is stored as written, quoted or not: a
`--word` in it is text. In `note`, `block`, `request-changes`, `reopen`, `withdraw`, `step` and
`set`, only the command's own option is read as an option, which is `--by <name>` of
`request-changes` (SPEC-0166).

`list`, `status` and `gate` also take `--json` (put it last) for tools that read the workflow. The
text output and exit codes stay the same:

```bash
node specs/tools/spec.mjs list --all --json        # { user, types, tickets: [...], errors: [{ dir, error }] }
node specs/tools/spec.mjs status SPEC-0003 --json  # ticket + goal, log, taskList, gate, evidence { fresh }, verify, next
node specs/tools/spec.mjs gate SPEC-0003 --json    # { stage, pass, errors, warnings, exceptions }
```

`gate` also takes `--draft <file>` (one of `proposal.md`, `design.md`, `tasks.md`,
`verification.md`): it gates as if that document contained the text read from stdin, and writes
nothing. Editors use it to show gate results while you type:

```bash
cat my-draft.md | node specs/tools/spec.mjs gate SPEC-0003 proposal --draft proposal.md --json
```

### In the Developer Cockpit

The [developer cockpit](https://github.com/tbaderts/developer-cockpit), a separate repository, has a **Spec Tickets** view and a spec-workflow overview on its
Dashboard. They show your tickets (owner = `git config user.name`), stage, gate result, task and AC
progress, evidence freshness and the documents, and refresh live when files under `specs/` change.
The current stage's document can be edited there, with the gate re-checked as you type
(`gate --draft`), and tasks can be ticked at the implement stage; `ticket.md` stays CLI-only.
Its buttons run the same CLI commands (new, advance, reopen, block/unblock, withdraw, note,
autopilot, approve), so every rule above applies unchanged. **Approve** there is a human action: it asks for
confirmation, is only offered while a stage is awaiting approval, and records the git user as
approver. The cockpit's WebSocket and AI features cannot trigger it. See `spec/03-views.md` (Spec Tickets)
in the cockpit's repository.

## The documents

| File | Stage | Owner | Gate checks |
|---|---|---|---|
| `ticket.md` | — | requester + CLI | Goal is stated. Frontmatter holds status, modules, approvals; the body ends with an audit log |
| `proposal.md` | 1 | agent | all sections filled; ≥1 `**AC-n**`; no `[open]` questions; modules set |
| `design.md` | 2 | agent | all sections; every AC in Test Strategy; every policy ruled `comply`/`n/a`/`exception` with justification |
| `tasks.md` | 3 | agent | every task has `verify:`; every AC covered by a task |
| *(implementation)* | — | agent | all tasks ticked; policy check on the diff passes |
| `verification.md` | 4 | agent + reviewer | every AC PASS with evidence; every policy reviewed; the `## Reviews` record complete; fresh `evidence/last-run.json` that passed; `Verdict: GOAL MET` |

All gates also fail while any `<!-- FILL … -->` marker remains.

## How "done" is established

Most automated workflows stop at "the agent says it's done". This one requires four kinds of
evidence before `done`:

1. **Reviews of the finished diff**, before the full run, so that a confirmed finding does not cost a
   second one (SPEC-0156):
   - the **code review** (`/code-review`) looks for correctness bugs;
   - the **security review** (`/security-review`) is required when the diff touches a path under
     `reviews.securityPaths` in `config.json`;
   - the **acceptance review** is done by the `spec-reviewer` agent, with fresh context, a read-only toolset
     and a brief to find reasons it is not done. It judges goal, ACs and policies. After a change to its
     prompt, to the policies or to the model, `node specs/tools/reviewer-eval.mjs run` in oms measures how many
     seeded defects it still finds (SPEC-0161; about ten reviewer sessions, gates nothing). See
     `oms-knowledge-base/delivery/reviewer-eval.md` in oms.
2. **Machine evidence.** `spec verify` runs the policy rules and every affected module's build and
   tests, including the consumers of a changed contract (`impacts` in `config.json`). The result
   is stored with a content fingerprint of those modules. Any later code change makes it stale and
   the gate refuses it.
3. **Traceability.** Each AC traces from proposal → design Test Strategy → task → passing test,
   and the agent must cite the test that proves it.
4. **Goal assessment.** The result is compared with the requester's original words in `ticket.md`,
   not only with the ACs the agent wrote.

The reviews are recorded in `verification.md` under `## Reviews`: whether each one ran and how many
findings it had, then one row per finding (`F-1`, …) with its source and its resolution, `fixed` or
`rejected` with the reason. The gate refuses:
- a missing or repeated row, and a count that differs from the listed findings;
- a finding without an id of the form `F-1`, or with an id used twice;
- a finding without a resolution, and a rejection without a reason;
- `n/a` for the security review without a reason, or although a security-relevant path is changed (or the
  changes since `baseBranch` cannot be read).

It checks the record, not that a review really ran. `spec ci` still accepts a ticket that passed the gate
with the former `## Independent Review` section. The paths are globs:

```json
"reviews": { "securityPaths": ["oms-core/src/main/java/org/example/oms/security/**"] }
```

Without the setting the security review is never required. The diff is taken against `baseBranch`,
as in the policy check: on that branch itself, a change that is already committed does not count. So verify
a ticket before committing it.
`spec gate <id> verify --base <ref>` shows the result for another base, `spec advance` has no such option.

The full run is not a task of the plan: a plan ends with the policy check (`spec check`).

## Following a verification

A verification takes a while: the diff is reviewed, `spec verify` runs every affected module's
commands, and then the agent traces the acceptance criteria, reviews the policies and writes
`verification.md`. `spec status <id>` shows where it is (SPEC-0154):

```
  verify:    running, step 4 of 7 — command 2 of 6: [oms-core] ./gradlew check, 3m12s of about 7m40s (evidence/oms-core-1.log)
  verify:    interrupted at command 2 of 6: [oms-core] ./gradlew check, started 14:02 UTC; the run's process is gone
  verify:    step 3 of 7 — acceptance review: second round, 6m05s
```

- **Step 4** is the `spec verify` run: the policy check, then each command with its position, the
  time it has been running and how long it usually takes. The log it names can be followed with any
  tool. *About* is the median of the 5 latest successful executions of the same command in the same
  module, whichever ticket they were for (SPEC-0164); a command that never ran before has no estimate.
- **The other steps** are the agent's. Before the run: `code-review`, `security-review` (the command also
  prints whether it is required) and `acceptance-review` (`review` is its former name and still
  works). After it: `trace` (acceptance criteria), `policy` (policy review) and `write-up`
  (`verification.md`). The agent announces each with `spec step <id> <step> ["note"]`; the line shows the step since it was announced. The step ends
  when the ticket leaves the verify stage (advance or reopen) or a new run starts. While the ticket
  is blocked the step is not shown, and its elapsed time, once shown again, includes the blocked
  time. After an interrupted run, `spec step` refuses
  the steps after the run until `spec verify` has run again; a review step ends the interrupted run.
- A run whose process ended without finishing (killed, machine restarted) shows as `interrupted`.
- `status --json` and `list --json` carry the same facts as `verify`: `state` (`queued`, `running`,
  `interrupted`, `passed`, `failed`, `none`), the step with its index and start time, the running
  `command` with `elapsedSeconds` and `expectedSeconds` (and `running`, every command running at
  that moment, when modules run side by side), the modules whose earlier result the run reuses
  (`reusedModules`), and every command of the run. That is where
  the developer cockpit can read it once DC-0012 ships; until then, follow it with `spec status`.
- The facts live in the ticket's `evidence/progress.json`. It is local working state: ignored by
  git (`spec install` adds the line to a repository's `.gitignore`), written only by the spec CLI (`spec verify` and `spec step`, and `spec advance` and
  `spec reopen` when they end the agent's step), never part of the evidence fingerprint, and removed
  when the ticket is archived.
- The durations behind *About* are in the folder `spec-verify-durations` in the repository's git directory:
  every execution of a verify command, also a failed one, the 50 latest per command. It is local to the
  machine and can be deleted at any time; without it the estimate comes from the tickets'
  `evidence/last-run.json`.

## Re-running a verification

`evidence/last-run.json` keeps a record per module (SPEC-0155): the fingerprint of the module's own
files, the commands it ran, their exit codes and when they ran. A second `spec verify` after a fix
therefore runs only the modules whose files changed, and their consumers. A module's files are its
own folders (its name and its `cwd`) and its **inputs**: the files and folders elsewhere in the
repository that its commands read, listed in `specs/config.json` (SPEC-0163):

```json
"spec-tooling": { "cwd": "specs/tools", "verify": ["node --test"], "inputs": ["specs/config.json", "specs/templates"] }
```

- An input is a path relative to the repository root, taken literally (no patterns). Files git
  ignores and ticket folders never count, and a path that does not exist counts once it appears.
  `spec verify` refuses an entry that is outside the repository or not a path. Symbolic links are
  not followed: name the folder they point to.
- What is not declared does not re-run a module; use `--all` then. That holds for the environment,
  for sibling checkouts, and in oms for the documents and source comments all over the repository
  that docs-check and check-kb-refs scan for oms-knowledge-base: declaring them would make that
  module stale with every change.

Which modules run:

- A module runs again when it has no passing record, when its files or its configured commands
  changed, or when a module whose `impacts` name it runs again (a changed contracts module re-runs
  its consumers).
- Every other module keeps its earlier passing result. The run prints `[module] reused: passed at
  …, unchanged`, and `last-run.json` marks its record and commands as `reused`, with their original
  time.
- `spec verify <id> --all` runs every module again and reuses nothing.
- Evidence is fresh when every module's own record still matches. When one does not, `spec status`
  shows `evidence:  pass, …, stale: <modules>`, `status --json` lists them in `evidence.staleModules`,
  and the verify gate names them. Evidence written before SPEC-0155 (one fingerprint for the whole
  run) is judged as before, and the next `spec verify` runs every module.
- Modules run side by side, a module's own commands one after another. `specs/config.json` sets how
  many at once, and which may never overlap:

  ```json
  "verify": { "concurrency": 2 },
  "modules": { "oms-core": { "verify": ["./gradlew check"], "lock": "gradle" } }
  ```

  `"concurrency"` defaults to 2; 1 runs one module at a time. Modules with the same `"lock"` never
  run at the same time; in oms every Gradle module (oms-ui included, whose last command is Gradle)
  has `"lock": "gradle"`, since they share the `oms-contracts` included build. A module also waits
  until the modules whose `impacts` name it have ended, whatever order the ticket lists them in.
  The run prints each command's result as it ends, with its module in front, and `spec status`
  lists every running command.
- A module's fingerprint is taken when its own commands end, so a file edited while other modules
  are still running makes it stale. If the engine itself fails in a module's run (a log it cannot
  write), that module fails and its commands that did not end are recorded with no exit code.

## Several verifications at once

`spec verify` can be started at any time: a run that would get in the way of another one waits in a queue
(SPEC-0158).

- **What a run holds.** Until its last command has ended, a run holds the modules it has to run. In the same
  checkout no other run gets them, nor another module with the same `"lock"`. A module marked
  `"heavy": true` is held for every worktree of the repository on this machine. In oms that is oms-core,
  whose integration tests time out when two of them share the machine.
- **What does not wait.** Runs that share none of this run at the same time, and a run that reuses all its
  earlier results never queues.
- **Order.** First come, first served: a run also waits behind an earlier run that is itself still waiting for
  something they both need.
- **Following it.** `spec status` shows `queued behind SPEC-0142 (oms-core), 3m12s`; `status --json` and
  `list --json` have the state `queued`, with `queue` (`behind`, `module`) and `waitedSeconds`. After the
  wait the run is planned again with the ticket and files as they are then; `specs/config.json` is read once,
  when the run starts. The wait is not part of any duration;
  `last-run.json` has it as `queuedSeconds`.
- **`--no-wait`** exits with code 4 instead of waiting, and writes nothing.
- **Runs that die** hold nothing: the next run goes on within 10 seconds, most of it time for a Gradle build of
  the dead run to stop. (A task that ignores the interrupt can go on a few seconds longer.) Only when a command of the dead run is still going does the queue wait for that
  command to end, for at most an hour.
- **What it does not see:** a Gradle or npm run started outside `spec verify`, in a terminal or an IDE, and
  runs in a second clone of the repository (worktrees of one clone share the queue).

The queue is the folder `spec-verify-queue` in the repository's git directory, one small file per run. It
never has to be cleaned by hand, with one rare exception: when another program got the process id of a dead
run's command, `--no-wait` keeps exiting with 4 until a run without that option has cleaned up (within an hour).

## Process metrics

`spec stats` reports how the workflow performs, from the ticket logs and `evidence/last-run.json` of all tickets,
archived ones included (SPEC-0160). It only reads. Its use is comparing two periods, before and after a change to
a skill or to the engine:

```bash
node specs/tools/spec.mjs stats --since 2026-11-01 --until 2026-11-30
node specs/tools/spec.mjs stats --since 2026-12-01 --json
node specs/tools/spec.mjs stats SPEC-0151 156          # these tickets, with a line for each
node specs/tools/spec.mjs stats --tickets              # all, with a line for each
```

`--since` and `--until` go by the ticket's `created` date, both included. Times are whole minutes (wall clock, nights
included), command durations whole seconds. The JSON has the same numbers, and every ticket in `tickets`.

- **Three clocks**, one running at a time: *work* in a stage, *awaiting approval* (from the passed gate to the
  answer) and *blocked*. So a stage's time leaves out the wait and the blocks; a stage entered twice has the sum.
- **Ticket lead time** is the sum of the three clocks from the first log line with a time to the last
  `verify → done`, for tickets that are done. Time between `done` and a later reopen is not in it. The `created` line has only a date, so the time before the first logged action is missing.
- **A stage counts** for the tickets that left it. What is still going at the end of a log is not counted, so the
  same logs always give the same numbers.
- **Left out** are tickets whose log has no time, or a stage change without one, or times out of order. They keep
  their counts.
- **Median and p90** are nearest-rank: always the value of a real ticket.
- **Reopens by cause**, the first that applies: `review` (the reason contains `review`), `failed-verify` (the last
  verify run since the previous reopen failed), `requested-changes` (changes were requested since the stage was
  entered), `other`.
- **Blocks by class**, by the word that comes first in the reason: `review` (review), `session` (session, hook denies
  or blocks, quiet window), `environment` (disk, free space, docker, port, testcontainers, network), `decision`
  (decision, please; or, when no other word matches, requester, maintainer, human), `other`. Before the design approval existed (SPEC-0153), a
  design held for review was a block of class `review`; since then that time is *awaiting approval*.
- **Causes and classes are read from free text**, so a reason that mentions a word in passing can land in the wrong
  one. A `spec note` written exactly like a line of the engine (`blocked: …`) is read as one.
- **Verify commands** come from each ticket's last run, without the results it reused from an earlier one.

## Archiving a ticket

`spec archive <id>` moves a `done` ticket to `specs/archive`, where it stays as the decision record.
It keeps the documents and `evidence/last-run.json`, logs `archived`, switches autopilot off and
drops the run logs, `.autopilot.json` and `evidence/progress.json`. The folder is moved first: if
the move fails (on Windows, for example, while another program such as the developer cockpit holds
the folder open), the command says which folder and why, and changes nothing, so it can simply be
repeated once the folder is free (SPEC-0162). A withdrawal moves the folder the same way.

## Withdrawing a ticket

A ticket that will not be implemented (superseded by another, merged, or dropped) is closed with
`spec withdraw <id> "<reason>"`, at any stage before `done` (SPEC-0040). The ticket gets status
`withdrawn`, keeps the stage it was at (`withdrawn_from`) and the reason (`withdrawn_reason`,
also in its log), loses autopilot and any pending approval, and moves to `specs/archive` at once.
It then takes no part in gates, `spec ci` or the hooks; `spec list --all` and `spec status` still
show it. A `done` ticket is archived instead. Withdrawing is the requester's decision, like
approving: the PreToolUse hook blocks it for agents, which block a ticket they think is obsolete
and say why. There is no un-withdraw command; move the folder back and edit `ticket.md` by hand.

## Requesting changes

While a stage awaits approval, the requester can send it back instead of approving it (SPEC-0153):

```bash
node specs/tools/spec.mjs request-changes SPEC-0003 "Use one table instead of two"
```

The ticket stays at its stage, not approved, and earlier approvals are kept. The feedback goes into
the ticket log with the requester's name, and `spec status` and the `--json` outputs
(`changesRequested`: `stage`, `feedback`, `by`) show it until the author submits the stage again
with `spec advance`. An agent that is waiting in `spec wait` is woken with the feedback, revises
the document and advances, which asks for approval again. The command is refused for a ticket
that is not awaiting approval or is blocked, and when no feedback is given; to go back to a stage
that is already approved, use `spec reopen`. Like approving, it is the requester's action: the
PreToolUse hook blocks it for agents.

## Human gates and autonomy

You choose how much autonomy to give in `specs/config.json`:

- `approvals.<stage>: true` means the ticket stops after that stage's gate passes until a human runs
  `spec approve`. The default asks for **proposal** and **design** approval (SPEC-0153): the proposal
  is where a human confirms *what* is being built, the design *how* (contracts, data model,
  locking) before any code exists. Everything after that is checked by evidence. Set
  `"verify": true` as well if you want to sign off on every result.
- A stage that awaits approval can also be sent back; see [Requesting changes](#requesting-changes).
  Agents do not `spec block` a document to get it reviewed: a block means something is wrong.
- A design that declares a policy `exception` **always** requires approval, whatever the config says.
- `autopilot.maxIdleStops`: how often the Stop hook may push a stalled agent before it gives up and
  switches autopilot off. Only the stops of the ticket's owning session count
  (see [Which session a ticket holds](#which-session-a-ticket-holds)).
- `autopilot.maxGateAttempts` / `maxVerifyAttempts`: when the agent should block instead of
  retrying.
- `git.branchPerTicket`: create a `spec/<id>-…` branch when implementation starts. It is off,
  because the repository works directly on `main` (see Git Workflow in CLAUDE.md). Turn it on only
  together with a branching workflow that pushes and merges those branches.
- `git.commitPerTask`: commit after each task. It is off, because CLAUDE.md asks for human review
  before committing.

## Hooks (`.claude/settings.json`)

| Hook | Always | Only while a ticket is on autopilot |
|---|---|---|
| PreToolUse | blocks the edits `config.json` → `hooks.deny` lists (in oms: `build/generated*` (P-03), stray `src/main/{openapi,avro}` outside oms-contracts (P-01)); blocks edits to `ticket.md`, `evidence/` and a ticket's `.autopilot.json`; blocks `spec approve`, `spec request-changes` and `spec withdraw` from the agent; blocks a shell line that ticks a box in `tasks.md` and runs `spec advance` (SPEC-0177) | for the owning session: blocks the `early` rules of `hooks.deny` before the plan gate passes, only inside that ticket's module folders (its name and `cwd`), or everywhere while it has no modules (in oms: code in the ticket's `oms-*` modules; SPEC-0112); for every session: blocks edits to policies, templates, tools and config |
| Stop | — | refuses to let the owning session stop before the ticket is done, awaiting approval or blocked |

### What the PreToolUse hook reads

The hook sees a shell line before it runs, and reads enough of bash and PowerShell to tell whether the line
runs the spec CLI or only mentions it (SPEC-0165):

- **Denied:** `spec approve`, `spec request-changes` and `spec withdraw` as a command, anywhere in the line and
  in any quoting: after `&&`, `;` or `|`, in `$( )`, in a loop or a function, in the text for a shell
  (`bash -c "…"`, `eval`, `cmd /c`, `… | bash`), or with a variable in front that may stand for the CLI.
- **Allowed:** text that mentions such a command where the program only takes text: a `git commit` message, the
  pattern of `grep` or `rg`, `echo`, a here-document that `cat` writes to a file, the text of `spec note`.
- **In doubt it denies.** A line the hook cannot read (an open quote) and a program it does not know (a Python
  script in a here-document, `ssh`) are denied when they name the CLI and then such a command. So is text that
  the line hands to something that may run it: a shell, `xargs`, any program behind its pipe that is not a known
  filter (`head`, `sort`), or a script that the line writes and then starts. What `grep`, `rg`, `git` or `gh`
  found is denied only behind a shell, `xargs`, `source` or `ssh`. `sed` and `awk` can run commands: they are
  denied when their arguments hold the command, or when they get it as input and may run it. The way out is the
  Write or Edit tool, `git commit -F <file>`, or two separate calls.

It also refuses a line that ticks a box in a `tasks.md` **and** runs `spec advance` (SPEC-0177), for every ticket and
session. The requester follows the boxes live, and a box ticked on the way out of the stage shows nothing. Tick each
task in a call of its own when its verify check passes, and advance in a later call. Reading `tasks.md` in the same line
is fine. The rule knows the plain ways to tick a box (`sed -i`, `perl -i`, a Python or Node script that replaces `[ ]`,
a redirection, `tee`, `Set-Content`) and allows what it does not recognise or cannot read: it guards a habit. It does not
see boxes that are ticked late in a separate call.

The rules for `ticket.md`, `evidence/`, `.autopilot.json` and, on autopilot, for policies, templates, tools and
config hold whatever the case of the path's letters, as on the file systems of Windows and macOS.

### Which session a ticket holds

Several Claude Code sessions can work in one checkout, so a ticket on autopilot has an **owning
session** (SPEC-0157): the session whose agent ran `spec autopilot <id> on`, which is the first step
of `/spec-run`. The Stop hook and the `early` rules act on that session and its subagents only.
Another session can stop, and can edit the ticket's modules, as if the ticket were not on autopilot;
its stops count no strike against the ticket.

- `spec status <id>` shows the owner, `autopilot: on (session 1a2b3c4d)`, and `--json` carries the
  full id as `autopilotSession`. The ticket log names the session that switched autopilot on.
- `/spec-run <id>` in another session takes the ticket over: that session becomes the owner and the
  idle-stop count starts again. Do this when the owning session has ended, or after `--resume` or
  `/clear` if the ticket no longer holds the session.
- `spec autopilot <id> off`, a withdrawal and the archive release the session. So does reaching
  `done`, as long as the ticket stays done: after a `spec reopen` the ticket holds that session again.
- A ticket switched on from a terminal or the developer cockpit has no owner: `spec status` shows
  `no session bound`, and the hooks hold every session, as they did before SPEC-0157, until a
  session runs `/spec-run` for it. One exception: a session that drives a ticket of its own is
  prompted about that ticket first, and its stops count no strike against the ticket without an
  owner while its own ticket holds it.
- The owner is kept in the ticket's `.autopilot.json`, which is local to the checkout, ignored by
  git and not editable by agents. `spec install` adds the line that ignores it.
- The binding goes through the PreToolUse hook, which sees the agent's `autopilot <id> on` command
  and notes the session for the command that follows. The note is valid for two minutes. It takes the
  command in its plain form, alone or after `cd <dir> &&`: one in `bash -c "…"` or `$( )`, or with the id
  or the CLI path in a shell variable, switches autopilot on without an owner; `spec status` shows that.
- The block on policies, templates, tools and config is not bound to a session: it holds everyone
  while any ticket is on autopilot.

The hooks are guardrails against an agent drifting, not a security boundary. A determined shell
command can still change files.

The hooks are registered in the committed `.claude/settings.json` (SPEC-0081), so every clone and
session gets them. Claude Code reads hook settings when a session starts, so a session that was
already running may need a review in `/hooks` or a restart. `specs/tools/settings-hooks.json` is the
reference copy of that registration. It also allows `node specs/tools/spec.mjs` without permission
prompts. Keep the two files in step (`spec install` merges the hooks into another repository's settings).
In oms, `node --test tools/spec-hooks/check-hooks.test.mjs` fails if they differ. It also runs the registered
commands through bash (Git Bash on Windows) to check that they deny and allow as described above. It is part
of spec-tooling's verify and of the CI build.

## Policies

`policies/architecture-policies.md` is the single list of architecture rules. Designs rule on each
policy and verifications review each one. Policies with a mechanical check have a rule in
`rules.json`:

| Rule type | Meaning |
|---|---|
| `forbid-path` | no file matching `paths` may exist in the change |
| `forbid-pattern` | no **added line** in matching files may match `pattern` |
| `immutable` | matching files may not be modified, deleted or renamed (e.g. applied changelogs) |
| `warn-on-change` | flag changes to matching files for review |
| `require-change` | if `paths` change in a module, something matching `then` must change too (`{module}` placeholder) |

`spec check` looks only at the change since the base branch, so existing debt does not block a
ticket. `spec check --all` audits the whole repository. In oms it currently reports the Jackson 2
`ObjectMapper` in `JsonHelper` and `ddl-auto: create-drop` in `application-dev.yml`.

## Extending

- **New policy:** add a `### P-NN — Title` section to `architecture-policies.md`, plus a rule in
  `rules.json` if it can be automated. New tickets get the row automatically.
- **New module:** add it to `config.json` → `modules` with its `verify` commands (and `cwd` if the
  build does not run from the module root, and `inputs` if its commands read files outside its
  folders; see [Re-running a verification](#re-running-a-verification)).
- **New hook rule:** add `{ "pattern", "unless"?, "early"?, "message" }` to `config.json` →
  `hooks.deny`. `pattern` and `unless` are regular expressions on the repository-relative path;
  `early` rules apply only while an autopilot ticket is before its plan gate, only to paths inside
  that ticket's module folders (or everywhere while it has no modules) and only to the ticket's
  owning session; the message may use
  `{path}`, `{ticket}` and `{stage}`.

## Tickets in several repositories

Each repository owns its tickets (SPEC-0086). A change is ticketed, committed and checked where
its code lives:

| Repository | Ticket ids | Modules |
|---|---|---|
| oms | `SPEC-nnnn` | the oms-* modules, `spec-tooling` (this CLI) |
| developer-cockpit | `DC-nnnn` | `developer-cockpit` |
| knowledge-server | `KS-nnnn` | `kb-server`, `kb-explorer` |

- **One engine, installed.** The engine is `specs/tools/spec.mjs`, the templates, the `spec-*`
  skills, the reviewer agent and the hook block. Its source is here in oms. Install or refresh it in
  a sibling checkout:
  ```bash
  node specs/tools/spec.mjs install ../developer-cockpit --prefix DC --project "Developer Cockpit"
  node specs/tools/spec.mjs install ../developer-cockpit --check   # exit 1 lists what drifted or is missing
  ```
  `install` overwrites the engine files. It writes `specs/config.json`, the policies,
  `specs/project.md` and this README only when they are missing, and merges the spec hooks into
  `.claude/settings.json` without touching other keys. After changing the engine in oms, re-run it
  for each repository, so that `install <repo> --check` passes.
- **Its local files are ignored** (SPEC-0167). `spec install` adds these lines to the end of the target's
  `.gitignore` where they are missing, and `--check` exits 1 and names a missing one:
  `specs/*/*/.autopilot.json`, `specs/*/*/evidence/progress.json` and `specs/*/*/evidence/*.log`. A
  commented or negated line does not count, and neither does another pattern that matches the same files. A run
  log that was committed before stays tracked: `git rm --cached 'specs/*/*/evidence/*.log'` ends that and keeps
  the files.
- **Per repository:**
  - `specs/config.json` → `idPrefix`, `project`, `modules`, `hooks.deny`;
  - its own `policies/architecture-policies.md` (numbered `P-01…` in each repository);
  - `specs/project.md`, which the skills read instead of any built-in project knowledge;
  - a `cockpit.yaml`, so the Developer Cockpit can open it.
- **Gates see their own repository.** `spec check` and the evidence fingerprint use the git diff of
  the repository the ticket lives in.
- **In the Developer Cockpit,** the workspace selector in the status bar switches between the
  repositories (each shown with its GitHub `owner/name`). The Spec Tickets view then shows that
  repository's tickets.
- Tickets SPEC-0002 … SPEC-0085 about the cockpit stay in the oms archive as history. New cockpit
  work is ticketed in developer-cockpit.
