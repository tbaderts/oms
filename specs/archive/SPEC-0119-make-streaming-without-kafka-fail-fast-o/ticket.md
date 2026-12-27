---
id: SPEC-0119
title: Make streaming without Kafka fail fast or work
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-streaming-service]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-11
blocked_from:
blocked_reason:
---

# SPEC-0119 — Make streaming without Kafka fail fast or work

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The streaming service used to document a mock mode (streaming.kafka.enabled=false). It no longer exists: with KAFKA_ENABLED=false there is no EventStreamProvider bean, so the service cannot serve streams and presumably fails at startup with an unclear Spring error. Either restore a mock or in-memory provider for development without Kafka, or reject KAFKA_ENABLED=false at startup with a clear message. Document the result in the module README. Found in SPEC-0117.

## Log

- 2026-12-11 created
- 2026-12-11 10:46 — autopilot on
- 2026-12-11 10:48 — proposal gate passed; awaiting human approval
- 2026-12-11 10:50 — proposal approved by Toni Badertscher
- 2026-12-11 10:50 — proposal → design
- 2026-12-11 10:51 — design → plan
- 2026-12-11 10:51 — blocked: Design ready for review: specs/changes/SPEC-0119-make-streaming-without-kafka-fail-fast-o/design.md. Unblock to continue with plan and implementation.
- 2026-12-11 11:21 — unblocked → plan
- 2026-12-11 11:21 — plan → implement
- 2026-12-11 11:27 — verify run: pass
- 2026-12-11 11:28 — implement → verify
- 2026-12-11 11:32 — verify run: pass
- 2026-12-11 11:32 — verify → done
- 2026-12-11 11:32 — autopilot off
- 2026-12-25 08:56 — archived
