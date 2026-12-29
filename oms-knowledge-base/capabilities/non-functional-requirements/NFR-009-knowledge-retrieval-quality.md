---
aliases: [non-functional-requirements/NFR-009-knowledge-retrieval-quality]
type: Requirement
title: "Knowledge retrieval quality"
description: "Knowledge base search returns the right document among the top five results for the evaluation queries."
tags: [non-functional, quality, search, knowledge-base]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-009"
priority: "should"
implementation: "implemented"
capability: "/capabilities/knowledge-services.md"
category: "quality"
metric: "Document recall@5 and mean reciprocal rank over the evaluation queries"
target: "recall@5 ≥ 0.90 and MRR ≥ 0.80"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/main/java/io/kbserver/index/KnowledgeIndexService.java"
  - resource: "https://github.com/tbaderts/knowledge-server/blob/main/kb-server/src/test/java/io/kbserver/index/RetrievalEvalTest.java"
  - resource: "repo:tools/retrieval-evals/oms-golden-queries.yaml"
---
# NFR-009 Knowledge retrieval quality

Knowledge base search returns the right document among the top five results for the evaluation queries.

| Category | Metric | Target |
|---|---|---|
| quality | Document recall@5 and mean reciprocal rank over the evaluation queries | recall@5 ≥ 0.90 and MRR ≥ 0.80 |

## How it is met

kb-server splits each page into sections and searches them. The golden queries, with the pages that count as a right
answer, and both floors are in `tools/retrieval-evals/oms-golden-queries.yaml`. How the index works:
[Knowledge Server](../../tools/knowledge-server.md#how-the-index-works).

## How it is verified

`RetrievalEvalTest` in the knowledge-server repository runs the queries against `oms-knowledge-base` and fails below a
floor. The command is at the top of the queries file.

## Known gaps

- The test is not part of this repository's build. Run it by hand after a larger change to the knowledge base.

Capability: [Knowledge Services](../knowledge-services.md).
