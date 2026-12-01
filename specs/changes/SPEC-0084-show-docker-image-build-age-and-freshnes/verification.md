# Verification — SPEC-0084: Show Docker image build age and freshness

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests are vitest in `../developer-cockpit`. They ran in `npm test` (evidence/developer-cockpit-2.log:
122 files passed, 1 skipped; 764 tests passed, 16 skipped). Per-test results were confirmed by name
with `npx vitest run test/main/DockerFreshness.test.ts test/main/DockerService.test.ts test/main/docker.ipc.test.ts test/renderer/imageAge.test.ts test/renderer/DockerView.test.tsx --reporter=verbose`,
which gave 32 passed and none skipped before the review fixes. Two review tests were added afterwards, and all pass. The `stderr` lines in that run are the expected
`[docker] … failed` warnings of the failure-path tests.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Image cell shows a relative build age, with the exact UTC time on hover | `DockerFreshness.test.ts` › "sets imageCreated from the container's image (SPEC-0084 AC-1)". `imageAge.test.ts` › "formats minutes, hours and days", "formats the exact time in UTC for the hover text". `DockerView.test.tsx` › "SPEC-0084 AC-1: shows the image build age with the exact time on hover" (cell has the image name + "built 2 d ago", `title` = "Built YYYY-MM-DD HH:mm UTC") | PASS |
| AC-2 | "newer image" badge when the tag resolves to another id; none when equal | `DockerFreshness.test.ts` › "flags a newer image when the tag resolves to another id (SPEC-0084 AC-2)" (moved tag → true; same → false; removed tag with non-zero exit and partial stdout → false). `DockerView.test.tsx` › "SPEC-0084 AC-2/AC-3: shows newer image and source changed badges" (badge only on the flagged row) | PASS |
| AC-3 | "source changed" for a commit in the build context after the build; hover has hash and subject | `DockerFreshness.test.ts` › "flags source changed when a commit in the build context is newer (SPEC-0084 AC-3)" (`kind: commit`, hash, subject, time; git `-C <context>`; exact compose args). `DockerView.test.tsx` › "…AC-2/AC-3…" (title "Commit 1f9a28d feat: … at 2026-11-30 16:04 UTC, after the image was built; rebuild the image"). Live stack: `oms-core` flagged by `1f9a28d` (tasks.md Notes) | PASS |
| AC-4 | "source changed" for an uncommitted file modified after the build; none when everything is older | `DockerFreshness.test.ts` › "flags uncommitted changes newer than the image, and nothing when all is older (SPEC-0084 AC-4)" (modified, untracked, renamed and deleted entries; a newer mtime → `kind: uncommitted`; all older → none). `DockerView.test.tsx` › "…AC-2/AC-3…" (uncommitted hover text) | PASS |
| AC-5 | Images compose doesn't build: age only, no source badge, no git for them | `DockerFreshness.test.ts` › "skips the source check for images compose does not build (SPEC-0084 AC-5)" (compose service without `build` and a non-compose container both get `imageCreated` and no `sourceChange`; git ran only with `-C <the one build context>`) | PASS |
| AC-6 | Summary "N of M containers run an outdated image", each counted once; none when nothing is outdated | `DockerView.test.tsx` › "SPEC-0084 AC-6: summarises outdated containers" ("2 of 3 …", where one container has both badges and an old-but-current one isn't counted), "SPEC-0084 AC-6: shows no summary when nothing is outdated" | PASS |
| AC-7 | Failing image inspect, compose or git: still `ok: true`, those fields empty, no error banner | `DockerFreshness.test.ts` › "a failing image lookup leaves only the image fields empty", "a failing container inspect returns the rows unchanged", "a failing compose or git lookup leaves only sourceChange empty" (all SPEC-0084 AC-7). `DockerService.test.ts` › "SPEC-0084 AC-7: listContainers still returns ok when freshness throws". The view's error banner is driven only by `ok: false`, which these paths never return | PASS |
| AC-8 | compose and git at most once per project per 60 s; image inspect every refresh | `DockerFreshness.test.ts` › "runs compose and git at most once per project per 60 s (SPEC-0084 AC-8)" (calls at 0, 5 and 59 s give 1 compose and 1 git log, and 3 image inspects; a call at 61 s gives the second compose). "caches a failed source check too…" (SPEC-0084 AC-8) | PASS |

## Goal Assessment

Goal: "for docker, I would like to see when the image was last built/updated, so I don't run on
stale/oudated images and also display if I'm running the latest avaliable version".

- **"When the image was last built/updated":** every row shows the image's build age, with the
  exact UTC time on hover (AC-1).
- **"So I don't run on stale/outdated images":** a "source changed" badge flags a compose-built
  service whose code changed after the build (AC-3, AC-4). The summary line makes it hard to miss
  (AC-6).
  - Against the live stack, it caught the real case in the proposal: `oms-core` built on
    2026-11-29, commit `1f9a28d` on 2026-11-30. It also caught `oms-streaming-service`,
    `oms-exchange-simulator` and kb-server/kb-explorer, which belong to another compose project.
- **"Running the latest available version":** a "newer image" badge flags a container whose tag
  has moved on locally (AC-2).
- **Remaining gaps:**
  - Remote registry versions are out of scope. The approved proposal makes that assumption
    explicit, and the docs repeat it.
  - A service that runs an image another service builds (`oms-query` runs `oms-core:latest`) gets
    the build age but no "source changed" badge. That matches AC-5, but it is a gap against the
    spirit of the goal: `oms-query` is just as stale as `oms-core`. It is documented as a limit,
    and recorded under Follow-ups. A reader still sees the same build age on both rows, and the
    badge on `oms-core`.
- I judge the goal met for local images, with the `oms-query` case as a known, documented follow-up
  rather than a blocker.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI/Avro. Only the cockpit's internal IPC type changes. |
| P-02 | Specification before code, generated models only | N/A | No contract models. `DockerContainer` is the cockpit's own type. |
| P-03 | Never edit generated code | PASS | No generated files in the diff. `dist/` is git-ignored build output. |
| P-04 | Contracts evolve compatibly | PASS | `DockerContainer` gains only optional fields. The existing Docker tests pass unchanged. |
| P-05 | Every state change is recorded in the event log | N/A | No order state. |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database. |
| P-08 | Concurrency and idempotency are explicit | N/A | Read-only. The cache is a per-instance map, and overlapping refreshes at worst repeat a read. |
| P-09 | Commands and queries stay separate | N/A | No OMS APIs. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state. |
| P-11 | Layering and conventions | PASS | `DockerFreshness` follows `DockerService`: injected `execFile`, typed results, no throwing, JSON parsing guarded. The renderer helper is in `src/renderer/lib`. |
| P-12 | Jackson 3 only | N/A | No Java. |
| P-13 | Errors and validation follow the framework specs | PASS | Each step degrades to unset fields and logs `[docker] freshness … failed`. `listContainers` catches anything unexpected and keeps the plain rows. `docker:list` keeps its result shape. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each slice's tests were run red before the code (T-2, T-3, T-4, T-5, T-6, T-7). Every AC is mapped above. |
| P-15 | Observability | PASS | Failures are logged with `console.warn('[docker] freshness …')`, the cockpit main process's existing logging. |
| P-16 | Security | PASS | No secrets. Label and compose values go to `execFile` as arguments with no shell. Only read commands run (`inspect`, `image inspect`, `compose config`, `git log/status/rev-parse`). |
| P-17 | Simplicity and dependencies | PASS | One class, one helper, three optional fields. No new dependencies. |
| P-18 | Modules build standalone | PASS | developer-cockpit `npm run typecheck` and `npm test` exit 0 (evidence). oms-knowledge-base: okf-check has no new errors. |
| P-19 | Documentation follows behaviour | PASS | New "## Docker" section in `oms-knowledge-base/tools/developer-cockpit.md`, and the cockpit README Docker row and section, including the limits. |

## Independent Review

spec-reviewer verdict: **MET**. It proved all eight ACs and found every policy PASS or N/A, with no
material goal gap. It reproduced the live check (21 containers; oms-core, streaming-service,
exchange-simulator, oms-ui, kb-server and kb-explorer flagged; cold call 3.2 s). Findings and
resolution:

1. **[minor] Overlapping cold refreshes could both run compose and git.** The cache was written
   only after the check finished, and the view's `setInterval` doesn't wait. That broke AC-8's
   "at most once per 60 s" when a cold check outlasts the interval. **Fixed:** the cache now holds
   the in-flight promise per project. New test: `DockerFreshness.test.ts` › "overlapping refreshes
   share one source check (SPEC-0084 AC-8)", which was red before the fix and is green now.
2. **[minor] Build contexts were checked one after another,** so a slow or hanging git delayed the
   list by up to 10 s per call per context. **Fixed:** the contexts of a project are checked in
   parallel (`Promise.all`), so the delay is bounded by the slowest context, not the sum. A single
   overall time budget was not added: each command keeps the existing 10 s timeout, and AC-7 holds.
3. **[minor, speculative] `docker.io/library/…` references would never match the short RepoTags.**
   **Fixed:** both sides are normalised. New test: "matches a fully qualified Docker Hub reference
   to its short tag (SPEC-0084 AC-2)", red before and green after.
4. **[minor, process] verification.md unfilled.** It was being drafted while the review ran; this
   document resolves it.
5. **[minor, speculative] Compose profiles and shell-only environment variables aren't seen by
   `docker compose config`.** **Documented:** added to the README's "Not checked" list. Neither
   compose file in use has profiles.

The reviewer also noted that, for pulled images, the age is the upstream build time, not when the
image was pulled. That is the correct reading of "when the image was built", and the hover text
says "Built …".

After the fixes: `DockerFreshness` and `DockerService` give 21 tests passed. The live re-run still
flags the same 6 containers (3.4 s cold). `spec verify` was re-run (below).

## Automated Evidence

`evidence/last-run.json`, ran 2026-12-01T07:57:47Z after the review fixes, result **pass**:
- Modules: developer-cockpit, oms-knowledge-base.
- Policy check (changes since main, merge-base e8f56ea2): no errors, no warnings.
- `npm run typecheck`: exit 0 (evidence/developer-cockpit-1.log).
- `npm test`: exit 0. 122 files passed (1 skipped); 766 tests passed, 16 skipped
  (evidence/developer-cockpit-2.log).

Also: a live run against the local Docker stack (tasks.md Notes).

## Follow-ups

- **Flag services that run an image another service builds** (`oms-query` on `oms-core:latest`).
  Match the container's image reference to the built service's `image:` in the same compose
  project, and reuse that service's source state.
- **Optional remote registry check** for newer tags or digests (network, credentials, rate limits),
  if wanted.
- **Optional extra source paths per service** (e.g. `oms-contracts` for `oms-core`), via a cockpit
  setting or a compose label.

## Verdict

Verdict: GOAL MET
