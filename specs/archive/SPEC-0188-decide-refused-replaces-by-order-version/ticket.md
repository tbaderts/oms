---
id: SPEC-0188
title: Decide refused replaces by order version
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0188 — Decide refused replaces by order version

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

T-1 of the oms-core architecture review (specs/docs/oms-core-architecture-review-2026-12-30.md, finding 1): Decide a refused replace by version, not by event id. With two oms-core instances, a refused replace can be missed, and the client order takes the new price, because PendingRequestResolver asks for a refusal with a higher order_events.id than the request, and ids are drawn in blocks per instance. Change: look at the client order's own CHILD_REPLACE_REJ events with a version above its REPLACE_REQUEST, whose causing child is still open. Remove existsByRootOrderIdAndEventAndIdGreaterThan, which only a test uses. Done when: a two-instance test stores the refusal with a lower id than the request, and the replace is refused. A static check forbids comparing OrderEvent.id.

## Log

- 2026-12-30 created
- 2026-12-30 12:24 — proposal gate passed; awaiting human approval
- 2026-12-30 12:41 — proposal approved by Toni Badertscher
- 2026-12-30 12:41 — proposal → design
- 2026-12-30 12:43 — design gate passed; awaiting human approval
- 2026-12-30 12:44 — design approved by Toni Badertscher
- 2026-12-30 12:44 — design → plan
- 2026-12-30 12:45 — plan → implement
- 2026-12-30 12:54 — implement → verify
- 2026-12-30 13:35 — verify run: pass
- 2026-12-30 13:35 — verify → done
- 2026-12-30 20:26 — archived
