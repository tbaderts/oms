# Design — SPEC-0117: Overhaul OMS documentation and remove legacy content

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

This ticket changes documentation and a documentation checker only. The state of things today:

- **Root `README.md`** (94 lines) has an ASCII diagram and lists oms-core, oms-streaming-service and
  oms-ui only.
- **Module READMEs**: `oms-core/README.md` (219 lines), `oms-streaming-service/README.md` (224),
  `oms-ui/README.md` (182), `oms-contracts/README.md` (78), `oms-exchange-simulator/README.md` (60),
  `oms-price-service/README.md` (32). oms-kafka-errors has none.
- **Default HTTP ports** (`server.port` in each `src/main/resources/application.yml`):
  - oms-core `${SERVER_PORT:8090}`
  - oms-streaming-service `${SERVER_PORT:8092}` (RSocket on 7000)
  - oms-exchange-simulator `${SERVER_PORT:8094}`
  - oms-price-service `${SERVER_PORT:8098}`
  - oms-ui `8080`
- **Secondary module documents.** They are mostly implementation journals and quick-starts that
  duplicate or contradict the READMEs and the knowledge base:
  - `oms-ui/docs/{ARCHITECTURE,OMS_ADMIN_UI_README,ORDER_DETAIL_SCREEN_IMPLEMENTATION,QUICKSTART,QUICKSTART_OMS_UI}.md`
  - `oms-streaming-service/ANALYSIS.md`, a point-in-time code-quality analysis
  - `oms-streaming-service/docs/FILTERED_STREAMING.md`
  - `oms-core/src/main/java/org/example/oms/service/execution/README.md`, a 324-line description of
    the execution pipeline inside the source tree
- **Legacy at the root.**
  - `ARCHITECTURE-REVIEW.md` (2026-08-15) names `oms-mcp-server`, `oms-kb-explorer` and Spring Boot
    4.0.x.
  - `docs/superpowers/{specs,plans}/2026-04-04-mission-control*.md` holds mission-control's design
    and plan.
- **Copilot files in `.github/`.**
  - `.github/agents/oms.agent.md` and `.github/chatmodes/Oms.chatmode.md` promise "order data via
    MCP tools". The knowledge server has no order tools (CLAUDE.md).
  - `.github/copilot-instructions.md` is older guidance.
- **Knowledge base.** `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and
  265 warnings:
  - 264 `OMS-DRIFT` warnings across 91 documents.
  - One `OMS-DEPRECATED`: `capabilities/functional-requirements/FR-034-search-orders-for-agents.md`.
  - `archive/` holds 7 deprecated documents plus `index.md`. Live pages link into it from 8 places:
    - `architecture/assessments/architecture-convergence-assessment.md`
    - `architecture/concepts/event-streaming.md`
    - `architecture/concepts/state-store.md`
    - `architecture/decisions/ADR-003-shared-table-cqrs.md`
    - `architecture/patterns/contract-first-codegen.md`
    - `capabilities/order-query.md`
    - `delivery/ai-augmented-development.md` (two)
    - `delivery/manifesto.md`
    - `delivery/skill-profiles.md`
  - `okf-conventions.md`, `semantic-layer/knowledge-base-strategy.md`, `CLAUDE.md` and
    `delivery/ai-augmented-development.md` describe `archive/` as where superseded documents live.
  - `animations/` holds 4 Manim scenes. One is about the knowledge server, which lives in another
    repository now. No page references them, and their renders are git-ignored.
- **The okf-check tool.**
  - `tools/okf-check/okf-check.mjs` keeps archive support (`ARCHIVE_DIR`). Its `OMS-DEPRECATED`
    message says "move it there", and its `OMS-STALE` message says "or archive it".
  - CI runs it in `.github/workflows/build.yml` → job `node` → matrix entry `oms-knowledge-base`,
    with `fetch-depth: 0` and `npm ci --prefix tools/okf-check`.
- **Existing SVG house style.** `oms-knowledge-base/architecture/illustrations/target-architecture/*.svg`
  sets it:
  - a `viewBox` with `role="img"` and an `aria-label`;
  - the font stack "Segoe UI, Inter, Helvetica, Arial";
  - the palette slate `#334155`, blue `#2563EB`, amber `#D97706`, teal `#0F766E` and green
    `#16A34A`, with light fills;
  - arrow markers in `<defs>`.

**Closest example:** `tools/okf-check/`. The new checker is its sibling: an ES-module Node script,
`node --test` tests with fixtures, a README, and the same CI job. I read `specs/project.md`,
`oms-knowledge-base/okf-conventions.md` (archive and alias rules),
`semantic-layer/knowledge-base-strategy.md` and `tools/okf-check/README.md`.

## Approach

Five workstreams. Each maps to What Changes in the proposal.

### 1. Documentation checker — `tools/docs-check/` (AC-1–AC-6, AC-8, AC-9)

- `docs-check.mjs`: zero-argument run from the repository root. It reads `docs-check.config.json`,
  runs the rules, and prints one `ERROR <file> [<RULE>]: <message>` line per finding.
  - Exit codes: 0 when clean, 1 on findings, 2 on a usage or config error.
  - `--root <dir>` points it at a fixture tree for tests.
- `docs-check.config.json` declares:
  ```json
  {
    "root": { "file": "README.md", "minSvg": 2,
      "sections": ["Overview", "Architecture", "Modules", "Quick start", "Observability", "Documentation", "Development workflow"] },
    "services": { "modules": ["oms-core", "oms-streaming-service", "oms-exchange-simulator", "oms-price-service", "oms-ui"],
      "minSvg": 1, "sections": ["Purpose", "Architecture", "Core features", "Run", "Configuration"] },
    "libraries": { "modules": ["oms-contracts", "oms-kafka-errors"], "sections": ["Purpose", "Usage"] },
    "linkChecked": ["README.md", "*/README.md", "CLAUDE.md", "AGENTS.md", "specs/project.md", ".github/copilot-instructions.md", ".github/agents/*.md"],
    "retiredTerms": ["oms-mcp-server", "oms-kb-explorer", "Jaeger", "Promtail", "Spring Boot 4.0", "Qdrant", "chatmode"],
    "liveDocs": ["README.md", "*/README.md", "CLAUDE.md", "AGENTS.md", "specs/project.md", ".github/**/*.md", "oms-knowledge-base/**/*.md"],
    "liveDocsExclude": ["oms-knowledge-base/log.md"],
    "kbCoverage": { "bundle": "oms-knowledge-base", "modules": ["oms-core", "oms-streaming-service", "oms-exchange-simulator", "oms-price-service", "oms-ui"] }
  }
  ```
- **Rules.**
  - `SECTIONS`: each required section appears as a `##` heading. The match is case-insensitive, and
    the heading may carry more words, e.g. "## Quick start (Docker)".
  - `MODULE-LINKS`: the root README's Modules section links `<dir>/` for every `includeBuild('<dir>')`
    in `settings.gradle` and every key of `specs/config.json` → `modules` except `spec-tooling`.
  - `SVG-COUNT`: count the `![…](x.svg)` or `<img src="x.svg">` references that point to repository
    files.
  - `SVG-RULES`: applies to every referenced SVG.
    - Well-formed XML, checked by a small stack-based tag tokenizer (no DTD; comments and CDATA
      skipped).
    - The root is `<svg>` with a `viewBox`.
    - It contains no `<script`, no `<foreignObject`, and no `href`/`xlink:href` other than `#…`
      fragments.
    - It contains no `<image`.
    - The theme rule: the first drawn element is a full-size background `<rect>` with an opaque
      `fill`, or the file has a `@media (prefers-color-scheme: dark)` block.
  - `PORT`: a service README states `| HTTP port | \`NNNN\` |` in its "At a glance" table. The rule
    compares it with `server.port` from the module's `src/main/resources/application.yml`:
    - parse it with js-yaml `loadAll` and take the first document without
      `spring.config.activate`;
    - resolve `${VAR:default}` to the default.
  - `LINKS`: every relative Markdown link or image target in `linkChecked` files exists. The
    `#anchor` is stripped; `http(s):` and `mailto:` are ignored.
  - `RETIRED`: no `retiredTerms` entry (case-sensitive, word-bounded) in `liveDocs` minus the
    exclusions, nor in any knowledge-base file whose front matter has `point_in_time: true`.
  - `KB-COVERAGE`: for each coverage module, some bundle concept has a `resource: "repo:<module>/…"`
    in its front matter, and the `index.md` in the same folder links that concept's file.
- Dependency: `js-yaml`, which okf-check already uses. Install it with `npm ci --prefix
  tools/docs-check`.
- **CI.** Add `{ module: docs, run: "npm ci --prefix tools/docs-check && node tools/docs-check/docs-check.mjs && node --test tools/docs-check/test/" }`
  to the `node` matrix in `build.yml`. A non-zero exit fails the job, which is AC-9.

### 2. Root README and diagrams (AC-1, AC-3)

- Diagram sources go in `.github/readme/`:
  - `oms-architecture.svg`: system context. oms-ui and API clients feed oms-core (command and query
    instances). oms-core uses PostgreSQL primary to replica, the outbox relay and Kafka with the
    Schema Registry. Kafka connects to oms-streaming-service, oms-exchange-simulator and
    oms-price-service. Alloy feeds the LGTM stack.
  - `order-flow.svg`: one command end to end. The request goes to the processor, then the task
    pipeline and state machine. One transaction writes `orders`, `order_events` and `outbox`. The
    relay publishes to Kafka, and from there the streaming service delivers to the UI blotter.
  - `oms-banner.svg`: the title banner, with the name, tagline and stack badges drawn as vector
    shapes.
- New README outline:
  - banner
  - one-paragraph Overview with a feature list
  - Architecture (diagram plus 5 bullets)
  - Order flow (diagram)
  - Modules (a table: module, role, port, README link)
  - Quick start (Docker Compose, then host-native)
  - Observability (Grafana, dashboards, ports)
  - Documentation (knowledge base, openwiki, specs)
  - Development workflow (spec-driven, `buildAll`/`checkAll`, conventional commits)
  - Tech stack
- Every fact is taken from `CLAUDE.md`, `docker-compose.yml` and the module configs.

### 3. Module READMEs and diagrams (AC-2, AC-3)

- Each service gets `<module>/docs/images/<module>-architecture.svg`, which shows the module's
  internal components, its inbound and outbound interfaces and its stores. oms-core also gets
  `command-pipeline.svg` (processor → tasks → state machine → appender and outbox).
- Common README outline:
  - title and a one-line tagline
  - an "At a glance" table (HTTP port, other ports, Kafka topics in and out, database, upstream and
    downstream)
  - Purpose
  - Architecture (diagram and prose)
  - Core features
  - Run (Gradle, Docker Compose)
  - Configuration (key env vars and properties, taken from `application.yml`)
  - Testing
  - Further reading (knowledge-base links)
- The libraries oms-contracts and oms-kafka-errors get Purpose and Usage (how a service includes
  them, and the package names) plus the rules they enforce.
- **Secondary documents.**
  - Facts that are unique and still true are folded into the module README or the matching
    knowledge-base page:
    - `oms-ui/docs/ARCHITECTURE.md` goes to the README Architecture section.
    - `FILTERED_STREAMING.md` goes to `capabilities/real-time-streaming.md`.
    - `execution/README.md` goes to `capabilities/execution-processing.md` and
      `framework/task-orchestrator.md`.
    - Open findings of `ANALYSIS.md` go to `architecture/technical-debt/`.
  - Then the files are deleted:
    - `oms-ui/docs/*.md`
    - `oms-streaming-service/ANALYSIS.md`
    - `oms-streaming-service/docs/FILTERED_STREAMING.md`
    - `oms-core/src/main/java/org/example/oms/service/execution/README.md`
- **Visual style for all diagrams** (one house style, extending the target-architecture
  illustrations):
  - a white rounded background rect, which satisfies the theme rule;
  - module colours: core blue, streaming teal, simulator amber, price green, UI violet `#7C3AED`,
    infrastructure slate;
  - 12–14 px labels and a consistent arrow marker set;
  - `role="img"` and an `aria-label` that describes the picture.

### 4. Knowledge base clean-up (AC-6, AC-7, AC-8)

1. **Delete deprecated content.** Remove `archive/` (8 files) and `FR-034-search-orders-for-agents.md`,
   then fix every inbound link:
   - drop the "see also" bullet, or
   - where the sentence carries history, replace the link with "(superseded design, removed in
     SPEC-0117; see git history)".
   - Update `functional-requirements/index.md` and `index.md`.
2. **Rewrite the archive rule.**
   - In `okf-conventions.md`, `semantic-layer/knowledge-base-strategy.md`,
     `delivery/ai-augmented-development.md` and `CLAUDE.md`, a superseded document is now deleted,
     and git history keeps it. The `aliases` rules for moved documents are unchanged.
   - okf-check's messages change: `OMS-DEPRECATED` becomes "deprecated; delete it (git history keeps
     it)", and `OMS-STALE` becomes "…or delete it". Archive support stays in the tool, harmless when
     the folder is absent.
   - Its tests and README are updated to match.
3. **Resolve drift.** For each of the 91 documents:
   - list its drift sources;
   - read `git log -p <doc's updated>..HEAD -- <source>`;
   - correct the document where the change altered behaviour, names, paths or numbers;
   - set `updated` to the review time.
   The verification records, per document, "corrected" or "reviewed, no change". Documents with
   `point_in_time: true` are only re-stamped, never rewritten (out of scope).
4. **Remove orphans.** Delete `animations/` (4 `.py` scenes) and its `.gitignore` entry. The
   knowledge-server scene belongs to the knowledge-server repository; the order-flow scenes are
   superseded by the new SVG order flow. The local untracked `animations/media/` render cache (156
   MB) is not deleted by the agent. The user is told it can go.
5. **Fill gaps.** Run `KB-COVERAGE`. Expected gaps are oms-price-service and possibly oms-ui as a
   deployable module. Each gap gets a concept page in `capabilities/` or `architecture/context/`,
   with `repo:` sources, linked from its index and listed in `log.md`.
6. **Run the `RETIRED` sweep** over live knowledge-base documents, and fix every hit.

### 5. Legacy outside the knowledge base (AC-5, AC-6)

- `git mv docs/superpowers/specs/2026-04-04-mission-control-design.md mission-control/docs/design.md`.
- `git mv docs/superpowers/plans/2026-04-04-mission-control.md mission-control/docs/implementation-plan.md`.
  Fix its internal path reference, link both from `mission-control/README.md`, and delete `docs/`.
- Delete `ARCHITECTURE-REVIEW.md`. Each finding is first compared with the code and with
  `architecture/technical-debt/`. A finding that is still open and not recorded there is added to
  `technical-debt/` with a reference to the original date.
- `.github/`:
  - Delete `chatmodes/Oms.chatmode.md`. Chat modes are superseded by custom agents, and
    `agents/oms.agent.md` covers the same role.
  - Correct `agents/oms.agent.md` and `copilot-instructions.md`: no order tools, current modules,
    knowledge-server tool names.
- `CLAUDE.md`: remove the SPEC-0031 migration note, fix the archive sentence, bump "Last Updated".
  `AGENTS.md` and `specs/project.md` are fixed where they are stale.

```mermaid
flowchart LR
  cfg[docs-check.config.json] --> chk[docs-check.mjs]
  chk -->|SECTIONS / MODULE-LINKS / SVG / PORT| rd[README.md + module READMEs]
  chk -->|LINKS| ld[CLAUDE.md, AGENTS.md, project.md, .github]
  chk -->|RETIRED / KB-COVERAGE| kb[oms-knowledge-base]
  okf[okf-check.mjs] -->|0 errors, 0 DRIFT, 0 DEPRECATED| kb
  ci[build.yml node job] --> chk & okf
```

## Contract Changes

None. No OpenAPI or Avro file changes; this ticket touches documentation and a Node tool only.

## Data & Persistence

None. No entities, tables or changelogs change.

## Events & Messaging

None. No events, outbox messages or topics change.

## Domain, State & Orchestration

None. No state machine, task or validation changes. Where documentation disagrees with the code,
the documentation is corrected to match the code. If the code looks wrong, a follow-up note is
added to the ticket log, and the code is not changed here.

## Alternatives & Decisions

- **Diagrams as hand-authored SVG**, not Mermaid in the README and not exported images.
  - Mermaid renders on GitHub, but its look is generic and its layout is hard to control. That
    misses the "professional look" in the goal.
  - Excalidraw and draw.io exports embed fonts or raster data and are hard to diff.
  - Hand-written SVG matches the existing target-architecture illustrations, diffs cleanly, and is
    small.
  - Rejected: Mermaid (look), PNG (not vector, as the goal says), external diagram services
    (unavailable offline, CSP).
- **Opaque white background** in every SVG rather than `prefers-color-scheme` styles. It is the
  simplest way to stay legible in GitHub dark mode, and it is the existing house style. The checker
  accepts either.
- **Diagram location:** `.github/readme/` for root assets and `<module>/docs/images/` per module.
  Root `docs/` is being retired as legacy, and `.github/` is the conventional home for repo-level
  presentation assets.
- **Delete `archive/`** rather than keep it hidden, as the goal says ("remove deprecated content").
  Git history is the archive. The okf-check archive support stays, so the tool needs no structural
  change.
- **Delete secondary module documents** after folding their content in, rather than updating them.
  Two homes for the same fact are what produced the drift. The README covers the module overview,
  and the knowledge base covers behaviour.
- **A new checker, not an okf-check extension.** okf-check validates one OKF bundle, while these
  rules span READMEs, `.github` and configs. Mixing them would blur its contract. The new tool
  reuses okf-check's layout and its only dependency, `js-yaml`, which is already in the repository
  (P-17).
- **No XML parser dependency.** A stack-based well-formedness check is enough for hand-written SVG
  and keeps the tool to one dependency. Rejected: `fast-xml-parser` (a new dependency for one rule)
  and jsdom (heavy).
- **Build change (P-17):** one new matrix entry in `.github/workflows/build.yml`. No Gradle changes.
- **Changed during implementation: the R10 warning is a test fixture.** The policy check warns
  about `tools/docs-check/test/fixtures/valid/settings.gradle`. It is fixture text that
  the PORT and MISSING rules read, not a build file. Gradle never sees it, and no real
  `settings.gradle` changes.
- **Changed during implementation: an extra KB correction.** The exchange simulator page listed
  replace (35=G) as not covered, while its own §2 documents it (SPEC-0023). The limitation now names
  only busts, corrections, DAY/GTD expiry and FOK.

## Risks & Mitigations

- **The drift review is large: 91 documents.** The cost is mitigated by working section by section
  with the source diffs. The risk is a rubber-stamp re-dating; that is mitigated because the
  verification lists the outcome per document, and the reviewer samples corrected and unchanged
  documents against the code.
- **Deleting the archive loses context that live pages relied on.** Mitigated: each inbound link is
  reviewed, and any reasoning that is still needed is moved into the live page before the deletion.
- **Retired-term false positives,** for example "Jaeger" in a valid history sentence. ADRs, `log.md`
  and `point_in_time` documents are excluded. Any other hit is rephrased, because live documents
  describe the present.
- **The `PORT` rule is brittle** if a README's table format drifts. The format is fixed in the
  outline and covered by a fixture test.
- **The checker in CI fails future PRs** that add a broken link. That is the intent. The message
  names the file and the rule.
- **Drift returns after any later code commit.** That is expected: drift is a warning, and AC-7 is
  proven at verify time. The permanent CI checks stay at 0 errors, no deprecated documents and no
  archive.
- **Parallel sessions** touch knowledge-base pages (SPEC-0116 has uncommitted assessment pages).
  Point-in-time assessments are out of scope. Before the drift pass, run `git status`, and leave
  another ticket's files alone.

## Test Strategy

All tests use Node's `node --test` in `tools/docs-check/test/` with fixture trees in
`tools/docs-check/test/fixtures/`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + repo | `docs-check.test.mjs#root README: sections, module links and two SVGs` (fixture `valid`); `repo.test.mjs#the repository passes docs-check` | Fixture: a missing section, an unlinked module, or only 1 SVG each give `SECTIONS`, `MODULE-LINKS`, `SVG-COUNT`. Repo: `docs-check.mjs` exits 0 on the real tree. |
| AC-2 | unit + repo | `docs-check.test.mjs#service README needs sections, an SVG and the configured port`; `#library README needs purpose and usage`; `repo.test.mjs#the repository passes docs-check` | A port mismatch against the fixture `application.yml` (with `${SERVER_PORT:n}`) gives `PORT`. A missing Usage section gives `SECTIONS`. The real tree passes. |
| AC-3 | unit + repo | `docs-check.test.mjs#svg rules` (fixtures `script.svg`, `external-href.svg`, `raster.svg`, `no-viewbox.svg`, `malformed.svg`, `transparent.svg`, `dark-media.svg`) | Each bad SVG gives `SVG-RULES` with its reason. `dark-media.svg` and an opaque-background SVG pass. The repo test covers the real SVGs. |
| AC-4 | unit + repo | `docs-check.test.mjs#broken links are reported with file and rule`; `#exit code is 1 on findings and 0 when clean` | A fixture README with `[x](missing.md)` makes the check print `ERROR README.md [LINKS]` and exit 1. Anchors and http links are ignored. |
| AC-5 | repo | `repo.test.mjs#legacy locations are gone and mission-control docs moved` | `docs/` and `ARCHITECTURE-REVIEW.md` do not exist. `mission-control/docs/design.md` and `implementation-plan.md` exist, and `mission-control/README.md` links both. |
| AC-6 | unit + repo | `docs-check.test.mjs#retired terms in live docs, not in excluded or point-in-time docs`; repo test | A term in a live fixture doc is reported as `RETIRED`. The same term in `log.md`, an ADR or a `point_in_time` doc is not. The real tree is clean. |
| AC-7 | repo + command evidence | `repo.test.mjs#knowledge base has no errors, deprecated documents or archive`; verify-time `node tools/okf-check/okf-check.mjs oms-knowledge-base --json` saved as evidence | The test asserts okf-check `--json` gives `errors.length === 0`, no `OMS-DEPRECATED`, no `status: deprecated` document and no `archive/`. The verify run additionally shows 0 `OMS-DRIFT` (see Risks for why drift is not asserted permanently). The okf-check tests (`tools/okf-check/test/okf-check.test.mjs`) cover the new messages. |
| AC-8 | unit + repo | `docs-check.test.mjs#kb coverage needs a concept with repo source linked from its index` | A fixture bundle without a concept for a module gives `KB-COVERAGE`. A concept that exists but is missing from its folder index also gives `KB-COVERAGE`. The real tree passes. |
| AC-9 | CI config | `repo.test.mjs#CI runs docs-check` | It parses `.github/workflows/build.yml` with js-yaml and asserts that the `node` job's matrix has an entry whose `run` invokes `tools/docs-check/docs-check.mjs`. The job's step runs `${{ matrix.run }}` without `continue-on-error`. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract files are touched. |
| P-02 | Specification before code, generated models only | n/a | No API or model code. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated` or `openwiki/` (generated) is edited. |
| P-04 | Contracts evolve compatibly | n/a | No contract change. |
| P-05 | Every state change is recorded in the event log | n/a | No runtime behaviour change. |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging code. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | n/a | No runtime code. |
| P-09 | Commands and queries stay separate | n/a | No runtime code. Documentation describes the existing separation. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No runtime code. |
| P-11 | Layering and conventions | comply | The new tool mirrors `tools/okf-check/` (script, config, `test/` with fixtures, README). |
| P-12 | Jackson 3 only | n/a | No Java code. |
| P-13 | Errors and validation follow the framework specs | n/a | No API errors. The tool uses okf-check's `ERROR <file> [<RULE>]` format and exit codes. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Fixture tests for every rule are written before the rule. Repo tests prove AC-1–AC-9 on the real tree. AC-7 drift is additionally shown by okf-check output at verify. |
| P-15 | Observability | n/a | No services change. The README documents the existing observability. |
| P-16 | Security | comply | SVGs are checked for `<script>`, `foreignObject` and external `href`. No secrets in docs; the README cites `$GF_SECURITY_ADMIN_PASSWORD` by name only. |
| P-17 | Simplicity and dependencies | comply | One tool with one dependency (`js-yaml`, already used by okf-check) and no XML library. One CI matrix entry. Removes about 20 legacy files. |
| P-18 | Modules build standalone | comply | No Gradle changes. Each module's README documents its standalone build. |
| P-19 | Documentation follows behaviour | comply | This ticket is the documentation. Every drifted knowledge-base page is reconciled with the code, and `log.md` records the change. |

## Knowledge Base Updates

- `archive/` (all 8 files) and `capabilities/functional-requirements/FR-034-search-orders-for-agents.md`
  are deleted. `index.md` and `functional-requirements/index.md` are updated.
- Inbound archive links are removed or replaced in:
  - `architecture/assessments/architecture-convergence-assessment.md`
  - `architecture/concepts/event-streaming.md`
  - `architecture/concepts/state-store.md`
  - `architecture/decisions/ADR-003-shared-table-cqrs.md`
  - `architecture/patterns/contract-first-codegen.md`
  - `capabilities/order-query.md`
  - `delivery/ai-augmented-development.md`
  - `delivery/manifesto.md`
  - `delivery/skill-profiles.md`
- `okf-conventions.md` and `semantic-layer/knowledge-base-strategy.md`: deprecated documents are
  deleted, and git history keeps them.
- `animations/` is deleted.
- All 91 `OMS-DRIFT` documents are corrected or re-stamped after review.
- Folded-in content goes to:
  - `capabilities/real-time-streaming.md` (filtered streaming)
  - `capabilities/execution-processing.md` and `framework/task-orchestrator.md` (execution
    pipeline)
  - `architecture/technical-debt/` (open findings from `ARCHITECTURE-REVIEW.md` and the
    streaming `ANALYSIS.md`)
- New concept pages for the modules that `KB-COVERAGE` finds missing (expected: oms-price-service).
- `tools/mission-control.md` links `mission-control/docs/`.
- `log.md` gets a SPEC-0117 entry.
