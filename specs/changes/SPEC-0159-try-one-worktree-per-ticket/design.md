# Design — SPEC-0159: Try one worktree per ticket

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Today every ticket is worked in the one checkout `c:\data\workspace\oms` on `main`
(CLAUDE.md, Git Workflow; `git.branchPerTicket: false` in `specs/config.json`).

What the spec engine assumes, read in `specs/tools/spec.mjs`:

- **It works on the tree it is in.** `ROOT` is derived from the script's own location (line 14).
  A worktree has its own copy of the script and sees only its own `specs/changes`.
- **Evidence is a content hash of the ticket's module folders** (`fingerprint`, line 497), listed
  with `git ls-files -co`. It is independent of commits. A second worktree's files are not in it.
- **The policy check diffs against the local branch `main`** (`policyCheck`, line 730:
  `git merge-base main HEAD`). `spec check`, `spec verify` and `spec advance` take `--base`.
- **`spec new` numbers a ticket as the highest local id plus one** (line 800). Two worktrees that
  each create a ticket get the same id.
- **Hooks run the script of the session's project folder** (`$CLAUDE_PROJECT_DIR` in
  `.claude/settings.json`). The autopilot owner is kept in the ticket's git-ignored
  `.autopilot.json`, so it is local to a worktree.
- **The `spec-plan` skill creates a branch with `git switch -c`** in the current checkout when
  `git.branchPerTicket` is true and the session is on `main`.

What the repository and the machine give:

- `.claude/settings.json`, `.claude/settings.local.json`, `.mcp.json` and `.vscode/mcp.json` are
  tracked, so a worktree has them. `node_modules`, `build/` and `.gradle/` are ignored, so a
  worktree starts without them.
- `specs/tools/spec.test.mjs` checks the sibling checkouts `../developer-cockpit` and
  `../knowledge-server` (lines 322, 821, 1227). A worktree must sit next to the main checkout for
  those paths to resolve.
- `.github/workflows/build.yml` runs on pull requests; oms-core's integration tests run there only
  with the label `run-integration`. `.github/workflows/spec-gates.yml` runs `spec ci` on every
  pull request.
- Liquibase changelogs are numbered files (the highest is `029-instrument-listing.yaml`) included
  one per line from `db.changelog-master.yaml`.
- The machine has 32 GB of memory (Docker is given 15 GB, the compose stack uses about 7 GB),
  16 logical processors and 39 GB of free disk. An oms-core verify run takes about 16 minutes
  alone (966 s in the evidence of SPEC-0139).
- The GitHub CLI `gh` is not installed. git is 2.38, which has worktrees.

Closest example: the spikes SPEC-0101 and SPEC-0116, which ran a measured procedure and recorded
it in a dated assessment with a small check of the record. Read:
`oms-knowledge-base/delivery/spec-driven-development.md`, `specs/README.md` (Human gates and
autonomy; Which session a ticket holds) and CLAUDE.md (Git Workflow).

## Approach

The spike has three parts: a mechanism test, the pilot, and the report with its consequences.

### 1. Mechanism tests (no pilot needed)

A new test file `specs/tools/worktree.test.mjs` builds a throwaway repository with the engine and
two worktrees, as `spec.test.mjs` builds its throwaway repositories, and proves what the pilot
relies on:

- evidence written in one worktree stays fresh while files of the same module change in the other;
- after a rebase onto a `main` that changed another module the evidence is fresh, and after a
  rebase onto a `main` that changed the ticket's own module it is stale;
- `spec check --base origin/main` in a worktree sees only the ticket's change when the local
  `main` is behind `origin/main`, and the default base sees more (this records the hazard).

It is a new file, so it does not collide with SPEC-0155's edits to `spec.test.mjs`.

### 2. The pilot

Pilot tickets: SPEC-0142 and SPEC-0143 (both oms-core, both with a changelog) and SPEC-0151
(simulator). This ticket itself is the fourth: its own change lands the same way.

Preconditions, checked before the first worktree is created:

- each pilot ticket has an approved design and a passed plan gate, in the main checkout;
- the pilot tickets' documents are committed to `main` and pushed (the maintainer asks for that
  commit, as today);
- SPEC-0155 is committed, so that every worktree carries the same engine;
- the maintainer has installed and signed in the GitHub CLI
  (`winget install GitHub.cli`, `gh auth login`).

Procedure per ticket (`<n>` is the ticket number, `<slug>` the ticket folder's slug):

```bash
# create — in the main checkout
git fetch origin
git worktree add ../oms-<n> -b spec/spec-<n>-<slug> origin/main
npm ci --prefix ../oms-<n>/tools/okf-check
npm ci --prefix ../oms-<n>/tools/docs-check

# work — one Claude Code session started in ../oms-<n>
/spec-run SPEC-<n>                      # the ticket is at implement; autopilot binds to this session
git commit ...                          # on the ticket branch, without asking

# before the final verify
git fetch origin && git rebase origin/main
node specs/tools/spec.mjs verify SPEC-<n> --base origin/main
node specs/tools/spec.mjs advance SPEC-<n> --base origin/main     # → done
git commit ...                          # ticket documents and evidence/last-run.json included

# land
git push -u origin spec/spec-<n>-<slug>           # after a later rebase: --force-with-lease
gh pr create --base main --title "<type>(<module>): <summary> (SPEC-<n>)" --body-file <summary>
gh pr edit --add-label run-integration            # oms-core tickets only
# the maintainer reviews on GitHub and chooses "Squash and merge"

# clean up — after the merge, in the main checkout
git worktree remove ../oms-<n>
git branch -D spec/spec-<n>-<slug>
git pull --ff-only origin main
```

Rules of the pilot:

- One Claude Code session per worktree, started in the worktree's folder, so that the hooks and
  the autopilot owner are that worktree's.
- SPEC-0142 and SPEC-0143 are implemented and verified at the same time. SPEC-0151 runs next to
  them.
- New tickets, the follow-ups included, are created only in the main checkout.
- Agents never merge a pull request and never push to `main`.
- The second oms-core ticket to land rebases on the first. It renames its changelog file to the
  next free number, with its changeset ids and its line in `db.changelog-master.yaml`.

What is measured, and from where:

| Figure | Source |
|---|---|
| Duration of an oms-core verify run alone and with a second one running | `seconds` in each ticket's `evidence/last-run.json`, with the run's start times from the ticket logs |
| Tests that timed out | the verify logs and test reports of the concurrent runs |
| Disk space of one worktree after a full build | `du -sh ../oms-<n>` |
| Time to create a worktree until it can build | wall clock of the create block above |
| Cost of a rebase | whether `spec status` reports the evidence stale afterwards, and the minutes of the re-run |
| Rebase conflicts | the files git reports, per ticket |

What is observed and written down, without a number: what `spec list` and the developer cockpit
show in the main checkout while a ticket lives in a worktree; whether a session in a worktree has
the project's memory and MCP servers; anything that failed.

### 3. Report, recommendation and consequences

- The report is `oms-knowledge-base/delivery/worktree-pilot-2026-12.md`, a point-in-time
  assessment. It has these sections, which the check below reads:
  `Pilot tickets` (a table: ticket, module, branch, pull request, merged commit, verify seconds
  alone, verify seconds concurrent), `Ticket ids and spec list`, `Developer cockpit`,
  `Landing order and rebase`, `Liquibase changelog numbers`, `Shared files`,
  `Disk space and machine load`, `Other findings`, `Recommendation`, `Follow-ups`.
- `Recommendation` starts with `Adopt` or `Do not adopt`.
- `Follow-ups` lists every follow-up ticket by id. Expected candidates, to be confirmed by the
  pilot: an engine command that creates and removes a ticket's worktree and the matching skill
  text; `origin/main` as the base in a worktree; ticket ids and `spec list` across worktrees;
  counting a GitHub review as `spec approve`; integration tests on every oms-core pull request;
  the cockpit's view across worktrees (a `DC-` ticket in its repository).
- **On `Adopt`:** CLAUDE.md's Git Workflow section is replaced by the text in Domain, State &
  Orchestration below, and `delivery/spec-driven-development.md` and `specs/README.md` (the `git`
  settings) are brought in line.
- **On `Do not adopt`:** CLAUDE.md and `specs/config.json` stay as they are, and the report has a
  section `What blocked it`.
- A second new test file, `specs/tools/worktree-pilot.test.mjs` (OMS-only, like
  `ci-workflow.test.mjs`), checks the report and its consequences; see Test Strategy.

Mapping of the proposal's What Changes: the pilot → part 2; landing through pull requests → the
procedure's land block; the report and its seven points → part 3; the recommendation and the
adoption changes → part 3.

## Contract Changes

None — the spike changes no API or schema. The pilot tickets bring their own.

## Data & Persistence

None by this ticket. The pilot tickets SPEC-0142 and SPEC-0143 each add a Liquibase changelog; the
clash of their numbers is one of the things the pilot records (see Approach, rules of the pilot).
A changelog renamed on a ticket branch was never applied from `main`, so P-07 is not touched.

## Events & Messaging

None — no events, messages or topics are involved.

## Domain, State & Orchestration

None for the OMS domain. The process text that changes on adoption is the Git Workflow section of
CLAUDE.md. Its new content:

- **Branches.** One branch per ticket, `spec/<id>-<slug>`, in its own worktree `../oms-<n>` next
  to the main checkout. It is created from `origin/main` when the ticket reaches implement.
- **`main`.** It moves only by squash-merged pull requests, and by commits of ticket documents for
  the stages before implement (ticket, proposal, design, plan), which the maintainer asks for as
  today. Never force-push `main`.
- **Commits.** On a ticket branch, agents commit without asking, with Conventional Commit
  messages that name the ticket. On `main`, the rule stays: only when the maintainer asks.
- **Pull requests.** The agent opens one when the verify gate has passed, titled as the
  Conventional Commit of the ticket. The maintainer reviews on GitHub and squash-merges. Agents
  never merge. A ticket branch may be force-pushed with `--force-with-lease` after a rebase.
- **Rebase before the final verify**, and pass `--base origin/main` to `spec verify` and
  `spec advance` in a worktree.
- **New tickets** are created in the main checkout.
- **Clean-up** after the merge: remove the worktree, delete the branch, pull `main`.
- **`git.branchPerTicket` stays `false`**, and the section says why: the setting makes the
  `spec-plan` skill run `git switch -c` in the current checkout, which is the single-checkout form
  of branching. The worktree is created as described here until the follow-up ticket teaches the
  engine to do it.

## Alternatives & Decisions

- **D1 — Worktrees sit next to the main checkout, as `../oms-<n>`.** Alternative: a folder inside
  the repository, or one level deeper (`../oms-wt/<n>`). Rejected: inside the repository the
  watchers and `git ls-files -o` of the main checkout would see them; one level deeper,
  `../developer-cockpit` and `../knowledge-server` no longer resolve and the engine's sibling
  tests fail.
- **D2 — Squash merge.** Alternatives: a merge commit; rebase-merge. A merge commit is excluded by
  the proposal. Rebase-merge keeps every working commit of the agent on `main`; squash gives one
  commit per ticket named after it, which is what CLAUDE.md asks for today ("prefer one ticket per
  commit").
- **D3 — Paper stages stay in the main checkout and on `main`.** Alternative: the whole ticket in
  its worktree from `spec new` on, with the proposal and the design as pull requests. Rejected for
  the pilot: `spec approve` is a local command today, ticket ids are numbered per checkout, and
  the cockpit shows one checkout. That alternative is the follow-up "count a GitHub review as
  `spec approve`".
- **D4 — `--base origin/main` in worktrees.** Alternative: keep the local `main` current by
  pulling in the main checkout before every verify. Rejected: the main checkout is shared with
  other sessions and is often dirty, and a forgotten pull makes the policy check read other
  tickets' merged changes as this ticket's. The mechanism test records the hazard.
- **D5 — The GitHub CLI opens the pull requests.** Alternative: push and let the maintainer open
  the pull request from the link GitHub prints. Kept as the fallback if `gh` is not installed. The
  CLI is a tool on the maintainer's machine, not a dependency of any build (P-17): nothing in the
  repository calls it.
- **D6 — No helper script.** Alternative: a script that wraps the create and clean-up blocks.
  Rejected for the spike: the commands are few, and writing the script first would decide what the
  pilot is meant to find out. The follow-up engine command replaces them if the result is
  `Adopt`.
- **D7 — `git.branchPerTicket` stays `false` on adoption.** Alternative: set it to `true`.
  Rejected: with `true`, the `spec-plan` skill switches the main checkout to a ticket branch,
  which is exactly what the worktree workflow avoids. Changing the skill is an engine change and
  out of this ticket's scope. AC-8 asks that the setting match the workflow text; the text states
  the value and the reason.
- **D8 — This ticket lands through its own worktree and pull request**, as the fourth pilot item.
  Alternative: commit it on `main` as today. Rejected: its change replaces the Git Workflow, so it
  should be the first to follow it. Its implementation needs its autopilot switched off for the
  edits under `specs/tools`, as every spec-tooling ticket does.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Two concurrent oms-core verify runs overload the machine and tests time out | That is a finding, not a failure of the pilot: the run is repeated alone, both durations are recorded, and the report says whether SPEC-0158's queue is needed. The five test classes known to time out under load are named in the report if they do |
| The local `main` lags behind `origin/main`, so the policy check reads too much | D4: `--base origin/main`; the mechanism test shows both behaviours |
| A ticket id is taken twice | New tickets only in the main checkout (rule of the pilot) |
| Rebase conflicts in files every ticket touches (`db.changelog-master.yaml`, `oms-knowledge-base/log.md`) | Expected and recorded. The second ticket resolves them by hand; the report proposes what removes them |
| A squash-merged branch looks unmerged to git | Clean-up deletes it with `git branch -D` after the pull request shows as merged |
| Disk fills up (39 GB free) | One worktree's size is measured after the first build, before the others are created. Worktrees are removed after their merge |
| The pilot's pull requests run CI without oms-core's integration tests | The label `run-integration` on oms-core pull requests; the ticket's own `spec verify` has already run them locally |
| The main checkout shows pilot tickets at an old stage, and the cockpit with it | Recorded as a finding. The cockpit's workspace selector can open a worktree's folder |
| A pilot ticket's design or plan is not approved in time | The pilot needs two oms-core tickets and one other. Any approved oms-core ticket with a changelog can replace SPEC-0142 or SPEC-0143; the report names the tickets actually used |
| Uncommitted work of other sessions in the main checkout | The pilot touches the main checkout only to fetch, to create and remove worktrees and to pull with `--ff-only`, which refuses instead of overwriting |

## Test Strategy

`worktree.test.mjs` tests the mechanism in a throwaway repository. `worktree-pilot.test.mjs`
checks the report and the repository after the pilot; it is written first and fails until the
report exists. Both run with `node --test` in `specs/tools`, the verify command of spec-tooling.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (throwaway repository) + record check | `worktree.test.mjs#evidence in one worktree stays fresh while the other worktree's files change`; `worktree-pilot.test.mjs#two oms-core pilot tickets were verified in overlapping windows` | `spec status --json` reports fresh evidence in worktree A after files of the same module changed in worktree B. The ticket logs of the two oms-core pilot tickets show a passed verify run each, with the implement-to-done intervals overlapping |
| AC-2 | record check (git history) | `worktree-pilot.test.mjs#each pilot ticket landed as one commit that names it`; `#main has no merge commit since the pilot started` | Every merged commit in the Pilot tickets table exists on `main`, has one parent and names its ticket in the subject. `git rev-list --merges <pilot start>..main` is empty. Each row names a pull request number |
| AC-3 | record check | `worktree-pilot.test.mjs#the report has a section for each of the seven points` | The seven headings exist, and each section names at least one ticket id, command or figure |
| AC-4 | record check | `worktree-pilot.test.mjs#the changelog clash is recorded and both changelogs are on main` | The section names two changelog files with different numbers; both exist and are included in `db.changelog-master.yaml` in number order. The second ticket's evidence shows `LiquibaseMigrationIntegrationTest` passed |
| AC-5 | integration (throwaway repository) + record check | `worktree.test.mjs#a rebase keeps evidence fresh when main changed another module and makes it stale when it changed this one`; `worktree-pilot.test.mjs#the cost of a rebase is recorded` | Both outcomes of the fingerprint after a rebase. The section states for a pilot ticket whether its evidence stayed fresh and, if not, the re-run's minutes |
| AC-6 | record check | `worktree-pilot.test.mjs#load and disk figures are recorded` | The table has numeric verify seconds alone and concurrent for an oms-core ticket; the section states whether a test timed out and the size of one worktree in GB |
| AC-7 | record check | `worktree-pilot.test.mjs#the recommendation is stated and every follow-up exists` | `Recommendation` starts with `Adopt` or `Do not adopt`. Every `SPEC-` id under `Follow-ups` is a ticket folder in this repository; a `DC-` id is one in `../developer-cockpit` when that checkout is present |
| AC-8 | record check + existing suites | `worktree-pilot.test.mjs#on Adopt the Git Workflow describes branch, worktree and pull request`; the spec-tooling suite; `docs-check` | With `Adopt`: CLAUDE.md's Git Workflow names the worktree, the ticket branch and the pull request, no longer says that all work happens directly on `main`, and states the value of `git.branchPerTicket` that `specs/config.json` has. `node --test` and the documentation check pass |
| AC-9 | record check | `worktree-pilot.test.mjs#on Do not adopt nothing changed and the blocker is named` | With `Do not adopt`: CLAUDE.md still describes work on `main`, `git.branchPerTicket` is `false`, and the report has a section `What blocked it` |
| AC-10 | existing check | `okf-check` (verify command of oms-knowledge-base); `worktree-pilot.test.mjs#the report is listed in the delivery index` | The report page passes the knowledge-base checker and is linked from `delivery/index.md` |

Exactly one of AC-8 and AC-9 applies; the test of the other one passes as not applicable, by the
recommendation it reads.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched |
| P-02 | Specification before code, generated models only | n/a | No API or model changes |
| P-03 | Never edit generated code | n/a | No generated code involved |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state is changed |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | comply | This ticket adds none. The pilot renames only a changelog that exists on a ticket branch and was never applied from `main`; applied changelogs are not edited |
| P-08 | Concurrency and idempotency are explicit | n/a | No command or consumer changes |
| P-09 | Commands and queries stay separate | n/a | No API changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions |
| P-11 | Layering and conventions | comply | The two test files follow the engine's own test style (`node:test`, throwaway repositories, OMS-only file like `ci-workflow.test.mjs`) |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No error handling changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the table above; `worktree-pilot.test.mjs` is written before the report and fails until the pilot's record satisfies it |
| P-15 | Observability | n/a | No runtime behaviour changes |
| P-16 | Security | comply | The GitHub sign-in stays with the maintainer's CLI; no token is written to the repository. Agents open pull requests and never merge or push to `main` |
| P-17 | Simplicity and dependencies | comply | No new library or build change. The GitHub CLI is a tool on the maintainer's machine that nothing in the repository calls (D5). No helper script (D6) |
| P-18 | Modules build standalone | comply | Each pilot ticket runs its modules' full verify commands in its own worktree; the composite build is unchanged |
| P-19 | Documentation follows behaviour | comply | The report, the delivery pages, `specs/README.md` and CLAUDE.md change in this ticket, see below |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/worktree-pilot-2026-12.md` — new: the pilot's report, a
  point-in-time assessment.
- `oms-knowledge-base/delivery/index.md` — links the report.
- `oms-knowledge-base/delivery/spec-driven-development.md` — on `Adopt`: where a ticket is worked
  (worktree and branch from implement on) and how it lands; otherwise a link to the report.
- `oms-knowledge-base/log.md` — the pilot and its result.
- Outside the knowledge base, on `Adopt`: CLAUDE.md (Git Workflow) and `specs/README.md` (the
  `git` settings under Human gates and autonomy).
