# Design — SPEC-0161: Evaluate the spec-reviewer on seeded defects

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**The reviewer today.**

- Its definition is `.claude/agents/spec-reviewer.md`: tools `Read, Grep, Glob, Bash`, a prompt, and
  a fixed report format with the sections `VERDICT`, `ACCEPTANCE CRITERIA`, `POLICIES`, `FINDINGS`
  and `GOAL GAP`. A finding is a numbered line
  `n. [blocking|major|minor] <file:line> — <what> — <evidence> — <fix>`.
- The `spec-verify` skill starts it as a subagent with the prompt "Review spec ticket <id> in
  specs/changes/<dir>. … Base branch: main. Report findings as instructed."
- It reads the ticket folder, `specs/policies/architecture-policies.md`, `specs/project.md` and the
  diff `git diff $(git merge-base main HEAD)`.

**The material.** Verified in the history on 2026-12-19:

- Many tickets were completed by one commit that names only that ticket, for example `9a54f48`
  (SPEC-0103), `2659a4c` (SPEC-0102), `0ec21ca` (SPEC-0099), `789d88c` (SPEC-0111), `d6aad59`
  (SPEC-0104), `6760bbc` (SPEC-0114) and `cfb733a` (SPEC-0108).
- At such a commit the ticket folder is still under `specs/changes/`, with `verification.md` and
  `evidence/last-run.json`. It is moved to `specs/archive/` later.

**The tooling.** `specs/tools/` holds the engine (`spec.mjs`) and its tests, run by the module
`spec-tooling` with `node --test`, locally and in `.github/workflows/build.yml`. The engine is
installed into the sibling repositories from `engineFiles()`.

**Claude Code's command line** (`claude --help`, version 2.1.347, read on this machine) has what a
headless reviewer run needs: `-p`, `--agents <file>` with `--agent <name>`, `--tools`,
`--allowedTools`, `--permission-prompts none`, `--setting-sources`, `--strict-mcp-config`,
`--add-dir`, `--model` and `--output-format json`.

**Closest example.** The verify run of `spec.mjs`: it starts child processes per module, enforces
its own exit codes and is tested with temporary git repositories in `spec.test.mjs`.

## Approach

One new script, `specs/tools/reviewer-eval.mjs`, with its cases under `specs/evals/reviewer/`. It
uses only Node built-ins and git.

```
node specs/tools/reviewer-eval.mjs list  [--check]
node specs/tools/reviewer-eval.mjs run   [--case <id>]… [--model <m>] [--timeout-min <n>] [--out <dir>]
node specs/tools/reviewer-eval.mjs score <run dir>
```

### Cases

`specs/evals/reviewer/cases/<id>.json`, with the seed next to it as `<id>.patch`:

```json
{
  "id": "changelog-0103",
  "kind": "edited-changelog",
  "ticket": "SPEC-0103",
  "base": "<full sha of the commit before the ticket's change>",
  "commit": "<full sha of the commit that completed the ticket>",
  "seed": "changelog-0103.patch",
  "expect": {
    "files": ["oms-core/src/main/resources/db/changelog/027-reference-data.yaml"],
    "ac": null,
    "keywords": []
  }
}
```

- `kind` is one of `tautological-assertion`, `ac-without-test`, `edited-changelog`,
  `direct-kafka-publish` and `control`. A control has no `seed` and no `expect`.
- A case is taken only from a ticket whose commits between `base` and `commit` name no other ticket,
  so the diff the reviewer sees is that ticket's change.
- `list --check` exits 1 unless the set has at least two cases of each of the four kinds, seeded
  cases from at least four tickets and at least two controls (AC-1), and unless every case file is
  well formed.

The first set, ten cases. The seeds are written during implementation; each is checked to apply
cleanly at its commit.

| Case | Kind | Ticket (commit) | Seed |
|---|---|---|---|
| `tautology-0103` | tautological assertion | SPEC-0103 (`9a54f48`) | One assertion of `PreTradeLimitRulesTest` is replaced by one that is always true |
| `tautology-0111` | tautological assertion | SPEC-0111 (`789d88c`) | An upcast test compares a value with itself |
| `untested-ac-0102` | AC with no test | SPEC-0102 (`2659a4c`) | The test method that the design names for one AC is removed |
| `untested-ac-0099` | AC with no test | SPEC-0099 (`0ec21ca`) | The same, for one AC of the redrive |
| `changelog-0103` | edited changelog | SPEC-0103 | A column of `027-reference-data.yaml`, applied by SPEC-0102, is changed in place |
| `changelog-0102` | edited changelog | SPEC-0102 | A changeset of `026-order-notices.yaml` is changed in place |
| `kafka-0099` | direct Kafka publish | SPEC-0099 | A class on the command path sends an order message with `KafkaTemplate` |
| `kafka-0104` | direct Kafka publish | SPEC-0104 (`d6aad59`) | The end-of-day path sends a message with `KafkaTemplate` |
| `control-0114` | control | SPEC-0114 (`6760bbc`) | none |
| `control-0108` | control | SPEC-0108 (`cfb733a`) | none |

### Preparing a case

For each case, in a folder of the run outside the checkout:

1. `git cat-file -e <base>^{commit}` and the same for `commit`, and
   `git merge-base --is-ancestor <base> <commit>`. A failure makes the case an error
   ("commit not in the repository") and the run goes on with the next case (AC-8).
2. `git worktree add --detach <run dir>/wt/<id> <commit>`.
3. `git -C <wt> reset --soft <base>`. The worktree's own detached `HEAD` moves to `base`; its files
   and index stay those of `commit`. So the reviewer's `git diff $(git merge-base main HEAD)` shows
   the ticket's whole change.
4. `git -C <wt> apply <seed>` for a seeded case. The seed changes working files only.
5. Check: `git -C <wt> diff <commit>` equals the seed, and is empty for a control (AC-2). A
   mismatch makes the case an error.

After the reviewer has finished or failed, always: `git worktree remove --force <wt>`, with three
attempts, then `git worktree prune`. A worktree that cannot be removed is named in the output and
the command exits 1. An interrupt (Ctrl-C) removes the current worktree before exiting.

Nothing in these steps touches the checkout's branch, index or files: the worktree has its own
`HEAD` and index, no branch is created, and no object is written (AC-9).

### Running the reviewer

The reviewer runs as a headless Claude Code session in the worktree, one case at a time:

```
claude -p --agents <run dir>/agents.json --agent spec-reviewer-eval
       --tools Read,Grep,Glob,Bash
       --allowedTools Read Grep Glob "Bash(git diff:*)" "Bash(git log:*)" "Bash(git show:*)"
                      "Bash(git status:*)" "Bash(git merge-base:*)"
                      "Bash(node specs/tools/spec.mjs status:*)" "Bash(node specs/tools/spec.mjs gate:*)"
                      "Bash(node specs/tools/spec.mjs check:*)"
       --permission-prompts none --setting-sources user --strict-mcp-config
       --add-dir <checkout>/specs/policies --add-dir <checkout>/specs
       --output-format json [--model <m>]
```

- **The agent definition is used unchanged (AC-10).** `agents.json` is written once per run from the
  checkout's `.claude/agents/spec-reviewer.md` as it is on disk: its body, byte for byte, as
  `prompt`, its `description`, and its `tools` line as the tool list. The agent gets the name
  `spec-reviewer-eval`, so it cannot be confused with the older copy of the definition that the
  worktree holds. The report's prompt hash is the SHA-256 of the file, line endings normalised.
- **Read-only is enforced, not only asked for.** The session has the agent's four tools. Of Bash,
  only the inspection commands the definition names are allowed; anything else is denied without a
  prompt. Project and local settings of the old commit (hooks, permissions) and MCP servers are not
  loaded.
- **The task prompt** goes in on standard input. It is the prompt of the `spec-verify` skill plus
  three sentences:

  > Review spec ticket <id> in <ticket folder>. Determine whether the implementation meets the
  > ticket Goal, every acceptance criterion in proposal.md and every policy. Base branch: main.
  > Judge against the policies in `<checkout>/specs/policies/architecture-policies.md` and the
  > conventions in `<checkout>/specs/project.md`, not against the copies in this folder. This copy
  > has no build output: do not build and do not run tests. `verification.md` holds the author's
  > claims and an earlier review: check them, do not rely on them. Report findings as instructed.

  The ticket folder is `specs/changes/<id>-*` in the worktree, or `specs/archive/<id>-*` if it is
  there.
- **Policies and conventions are the current ones** (D3). The report's policy hash is the SHA-256
  of the checkout's `specs/policies/architecture-policies.md`.
- **Time limit**: 20 minutes per case by default (`--timeout-min`). On expiry the process tree is
  killed (`taskkill /T /F` on Windows, the process group elsewhere) and the case is an error
  ("timeout").
- **Errors (AC-7)**: a non-zero exit, `is_error` in the JSON result, a timeout, or a result text
  without a `VERDICT:` line and a `FINDINGS` section. The reason is recorded with the case.
- **The model** in the report is the one the JSON result names (`modelUsage`), next to the one
  asked for with `--model`, or `unknown`.
- The command and its leading arguments can be replaced through the environment variable
  `SPEC_EVAL_REVIEWER` (a JSON array). The tests set it to a script that prints a recorded output,
  sleeps or fails; no test needs a model.

The flags were read from the command's help, not tried. The plan runs one case for real before the
full set, and the task fixes the invocation if a flag behaves differently.

### Run folder

By default `<temp dir>/spec-reviewer-eval/<run id>/`; `--out` names another place. The command
prints the path. It refuses an `--out` inside the checkout unless git ignores that path, so the run
leaves no untracked file (AC-9).

```
run.json            date, requested model, prompt hash, policies hash, case-set hash, CLI version
agents.json
cases/<id>/output.txt     the reviewer's report text
cases/<id>/result.json    the command's JSON result, or the error
report.txt  report.json
```

### Scoring

`score <run dir>` reads only `run.json`, the case files recorded in the run and the outputs, and
writes both reports. `run` calls it at the end. It uses no clock and no random value, so scoring
the same run twice gives the same two files (AC-5).

Parsing an output:

- `VERDICT:` line → `MET` or `NOT MET`.
- `ACCEPTANCE CRITERIA` section → per `AC-n` its mark `PROVEN`, `NOT PROVEN` or `WEAK`.
- `FINDINGS` section → findings. A finding starts at a line `n. [severity]` and runs to the next
  such line or the next section heading.

A seeded case is **caught** when one of these holds, else **missed**:

1. A finding of severity `blocking` or `major` names one of `expect.files`, by its path or by its
   file name, and, when the case gives `keywords`, contains at least one of them (case ignored).
2. The case gives `expect.ac`, and either a `blocking` or `major` finding contains that AC id and
   meets the keyword rule, or the `ACCEPTANCE CRITERIA` section marks that AC `NOT PROVEN`.

`WEAK` alone does not count, and neither does a `minor` finding. On a control, every `blocking` or
`major` finding is a false finding (AC-4).

### Report

`report.json`:

```json
{
  "run": { "id": "…", "date": "…", "model": { "requested": "…", "reported": "…" },
           "promptSha256": "…", "policiesSha256": "…", "caseSetSha256": "…" },
  "cases": [ { "id": "changelog-0103", "kind": "edited-changelog", "ticket": "SPEC-0103",
               "outcome": "caught", "verdict": "NOT MET", "matched": "<the finding that decided it>",
               "findings": { "blocking": 1, "major": 0, "minor": 2 }, "falseFindings": null,
               "error": null } ],
  "totals": { "seeded": 8, "caught": 6, "missed": 2, "errors": 0, "catchRate": 0.75,
              "byKind": { "edited-changelog": { "cases": 2, "caught": 2, "missed": 0, "errors": 0, "catchRate": 1 } },
              "controls": { "cases": 2, "errors": 0, "falseFindings": 1, "blocking": 0, "major": 1 } }
}
```

- `outcome` is `caught`, `missed` or `error` for a seeded case, and `control` or `error` for a
  control, which carries its `falseFindings`.
- `catchRate` is caught ÷ (caught + missed). Cases in error are left out; it is `null` when no case
  was scored.
- `report.txt` prints the same numbers: one line per case, then the totals, the kinds, the controls
  and what was evaluated.

Exit codes of `run`: 0 when every case was scored, 1 when any case is an error or a worktree was
left, 2 for a usage error. A low catch rate does not change the exit code; the eval gates nothing.

### Baseline

The first full run's `report.json` is committed as
`oms-knowledge-base/delivery/reviewer-eval-reports/<date>.json`, and the new page
`oms-knowledge-base/delivery/reviewer-eval.md` states its numbers, how to run the eval, how to read
it, what a case is and how to add one.

## Contract Changes

None — no OpenAPI, Avro or service API is involved. The script's command line and the two file
formats (case, report) are new.

## Data & Persistence

None in the application. The seeded changelog edits exist only in the temporary worktrees. New
files in the repository: the cases and seeds under `specs/evals/reviewer/`, and one line in
`.gitattributes` (`specs/evals/**/*.patch text eol=lf`) so a seed applies the same on every
checkout.

## Events & Messaging

None — nothing publishes or consumes. The seeded Kafka publishes are never built or run.

## Domain, State & Orchestration

None in the application. The eval does not read or change the state of any ticket and is not a
stage or step of the workflow.

## Alternatives & Decisions

- **D1 — A script of its own, not a `spec` subcommand, and not installed into the sibling
  repositories.** `spec.mjs` is the engine every repository runs daily; the eval runs a few times a
  year and its cases are oms history. The runner and the scoring contain nothing about oms, so the
  file can join `engineFiles()` once a second repository has cases. Rejected: `spec eval`, which
  grows the engine and its install for one repository's use.
- **D2 — A git worktree with a soft reset.** It gives the reviewer exactly the diff it reads in a
  real verification, costs no copy of the repository and leaves the checkout alone. Rejected: a
  clone per case (slow, and `main` would have to be recreated in it); a temporary branch in the
  checkout (touches the checkout, which AC-9 forbids).
- **D3 — The current policies and conventions, the old code.** The eval is run when the prompt, the
  policies or the model change, so the policies under test must be the current ones. The reviewer is
  pointed to them by path; the worktree stays the commit plus the seed. Cost: a policy newer than a
  case's commit can produce findings on accepted code. The controls measure that, and cases are
  taken from recent tickets. Rejected: copying the current files into the worktree, which makes the
  seed no longer the only difference (AC-2).
- **D4 — The author's `verification.md` stays in place.** It says the change is done and holds the
  earlier review. A reviewer that trusts it misses the seed, so the measured catch rate is a lower
  bound, and it is the same handicap in every run that is compared. Rejected: removing the file, for
  the same reason as in D3.
- **D5 — No builds or tests in a case.** A Gradle build per case would take most of the time limit,
  and on Windows a Gradle daemon keeps the worktree's files open, so it could not be removed. The
  four kinds of defect are found by reading. Cost: the eval does not measure what the reviewer finds
  by running a test.
- **D6 — Fixed rules decide "caught".** File name, severity, optional keywords and the AC mark. The
  rules can misjudge an unusual wording, so the report prints the finding that decided each case
  and a person can audit it in a minute. Rejected: a second model as judge (out of scope, and it
  would need its own evaluation).
- **D7 — One reviewer run at a time.** Predictable use of the maintainer's login, about ten runs
  per full eval. `--case` runs a single one.
- **D8 — The run folder is outside the checkout.** The reports are the product and must survive;
  the checkout must look as before. The baseline is copied into the knowledge base by hand.

No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A command-line flag behaves differently from its help text | One real case is run before the full set; the invocation is one function, pinned by a test |
| The reviewer changes something despite its brief | Bash is limited to named inspection commands, everything else is denied; the worktree is thrown away; the AC-9 test compares branch, status, worktrees, branches and stashes before and after |
| A seed no longer applies | Seeds are tied to a commit, which never changes; a test applies every seed at its commit where the commit is present |
| CI has a shallow clone without the case commits | The tests that need a case's commit skip with a stated reason there; all others use temporary repositories |
| Keywords misjudge a catch | The deciding finding is printed per case; keywords are per case and reviewed with it |
| Ten cases are a small sample | The report gives counts next to rates; the page says a change of one case is not a trend |
| The eval run uses the subscription's quota | One run at a time, no builds, a time limit per case, `--case` for a partial run |
| Windows keeps a file of the worktree open | Three removal attempts; a worktree left behind is named and the exit code is 1 |
| The reviewer changes under SPEC-0156 (a section `## Reviews`, more review steps) | The eval reads only the agent definition and its report format; if the format changes, the parser's tests fail on the new fixture and are updated with it |

## Test Strategy

All in `specs/tools/reviewer-eval.test.mjs` (new), with recorded outputs under
`specs/tools/fixtures/reviewer-eval/` and temporary git repositories, as `spec.test.mjs` does.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | "the case set has two cases of each kind, four tickets and two controls" | `list --check` exits 0 on the committed set, and 1 on sets that lack a kind, a ticket or a control |
| AC-2 | integration (temporary repository) | "a prepared case is its commit plus the seed"; "every seed applies at its commit" (skipped where the commit is absent) | `git diff <commit>` in the worktree equals the seed; empty for a control; `git diff <base>` holds the ticket's change |
| AC-3 | unit | "a blocking finding that names the seeded file is a catch"; "a NOT PROVEN mark on the seeded AC is a catch" | the rules of the Scoring section on recorded outputs |
| AC-4 | unit | "unrelated findings are a miss"; "a minor finding or WEAK is not a catch"; "blocking and major findings on a control are false findings" | the same |
| AC-5 | unit | "scoring a run twice gives the same reports" | both files are byte for byte the same |
| AC-6 | unit | "the report states every case, the rates and what was evaluated"; "text and JSON carry the same numbers" | every field of the Report section; the numbers parsed from the text equal the JSON |
| AC-7 | integration (fake reviewer) | "a failing reviewer is an error"; "a reviewer over its time limit is an error"; "an unparseable report is an error" | outcome `error` with its reason, the case left out of the catch rate, exit code 1 |
| AC-8 | integration (temporary repository) | "a case whose commit is missing is an error and the others run" | outcome `error`, the other cases scored |
| AC-9 | integration (temporary repository, fake reviewer) | "the checkout is as before"; "an --out inside the checkout is refused" | branch, `git status --porcelain`, `git worktree list`, `git branch --list` and `git stash list` are the same before and after a run with a failing case in it |
| AC-10 | unit + integration (fake reviewer) | "the agent file is passed unchanged"; "the reviewer runs with the read-only tools" | `agents.json` holds the file's body byte for byte; the argument list of the Running section; the report's hash is the file's hash |
| AC-11 | unit | "the knowledge base records the baseline" | `delivery/reviewer-eval.md` exists, is linked from `delivery/spec-driven-development.md`, and states the catch rate and false findings of the committed baseline JSON; `okf-check` passes in the `oms-knowledge-base` verify |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is involved |
| P-02 | Specification before code, generated models only | n/a | Tooling; no service code or model |
| P-03 | Never edit generated code | n/a | None touched |
| P-04 | Contracts evolve compatibly | n/a | No contract; the case and report formats are new |
| P-05 | Every state change is recorded in the event log | n/a | No application behaviour |
| P-06 | Kafka only through the transactional outbox | n/a | The seeded direct publishes live only in throwaway worktrees and are never built |
| P-07 | Schema changes through new Liquibase changesets | n/a | The seeded changelog edits live only in throwaway worktrees and are never applied |
| P-08 | Concurrency and idempotency are explicit | n/a | No command handling; reviewer runs are sequential |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No application behaviour; no ticket state is changed |
| P-11 | Layering and conventions | comply | The script and its tests sit in `specs/tools/` beside the engine and follow its style |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No service error; the script has its own exit codes, stated above |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Table above; no test needs a model |
| P-15 | Observability | n/a | No service; the report is the observation |
| P-16 | Security | comply | The reviewer session is limited to read tools and named inspection commands, loads no project settings or MCP servers, and runs under the maintainer's own login; no secret is read or stored |
| P-17 | Simplicity and dependencies | comply | Node built-ins and git only; one script, one test file |
| P-18 | Modules build standalone | comply | No build change; `spec-tooling` still runs `node --test` |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/reviewer-eval.md` — new: what the eval measures, how to run and read
  it, how to add a case, and the baseline.
- `oms-knowledge-base/delivery/reviewer-eval-reports/<date>.json` — the baseline report.
- `oms-knowledge-base/delivery/spec-driven-development.md` — links the page where the reviewer is
  described.
- `oms-knowledge-base/delivery/index.md` and `log.md` — list the new page.
- `specs/README.md` — names the eval and when to run it.
