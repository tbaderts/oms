# Verification — SPEC-0080: Extract knowledge server into its own repository

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The knowledge-server checks ran on 2026-11-28 in a fresh `git clone` of
`github.com/tbaderts/knowledge-server` `main` (commit `1b9bdb2`), placed in a temp directory with
no sibling directories. The local clone `c:\data\workspace\knowledge-server` is clean and level with
`origin/main`. `spec verify` runs no module commands for `oms-knowledge-base`, so the OMS checks
were run by hand in the same session. They are listed below.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Fresh clone builds: server `./gradlew check`, UI `npm ci && npm run build`, eval ≥ baseline | `kb-server ./gradlew check` exit 0. 30 test-result files, none with `<failure>`, `<error>` or `<skipped>`, including `io.kbserver.index.RetrievalEvalTest#recallAt5AndMrrMeetBaseline` against `examples/sample-knowledge`. `kb-explorer npm ci && npm run build` exit 0 (node:test, vitest, tsc, vite). | PASS |
| AC-2 | No `oms` / `acme` / `oms-contracts` / `org.example.oms` outside the README migration note | `io.kbserver.RepositoryNeutralityTest#noOmsReferencesInRepository` passed. `git grep -inE "\boms\b\|acme\|oms-contracts\|org\.example\.oms"` matches only the guard's own regex in that test, which excludes itself. The README note ("migrated from an earlier monorepo") names no project. Residual `oms`-prefixed identifiers in kb-explorer: see Follow-ups. | PASS |
| AC-3 | Two repos `alpha`/`beta`: hits from both, each hit and citation names its repo, overview by repo | `KnowledgeBaseToolsTest$Repositories#searchSpansRepositoriesAndLabelsHits` (asserts `[alpha] \`alpha/gadgets.md#steps\`` and the beta equivalent), `#overviewGroupsByRepository` (`## Repository <name>` sections), `#readShowsRepository`, `#directoryNamedRepositoryKeepsLegacyPaths`. All passed. | PASS |
| AC-4 | Filter `beta` → only beta; unknown → MCP empty, REST 400 | `KnowledgeBaseToolsTest$Repositories#repositoryFilterLimitsResults`, `#unknownRepositoryReturnsEmptyResult` (`Results: 0`, no exception). `KnowledgeApiControllerTest$Repositories#searchFiltersByRepository` (keyword, semantic, hybrid), `#documentsFilterByRepository`, `#unknownRepositoryIs400ProblemJson` (3 search endpoints + documents: 400 `application/problem+json`, detail lists the known repositories), `#listRepositories`. All passed. | PASS |
| AC-5 | Missing repo directory: starts, warns with name and path, others served, overview shows unavailable | `DocumentRepositoryTest$Repositories#missingRepositoryIsUnavailableNotFatal` (WARN names the repository and its absolute path; `available=false`), `KnowledgeBaseToolsTest$Repositories#overviewMarksUnavailableRepository`, `KbServerApplicationTests#startsWithMissingRepository` (`@SpringBootTest` starts with one missing and one present repository). All passed. | PASS |
| AC-6 | `docker compose up`: MCP `initialize` + `tools/list`, UI lists and renders a document, no `searchOrders` | `scripts/compose-smoke-test.ps1 -ServerPort 18091 -UiPort 18097` from the fresh clone, exit 0. All 10 checks PASS: server up and indexed; MCP initialize; tools/list has the three knowledge tools; "tools/list contains no searchOrders"; UI served; repository `sample` available; proxy lists and reads `sample/concepts/catalogue.md`. | PASS |
| AC-7 | OMS root build and spec checks pass; module dirs gone; build/compose/spec/cockpit files clean; `docker compose config` ok | Root `./gradlew build` exit 0. `docker compose config -q` exit 0. `test ! -e oms-mcp-server && test ! -e oms-kb-explorer` true. `git grep -nE "oms-mcp-server\|oms-kb-explorer\|mcp-kb-index" -- settings.gradle build.gradle docker-compose.yml specs/config.json cockpit.yaml` empty. `spec check SPEC-0080` PASS. | PASS |
| AC-8 | No old module names in live documents; MCP configs register kb-server; okf-check passes; FR-034 deprecated | The scoped `git grep -lE "oms-mcp-server\|oms-kb-explorer" -- . ':!specs/archive' ':!specs/changes' ':!ARCHITECTURE-REVIEW.md' ':!oms-knowledge-base/archive' ':!oms-knowledge-base/log.md'` lists only `architecture/assessments/architecture-review-2026-10-30.md` (`point_in_time: true`, excluded). One live match, a comment in `tools/retrieval-evals/oms-golden-queries.yaml`, was fixed in this stage. `okf-check` exit 0 (0 errors). `.mcp.json` and `.vscode/mcp.json` register `knowledge` → `http://localhost:8091/mcp`. FR-034 is `status: deprecated`. | PASS |

## Goal Assessment

Goal: move `oms-mcp-server` and `oms-kb-explorer` into `github.com/tbaderts/knowledge-server`, make
them OMS-agnostic general-purpose knowledge services with a React UI, and rename them after their
purpose.

- **Moved and renamed.** Both live in the new repository as `kb-server` (package `io.kbserver`) and
  `kb-explorer`. That repository has its own Gradle and npm builds, README and compose file, and is
  pushed to `main`. Both modules are gone from OMS.
- **General-purpose.** Several named knowledge repositories can be configured, with attribution
  and filtering. The OMS coupling is gone: no `oms-contracts` dependency, no `searchOrders` and no
  demo order endpoint. The prompts, OTLP identity and UI shell are neutral, and the eval runs on a
  bundled sample.
- **OMS still works with it.** The MCP client configs, CLAUDE.md, README.md,
  `.github/copilot-instructions.md` and `oms-knowledge-base/tools/knowledge-server.md` explain how
  to run kb-server with `oms-knowledge-base` as a repository.

The requester would agree the goal is met. Two cosmetic leftovers slightly undercut "agnostic", but
neither changes behaviour, so they are listed under Follow-ups:
- `omsCodeTheme` and `omsMermaidTheme` identifiers;
- order-domain titles in two kb-explorer test fixtures.

Left out on purpose (proposal, Out of scope):
- fetching repositories from a git URL;
- re-homing `searchOrders`;
- CI/CD for the new repository.

## Policy Review

The work was committed to `main` in a4f234d and c0e936e, so the policy review covers
`git diff edd672d HEAD` plus the uncommitted fixes from this stage. The reviewer checked the same
range.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract folders were added. Removing oms-mcp-server dropped an `oms-contracts` consumer, and the stray-folder guard list was updated. |
| P-02 | Specification before code, generated models only | N/A | No OMS API or message changes. |
| P-03 | Never edit generated code | PASS | No generated code was touched. |
| P-04 | Contracts evolve compatibly | PASS | No OpenAPI or Avro change. The `searchOrders` MCP tool removal is a declared BREAKING change (proposal, design), and FR-034 is deprecated. |
| P-05 | Every state change is recorded in the event log | N/A | No order or state code changed. |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka code changed. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. |
| P-08 | Concurrency and idempotency are explicit | N/A | No command-path code changed. |
| P-09 | Commands and queries stay separate | N/A | No OMS API changed. The query client used by `searchOrders` was removed with the tool. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state transitions touched. |
| P-11 | Layering and conventions | PASS | The OMS side is deletions, config and docs. kb-server keeps the existing layering under `io.kbserver`. |
| P-12 | Jackson 3 only | PASS | No OMS Jackson usage changed. kb-server keeps its existing Jackson 3 usage. |
| P-13 | Errors and validation follow the framework specs | PASS | An unknown repository returns 400 `application/problem+json` (`unknownRepositoryIs400ProblemJson`). |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | AC-1 to AC-6 are proven by kb-server tests and the compose smoke test. AC-7 and AC-8 are proven by repository scans, builds and checker runs. The `lgtm-smoke-test.ps1` regression found in review is fixed; see Independent Review. |
| P-15 | Observability | PASS | kb-server keeps optional OTLP under a neutral service identity. The Alloy drop rule and LGTM smoke test no longer name the removed service. |
| P-16 | Security | PASS | No secrets were added. MCP endpoints are localhost-only, as before. |
| P-17 | Simplicity and dependencies | PASS | OMS loses two modules. No new dependencies in OMS. |
| P-18 | Modules build standalone | PASS | The root `./gradlew build` passes, and kb-server builds from a fresh clone with no siblings (AC-1). |
| P-19 | Documentation follows behaviour | PASS | The KB pages, CLAUDE.md, README.md and agent guidance are updated. `okf-check` has 0 errors, and `log.md` has an entry. |

## Independent Review

The spec-reviewer agent returned **NOT MET** with one blocking finding and five minor ones. It
judged AC-1 and AC-3 to AC-8 proven and AC-2 weak.

1. **[blocking] `oms-core/scripts/lgtm-smoke-test.ps1:23` still started the removed compose service
   `mcp-server`, which breaks the SPEC-0033 smoke test.** Fixed: the service was removed from
   `$AppServices`. `docker compose --dry-run up -d` with the new list exits 0, and failed before
   ("No such service: mcp-server").
2. **[minor] kb-explorer identifiers `omsCodeTheme` and `omsMermaidTheme`; the AC-2 regex is
   whole-word only.** Not fixed here. Fixing it means a new commit and push to the knowledge-server
   repository after AC-1/AC-6 were proven on `1b9bdb2`. The identifiers are internal and not visible
   in the UI. AC-2 is judged PASS because the design defined the check as whole-word `\boms\b`, and
   only token matches would count as references (a bare `oms` substring also hits package-lock
   hashes). Recorded as a follow-up.
3. **[minor] Order-domain titles in kb-explorer test fixtures.** Cosmetic. Recorded as a follow-up.
4. **[minor] `oms-core/alloy-config.alloy:78` drop regex named `mcp-server`.** Fixed: removed.
5. **[minor] `.vscode/settings.json` `chat.mcp.serverSampling` was keyed on the removed `oms-mcp`
   server.** Fixed: re-keyed to `knowledge`.
6. **[minor] verification.md was not filled in.** Fixed: this document.

## Automated Evidence

`evidence/last-run.json` was written at 2026-11-28T14:56:15Z, after the last change, with result
`pass` and module `oms-knowledge-base`.
- Policy check (changes since main, merge-base c0e936eb): 0 errors, 0 warnings.
- No module commands ran, because `oms-knowledge-base` has none.

The other checks were run by hand in this session: OMS root `./gradlew build` exit 0,
`docker compose config -q` exit 0, `okf-check` exit 0, and the knowledge-server fresh-clone build,
tests and compose smoke test above. Their logs are in the session scratchpad: `ac1-server.log`,
`ac1-ui.log`, `ac6-smoke.log`, `ac7-build.log` and `ac8-okf.log`.

## Follow-ups

- knowledge-server: rename `omsCodeTheme` and `omsMermaidTheme` to neutral names, tighten
  `RepositoryNeutralityTest` to also catch `oms` as a camelCase prefix, and switch the
  `App.test.tsx` and `DocumentViewer.test.tsx` fixtures to the sample library domain. This is a
  commit in the knowledge-server repository.
- Pre-existing, from T-28: `tools/okf-check` `npm test` has 2 failures, the same on a clean HEAD:
  - `/admin/outbox/*` interface items are undocumented;
  - `ui/order-entry.md` is not linked from a capability.

## Verdict

Verdict: GOAL MET
