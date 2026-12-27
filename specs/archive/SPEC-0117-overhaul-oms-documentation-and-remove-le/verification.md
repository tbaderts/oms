# Verification — SPEC-0117: Overhaul OMS documentation and remove legacy content

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

The tests live in `tools/docs-check/test/`: `docs-check.test.mjs` uses fixtures, and `repo.test.mjs`
runs on the real tree. The okf-check tests are in `tools/okf-check/test/`. All of them ran in
`npm --prefix tools/docs-check test` (14/14) and `npm --prefix tools/okf-check test`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Root README sections, module links, ≥ 2 SVGs | `docs-check.test.mjs#root README: sections, module links and two SVGs`; `repo.test.mjs#the repository passes docs-check`; `node tools/docs-check/docs-check.mjs` → `0 error(s)`. The README embeds 3 SVGs from `.github/readme/` | PASS |
| AC-2 | Service and library READMEs: sections, SVG, port | `docs-check.test.mjs#service README needs sections, an SVG and the configured port`, `#library README needs purpose and usage`; repo test. Ports 8090, 8092, 8094, 8098 and 8080 match `application.yml` | PASS |
| AC-3 | SVG rules (well-formed, viewBox, no script/href/raster, background) | `docs-check.test.mjs#svg rules` (including the `on…=` event-handler case); the repo test checks all 9 real SVGs. Each was rendered in headless Chrome, and the PNGs are in `renders/` | PASS |
| AC-4 | Every link resolves; a bad fixture fails with file and rule | `docs-check.test.mjs#broken links are reported with file and rule`, `#exit code is 1 on findings and 0 when clean`, `#links inside code are not checked`; repo test | PASS |
| AC-5 | `docs/` and `ARCHITECTURE-REVIEW.md` gone; mission-control docs moved and linked | `repo.test.mjs#legacy locations are gone and mission-control docs moved` | PASS |
| AC-6 | No retired terms in live docs | `docs-check.test.mjs#retired terms in live docs, not in excluded or point-in-time docs`; repo test (RETIRED rule) | PASS |
| AC-7 | okf-check: 0 errors, 0 deprecated, 0 drift, no archive | `repo.test.mjs#knowledge base has no errors, deprecated documents or archive`; `okf-check` → `208 concepts, 0 error(s), 0 warning(s)` | PASS |
| AC-8 | Each deployable module has a KB concept sourced from it and linked | `docs-check.test.mjs#kb coverage needs a concept with repo source linked from its index`; repo test (KB-COVERAGE rule) | PASS |
| AC-9 | CI runs the check, and a violation fails the job | `repo.test.mjs#CI runs docs-check` parses `.github/workflows/build.yml`. The `docs` matrix entry runs `docs-check.mjs`, which exits 1 on any finding | PASS |

## Goal Assessment

The goal asked for four things:

1. **A professional root README with vector graphics.** It has a banner and two diagrams
   (architecture and order flow), drawn in one house style, and a modules table, a quick start
   with the dev sign-ins, and observability links.
2. **Module documentation with architecture, purpose, core features and graphics.** Every service
   module has a README with those sections and its own diagram. oms-core has two: components and
   the command pipeline. The two libraries have Purpose and Usage.
3. **A knowledge base with nothing deprecated or outdated.**
   - The archive and the withdrawn FR-034 are deleted.
   - Every drifted page went through mechanical checks against the code: identifiers, removed
     identifiers, superseded claims, pipelines, topics and `/api` paths. A second pass after the
     independent review caught what the first missed (see below and tasks.md → Drift review).
   - Contradictions found on the way were fixed, among them simulator replace support, the system
     context diagram and the technical-debt register.
4. **Legacy removed.**
   - `docs/` is gone, and its mission-control content moved to `mission-control/docs/`.
   - `ARCHITECTURE-REVIEW.md`, the chat mode, the animation scenes, the streaming `ANALYSIS.md`,
     oms-core's `readme.txt`, `FILTERED_STREAMING.md` and `oms-ui/docs/*.md` are deleted, their
     still-true content folded into the READMEs.

`tools/docs-check` in CI keeps the structure from decaying.

Left out on purpose, as the proposal's non-goals: `openwiki/` (generated) and point-in-time
assessments, ADRs and the log.

## Policy Review

The diff was reviewed with the SPEC-0116 peer session's files excluded: oms-core's `profile/*`
tests, `PreTradeLimitServiceTest` and the load-baseline assessment.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract changed. No `src/main/openapi` or `src/main/avro` outside oms-contracts. Only the oms-contracts README changed |
| P-02 | Specification before code, generated models only | N/A | Documentation only; no models written |
| P-03 | Never edit generated code | PASS | No generated code or `openwiki/` touched |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No state-change code |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging code |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No concurrent or idempotent code paths changed |
| P-09 | Commands and queries stay separate | N/A | No command or query code changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition code changed |
| P-11 | Layering and conventions | PASS | The only source edit is one doc-comment line in `RSocketStreamingService.ts`, repointing a deleted doc to the streaming README |
| P-12 | Jackson 3 only | N/A | This ticket changes no Java |
| P-13 | Errors and validation follow the framework specs | N/A | No error or validation code changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC is proven by a `node --test` test in `tools/docs-check/test/`, written before the docs (T-1 to T-8) |
| P-15 | Observability | PASS | No telemetry changed. The READMEs describe the OTLP setup as it is; the stale "Prometheus metrics" wording was removed |
| P-16 | Security | PASS | No secrets added. The READMEs document only the existing dev defaults, which are already in `keycloak/oms-realm.json` and compose |
| P-17 | Simplicity and dependencies | PASS | One new tool, `tools/docs-check`, whose only dependency is js-yaml, plus one CI matrix entry. The R10 warning is fixture text, recorded in design.md |
| P-18 | Modules build standalone | N/A | No Gradle build changed |
| P-19 | Documentation follows behaviour | PASS | The ticket is documentation. Each README was checked against its code, and the KB log has the entry |

## Independent Review

The spec-reviewer agent ran all the checks and read the READMEs and knowledge-base pages against the
code. Its verdict was **NOT MET**: one blocking finding and eight non-blocking ones. Every finding
is fixed:

| # | Finding | Resolution |
|---|---|---|
| 1 (blocking) | Re-stamped KB pages still said `commands.DLT` or `<topic>.DLT`; the real name is `<topic>.<service>.DLT` (SPEC-0077) | Fixed in message-api, NFR-005, exception-handling, glossary and target-architecture. A second sweep over every live page also fixed contract-first-codegen, exchange-simulator, admin-ui and knowledge-services (tasks.md → Drift review, "Correction after the independent review"). The Goal Assessment no longer claims a full re-read |
| 2 | oms-core README: failures go to `commands.DLT` | Now `commands.oms-core.DLT` |
| 3 | Simulator README: execId `<orderId>-F<n>` | Now a deterministic ULID per fill (SPEC-0087), with a sentence on why it is deterministic |
| 4 | Streaming README: `docker compose … oms-streaming-service` is the container name, not the service | Now `streaming-service` |
| 5 | oms-core README and SVG put redrive under `/api/query/admin/**` | Redrive is listed under `/api/command/admin/**`, in the README (features, roles, endpoints) and the SVG |
| 6 | oms-core generates 6 interfaces, not 2; price-service and oms-ui generate `MarketDataApi` | Fixed in the oms-core and oms-contracts READMEs, `CLAUDE.md`, `specs/project.md`, `.github/copilot-instructions.md` and `contract-first-codegen.md` |
| 7 | `oms_order_executions` and `ORDER_EXECUTION_TOPIC` missing from the oms-core README and SVG | Added to both |
| 8 | Diagram renders promised as evidence, but none attached | The 9 PNGs are in `renders/`; agents may not write to `evidence/` |
| 9 | RETIRED excluded ADRs and storyboards, beyond AC-6 | Exclusions narrowed to `log.md`; the check is still clean. Also added the missing `on…=` SVG test (P-14 caveat) |

**Re-review.** The same reviewer then re-checked the fixes:
- **Verdict: MET.** It confirmed all nine findings fixed in the files, with every check green.
- **A fresh sample** of ports, compose service names, admin-ui class names and endpoint paths found
  two non-blocking leftovers. Both are fixed:
  - `ui/admin-ui.md` described feature flags as a hard-coded `FEATURE_FLAGS` constant. They now
    come from `/api/config` (`oms.ui.features.*`, with the `DEFAULT_FEATURE_FLAGS` fallback), and
    the tab list now matches `App.tsx`.
  - `.github/copilot-instructions.md` named only `ExecuteApi` and `SearchApi`; it now names all
    six interfaces.
- **Gates:** the reviewer found no weakened checker or gate rule.

## Automated Evidence

`evidence/last-run.json` was written at 2026-12-11T08:35:26Z, with result **pass** and fingerprint
`95253b40aa38f3f2`. It ran after the last fix from the re-review.

- **Modules:** oms-knowledge-base, oms-core, oms-streaming-service, oms-exchange-simulator,
  oms-price-service, oms-ui, oms-contracts, oms-kafka-errors and mission-control.
- **Commands:** every one exited 0.
  - `./gradlew check` in oms-core, oms-streaming-service, oms-exchange-simulator,
    oms-price-service, oms-contracts and oms-kafka-errors.
  - `npm test` and `gradlew check` in oms-ui.
  - `npm run typecheck` and `npm test` in mission-control.
- **Full integration suite:** the first verify run (T-27) ran oms-core's integration tests
  in full (Testcontainers). Nothing oms-core builds from has changed since, so Gradle reused that
  result in the second run.
- **Policy check:** PASS, 0 errors. One R10 warning on the docs-check fixture `settings.gradle`,
  which is fixture text, as recorded in design.md.

The checks that prove the ACs are not module verify commands, so they were run on the final tree:

| Command | Result |
| --- | --- |
| `node tools/docs-check/docs-check.mjs` | `0 error(s)`, exit 0 |
| `npm --prefix tools/docs-check test` | 14/14 pass |
| `node tools/okf-check/okf-check.mjs oms-knowledge-base` | `208 concepts, 0 error(s), 0 warning(s)` |
| `npm --prefix tools/okf-check test` | 66/66 pass |

## Follow-ups

Out of scope for a documentation ticket, recorded for new tickets:
- **Port clash.** mission-control and kb-explorer both use 8097.
- **Streaming mock mode is gone.** With `KAFKA_ENABLED=false`, oms-streaming-service has no
  `EventStreamProvider` bean. Either restore a mock provider, or make the property fail fast with a
  clear message.
- **Templates.** `specs/templates/design.md` still names the removed `OrderAcceptCommandProcessor` as an
  example. The templates are gate configuration, so changing them is a human decision.
- **TD-17 code leftovers.** `useSpringBoot3` in the generator config, test files under `src/main`,
  and `$buildDir` (see the technical-debt register).
- **TD-14.** The gate configuration change is a human decision.
- **Local disk.** `oms-knowledge-base/animations/media` (about 156 MB, git-ignored) can be deleted
  by hand now that the scenes are gone.

## Verdict

Verdict: GOAL MET
