---
aliases: [oms-knowledge-base-strategy]
type: Strategy
title: "Knowledge Base Strategy"
description: "How the OMS knowledge base is organised, kept true and served to people and AI agents: the section layout, the two access channels, authoring rules for retrieval, and how freshness is checked."
tags: [knowledge-base, strategy, okf, mcp, agents]
status: stable
updated: "2026-12-28T22:45:55Z"
sources:
  - resource: "repo:tools/okf-check/okf-check.mjs"
  - resource: "repo:tools/okf-check/test/kb-content.test.mjs"
  - resource: "repo:tools/okf-check/test/kb-coverage.test.mjs"
  - resource: "repo:tools/retrieval-evals/oms-golden-queries.yaml"
---
# Knowledge Base Strategy

The knowledge base says what the OMS does, why it is built the way it is, and how the team works. Code and contracts
are the truth for *how* it behaves; the knowledge base links to them. This page explains how the bundle is organised
and which rules keep it useful for people and agents.

## Sections by question

The bundle is split by the question that a reader brings:

| Question | Section |
|---|---|
| What can the OMS do, for whom, and is it built? | [Capabilities](../capabilities/index.md): capabilities, use cases, actors, requirements |
| What is an order, what are its states and quantities, how do other systems talk to us? | [Domain](../domain/index.md): model, concepts, interfaces |
| Which framework does every flow use? | [Core OMS Framework](../framework/index.md) |
| How is the system put together and why? How do I write code that fits? | [Architecture](../architecture/index.md): context, concepts, decisions, patterns, technical debt |
| Where does it run and how do I observe it? | [Infrastructure](../infrastructure/index.md) |
| What do users see? | [User Interface](../ui/index.md) |
| Which tools help me? | [Tools](../tools/index.md) |
| How do we build and ship? | [Software Delivery](../delivery/index.md) |
| How is this knowledge base organised and checked? | [Semantic Layer](index.md) |
| What used to be true? | git history and the [log](../log.md) |

## Content rules

- **One topic, one page.** A topic that two pages describe is merged, or one of them is deleted. Capabilities link to
  the detailed specifications instead of repeating them.
- **Pages describe the present.** A gap goes into a short "Known gaps" section, and debt into the
  [technical debt register](../architecture/technical-debt/technical-debt-register.md), which holds open debt only.
- **Built or planned is always visible.** Capabilities carry `maturity`, requirements carry `implementation`, and a
  specification that describes more than is built starts with an *Implementation status* note.
- **Superseded pages are deleted.** What is still needed moves to the live page first. Git keeps the rest.
- **Reviews are not kept.** A review of the system or of the knowledge base changes the pages it is about; its open
  findings become debt entries or tickets. Measurements are not reviews: the current figures have a live page.

## Two access channels

The same files serve two channels:

| Channel | Best for |
|---|---|
| **Files** (an agent or IDE reads `oms-knowledge-base/` directly) | A known path, quick lookups next to the code |
| **MCP** ([Knowledge Server](../tools/knowledge-server.md): overview, search, read, related pages) | Questions in natural language, single sections with citations, filters by type, tag or status |

People read in the [KB Explorer](../tools/kb-explorer.md) and use the
[Developer Cockpit](../tools/developer-cockpit.md) for the capability catalogue and storyboards.

## Writing for retrieval

Search returns sections, cited as `path#anchor`. That gives these rules:

- **The description uses the reader's words.** Title, description and tags form one searchable section per page.
- **Headings name their subject.** "Order state transitions" is found, "Details" is not.
- **The first sentence says what the section covers** and names the classes, tables and topics it is about.
- **Sections stay short**, under about 1,800 characters where possible. Long ones are split or cut.
- **Link, do not repeat.** Links also give "cited by".
- **A moved page keeps its old id** in `aliases`, so links that agents and people hold still resolve.

What could be improved further is in the [Suggestions for the Semantic Layer](semantic-suggestions.md).

## Keeping the pages true

- **With each change:** every spec ticket updates the pages that its change affects (policy P-19).
- **By checks:** structure, names against the code, coverage of the code, references and search quality.
  [Schema and Constraints](schema-and-constraints.md) lists them all.
- **By warnings:** `okf-check` names pages that are old, or whose source code changed after them.
- **By full reviews:** a review that reads every page against the code moves `reviewed_since` in the
  [conventions](../okf-conventions.md). The checker then fails for each page that nobody has reviewed.
