# Design — SPEC-0165: Tighten the spec hooks' command and file matching

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `hookPreTool` in `specs/tools/spec.mjs` gets the tool input as JSON. With a `command` it searches the text with two
  regular expressions: one for `spec.mjs approve|withdraw|request-changes` (exit 2 and a message), one for
  `spec.mjs autopilot <id> on` (writes the session's claim to the ticket's `.autopilot.json`). With a `file_path` it
  compares the path relative to the repository with patterns, case-sensitively.
- `.claude/settings.json` registers it for `Edit|Write|MultiEdit|NotebookEdit|Bash|PowerShell`. The input's `tool_name`
  says which shell reads the line.
- The CLI takes its command from the first argument only (`process.argv[2]`), so `spec.mjs --x approve` is no approval.
- `tools/spec-hooks/check-hooks.test.mjs` runs the registered command through bash. **It passes on Linux as it is**
  (checked on 2026-12-26: 7 tests, 3 seconds), so it can run in the CI job. This answers the proposal's open question.
- `specs/tools/spec.test.mjs` has a test that relies on today's gap: "a claim expires, so quoted command text cannot bind a
  session later" makes its claim with a quoted `grep`.
- The gap costs work: writing this design through a shell here-document was denied, because its text quotes the command.

**Closest example:** none for reading a shell line. The deny and claim code around it stays as it is.

## Approach

The two expressions are replaced by a small reader of shell lines, in `spec.mjs` (about 150 lines). It does not run or
expand anything.

### 1. Is there anything to look at?

The line is taken without quotes, backslashes, backticks and carets. Without `spec.mjs` in it, in any case, the hook
allows it at once. Nearly every line ends here.

### 2. Reading the line: `readShell(text, dialect)`

It returns the simple commands of the line, or says that the line is **unreadable**. `dialect` is `powershell` for the
PowerShell tool, else `bash`.

| | bash | powershell |
|---|---|---|
| Quotes | `'…'`, `"…"`, `$'…'` | `'…'` and `"…"` with doubled quotes inside, `@'…'@`, `@"…"@` |
| Escape | backslash | backtick; a backslash is a letter of the word |
| Comment | `#` at the start of a word | the same, and `<# … #>` |
| Commands end at | `;` `&` `&&` `\|` `\|\|` `\|&` line break `(` `)` `{` `}` | the same; a leading `&` is the call operator |
| Read as commands of their own | `$( )`, backticks, `<( )`, `>( )`, also inside `"…"` and unquoted here-documents | `$( )`, also inside `"…"` and `@"…"@` |
| Here-documents | `<<X`, `<<-X`, quoted or not; `<<<` is a word | none |

Each simple command has its words (text without quotes, and whether a `$` expansion is in it), its here-document texts,
the commands after it in the same pipeline, and whether it stands at the top level of the line. Redirections and the
keywords `if then elif else while until do time ! {` are not words of the command. Leading assignments are kept apart.

A quote, here-document or bracket that does not end makes the line unreadable, and so does nesting deeper than 8.

### 3. Does it run a human-only command?

`H` is `approve`, `withdraw` or `request-changes`. A text **names** one when it holds `spec.mjs` in any case and an `H`
after it. For each simple command, the first rule that fits decides:

| # | The command | Decision |
|---|---|---|
| 1 | Its program is a **shell** with text to run: `bash sh zsh dash ksh` with `-c` (also joined, `-lc`); `eval`; `powershell pwsh` with `-Command` or `-c`; `cmd` with `/c` or `/k`; `iex`, `Invoke-Expression` | Read that text as a line of its own, by these rules |
| 2 | A shell of rule 1 without such text, with a here-document | Read the here-document as a line of its own |
| 3 | Its program only takes **text**: `echo printf grep egrep fgrep rg cat tee Write-Output Write-Host Select-String`; `git` with `commit tag notes log grep show diff`; `gh` with `pr issue release` | Allow, unless a later command of the pipeline is a shell of rule 1, `xargs`, `source` or `.`, and the text names one: deny |
| 4 | One of its words is a path to the CLI (its last part is `spec.mjs` in any case); the **first** such word counts | The next word is the CLI's command. `H`: deny. Another fixed word: allow, what follows is its text. A word with an expansion: deny if the whole line names one, else allow |
| 5 | Any other command | Deny if one of its words or here-documents names one; else allow |

A leading assignment whose value names one is denied, as in rule 5. An unreadable line is denied when it names one
(AC-6).

The program is the first word, by its last path part, without `.exe` and in any case. The denial message is the one of
the `H` found, as today.

What this does to the lines of the proposal:

| Line | Rule | Result |
|---|---|---|
| `node specs/tools/spec.mjs "approve" SPEC-1`, `… SPEC.MJS approve …` | 4 | denied |
| `cd specs/tools && node ./spec.mjs approve 1` | 4 | denied |
| `git commit -m "$(cat <<'EOF' … never run spec.mjs approve … EOF)"` | 3, 3 | allowed |
| `bash -c "node specs/tools/spec.mjs approve 1"` | 1, then 4 | denied |
| `bash -c "grep 'spec.mjs approve' README.md"` | 1, then 3 | allowed |
| `echo "node specs/tools/spec.mjs approve 1" \| bash` | 3 | denied |
| `node specs/tools/spec.mjs note 1 "never run spec.mjs approve"` | 4 | allowed |
| `python3 - <<'EOF' … spec.mjs approve … EOF`, `ssh host "… spec.mjs approve 1"` | 5 | denied: the hook cannot tell |

### 4. Does it claim a ticket?

Only when the line is readable, and only for a simple command at the top level whose first word is the CLI's path, or is
`node` with the CLI's path as its first word that is no option. The words after the CLI must be `autopilot`, the id and `on`,
without an expansion. Such a command claims as today, also after `cd <dir> &&`. A denied line is refused before any claim
is written, as today.

### 5. File paths

The four process rules (`ticket.md`, `evidence/`, `.autopilot.json`; policies, tools, templates and config on autopilot)
get the `i` flag. A path that lies outside the repository only by its case (on macOS) is taken as inside for these four
rules; on Windows `path.relative` does that already. The repository's own `hooks.deny` rules see the path as today.

### 6. check-hooks

- A case for `request-changes` next to those for `approve` and `withdraw`.
- `specs/config.json`: spec-tooling's `verify` gets the second command
  `node --test ../../tools/spec-hooks/check-hooks.test.mjs`, and its `inputs` get `tools/spec-hooks` and
  `.claude/settings.json`, which that test reads. The pinned list in `spec.test.mjs` follows.
- `.github/workflows/build.yml`: the spec-tooling job runs it too.

### 7. CLAUDE.md

"Never run `spec approve`; approvals are for humans." becomes "Never run `spec approve`, `spec request-changes` or
`spec withdraw`; they are for humans."

## Contract Changes

None — no OpenAPI, Avro or service API is involved.

## Data & Persistence

None — `.autopilot.json` keeps its format.

## Events & Messaging

None — nothing publishes or consumes.

## Domain, State & Orchestration

No ticket stage or gate changes. The hook's answers keep their form: exit 0 without output, or exit 2 with the message of
the command or file rule.

## Alternatives & Decisions

- **D1 — Read the line, do not extend the expressions.** Whether `spec.mjs approve` is run or only mentioned depends on
  quotes, here-documents and the program before it, which an expression cannot follow. Rejected: a shell parser from npm
  (the engine has no dependencies and is one file that `install` copies), and asking `bash -n` (it checks syntax, gives
  no words, and is absent on some Windows machines).
- **D2 — Unknown means deny, for lines that name a human-only command.** Rule 5. It keeps denying some harmless lines, for
  example a Python script in a here-document whose text quotes the command. They are denied today as well; the way out is
  the file tools, or `git commit -F <file>`. The list of rule 3 is short on purpose and one constant.
- **D3 — `sed`, `awk`, `find` and `ssh` are not in the list of rule 3.** They can run commands from their arguments.
- **D4 — A claim needs the plain form.** A wrapped `autopilot <id> on` still switches autopilot on, but without an owner, and
  `spec status` shows `no session bound`. That is the documented behaviour for lines the hook cannot read.
- **D5 — The test of SPEC-0157 that claims with a quoted `grep` changes.** That claim is the gap this ticket closes. The
  test keeps its subject, the expiry, with a claim from a real command that never ran. A new test states that the `grep`
  claims nothing.
- **D6 — check-hooks becomes a verify command and a CI step** (build change). It takes 3 seconds and is the only test that
  goes through the registered command.
- **D7 — The hook stays a guardrail.** A script file, an npm script, or a variable that holds the word is not found, as the
  proposal says. The README keeps its sentence that the hooks are no security boundary.

No dependency.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The reader misreads a line and lets a human-only command pass | Rule 5 and the unreadable case deny by default. Table tests run every wrapper with every command and quoting. The acceptance review is asked to look for a line that passes |
| It refuses ordinary work | Lines without `spec.mjs` are never read. The test of AC-11 holds the everyday lines, among them the commit form with `$(cat <<'EOF' …)` that agents use |
| It throws on odd input and blocks every shell call, or lets it pass | An error inside the reader counts as unreadable |
| It is slow on a long here-document | One pass over the text. A test reads a line of 1 MB in under a second |
| bash and PowerShell differ in more than the table shows | Only what changes the words matters here. What the table lacks ends in rule 5 or in unreadable |
| A ticket on autopilot blocks this very change | Known since SPEC-0157: the ticket is implemented with autopilot off |

## Test Strategy

In `specs/tools/spec.test.mjs` through `spec hook pre-tool` with the JSON a session sends, unless named otherwise. The
tests of AC-1 to AC-6 are tables; each row runs for all three commands. To stay fast they call the exported decision
function, and one row of each table goes through the process. For that `spec.mjs` runs `main()` only when it is started as
a program, as `reviewer-eval.mjs` does.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + integration | "a human-only command is denied in every spelling" | quoted and absolute path, quoted word, script name in another case, `node` options: denied with that command's message |
| AC-2 | unit + integration | "a human-only command is found anywhere in a line" | after `cd … &&`, `;`, `\|\|`, `\|`, `&`, a line break; in `$( )`, backticks, `( )`, `{ }`, and inside `"…"` |
| AC-3 | unit + integration | "a human-only command is found in the text given to a shell" | the wrappers of rule 1, nested twice, a here-document to `bash`, and `echo … \| bash` |
| AC-4 | unit + integration | "a human-only command is denied in PowerShell" | backslash path, after `&`, `;`, in `$( )`; a doubled quote and a here-string do not hide it |
| AC-5 | unit + integration | "text that mentions a human-only command is allowed" | the four forms of the AC, and the commit message through `$(cat <<'EOF' …)`; denied when piped into a shell |
| AC-6 | unit + integration | "a line that cannot be read is denied when it names a human-only command" | open `'`, `"`, `$(` and here-document; the same lines without the command are allowed |
| AC-7 | integration | "a session claims with autopilot on as its own command" and the SPEC-0157 tests | alone, after `cd <dir> &&`, with a quoted id and path: the claim names the session |
| AC-8 | integration | "a mention or a wrapped autopilot on claims nothing" | the forms of AC-5, AC-3 and an open quote: exit 0 and `.autopilot.json` unchanged or absent |
| AC-9 | integration | "the ticket's own files are protected in any case" | the three files under `changes` and `archive`, case changed in each path part, relative and absolute: exit 2 with the exact path's message |
| AC-10 | integration | "policies, tools, templates and config are protected in any case on autopilot" | the four paths; allowed with autopilot off |
| AC-11 | unit + integration | "ordinary commands and edits are allowed" | the lines and files of the AC, and a list of everyday lines that contain `spec.mjs` |
| AC-12 | e2e (registered command) | `check-hooks.test.mjs` "pre-tool denies spec request-changes"; "this repository declares the inputs of spec-tooling …" (existing, extended) | exit 2 and the message; `last-run.json` of this ticket's verify holds the check-hooks command with exit code 0 |
| AC-13 | unit | "CLAUDE.md names every human-only command" | the section names the three; docs-check passes in the verify of `oms-knowledge-base` |
| AC-14 | integration (siblings, skipped where absent) | "developer-cockpit install is current …", "knowledge-server install is current …" (existing) | `install --check` exits 0 |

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
| P-11 | Layering and conventions | comply | Changes stay in `specs/tools/spec.mjs`, its tests and `tools/spec-hooks/`, in their style |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No service error; exit codes of the CLI are stated above |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the table; tests are written first |
| P-15 | Observability | n/a | No service |
| P-16 | Security | comply | The human approval gate is held against more spellings; it stays a guardrail, not a security boundary (D7) |
| P-17 | Simplicity and dependencies | comply | No dependency (D1). The verify command and CI step are decided in D6 |
| P-18 | Modules build standalone | comply | No module build changes |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `specs/README.md`, "Hooks": what counts as running a command and what as a mention, that a line the hook cannot read is
  denied when it names one, that file rules ignore case, and that check-hooks runs with spec-tooling's verify. Its copies in
  the siblings follow.
- `CLAUDE.md`: the never-run rule.
- `oms-knowledge-base/delivery/ci-cd.md`: the `node` job's row names check-hooks.
- `oms-knowledge-base/log.md`: one entry.
