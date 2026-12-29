---
type: Use Case
title: "Ask an AI assistant about the OMS"
description: "A developer asks an AI assistant a question about the OMS, and it answers from the knowledge base with citations."
tags: [use-case, ai-assistant, mcp, question]
status: stable
updated: "2026-12-28T23:27:55Z"
id: "UC-015"
actors: [/capabilities/actors/ai-agent.md, /capabilities/actors/developer.md]
capability: "/capabilities/knowledge-services.md"
---
# UC-015 Ask an AI assistant about the OMS

A developer asks an AI assistant a question about the OMS, and it answers from the knowledge base with citations.

Capability: [knowledge-services](../knowledge-services.md). Actors: [AI Agent](../actors/ai-agent.md), [Developer](../actors/developer.md).

## Preconditions

- The knowledge server runs and is registered with the assistant.

## Main Flow

1. The assistant searches the knowledge base, filtered by type, tag or status.
2. It reads the cited sections and follows their links.
3. It answers and names the pages it used.

## Alternative Flows

- The assistant asks for a page that has moved: it gets the current page and its new path.
- The embedding model is not available: the search uses keywords only. If it was missing when the server built its
  index, this stays so until the server is restarted.
- The question is about a live order: the assistant needs the query API, since the knowledge server has no order data.

## Postconditions

- The developer has an answer with citations.

## Requirements

- [FR-033 Serve the knowledge base to AI agents](../functional-requirements/FR-033-serve-knowledge-base.md)
- [FR-045 Serve OKF metadata and links to AI agents](../functional-requirements/FR-045-okf-aware-knowledge-tools.md)
- [FR-047 Resolve moved knowledge documents](../functional-requirements/FR-047-resolve-moved-knowledge-documents.md)
- [NFR-009 Knowledge retrieval quality](../non-functional-requirements/NFR-009-knowledge-retrieval-quality.md)
