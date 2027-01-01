---
id: SPEC-0185
title: Connect knowledge base pages through typed relations
type: feature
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

# SPEC-0185 — Connect knowledge base pages through typed relations

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Connect the content of the knowledge base through typed relations, so that people and agents can go from a capability to its specification and to the decision behind it, and make reviews recordable.

State on 2026-12-30, measured on the running knowledge server with KB_RELATION_KEYS=capability,actors: 213 relations, 0 unresolved. All 200 capabilities, requirements, use cases and actors are connected. The other 76 typed pages (specifications, domain concepts, components, architecture, decisions, patterns, interfaces and others) have no typed relation.

1. Add a relations block with the vocabulary specifies, decidedBy and dependsOn to those pages where it fits (items 1 and 2 of oms-knowledge-base/semantic-layer/semantic-suggestions.md). Document the vocabulary in okf-conventions.md. okf-check verifies the relation name, that the target exists and that its type is allowed, and warns about a page of these types without a relation.
2. Let okf-check accept the verified key, so that a review by a tool or a person can be recorded (item 5). Only a person adds a human entry.
3. Correct the pages that are out of date: semantic-layer/knowledge-graph.md and semantic-suggestions.md say that no relation is active; tools/knowledge-server.md lacks the OpenRouter embedding settings.

## Log

- 2026-12-30 created
- 2026-12-30 07:40 — autopilot on (session 472e1909)
- 2026-12-30 07:42 — proposal gate passed; awaiting human approval
- 2026-12-30 07:43 — proposal approved by Toni Badertscher
- 2026-12-30 07:43 — proposal → design
- 2026-12-30 07:45 — design gate passed; awaiting human approval
- 2026-12-30 07:46 — design approved by Toni Badertscher
- 2026-12-30 07:46 — design → plan
- 2026-12-30 07:46 — plan → implement
- 2026-12-30 07:52 — implement → verify
- 2026-12-30 08:00 — verify run: pass
- 2026-12-30 08:00 — verify → done
- 2026-12-30 08:00 — autopilot off
- 2026-12-30 20:25 — archived
