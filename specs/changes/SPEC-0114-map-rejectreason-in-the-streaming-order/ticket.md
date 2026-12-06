---
id: SPEC-0114
title: Map rejectReason in the streaming order conversion
type: fix
status: proposal
awaiting:
autopilot: false
modules: [oms-streaming-service]
approvals: []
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
