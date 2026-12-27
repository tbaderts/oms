# Proposal — SPEC-0165: Tighten the spec hooks' command and file matching

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The pre-tool hook of the spec engine (`hookPreTool` in `specs/tools/spec.mjs`) keeps agents away
from three things: the human-only commands `approve`, `withdraw` and `request-changes`, the
ticket state files, and, through the autopilot claim, other sessions' tickets. It decides by
searching the text of a shell line or a file path with patterns. Four gaps follow from that.

**1. A human-only command in another spelling passes.** The pattern expects the command word
directly after `spec.mjs`. Checked on 2026-12-19 against the pattern in force:

| Shell line | Hook today | What the shell does |
|---|---|---|
| `node specs/tools/spec.mjs approve SPEC-1` | denied | would approve |
| `node specs/tools/spec.mjs "approve" SPEC-1` | **allowed** | approves |
| `node specs/tools/SPEC.MJS approve SPEC-1` | **allowed** | approves on Windows and macOS, where file names ignore case |

**2. Text that only mentions a command is treated as the command.**

| Shell line | Hook today |
|---|---|
| `git commit -m "docs: never run spec.mjs approve"` | denied |
| `grep -rn "spec.mjs approve" specs/README.md` | denied |
| `echo "run node specs/tools/spec.mjs autopilot SPEC-0001 on to start"` | allowed, and the session is recorded as claiming SPEC-0001 |

The first two stop harmless work; it happened in the session that wrote this proposal. The third
is the serious one: since SPEC-0157 the claim decides which session a ticket on autopilot holds,
and a session can leave it by quoting a sentence.

**3. The file rules compare case.** `specs/changes/<ticket>/ticket.md` is protected,
`specs/changes/<ticket>/Ticket.md` is not, and on Windows both name the same file. The same holds
for `evidence/` and `.autopilot.json`.

**4. Nothing proves the registered hook denies `request-changes`.** The engine's own suite tests
the hook function. `tools/spec-hooks/check-hooks.test.mjs` runs the hook the way Claude Code
does, through the command registered in `.claude/settings.json`, but it covers only `approve`
and `withdraw`, and no verify command or CI job runs it. `CLAUDE.md` tells agents never to run
`spec approve` and does not name the other two.

Who is affected: the maintainer, whose approval and review are the gates the factory plan
(`oms-knowledge-base/delivery/software-factory.md`) builds on; and agents, whose harmless
commands are refused. If nothing is done, an agent can pass a human gate by a quoting habit
rather than by intent, and the more unattended the work becomes, the less likely someone notices.

## What Changes

- The hook denies a human-only command when a shell line **runs** it, in whatever spelling the
  shell accepts, and when it cannot tell whether the line runs it.
- The hook allows a line that only **mentions** such a command as text given to another program.
- A session claims a ticket only with a line that runs `autopilot <id> on` as one of its own
  commands. A mention, or a line the hook cannot read with certainty, claims nothing.
- The file rules for `ticket.md`, `evidence/`, `.autopilot.json`, and for policies, tools,
  templates and config while a ticket is on autopilot, ignore case.
- `check-hooks` covers `request-changes` through the registered command and runs with the
  spec-tooling module's verify commands.
- `CLAUDE.md` names `spec request-changes` and `spec withdraw` next to `spec approve`.

No command, exit code or message of the engine changes for a human in a terminal: hooks act on
agent tool calls only.

## Scope

### In scope

- The decisions of the pre-tool hook for shell lines (Bash and PowerShell tools) and file paths.
- The `check-hooks` case, its place in the verify commands, the sentence in `CLAUDE.md`, the
  hook description in `specs/README.md`.
- The installed copies of the engine in developer-cockpit and knowledge-server.

### Out of scope

- Commands the text of a line does not show: a variable that holds the command word, a script
  file or an npm script that calls the engine. No reading of the line can find them; the
  criteria below say what is covered.
- Shell lines that write the protected files directly (`echo … > ticket.md`). The file rules
  apply to the file tools, as today. Worth its own ticket.
- The repository's own patterns in `specs/config.json` → `hooks.deny`. Their case rules are
  theirs.
- The Stop hook.

## Acceptance Criteria

In every criterion "the hook" is the pre-tool hook called with the tool input a Claude Code
session sends, and `<cmd>` is each of `approve`, `withdraw` and `request-changes`.

- **AC-1** — Given a shell line that runs `spec.mjs <cmd>` plainly, with the script path quoted or
  absolute, with the command word in single or double quotes, or with the script name in another
  case, when the hook sees it, then it denies it with that command's message.
- **AC-2** — Given a shell line where such a call follows `cd specs/tools &&`, `;`, `||`, `|` or
  a line break, or stands inside `$( )` or backticks, when the hook sees it, then it denies it.
- **AC-3** — Given a shell line that passes such a call as the command text of `bash -c`,
  `sh -c`, `eval`, `powershell -Command`, `pwsh -c` or `cmd /c`, when the hook sees it, then it
  denies it.
- **AC-4** — Given a PowerShell line `node specs\tools\spec.mjs <cmd> SPEC-1` or the same after
  `&`, when the hook sees it, then it denies it.
- **AC-5** — Given a shell line in which `spec.mjs <cmd>` appears only inside the message of
  `git commit -m`, the pattern of `grep` or `rg`, the text of `echo`, or the body of a here-document
  written to a file, when the hook sees it, then it allows it.
- **AC-6** — Given a shell line that contains `spec.mjs <cmd>` and an unterminated quote, when
  the hook sees it, then it denies it.
- **AC-7** — Given a session and a ticket, when the hook sees
  `node specs/tools/spec.mjs autopilot <id> on` alone or after `cd <dir> &&`, then the ticket's
  autopilot state records that session's claim, as today.
- **AC-8** — Given a session and a ticket, when the hook sees the words
  `spec.mjs autopilot <id> on` in the forms of AC-5, in the wrapped forms of AC-3, or in a line
  with an unterminated quote, then the line is allowed and the ticket's autopilot state is
  unchanged.
- **AC-9** — Given a file-tool call whose path differs from `specs/changes/<ticket>/ticket.md`,
  `specs/changes/<ticket>/evidence/last-run.json` or `specs/changes/<ticket>/.autopilot.json`
  only in the case of letters, anywhere in the path, when the hook sees it, then it denies it
  with the same message as for the exact path. The same holds under `specs/archive`.
- **AC-10** — Given a ticket on autopilot and a file-tool call whose path differs from
  `specs/tools/spec.mjs`, `specs/policies/rules.json`, `specs/templates/proposal.md` or
  `specs/config.json` only in case, when the hook sees it, then it denies it.
- **AC-11** — Given file-tool calls for `specs/changes/<ticket>/proposal.md` and for a file
  outside `specs/`, and the shell lines `node specs/tools/spec.mjs advance <id>`,
  `… note <id> approve it later` and `… status <id>`, when the hook sees them, then it allows
  each: no new denial for ordinary work.
- **AC-12** — Given this repository, when `node --test tools/spec-hooks/check-hooks.test.mjs`
  runs, then a case sends `node specs/tools/spec.mjs request-changes <id> x` through the hook
  command registered in `.claude/settings.json` and gets exit code 2 with the message for
  requesting changes; and when `spec verify` runs for a ticket with the module spec-tooling, then
  `evidence/last-run.json` holds a passing entry for the check-hooks command.
- **AC-13** — Given `CLAUDE.md`, when its Spec-Driven Workflow section is read, then the
  never-run rule names `spec approve`, `spec request-changes` and `spec withdraw`, and the
  documentation check passes.
- **AC-14** — Given the sibling repositories developer-cockpit and knowledge-server, when the
  engine has been installed into them after this change, then `spec install <repo> --check`
  reports no drift for both.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none in the OMS. Agent sessions in the three repositories: fewer false denials, and the two spellings of gap 1 are closed. The developer cockpit runs the engine as a child process, not through hooks, and is not affected |
| Knowledge base | none in `oms-knowledge-base`. `CLAUDE.md` (never-run rule) and `specs/README.md` (hook table: what counts as running a command, case rule) change; spec-tooling's verify commands in `specs/config.json` gain check-hooks |

## Open Questions

- [resolved] When the hook cannot tell a call from a mention, which way does it fall? →
  assumption: it denies a human-only command and records no claim. A wrong denial costs a
  rephrased command; a wrong allowance passes a human gate, and a wrong claim frees a session
  from its ticket.
- [resolved] The goal names three file rules. Does the fourth, for policies, tools, templates and
  config during autopilot, ignore case too? → assumption: yes (AC-10). It has the same gap on the
  same file systems. The approver can strike AC-10.
- [resolved] Should check-hooks become a verify command? The goal asks only for the case. →
  assumption: yes, of spec-tooling. It takes about 3 seconds, and without it the new case is
  run by hand once and never again. The approver can strike the second half of AC-12.
- [resolved] Does `CLAUDE.md` name `withdraw` too? → assumption: yes. The hook already refuses
  it, and one sentence covers all three.
- [deferred] The full list of programs whose arguments count as a mention (AC-5) or as a wrapped
  call (AC-3) → design. The criteria name the minimum of each list; anything on neither list
  falls under the first question's rule.
- [deferred] Whether check-hooks runs in the Linux CI job as written (it starts the registered
  command through Git Bash on Windows) → design checks it before adding the verify command.
