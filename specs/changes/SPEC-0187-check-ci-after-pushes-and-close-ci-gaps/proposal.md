# Proposal — SPEC-0187: Check CI after pushes and close CI gaps

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Claude pushes each finished ticket to `main` and starts the next one without looking at GitHub again.
CI reports but does not block ([CI/CD](../../../oms-knowledge-base/delivery/ci-cd.md), Known gaps),
so a red run is only an email to the maintainer.

- **Red runs went unanswered.** The nightly `build` failed on 23, 24 and 25 December 2026: twice in
  the docs check, once in oms-core's integration tests. The push of 23 December had already failed
  in the same docs job, and the two nightlies after it failed there too.
- **CI checks less than the local gate.** `spec verify` runs the oms-ui lint, the tests of
  `tools/okf-check` and `check-kb-refs`; `build.yml` runs none of them. A commit made without a
  ticket, or one whose ticket did not include the module, can break them unseen.
- **Nothing keeps the two in step.** `ci-workflow.test.mjs` checks that every module has a job, not
  that the job runs the module's checks.

If nothing changes, the next ticket is built on a broken `main`, and the cause gets harder to find
with each commit on top.

## What Changes

- **A CI status command for oms.** Given a pushed commit, it waits for that commit's GitHub runs and
  says whether they passed. For a failure it names the workflow, the job and the step, and gives
  the command that shows the log. It can also report the last nightly `build`.
- **A rule in CLAUDE.md, Git Workflow.** After each push, Claude runs the command in the background
  and does not start the next ticket until it reports success. A failure that the push caused is
  fixed first. Any other failure is reported to the maintainer.
- **The nightly result at session start.** A new Claude Code session in oms is told when the last
  nightly `build` failed. It is told nothing when the nightly passed.
- **More checks in `build.yml`:** the oms-ui lint, the `okf-check` tests and `check-kb-refs`.
- **A guard** that fails when a check of the local gate is missing from `build.yml`.

## Scope

### In scope

- The command, its tests, the session-start hook and the CLAUDE.md rule, in oms.
- The three missing checks in `build.yml`, and the guard.
- The knowledge-base page on CI/CD.

### Out of scope

- **developer-cockpit and knowledge-server.** Each needs its own ticket. The shared spec engine and
  its skills stay unchanged, so nothing has to be copied there.
- **Blocking:** branch protection, required checks and pull requests (SPEC-0159).
- **A hook that enforces the wait after a push.** The rule is an instruction.
- **oms-core's integration tests on every push.** They stay nightly and on demand.
- **The browser end-to-end test**, which needs the compose stack.
- **The `OpenWiki Update` workflow**, the `spec-gates` trigger, Dependabot and CodeQL.
- **Fixing or re-running CI without a Claude session**, for example with `claude-code-action`.

## Acceptance Criteria

- **AC-1** — Given a pushed commit whose GitHub runs all succeed, when the command is run for that
  commit, then it waits until every run has completed, prints one line per run and exits 0.
- **AC-2** — Given a pushed commit with a failed run, when the command is run for it, then it exits 1
  and prints the workflow, each failed job with its failed step, the run's URL and the `gh` command
  that shows the failed log.
- **AC-3** — Given that the result cannot be determined (`gh` missing or not signed in, GitHub
  unreachable, no run for the commit within the start limit, a run not finished within the time
  limit, or a cancelled run), when the command is run, then it exits 2 with the reason, and never
  reports success.
- **AC-4** — Given that the last completed nightly `build` on `main` failed, when a Claude Code
  session starts in oms, then the session's context names the failed jobs, the date and the run's
  URL. Given that it passed, then nothing is added.
- **AC-5** — Given that `gh` is missing, not signed in, or does not answer, when a session starts,
  then the hook exits 0 within 10 seconds, says in one line that the nightly could not be read, and
  the session starts normally.
- **AC-6** — Given `build.yml`, when a push to `main` runs it, then it runs the oms-ui lint, the
  `okf-check` tests and `check-kb-refs`, and a failure of any of them fails its job.
- **AC-7** — Given a `verify` command in `specs/config.json` that `build.yml` does not run, when the
  workflow tests run, then they fail and name the module and the command. The only listed exception
  is oms-core's `check`, which is split into unit tests on push and integration tests nightly.
- **AC-8** — Given CLAUDE.md, when its Git Workflow section is read, then it names the command to run
  after each push, says that the next ticket waits for success, and says what to do on exit 1 and
  exit 2. A test checks that the command it names exists.
- **AC-9** — Given the CI/CD page, when it is read after this change, then it describes the command,
  the session-start check and the added CI checks, no longer lists them as gaps, and the
  knowledge-base and documentation checks pass.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base. `.github/workflows/build.yml`, `.claude/settings.json`, CLAUDE.md and a new tool folder are inputs of spec-tooling |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None at runtime. Every Claude Code session in oms runs the new session-start hook. A ticket takes longer to close by the length of a `build` run, 4 to 8 minutes in recent runs. The command needs a signed-in GitHub CLI |
| Knowledge base | `delivery/ci-cd.md`, `log.md` |

## Open Questions

- [resolved] Is the check after a push an instruction or enforced by a hook? → assumption: an
  instruction in CLAUDE.md. A hook would hold every session that shares this checkout, and an
  instruction is easy to tighten later if it is not followed.
- [resolved] May Claude commit and push the fix of a red run without asking? → assumption: yes, if
  the ticket's own push caused the failure; the fix carries the ticket's id. The goal asks for the fix
  before the next ticket. For any other failure Claude reports and asks, as CLAUDE.md requires today.
- [resolved] How often does Claude try? → assumption: after three failed fixes of the same failure it
  stops and reports, like `autopilot.maxVerifyAttempts`.
- [resolved] What may Claude do while it waits? → assumption: finish the current ticket's paperwork
  and answer questions, but not start the next ticket.
- [resolved] Which scheduled runs count as the nightly? → assumption: only `build`. `OpenWiki Update`
  is also scheduled and failed on 29 December, but it needs its own decision (set it up or delete it),
  and until then it would raise the same warning in every session.
