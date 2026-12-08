---
id: SPEC-0106
title: Replace command switches with one registry
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-core]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0106 — Replace command switches with one registry

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Declare each command type once in a registry, with its Avro mapping, its order id and its processor, replacing the three hand-written switches in CommandListener and CommandDispatcher and the inline fully qualified class names. Closes C-3 and C-7. (Review 2026-12-04, ticket 12)

## Log

- 2026-12-04 created
- 2026-12-05 06:03 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:20 — design → plan
- 2026-12-05 06:20 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:30 — plan → implement
- 2026-12-05 08:01 — verify run: fail
- 2026-12-05 08:14 — verify run: pass
- 2026-12-05 08:15 — implement → verify
- 2026-12-05 08:16 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
