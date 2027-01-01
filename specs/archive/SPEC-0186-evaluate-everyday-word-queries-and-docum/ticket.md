---
id: SPEC-0186
title: Evaluate everyday-word queries and document search exclude
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0186 — Evaluate everyday-word queries and document search exclude

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Bring the results of knowledge-server ticket KS-0019 into the oms repository. 1. Add the 30 everyday-word queries that KS-0019 measured (oms-queries.yaml in its ticket folder in ../knowledge-server/specs/archive) to tools/retrieval-evals/oms-golden-queries.yaml under the key everyday, so that the retrieval evaluation reports them separately; the 52 golden queries and the floors stay as they are. 2. Document in the knowledge base how a repository leaves folders out of search (KB_REPO_SEARCH_EXCLUDE), that storyboards should be left out for the OMS, and how to run the evaluation with embeddings. 3. Correct the pages that describe semantic search or suggest improvements to it with the figures and the two rejected experiments of KS-0019. Reference figures of 2026-12-30: everyday recall@5 0.333 with keyword search and 0.700 with hybrid search, golden recall@5 1.000 with both.

## Log

- 2026-12-30 created
- 2026-12-30 10:37 — autopilot on (session af5b6f47)
- 2026-12-30 10:37 — proposal gate passed; awaiting human approval
- 2026-12-30 10:38 — proposal approved by Toni Badertscher
- 2026-12-30 10:38 — proposal → design
- 2026-12-30 10:39 — design gate passed; awaiting human approval
- 2026-12-30 10:40 — design approved by Toni Badertscher
- 2026-12-30 10:40 — design → plan
- 2026-12-30 10:40 — plan → implement
- 2026-12-30 10:51 — implement → verify
- 2026-12-30 11:03 — verify run: pass
- 2026-12-30 11:04 — verify → done
- 2026-12-30 11:04 — autopilot off
- 2026-12-30 20:25 — archived
