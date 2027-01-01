# Design — SPEC-0187: Check CI after pushes and close CI gaps

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **CI.** `.github/workflows/build.yml` runs on every push to `main`, nightly and on demand.
  `openwiki-wiki-publish.yml` also runs on a push that changes `openwiki/`. So one commit can have
  several push runs, and a commit that was `main`'s head at night has a `schedule` run too.
- **The guard.** `specs/tools/ci-workflow.test.mjs` checks triggers, action pins and that every
  module has a job. It does not compare commands.
- **The local gate.** `specs/config.json` → `modules.<m>.verify`, run in the module's `cwd`.
- **Hooks.** `.claude/settings.json` registers PreToolUse and Stop.
  `tools/spec-hooks/check-hooks.test.mjs` requires its `hooks` to equal
  `specs/tools/settings-hooks.json`, the block that `spec install` merges into the sibling
  repositories. `mergeSettings` leaves other hook events alone.
- **The autopilot guard.** While any ticket is on autopilot, the PreToolUse hook denies edits to
  `specs/tools/` and `specs/config.json`. This ticket has to change one file in each.
- **`gh`, tried on this machine (2.45.0).** `gh run list --commit` needs the full SHA; a short one
  returns an empty list without an error. Not signed in: exit 4. A bad token: exit 1, HTTP 401.
  One call takes about 1.2 s.
- **The three missing checks pass today.** The `okf-check` tests (87) and `check-kb-refs` also pass
  in a fresh clone with only `npm ci --prefix tools/okf-check`. The lint passes in this checkout.

Closest examples: `tools/spec-hooks/check-hooks.test.mjs` (an OMS-only check that spec-tooling
verifies) and SPEC-0126 (a new `verify` command). Read: `delivery/ci-cd.md`, `specs/README.md`
(hooks).

## Approach

### 1. The command: `tools/ci-status/ci-status.mjs`

One Node file without dependencies, which calls `gh`. It runs from the repository root of its own
location, so `gh` finds the right repository.

```text
node tools/ci-status/ci-status.mjs push [<commit>] [--start-limit 120] [--time-limit 1800] [--interval 15]
node tools/ci-status/ci-status.mjs nightly [--hook]
```

**`push`** (limits in seconds; the commit defaults to `HEAD`):

1. Resolve the commit to a full SHA with `git rev-parse --verify <commit>^{commit}`.
2. Poll `gh run list --commit <sha> --event push --limit 50 --json databaseId,workflowName,status,conclusion,url`
   every interval.
3. Until the start limit an empty list means "not started yet"; after it, exit 2.
4. Finish when every run is `completed`, or at the time limit.
5. For each failed run, read `gh run view <id> --json jobs` and print its failed jobs and steps.

| Exit | When |
|---|---|
| 0 | Every run completed with the conclusion `success` |
| 1 | At least one run ended in `failure`, `timed_out` or `startup_failure`, also when another run is still unfinished at the time limit |
| 2 | Anything else: any other conclusion (such as `cancelled`), no run, time limit, `gh` missing or not signed in, an unknown commit, wrong arguments |

A failed `gh` call is retried at the next poll; three in a row end with exit 2. A missing `gh`
(`ENOENT`) and "not signed in" (exit 4) end at once. If the jobs of a failed run cannot be read, it
is still exit 1, with the URL and the reason.

```text
FAILED   build  https://github.com/…/actions/runs/123
  docs: Check
  log: gh run view 123 --log-failed
passed   OpenWiki Wiki Publish  https://github.com/…/actions/runs/124
CI failed for 3395ec9b.
```

**`nightly`** reads the newest completed run with
`gh run list --workflow build.yml --event schedule --branch main --status completed --limit 1`, and
its failed jobs when it did not succeed. Exit codes as above. With `--hook` it always exits 0,
prints nothing when the nightly passed, allows each `gh` call 4 seconds and does not retry:

```text
The last nightly build of main FAILED (2026-12-25, commit a9b3babb): oms-core integration tests.
https://github.com/…/actions/runs/51755592658
Tell the maintainer. Check first whether a later commit already fixed it.
```

or, when it cannot be read: `The last nightly build could not be read: <reason>.`

### 2. The session-start hook

In `.claude/settings.json`, next to the two spec hooks:

```json
"SessionStart": [
  {
    "matcher": "startup|resume|clear",
    "hooks": [
      {
        "type": "command",
        "command": "node \"$CLAUDE_PROJECT_DIR/tools/ci-status/ci-status.mjs\" nightly --hook",
        "timeout": 10
      }
    ]
  }
]
```

Claude Code adds the output of a SessionStart hook to the session's context. A compaction does not
run it again. At most two `gh` calls run, so the hook ends within about 8 seconds at worst and
1 to 3 seconds normally.

`check-hooks.test.mjs` compares the shared events with `settings-hooks.json` as before, and checks
`SessionStart` separately. `settings-hooks.json` does not change, so the siblings do not get the hook.

### 3. The rule in CLAUDE.md, Git Workflow

A new bullet after "A finished ticket":

> - **After each push,** run `node tools/ci-status/ci-status.mjs push <commit>` in the background and
>   do not start the next ticket before it exits 0.
>   - Exit 1, caused by your push: fix it, commit the fix with the same ticket id, push, and check
>     again. No need to ask. After three failed fixes, stop and report.
>   - Exit 1 for another reason (a flaky test, someone else's commit), or exit 2 (no result): tell the
>     maintainer what it printed and ask how to go on.

### 4. More checks in `build.yml`

| Job | Now | New |
|---|---|---|
| `npm`, oms-ui | `npm test` | `npm test && npm run lint` |
| `node`, oms-knowledge-base | `okf-check` | `okf-check`, then `npm --prefix tools/okf-check test`, then `node tools/okf-check/check-kb-refs.mjs .` |
| `node`, spec-tooling | `node --test` and the hook check | also `node --test ../../tools/ci-status/ci-status.test.mjs` |
| `node`, docs | `docs-check.mjs` | `docs-check.mjs --root .`, the same check written as in the local gate |

All are chained with `&&`, so the first failure fails the job.

### 5. The guard, and the gate for the new tests

- `ci-workflow.test.mjs` gets `uncoveredCommands(config, workflow)`. It reduces both sides to one form:
  split at `&&`; follow `cd` and `working-directory`; read `npm --prefix D x` as `npm x` in D and
  `npm run test` as `npm test`; resolve script and folder arguments to paths from the repository root;
  read `tasks: "assemble check"` as `./gradlew check`. A `verify` command without a counterpart is
  returned as `<module>: <command>`.
- The only exception is a constant: `oms-core: ./gradlew check`. It is accepted only while the
  workflow runs oms-core's `test` on push and `integrationTest` in the integration job.
- `specs/config.json`, spec-tooling: `verify` gets
  `node --test ../../tools/ci-status/ci-status.test.mjs`, `inputs` gets `tools/ci-status`.

### Editing the guarded files

**Approving this design also approves this step.** The two edits in section 5 are denied while the
ticket is on autopilot. As in SPEC-0126, I switch this ticket's autopilot off for that one task
(`spec autopilot SPEC-0187 off`), make the two edits, and switch it on again. The guard itself is not
changed, and no existing check is removed or weakened. If another ticket is on autopilot at that
moment, the guard still holds, and I wait or block.

## Contract Changes

None — no OpenAPI or Avro contract changes. The command line above is the only interface.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

None — no order events, outbox messages or topics.

## Domain, State & Orchestration

None — no order state. The command's outcomes are the exit codes above.

## Alternatives & Decisions

- **Decision — a small script around `gh`.** `gh run watch --exit-status` follows one run by its id,
  does not wait for a run to appear, and cannot tell "failed" from "no answer".
- **Decision — a tool of oms, not a command of the spec engine.** The engine is copied unchanged into
  the siblings, and the proposal leaves them out. A later ticket can move it.
- **Decision — `gh`, not the GitHub API with a token.** `gh` is signed in already, so no secret is
  handled. No new package is needed.
- **Decision — anything unclear is exit 2.** A cancelled run is not a pass, and calling it a failure
  would send Claude looking for a bug that does not exist.
- **Decision — the guard compares commands in a reduced form.** Generating `build.yml` from
  `config.json` would remove the drift, but it is a larger change to a file people read.
- **Decision — the hook only reports.** It never blocks a session, and does not start a fix.
- **Changed during implementation: `specs/README.md` stays as it is**, because the siblings must hold the
  same text (`spec.test.mjs`, SPEC-0157 AC-12). The oms-only hook is described on the CI/CD page.
- **Changed during verification: oms-ui is a module of the ticket too.** Its README and the comment in its
  ESLint config said that the lint is not in CI. No code of oms-ui changes.
- **Changed during verification: `spec.test.mjs` is a third guarded file.** It pins the lists of
  spec-tooling in `specs/config.json`. The maintainer allowed the edit on 2026-12-30; it adds two entries.
- **Changed during implementation: a time limit below the start limit also ends the wait for a first
  run**, with exit 2. The code review found that it ended as a pass.

## Risks & Mitigations

- **A session starts 1 to 3 seconds later.** Accepted; the limit is 10 seconds.
- **A failed nightly is reported in every new session until the next nightly passes**, also after
  the fix. The text says to check for a later fix.
- **A red run now stops the ticket queue, also a flaky one.** Intended. Claude reports it instead of
  re-running until green.
- **Job and step names in the output come from workflow files on `main`.** They are printed as plain
  text with control characters removed. Run titles, which carry commit messages, are not printed.
- **More work in CI.** The added checks took about 11, 10 and 5 seconds locally.
- **Another session's commit becomes `HEAD` in the shared checkout.** The rule passes the commit
  explicitly.

## Test Strategy

`ci-status.test.mjs` is `tools/ci-status/ci-status.test.mjs`. Its logic tests pass in a fake `gh` and a
fake clock, so they do not wait or use the network. The tests marked *process* start the real script
with a stand-in `gh` on the `PATH`.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | unit, process | ci-status.test.mjs#push waits for every run and exits 0 | No run, then queued, then one of two done, then both passed: polls until the end, one line per run, exit 0; only push runs and the full SHA are asked for |
| AC-2 | unit, process | ci-status.test.mjs#push names the failed jobs and steps | Exit 1 with workflow, each failed job and step, URL and log command; also when a second run is cancelled or unfinished |
| AC-3 | unit, process | ci-status.test.mjs#push exits 2 when the result is unknown | One case each: `gh` missing, not signed in, three errors in a row, no run, time limit, cancelled, an unknown conclusion, an unknown commit; none prints that CI passed. Two errors followed by an answer still give 0 |
| AC-4 | unit; hook | ci-status.test.mjs#nightly hook reports a failure and is silent on success; check-hooks.test.mjs#session start reports the nightly | Jobs, date and URL on failure; empty output on success. The command registered in settings.json is run through bash |
| AC-5 | process; hook | ci-status.test.mjs#nightly hook never fails a session | `gh` missing, not signed in, and hanging: exit 0, one line, under 10 seconds |
| AC-6 | unit | ci-workflow.test.mjs#the added checks run on every push (SPEC-0187 AC-6) | The three commands are in jobs without a condition, chained with `&&`, without `continue-on-error` or `\|\| true` |
| AC-7 | unit | ci-workflow.test.mjs#every verify command runs in CI (SPEC-0187 AC-7) | Nothing is uncovered today. A copy of the workflow without the lint, and a config with an extra command, each report module and command. The oms-core exception fails when a half is missing |
| AC-8 | unit | ci-status.test.mjs#CLAUDE.md tells how to check a push | The Git Workflow section names the script and `push`, the wait, exit 1 and exit 2; the script exists |
| AC-9 | check | ci-status.test.mjs#the CI page describes the check; okf-check, check-kb-refs, docs-check | The page names the command and the session-start check and no longer lists the two gaps; the checkers pass |

After the ticket's own push, the command is run for real on that commit. It is a trial, not evidence
for the gate, because the push follows the verification.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | n/a | The command only reads |
| P-09 | Commands and queries stay separate | n/a | No oms-core code |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state |
| P-11 | Layering and conventions | n/a | No Java code; the tool follows the layout of the other folders in `tools/` |
| P-12 | Jackson 3 only | n/a | No Java code |
| P-13 | Errors and validation follow the framework specs | n/a | No API; every failure ends in a reason and an exit code |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy above; tests are written before the code |
| P-15 | Observability | n/a | No service code; a command-line tool prints its result |
| P-16 | Security | comply | No secret is read or stored; `gh` holds the sign-in. Arguments go to `gh` and `git` as a list, never through a shell |
| P-17 | Simplicity and dependencies | comply | One file, no new package; decisions above |
| P-18 | Modules build standalone | comply | No Gradle build changes; both modules are verified |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/ci-cd.md`: the check after a push and at session start, the new commands
  in the job table, the wider guard; the two closed gaps are removed.
- `oms-knowledge-base/delivery/testing.md`: the lint is no longer missing in CI (found during implementation).
- `oms-knowledge-base/architecture/context/oms-ui.md`: the lint also runs in CI (found by the acceptance review).
- `oms-knowledge-base/log.md`: an entry for the day of the change.

Outside the knowledge base: CLAUDE.md (Git Workflow), and the same correction in `oms-ui/README.md` and the comment
of `oms-ui/frontend/eslint.config.mjs`.
