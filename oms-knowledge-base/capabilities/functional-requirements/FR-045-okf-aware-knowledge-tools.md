---
aliases: [functional-requirements/FR-045-okf-aware-knowledge-tools]
type: Requirement
title: "Serve OKF metadata and links to AI agents"
description: "The knowledge tools show each page's type, status, tags and trust tier, filter search by them, and follow links and typed relations between pages."
tags: [functional, knowledge-services, metadata, backlinks, typed-relations]
status: stable
updated: "2026-12-30T07:50:11Z"
id: "FR-045"
priority: "should"
implementation: "implemented"
capability: "/capabilities/knowledge-services.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/FrontMatter.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/OkfMetadata.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/docs/ConceptLinks.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/KnowledgeBaseTools.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/kb/RelatedKnowledgeTool.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/index/KnowledgeIndexService.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/docs/OkfMetadataTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/kb/KnowledgeBaseToolsTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/kb/RelatedKnowledgeToolTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/index/KnowledgeIndexServiceTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/docs/ConceptLinksTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/api/KnowledgeApiControllerTest.java"
---
# Serve OKF metadata and links to AI agents

What the knowledge tools do:
- front matter is parsed (SnakeYAML, safe constructor) and never indexed as text; title, description and tags are searchable;
- `searchKnowledgeBase` filters by `type`, `tag` and `status` (legacy Active/Complete/Draft mapped) and shows type, status and trust tier per hit;
- `searchKnowledgeBase` with `relatedTo` searches only one page and the pages related to it;
- `getRelatedKnowledge` lists the pages related to a page through typed relations, in both directions, up to three steps away;
- `readKnowledgeBase` starts with a metadata summary and ends with outgoing links (broken ones marked) and "cited by";
- `getKnowledgeBaseOverview` lists concepts only (no `index.md`/`log.md`), with type, status, trust and staleness;
- `GET /api/kb/documents` returns the metadata as an `okf` object for the KB explorer.

Typed relations come from a page's `relations` block and from the front matter keys named in the server setting
`KB_RELATION_KEYS`, which is empty by default. The OMS uses both
([Knowledge Graph](../../semantic-layer/knowledge-graph.md#relations-that-the-knowledge-server-follows)).

Capability: [knowledge-services](../knowledge-services.md).
