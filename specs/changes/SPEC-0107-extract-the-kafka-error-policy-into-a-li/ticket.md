---
id: SPEC-0107
title: Extract the Kafka error policy into a library
type: refactor
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-streaming-service, oms-exchange-simulator]
approvals: []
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
