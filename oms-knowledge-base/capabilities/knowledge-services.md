---
type: Capability
title: "Knowledge Services"
description: "Making this knowledge base available to AI assistants (MCP) and to people: search, reading, relations between pages, and the capability catalogue."
tags: [knowledge-base, documentation, search, mcp, ai-assistant, kb-explorer, catalogue]
status: stable
updated: "2026-12-30T07:50:11Z"
maturity: "implemented"
commands: []
features: []
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/KnowledgeBaseTools.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/RelationsPanel.tsx"
relations:
  dependsOn: [/tools/knowledge-server.md, /tools/kb-explorer.md, /tools/developer-cockpit.md]
---
# Knowledge Services

AI assistants and people get the same knowledge base. AI assistants use the knowledge server over MCP, people
the KB Explorer or the developer cockpit. The knowledge server is a general tool in its own
[repository](https://github.com/tbaderts/knowledge-server).

## What an AI assistant can do with the knowledge base

- **Search** by words and by meaning, filtered by the metadata of the pages.
- **Read** a page or one section.
- **Follow relations.** `getRelatedKnowledge` walks from a page to those related to it, for example from a
  capability to the pages that specify it, and from there to the decision behind them. A search can be limited to a page and its related pages (`relatedTo`).

## What a person can do with the knowledge base

- **KB Explorer:** browse by type or folder, search, and follow links, backlinks and relations.
- **Developer cockpit:** browse the catalogue of capabilities, use cases, requirements and actors, with what
  is built and what is not.

The knowledge server has no order data. An assistant that needs live orders uses the
[Query API](../domain/interfaces/query-api.md).

## Actors and use cases of knowledge services

- [UC-015 Ask an AI assistant about the OMS](use-cases/UC-015-ask-ai-assistant.md): [Developer](actors/developer.md), [AI Agent](actors/ai-agent.md)
- [UC-016 Browse the knowledge base and capability catalogue](use-cases/UC-016-browse-knowledge.md): [Developer](actors/developer.md)

## Requirements of knowledge services

- [FR-033 Serve the knowledge base to AI agents](functional-requirements/FR-033-serve-knowledge-base.md)
- [FR-045 Serve OKF metadata and links to AI agents](functional-requirements/FR-045-okf-aware-knowledge-tools.md)
- [FR-035 Browse the knowledge base in a web UI](functional-requirements/FR-035-browse-knowledge-base.md)
- [FR-046 Browse the knowledge base by OKF type, metadata and links](functional-requirements/FR-046-okf-aware-kb-explorer.md)
- [FR-047 Resolve moved knowledge documents](functional-requirements/FR-047-resolve-moved-knowledge-documents.md)
- [FR-048 Browse the capability catalogue](functional-requirements/FR-048-browse-capability-catalogue.md)
- [NFR-009 Knowledge retrieval quality](non-functional-requirements/NFR-009-knowledge-retrieval-quality.md)

## Interfaces and details of knowledge services

- [Knowledge Server](../tools/knowledge-server.md): tools, filters and settings
- [KB Explorer](../tools/kb-explorer.md)
- [Developer Cockpit](../tools/developer-cockpit.md)
- [Knowledge Base Strategy](../semantic-layer/knowledge-base-strategy.md)
- [Knowledge Base Conventions](../okf-conventions.md)

## Known gaps of knowledge services

- **Search, links and relations show the pages as they were when the server started.** Reading a page gives its
  current text. A changed or new page is found only after a restart.
