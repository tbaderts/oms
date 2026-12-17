---
id: SPEC-0138
title: Fetch reference price outside the database transaction
type: fix
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: []
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0138 — Fetch reference price outside the database transaction

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A slow price service no longer holds a database connection. The reference price of a MARKET order is fetched before the create transaction starts, or served from a cache with a short lifetime, and a circuit opens after repeated failures. Consider a separate connection budget for REST creates and for Kafka commands. Closes R-3. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 11:54 — From SPEC-0136: creates of one account that queue on the account limit row behind a create that is slow to get its price now fail after the lock limit (3 s) with 409 retryable (REST) or are retried (Kafka), where they used to wait. Moving the price call out of the lock removes that.
