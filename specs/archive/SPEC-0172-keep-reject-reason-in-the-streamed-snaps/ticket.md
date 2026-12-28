---
id: SPEC-0172
title: Keep reject reason in the streamed snapshot
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-streaming-service, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0172 — Keep reject reason in the streamed snapshot

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

An order in the blotter's snapshot shows its reject reason and notices, as the same order does live. SPEC-0114 mapped rejectReason in KafkaEventStreamProvider, but OmsQueryClient.toOrderDto, which parses the search response before it, reads neither rejectReason nor notices, so both are still always missing in the snapshot. The SPEC-0114 and SPEC-0094 tests mock OmsQueryClient and did not see it. Test from the JSON response to the streamed event. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — set modules = oms-streaming-service, oms-knowledge-base
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:37 — proposal approved by Toni Badertscher
- 2026-12-27 09:37 — proposal → design
- 2026-12-27 14:17 — design gate passed; awaiting human approval
- 2026-12-27 14:22 — design approved by Toni Badertscher
- 2026-12-27 14:22 — design → plan
- 2026-12-27 14:56 — plan → implement
- 2026-12-27 15:02 — implement → verify
- 2026-12-27 15:07 — verify run: pass
- 2026-12-27 15:07 — verify → done
- 2026-12-27 15:41 — archived
