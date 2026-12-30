---
type: Reference
title: "Schema and Constraints"
description: "Every automatic check of the knowledge base, what it protects and which tool runs it: okf-check rules, content and coverage tests against the code, check-kb-refs, the retrieval evaluation and the storyboard check."
tags: [semantic-layer, okf, checker, constraints, quality]
status: stable
updated: "2026-12-30T10:50:00Z"
sources:
  - resource: "repo:tools/okf-check/okf-check.mjs"
  - resource: "repo:tools/okf-check/check-kb-refs.mjs"
  - resource: "repo:tools/okf-check/test/okf-check.test.mjs"
  - resource: "repo:tools/okf-check/test/kb-content.test.mjs"
  - resource: "repo:tools/okf-check/test/kb-coverage.test.mjs"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/index/RetrievalEvalTest.java"
---
# Schema and Constraints

The [conventions](../okf-conventions.md) define the schema: types, keys and folders. This page lists the checks that
enforce it and what each one protects. Run them from the repository root:

```bash
node tools/okf-check/okf-check.mjs oms-knowledge-base   # the bundle rules
npm --prefix tools/okf-check test                       # rules on fixtures; content and coverage against the code
node tools/okf-check/check-kb-refs.mjs                  # references to the knowledge base from the whole repository
node tools/docs-check/docs-check.mjs                    # READMEs and links outside the bundle
```

`spec verify` runs all four for a ticket that lists the module `oms-knowledge-base`.

## Bundle rules (`okf-check`)

These rules check the structure of the bundle. A finding is an error and fails the check.

| Rule | Checks | Protects |
|---|---|---|
| `OKF-FM`, `OKF-TYPE`, `OMS-KEYS`, `OKF-STATUS`, `OMS-VOCAB` | Front matter parses; `type` is in the vocabulary; `title`, `description`, `tags`, `status` are present | Every document is typed and findable |
| `OKF-TIME`, `OKF-ACTOR` | Timestamps have an offset; actors are well-formed | Provenance can be read by tools |
| `OMS-VERIFIED` | `verified` is a list of reviews, each with an actor and a time | The trust tier rests on complete entries |
| `OMS-REL` | A [relation](../okf-conventions.md#relations-between-pages) has a known name, its target is a page, and both ends have an allowed type | The knowledge server's relations lead somewhere and mean what they say |
| `OKF-INDEX-ROOT`, `OKF-INDEX`, `OKF-LOG` | The root declares `okf_version`; every folder's `index.md` links its documents and sub-folders; the log is newest first | Nothing is orphaned; navigation works |
| `OKF-LINK` | Every link stays in the bundle and resolves | No dead links |
| `OMS-CAP` | A Capability has `maturity` and `commands`, and links at least one Requirement and one Use Case | The catalogue is complete |
| `OMS-UC` | A Use Case has a unique `UC-nnn`, actors, a capability and at least one requirement link, and is in `capabilities/use-cases/` | Use cases are traceable |
| `OMS-ACTOR` | An Actor has a `kind` and is in `capabilities/actors/` | Actors are typed |
| `OMS-REQ` | A Requirement has a unique `FR-nnn` or `NFR-nnn` in its folder, a priority, an implementation and a capability | Requirements are traceable |
| `OMS-TRACE` | Every Requirement is linked from at least one Use Case | No requirement without a reason |
| `OMS-ADR` | A Decision has a unique `ADR-nnn` that starts its file name | Decisions are citable |
| `OMS-SRC`, `OMS-PROV` | `repo:` sources exist; implemented and partial requirements cite code and a test; most structured types say who generated them | Claims point at real code |
| `OMS-REVIEWED` | `updated` is on or after `reviewed_since` | No page escapes a full review |
| `OMS-RETIRED` | Prose contains no `retired_terms` | Known-false claims cannot come back |
| `OMS-ARCHIVE` | A deprecated document names `superseded_by`; a document in `archive/` is deprecated | Readers are sent to the current page |
| `OMS-ALIAS` | `aliases` are unique and are not the id of a current document | Old ids resolve to exactly one page |

### Freshness warnings (SPEC-0064)

Warnings ask for a look at a page; all but `OMS-UNRELATED` are about its age. They are printed as `WARN` lines and never change the exit code.

| Rule | Warns when | What to do |
|---|---|---|
| `OMS-AGE` | `updated` is older than `review_after_days` (in the conventions) | Review the page and set `updated` |
| `OMS-STALE` | `stale_after` has passed | Review the page, then move `stale_after` or delete the page |
| `OMS-DEPRECATED` | A document is `deprecated` | Move what is still needed to the live page and delete it |
| `OMS-UNRELATED` | A Specification, Interface, Domain Concept, Pattern, Architecture, Component or Decision has no relation in either direction | Declare one that is true; if none is, leave the warning and add the page to the exemptions of the relations test |
| `OMS-DRIFT` | A `repo:` source was committed after the page's `updated` and after the page's own last commit | Check that the page still matches the code, then set `updated` |

A page without `repo:` sources never drifts, so give every page about code its `sources`.

`okf-check --json` prints errors, warnings and statistics. `okf-check --fix-indexes` adds the entries that
`OKF-INDEX` reports as missing; with `--dry-run` it only lists them. The developer cockpit shows all of this in its
[Health panel](../tools/developer-cockpit.md#health).

## Content checks (`kb-content.test.mjs`)

These tests compare what the pages say with the code and with the bundle's own promises.

| Test | Checks |
|---|---|
| No reviews | No review or assessment document, by type, folder or file name; `Assessment` is not in the vocabulary. The reviewer evaluation in `delivery/` is exempt, because it evaluates a live tool |
| Required topics | Each core topic (idempotence, locking, event sourcing, order tree, Kafka clients, CQRS, APIs, state machine, validation, pipelines, event log) has one page that its folder's index links |
| Class names | Every compound class name in a code span, and every type that a Java sample declares, occurs in the source code. Pages about planned work and pages about the sibling repositories are exempt |
| Debt register | It holds only open debt: each row has a severity, a place that exists, an impact and a fix; ids are unique; no section about resolved debt |
| Relations | Every page that can have a relation has one, or is exempt with a reason. Every Decision is named by a page, and every built Capability has a page that specifies it or a component it depends on. The table in the conventions equals the rule of the checker |
| Suggestions | The [Suggestions for the Semantic Layer](semantic-suggestions.md) have their ranked table with every column filled |

The class name test proves that a name exists, not that the sentence about it is true.

## Coverage against the code (`kb-coverage.test.mjs`)

These tests start from the code and look for its page.

- **Commands:** every command schema belongs to exactly one capability, and a capability is not `implemented` while one
  of its commands is not dispatched.
- **Features:** every OpenAPI path, other HTTP endpoint, RSocket route, scheduled job and UI tab is in the `features` of a capability, and
  every listed item exists. An exemption carries its reason in the test.
- **Interfaces:** every OpenAPI path, controller base path, Avro schema and Kafka topic of oms-core is documented by exactly one
  Interface (`covers`).
- **Domain:** every JPA entity and every order and cancel state is documented.
- **Navigation:** every page is reachable from the root index, and every specification and concept paper in `domain/`,
  `framework/` and `ui/` is linked from a capability.
- **Catalogue view:** the developer cockpit's scan finds every requirement.
- **Layout:** the bundle root has only the agreed folders and files.

## References from the rest of the repository (`check-kb-refs`)

It reads the markdown, source, script, YAML, JSON, XML, HTML and style files of the repository, but not, for example,
`.avsc`, `.sql` or `.alloy` files. It fails on:

- an `oms-knowledge-base/…` path that does not exist;
- a retired folder name, or an `oms-core/docs/…` path that does not exist;
- a **retired file name**: the last part of an entry in `aliases`, when no current page has that name. A page that is moved
  or replaced is therefore checked as soon as its old id is in `aliases`.

It leaves out history and tooling: spec tickets, OpenWiki, the log, the conventions, applied Liquibase changelogs and the
checker itself. In test sources it checks only the retired names, because tests build paths that do not exist.

## Search quality and storyboards

These checks live in the sibling repositories.

- **`RetrievalEvalTest`** (knowledge-server) runs the golden queries of `tools/retrieval-evals/oms-golden-queries.yaml` with
  keyword search. It fails below recall@5 of 0.90 or an MRR of 0.80, when an expected page does not exist, or when a
  top-level section has no query
  ([NFR-009](../capabilities/non-functional-requirements/NFR-009-knowledge-retrieval-quality.md)). The command is in
  [Knowledge Server](../tools/knowledge-server.md#measuring-search-quality). CI of this repository does not run it.
  Everyday-word queries, and semantic and hybrid search on request, are reported without a floor.
- **`npm run check:storyboards`** ([developer cockpit](../tools/developer-cockpit.md#storyboards)) checks the storyboards, which
  are not part of the bundle.

## Known gaps

- No check reads the meaning of a page. `reviewed_since` and `OMS-DRIFT` only say when somebody has to read it again.
- `OKF-LINK` and docs-check ignore the anchor of a link (`page.md#heading`), so a renamed heading breaks links unnoticed.
- A `verified` entry is checked for its form only. Nothing tells whether the review took place, or that the page changed since.
- `OMS-REL` cannot tell whether a relation is true.
- Tags, `names`, `category`, `metric`, `target` and `component` are not checked.
