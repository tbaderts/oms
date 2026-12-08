---
id: SPEC-0107
title: Extract the Kafka error policy into a library
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0107 — Extract the Kafka error policy into a library

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Extract the Kafka error policy classes into a shared library module consumed like oms-contracts, so the retry and dead-letter rules exist once instead of in three copies. Closes M-1. (Review 2026-12-04, ticket 13)

## Log

- 2026-12-04 created
- 2026-12-05 06:03 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:20 — design → plan
- 2026-12-05 06:20 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:30 — plan → implement
- 2026-12-05 06:55 — set modules = oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator
- 2026-12-05 07:15 — verify run: pass
- 2026-12-05 07:27 — implement → verify
- 2026-12-05 07:32 — verify run: pass
- 2026-12-05 07:33 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
