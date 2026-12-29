---
aliases: [functional-requirements/FR-046-okf-aware-kb-explorer]
type: Requirement
title: "Browse the knowledge base by OKF type, metadata and links"
description: "The KB explorer groups concepts by type and folder, shows each document's type, status, trust tier, staleness, keys and sources, and navigates links and backlinks in the app."
tags: [functional, knowledge-services, kb-explorer, metadata, typed-relations]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-046"
priority: "should"
implementation: "implemented"
capability: "/capabilities/knowledge-services.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/sidebar.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/header.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/links.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/search.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/TreeView.tsx"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/sidebar.test.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/header.test.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/links.test.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/okf/search.test.ts"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/api/KnowledgeApiController.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/api/KnowledgeApiControllerTest.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/RelationsPanel.tsx"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-explorer/src/components/RelationsPanel.test.tsx"
---
# Browse the knowledge base by OKF type, metadata and links

What the KB explorer shows:
- sidebar *Types* view (by OKF type; capabilities by maturity, requirements FR/NFR by id) and *Folders* view (the bundle hierarchy, `index.md` as the folder entry), with status and trust filters;
- a header above each document: type, status, trust tier, stale warning, version, updated, tags, description, maturity/id/priority/implementation, the capability as a link, and the sources (bundle documents as links, `repo:` paths as text, URLs external);
- a links panel with outgoing links (broken ones struck through) and "cited by", from `GET /api/kb/documents/links`;
- a relations panel with the typed relations of the page in both directions, when the server has any;
- links inside documents open in the explorer, external links in a new tab;
- search results with title, type, status and trust, and type/tag filters.

Capability: [knowledge-services](../knowledge-services.md).
