# Proposal — SPEC-0117: Overhaul OMS documentation and remove legacy content

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The ticket Goal asks for four things: a professional root README with vector graphics, better module
documentation with graphics, a knowledge base without deprecated or outdated content, and removal of
legacy documentation across the repository. Today:

- **Root `README.md`** (94 lines) is what GitHub visitors see first. It lists only three of the
  deployable modules: oms-exchange-simulator, oms-price-service, oms-contracts, oms-kafka-errors and
  mission-control are missing. Its architecture picture is an ASCII box diagram that shows neither the
  outbox, the query replica, the exchange simulator, the price service nor the LGTM stack.
- **Module READMEs** vary widely: oms-price-service has 32 lines, oms-kafka-errors has none,
  oms-core and oms-streaming-service have more than 200 lines. None has a diagram, and none follows a
  common structure (purpose, architecture, features, run, configuration).
- **Knowledge base**: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors but
  265 warnings. 264 of them are `OMS-DRIFT` across 91 documents: a source file changed after the
  document was last reviewed. One is `OMS-DEPRECATED`: `FR-034-search-orders-for-agents.md` is
  deprecated but sits outside `archive/`. `archive/` still holds 7 superseded documents. The Manim
  scenes in `animations/` are not referenced by any page.
- **Legacy outside the knowledge base**:
  - `ARCHITECTURE-REVIEW.md` (2026-08-15) describes modules that no longer exist here
    (`oms-mcp-server`, `oms-kb-explorer`) and Spring Boot 4.0.x.
  - `docs/superpowers/` holds the mission-control design and plan, away from mission-control.
  - `CLAUDE.md` still carries a migration note about the retired Jaeger, Prometheus and Promtail
    containers.

Doing nothing costs three things. New readers form their first impression from an incomplete
README. Agents and humans keep reading documents that contradict the code, because 91 knowledge-base
pages are unverified against their sources. Retired module names keep surfacing in search.

## What Changes

- The root `README.md` is rewritten. It has a clear structure (overview, architecture, modules,
  quick start, observability, documentation, development workflow) and embeds SVG diagrams committed
  to the repository: at least a system architecture overview and an order flow.
- Each service module gets a README with a common structure: purpose, architecture, core features,
  run and configuration. Each embeds at least one SVG diagram. The service modules are oms-core,
  oms-streaming-service, oms-exchange-simulator, oms-price-service and oms-ui.
  - The libraries oms-contracts and oms-kafka-errors get a shorter README with purpose and usage.
    oms-kafka-errors gets one for the first time.
- The knowledge base:
  - Deprecated documents are deleted, `archive/` included. Git history keeps them.
  - Every `OMS-DRIFT` document is reviewed against its sources, and then corrected or re-stamped.
  - Gaps are filled where a deployable module has no knowledge-base page.
  - Content that has no purpose any more is removed or brought up to date, for example the
    unreferenced animation scenes.
- Legacy outside the knowledge base is removed:
  - `docs/` is gone. The mission-control design and plan move next to mission-control.
  - `ARCHITECTURE-REVIEW.md` is gone from the root. Any finding still relevant is carried into the
    knowledge base.
  - Retired names and stale instructions are removed from live documentation, `CLAUDE.md` included.
- A documentation check (a script) enforces the structural rules below, and CI runs it.
- No runtime behaviour, API, message or data changes. Nothing is **BREAKING**.

## Scope

### In scope

- The root `README.md`, and the README of every module listed above, plus mission-control's links
  to its relocated design documents.
- The SVG diagrams those READMEs embed, committed as source files in the repository.
- The whole `oms-knowledge-base/` folder: deleting deprecated documents, resolving drift, filling
  gaps and removing orphans.
- `docs/`, `ARCHITECTURE-REVIEW.md`, and outdated statements in `CLAUDE.md`, `AGENTS.md` and
  `specs/project.md`.
- A documentation check script with a test, run in CI.

### Out of scope

- `openwiki/`: it is generated and must never be hand-edited. The scheduled OpenWiki workflow
  refreshes it.
- Archived spec tickets under `specs/archive/`: they are historical records.
- `oms-knowledge-base/log.md` and documents marked `point_in_time: true`, such as dated assessments.
  These are records of what was true at a date, and they are not rewritten.
- Code, contract, configuration or behaviour changes. Where a document is wrong because the code is
  wrong, a follow-up ticket is raised instead.
- The knowledge-server repository and its `kb-explorer` UI.
- Storyboards (`oms-knowledge-base/storyboards/`): they belong to the developer cockpit and are
  outside the knowledge-base bundle.
- Raster screenshots and animated media.

## Acceptance Criteria

- **AC-1** — Given the repository after this change, when the documentation check runs on the root
  `README.md`, then it finds these sections: overview, architecture, modules, quick start,
  observability, documentation and development workflow.
  - The modules section links every module directory in `settings.gradle` and `specs/config.json` →
    `modules` (except `spec-tooling`).
  - The README embeds at least two repository-local `.svg` files.
  - The check exits 0.
- **AC-2** — Given each service module (oms-core, oms-streaming-service, oms-exchange-simulator,
  oms-price-service, oms-ui), when the documentation check runs on its `README.md`, then the README
  has the sections purpose, architecture, core features, run and configuration, and embeds at least
  one repository-local `.svg`.
  - The HTTP port the README states equals the default `server.port` in that module's
    `application.yml`.
  - oms-contracts and oms-kafka-errors each have a `README.md` with the sections purpose and usage.
- **AC-3** — Given any `.svg` embedded by the READMEs above, when the documentation check reads it,
  then it passes these rules:
  - it is well-formed XML with a `viewBox`;
  - it contains no `<script>`, no external `href`, and no embedded raster `<image>`;
  - it declares a background, or styles for both light and dark colour schemes, so it reads in
    GitHub's light and dark themes.
- **AC-4** — Given the root README, the module READMEs, `CLAUDE.md`, `AGENTS.md` and
  `specs/project.md`, when the documentation check resolves every relative link and image path, then
  every target exists.
  - Given a fixture README with a broken link, an SVG containing `<script>` or a README missing a
    required section, the check exits non-zero and names the file and the rule. A test proves this.
- **AC-5** — Given the repository after this change, when it is listed, then `docs/` and the root
  `ARCHITECTURE-REVIEW.md` no longer exist.
  - The mission-control design and implementation plan exist under `mission-control/`, and
    `mission-control/README.md` links them.
- **AC-6** — Given live documentation, when the documentation check searches it for a list of
  retired terms, then it finds none.
  - Live documentation means every README above, `CLAUDE.md`, `AGENTS.md`, `specs/project.md` and
    `oms-knowledge-base/`, excluding `log.md` and `point_in_time` documents.
  - The retired terms are at least `oms-mcp-server`, `oms-kb-explorer`, `Jaeger`, `Promtail` and
    `Spring Boot 4.0`.
- **AC-7** — Given the knowledge base after this change, when
  `node tools/okf-check/okf-check.mjs oms-knowledge-base` runs, then it reports 0 errors, 0
  `OMS-DEPRECATED` and 0 `OMS-DRIFT` warnings. No document has `status: deprecated`, and `archive/`
  no longer exists.
  - Old paths of deleted documents that live pages linked to are either re-pointed or removed, so
    the link checks stay at 0 errors.
- **AC-8** — Given each deployable module built from this repository (oms-core,
  oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui), when the knowledge base
  is searched for a concept whose `repo:` sources include a path in that module, then at least one
  exists, and the knowledge-base index links it.
- **AC-9** — Given a push or pull request, when CI runs, then the documentation check runs, and a
  violation fails the job.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-contracts, oms-kafka-errors, mission-control (documentation only) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none at runtime. The knowledge server indexes fewer, more accurate documents, and deleted archive paths stop resolving. |
| Knowledge base | All sections reviewed. `archive/` deleted. The 91 drifted documents corrected or re-stamped. `index.md`, the section indexes and `log.md` updated. |

## Open Questions

- [resolved] Does "oms\docs (content here still needed)" mean the content must be kept, or is it a
  question of whether it is still needed? → assumption: keep the content. The mission-control
  design and plan move under `mission-control/` (linked from its README), and `docs/` is deleted.
  This is reversible from git history.
- [resolved] Does "remove deprecated content" mean deleting `archive/` outright, or keeping it
  hidden? → assumption: delete it, as the goal asks. Git history preserves every document. Old
  `aliases` that point into the archive go with it.
- [resolved] Should `ARCHITECTURE-REVIEW.md` be moved or deleted? → assumption: delete it from the
  root. Findings that are still open and not already in
  `architecture/assessments/architecture-review-2026-10-30.md` or `architecture/technical-debt/` are
  carried there. Everything else is superseded.
- [resolved] Should the Manim `animations/` scenes stay? → assumption: the design decides. They
  stay, linked from a page, if they depict the current architecture. Otherwise they are deleted.
- [resolved] Where do the SVGs live, and how are they made? → assumption: hand-authored SVG source
  next to the README that uses them (a module's `docs/images/`, a root `.github/assets/` or similar;
  fixed in the design). They follow one shared palette and typography, so the set looks consistent.
- [resolved] "Professional look" cannot be fully tested automatically. → assumption: the ACs check
  structure, validity and theme legibility. The requester judges the visual quality when reviewing
  the verification, and rendered previews of each diagram are attached as evidence.
- [resolved] Does a drifted document always need content changes? → no. Each one is checked against
  the source commits that triggered the warning. It is corrected where it is wrong, and its
  `updated` stamp is refreshed in either case. The verification records which documents changed.
