# Proposal — SPEC-0115: Update deprecated CI actions and vitest config

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0096 put every module under a GitHub Actions build on push (`.github/workflows/build.yml`).
Its verification listed two follow-ups that this ticket closes (ticket Goal; SPEC-0096
`verification.md` → Follow-ups):

- **Deprecated actions.** `build.yml` and `spec-gates.yml` pin `actions/checkout@v4`,
  `actions/setup-java@v4`, `actions/setup-node@v4`, `actions/upload-artifact@v4` and
  `gradle/actions/setup-gradle@v4`. All five v4 majors run on the Node 20 runtime
  (`runs.using: node20`), which GitHub has deprecated, so every run carries deprecation
  annotations. setup-java@v4 is itself flagged. Each current major runs on `node24` (checked in
  each action's `action.yml` on its default branch).
- **Deprecated vitest option.** `mission-control/vitest.config.ts` uses
  `environmentMatchGlobs: [['test/ui/**', 'jsdom']]`. The installed vitest (3.2.7) logs
  `"environmentMatchGlobs" is deprecated. Use test.projects to define different configurations
  instead.` on every run, and the option is removed in a later vitest major.

The people affected are the maintainer and the agents who read CI results: the annotations are
noise that hides real warnings. If nothing is done, GitHub's removal of the Node 20 runtime from
hosted runners will make these steps fail, which turns the build red for every module at once, and
a vitest major upgrade would silently run the UI tests in the `node` environment, where they fail.

Current major versions, looked up on 2026-12-08 through the public GitHub REST API
(`api.github.com/repos/<owner>/<repo>/releases`) with `curl`, because the `gh` CLI is not
installed on this machine:

| Action | Pinned now | Current major (latest release) | Runtime of current major |
|---|---|---|---|
| actions/checkout | v4 | **v7** (v7.0.1, 2026-07-20) | node24 |
| actions/setup-java | v4 | **v6** (v6.3.0, 2026-11-14) | node24 |
| actions/setup-node | v4 | **v7** (v7.2.0, 2026-12-02) | node24 |
| actions/upload-artifact | v4 | **v7** (v7.0.2, 2026-10-07) | node24 |
| gradle/actions/setup-gradle | v4 | v6 (v6.4.1, 2026-10-28); **target v5** (v5.0.2, MIT) by requester decision | node24 (v5 and v6) |

None of the release notes of these majors breaks an input this repository uses (`distribution`,
`java-version`, `node-version`, `cache`, `cache-dependency-path`, `fetch-depth`, `name`, `path`,
`if-no-files-found`). gradle/actions v6 is the exception in kind rather than in inputs: its caching
moved to a proprietary component under the Gradle Terms of Use. The requester chose v5, which is
MIT-licensed and already on node24 (see Open Questions).

## What Changes

- `build.yml` and `spec-gates.yml` use the current major of each action listed above, except
  gradle/actions/setup-gradle, which moves to v5 rather than v6 (requester decision). A workflow
  run shows no Node 20 or deprecated-action annotation.
- The build workflow still runs the same jobs, with the same names, on the same triggers, and is
  green on push to `main`.
- `specs/tools/ci-workflow.test.mjs` also checks that no `uses:` line in these two workflows pins
  a major below the minimum this ticket sets, so a copy-paste of an old step is caught locally.
- mission-control's vitest config defines its environments with `test.projects`: files under
  `test/ui/**` run in `jsdom`, all other test files in `node`, exactly as today. No deprecation
  warning is logged. `npm test` (including its separate LoadGenerator run) and
  `npm run typecheck` keep working unchanged.
- No behaviour change in any service, contract or UI.

## Scope

### In scope

- Action version bumps in `.github/workflows/build.yml` and `.github/workflows/spec-gates.yml`.
- A static guard on the pinned majors in `specs/tools/ci-workflow.test.mjs`.
- `mission-control/vitest.config.ts` moved from `environmentMatchGlobs` to `test.projects`, and
  whatever minimal change to its `test` script that needs, if any.
- Updating `oms-knowledge-base/delivery/ci-cd.md` if it names action versions or the vitest
  setup (today it does not name versions).

### Out of scope

- `.github/workflows/openwiki-update.yml`: it is maintained by OpenWiki (the workflow is in its own
  PR's `add-paths`), and its third-party step is already pinned by SHA. See Open Questions.
- Upgrading vitest itself, jsdom, Node (stays 22 on the runners) or Java (stays 25).
- Other SPEC-0096 follow-ups: oms-ui's `CI=false` and its `react-hooks/exhaustive-deps` warnings
  (SPEC-0110), okf-check / check-kb-refs / spec-hooks tests in CI (TD-14).
- Pinning actions by commit SHA, Dependabot for actions, branch protection.
- oms-ui's own test configuration (react-scripts / Jest).

## Acceptance Criteria

- **AC-1** — Given `build.yml` and `spec-gates.yml` after this change, when
  `cd specs/tools && node --test` runs, then `ci-workflow.test.mjs` passes and asserts that every
  `uses:` of actions/checkout is `@v7`, actions/setup-java `@v6`, actions/setup-node `@v7`,
  actions/upload-artifact `@v7` and gradle/actions/setup-gradle `@v5`; and given a step reverted to any `@v4` of these, the same test fails naming
  the file and the action.
- **AC-2** — Given the change pushed to `main`, when the `build` workflow run for that commit
  completes, then its conclusion is `success`, every module job that ran before this ticket
  (11 jobs: 7 gradle, 2 npm, 2 node; integration skipped on push) ran and succeeded under the same
  name.
- **AC-3** — Given that same `build` run, when its check-run annotations are listed through the
  GitHub API (`GET /repos/{owner}/{repo}/check-runs/{id}/annotations` for each job), then no
  annotation mentions `Node.js 20`, `node20` or `deprecated`.
- **AC-4** — Given a `build` run started by `workflow_dispatch` on the changed commit, when it
  completes, then the `oms-core integration tests` job succeeds and has no annotation mentioning
  `Node.js 20`, `node20` or `deprecated` (this covers the integration job's setup-java,
  setup-gradle and upload-artifact steps, which do not run on push).
- **AC-5** — Given a pull request touching the changed workflows, when the `spec-gates` workflow
  runs, then it succeeds and has no annotation mentioning `Node.js 20`, `node20` or `deprecated`.
  (If no pull request is opened, the check is met by AC-1's static assertion on `spec-gates.yml`;
  verification states which evidence was used.)
- **AC-6** — Given the new `mission-control/vitest.config.ts`, when `npx vitest list --json` runs
  in `mission-control`, then every file under `test/ui/` is listed in a project whose environment
  is `jsdom`, every other `test/**/*.test.{ts,tsx}` file in a project whose environment is `node`,
  and the set of listed test files equals the set listed before the change.
- **AC-7** — Given the new config, when `npm run typecheck && npm test` runs in `mission-control`
  (as the CI npm job does), then it exits 0 with the same number of passing tests as before the
  change, and its output contains no `environmentMatchGlobs` and no `deprecated` warning from
  vitest (the same command on the old config does print vitest's `environmentMatchGlobs`
  deprecation warning, so the check can detect it).

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling (workflows, `ci-workflow.test.mjs`), mission-control (vitest config) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none; CI results only. Job names are unchanged |
| Knowledge base | `delivery/ci-cd.md` only if it describes action versions or the mission-control test environments; no change expected |

## Open Questions

- [resolved] Which gradle/actions major: v6 or v5? v6 is the current major, but from v6 its caching
  is a proprietary component (`gradle-actions-caching`) under the Gradle Terms of Use; using v6
  with caching enabled accepts those terms. v5 (v5.0.2) is MIT, already runs on node24 and so
  also clears the deprecation. → requester decision (2026-12-09): **v5**, to avoid the Gradle
  Terms of Use that come with v6's caching. AC-1 asserts `@v5`.
- [resolved] Does spec-gates.yml belong in scope although the Goal names "the build workflow"? →
  assumption: yes; it uses the same deprecated checkout and setup-node majors, and leaving it would
  keep the annotations on every pull request.
- [resolved] Does openwiki-update.yml belong in scope? → assumption: no; OpenWiki maintains that
  workflow and may regenerate it. Bumping its checkout and setup-node is a one-line follow-up if
  the requester wants it.
- [resolved] Pin by major tag (`@v7`) or by full version or SHA? → assumption: major tag, as today;
  SHA pinning is a separate hardening decision.
- [resolved] What replaces `environmentMatchGlobs` in vitest 3.2.7? → `test.projects` (inline
  project configs, each with its own `include` and `environment`, sharing the root config through
  `extends: true`). vitest's own deprecation message names it. `test.workspace` is itself
  deprecated in 3.2, so it is not an option.
- [resolved] Do the `@vitest-environment` per-file comments offer a simpler route? → no test file
  uses them today, and the Goal names `test.projects`.
