---
id: SPEC-0114
title: Map rejectReason in the streaming order conversion
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-streaming-service]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0114 — Map rejectReason in the streaming order conversion

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

KafkaEventStreamProvider#convertQueryDtoToOrderDto does not map rejectReason, so a rejected order streamed to the blotter from the query snapshot has no reject reason while the same order from Kafka does. Map it, with a test. From SPEC-0094 follow-up.

## Log

- 2026-12-06 created
- 2026-12-09 06:14 — proposal gate passed; awaiting human approval
- 2026-12-09 06:14 — proposal approved by Toni Badertscher
- 2026-12-09 06:14 — proposal → design
- 2026-12-09 06:17 — blocked: design ready for requester review
- 2026-12-09 08:27 — unblocked → design
- 2026-12-09 08:27 — design → plan
- 2026-12-09 08:28 — plan → implement
- 2026-12-09 08:32 — verify run: pass
- 2026-12-09 08:35 — verify run: pass
- 2026-12-09 08:35 — implement → verify
- 2026-12-09 08:35 — verify → done
- 2026-12-25 08:17 — archived
