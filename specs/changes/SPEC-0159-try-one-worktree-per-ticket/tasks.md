# Tasks — SPEC-0159: Try one worktree per ticket

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [ ] **T-1** STOP: check the pilot's preconditions with the maintainer. SPEC-0142, SPEC-0143 and SPEC-0151 are at implement with a passed plan gate; their documents and SPEC-0155 are committed and pushed to `main`; the GitHub CLI is installed and signed in. Agents do not commit on `main`: if one is missing, block the ticket and name it. If SPEC-0142 or SPEC-0143 is not ready, the maintainer names another approved oms-core ticket with a changelog (AC-1, AC-2)
  - files: none
  - verify: `gh auth status` exits 0; `node specs/tools/spec.mjs list` shows the three pilot tickets at implement; after `git fetch origin`, `git status --porcelain -- specs/tools specs/changes/SPEC-0142-* specs/changes/SPEC-0143-* specs/changes/SPEC-0151-* specs/changes/SPEC-0159-*` is empty and `git diff origin/main -- specs/tools specs/changes/SPEC-0159-*` is empty
- [ ] **T-2** Create this ticket's own worktree `../oms-159` on the branch `spec/spec-0159-try-one-worktree-per-ticket` from `origin/main` with the design's create block, timing it, and continue the ticket in a session started there. Note the seconds under Notes (AC-6)
  - files: none (../oms-159)
  - verify: `git worktree list` shows `../oms-159` on the ticket branch, and `node specs/tools/spec.mjs status SPEC-0159` run in `../oms-159` shows the ticket at implement
- [ ] **T-3** Write `worktree.test.mjs` with the three mechanism tests of the design, in a throwaway repository with two worktrees: evidence stays fresh while the other worktree's files change; a rebase keeps evidence fresh when `main` changed another module and makes it stale when it changed this one; `spec check --base origin/main` sees only the ticket's change when the local `main` is behind, and the default base sees more. They describe the engine as it is, so no engine change follows; if one fails, record it as a finding and block (AC-1, AC-5)
  - files: specs/tools/worktree.test.mjs
  - verify: `cd specs/tools && node --test worktree.test.mjs` passes with three tests
- [ ] **T-4** Write `worktree-pilot.test.mjs` (OMS-only, like `ci-workflow.test.mjs`) with the record checks of the design's Test Strategy, reading `oms-knowledge-base/delivery/worktree-pilot-2026-12.md`. It fails until the report exists (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: specs/tools/worktree-pilot.test.mjs
  - verify: `cd specs/tools && node --test worktree-pilot.test.mjs` fails, and every failure names the missing report or a missing section of it
- [ ] **T-5** Create the worktrees `../oms-142`, `../oms-143` and `../oms-151` with the create block, from the main checkout. Note the seconds of one creation and the free disk space before and after (AC-6)
  - files: none (../oms-142, ../oms-143, ../oms-151)
  - verify: `git worktree list` shows the three folders, each on its `spec/spec-<n>-<slug>` branch, and `node specs/tools/spec.mjs status SPEC-<n>` in each shows the ticket at implement
- [ ] **T-6** STOP: the maintainer starts one Claude Code session in each of `../oms-142` and `../oms-143` with `/spec-run SPEC-<n>`, so that both are implemented and verified at the same time, and one in `../oms-151`. Each session rebases on `origin/main` before its final verify and passes `--base origin/main` to `spec verify` and `spec advance`. Wait until the three tickets are done in their worktrees (AC-1, AC-6)
  - files: none
  - verify: in each worktree `node specs/tools/spec.mjs status SPEC-<n> --json` reports status `done` with fresh evidence, and the logs of SPEC-0142 and SPEC-0143 show a passed verify run each, with overlapping implement-to-done intervals
- [ ] **T-7** Record the measurements of the concurrent runs: the oms-core verify `seconds` of both tickets from `evidence/last-run.json`, any test that timed out (verify logs and test reports), and `du -sh ../oms-142` after its full build (AC-6)
  - files: none (the figures go under Notes)
  - verify: the Notes hold two numeric verify durations, a statement on timeouts that names the tests if there were any, and a size in GB
- [ ] **T-8** Land the first oms-core pilot ticket: its session pushes the branch, opens the pull request with `gh pr create --base main` and adds the label `run-integration`; the checks pass; STOP for the maintainer to review and squash-merge. Agents never merge (AC-2)
  - files: none
  - verify: `gh pr view <number> --json state,statusCheckRollup` shows `MERGED` with passed checks, and after `git fetch origin`, `git log origin/main -1 --format=%s` names the ticket
- [ ] **T-9** Rebase the second oms-core pilot ticket on `origin/main`: rename its changelog file, its changeset ids and its line in `db.changelog-master.yaml` to the next free number, and resolve the other conflicts. Record the files git reported, what `spec status` says about its evidence after the rebase, and the minutes of the verify re-run, which is also the duration of an oms-core verify run alone (AC-4, AC-5, AC-6)
  - files: none in this worktree (the second ticket's worktree)
  - verify: in that worktree `node specs/tools/spec.mjs verify SPEC-<n> --base origin/main` exits 0 and its verify log shows `LiquibaseMigrationIntegrationTest` passed; the Notes hold the conflict list, fresh or stale, and the re-run's minutes
- [ ] **T-10** Land the second oms-core pilot ticket and SPEC-0151 the same way as T-8 (push with `--force-with-lease` after a rebase); STOP for the maintainer's review and squash-merge of each (AC-2)
  - files: none
  - verify: `gh pr view` shows both pull requests `MERGED` with passed checks; `git rev-list --merges <pilot start>..origin/main` is empty; both changelogs are included in `db.changelog-master.yaml` on `origin/main`, in number order
- [ ] **T-11** Record the observations that have no number: what `spec list` and the developer cockpit show in the main checkout while the tickets live in worktrees; whether a worktree session has the project's memory and MCP servers; how ticket ids were kept unique; which shared files conflicted; anything that failed (AC-3)
  - files: none (the observations go under Notes)
  - verify: the Notes hold one entry for each of: ticket ids and spec list, developer cockpit, shared files, other findings
- [ ] **T-12** Clean up the merged tickets' worktrees and branches with the clean-up block, from the main checkout (AC-2)
  - files: none
  - verify: `git worktree list` shows only the main checkout and `../oms-159`, and `git branch --list 'spec/spec-014*' 'spec/spec-0151*'` prints nothing
- [ ] **T-13** Decide the recommendation from the findings and create each follow-up ticket in the main checkout with `spec new` (in `../developer-cockpit` for a cockpit finding). STOP for the maintainer to commit the new ticket folders to `main`; then rebase this branch so that they exist here (AC-7)
  - files: specs/changes/ (new ticket folders, created in the main checkout)
  - verify: every follow-up id in the Notes is a folder under `specs/changes/` in `../oms-159` after the rebase
- [ ] **T-14** Write the report `delivery/worktree-pilot-2026-12.md` with the sections the design names, from the Notes, the ticket logs and the evidence files; link it from `delivery/index.md` and add the `log.md` entry (AC-3, AC-4, AC-5, AC-6, AC-7, AC-10)
  - files: oms-knowledge-base/delivery/worktree-pilot-2026-12.md, oms-knowledge-base/delivery/index.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and `cd specs/tools && node --test worktree-pilot.test.mjs` passes except the AC-8 or AC-9 check
- [ ] **T-15** Apply the recommendation. On `Adopt`: replace CLAUDE.md's Git Workflow section with the text of the design (Domain, State & Orchestration), and bring `delivery/spec-driven-development.md` and the `git` settings text in `specs/README.md` in line; `git.branchPerTicket` stays `false` and the section says why. On `Do not adopt`: leave CLAUDE.md and `specs/config.json` alone, add the section `What blocked it` to the report and link the report from `delivery/spec-driven-development.md` (AC-8, AC-9)
  - files: CLAUDE.md, specs/README.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/delivery/worktree-pilot-2026-12.md
  - verify: `cd specs/tools && node --test` passes (every test file), and `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [ ] **T-16** Run spec verify on the rebased branch (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: after `git fetch origin && git rebase origin/main`, `node specs/tools/spec.mjs verify SPEC-0159 --base origin/main` exits 0

## Notes

- **Who does what.** One session in `../oms-159` works this ticket. The pilot tickets are worked
  by their own sessions, one per worktree (T-6). Tasks marked STOP wait for the maintainer.
- **Autopilot.** T-3 and T-4 create files under `specs/tools`, which the hook denies while a
  ticket of that worktree is on autopilot: this ticket runs with its autopilot off for them, as
  every spec-tooling ticket does.
- **After the verify gate** this ticket lands like the pilot tickets: push the branch, open the
  pull request, the maintainer squash-merges, then `../oms-159` is removed. Its own merged commit
  cannot be in its report: the Pilot tickets table lists the three pilot tickets, and the report
  names this ticket's pull request once it is open.
- **Measurements and observations** of T-2, T-5, T-7, T-9 and T-11 are recorded here as they are
  made, and the report is written from them.
