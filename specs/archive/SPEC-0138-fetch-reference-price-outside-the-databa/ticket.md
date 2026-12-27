---
id: SPEC-0138
title: Fetch reference price outside the database transaction
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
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
- 2026-12-17 14:37 — autopilot on
- 2026-12-17 14:39 — proposal gate passed; awaiting human approval
- 2026-12-17 14:39 — proposal approved by Toni Badertscher
- 2026-12-17 14:39 — proposal → design
- 2026-12-17 14:41 — design → plan
- 2026-12-17 14:41 — blocked: Design ready for review (standing preference: hold designs). Key points: a BeforeTransaction hook in CommandDispatcher prefetches a MARKET/MOC create's price on the thread before the transaction; PreTradeLimitService.checkPrice uses it; a hand-written circuit breaker (5 failures, 30 s, one trial) wraps the price client; no cache, no new dependency. Unblock to continue, or add a note with changes.
- 2026-12-17 14:41 — unblocked → plan
- 2026-12-17 14:41 — plan → implement
- 2026-12-17 14:51 — reopened at design: The new gauge oms.pretrade.price_service.circuit_open fails DashboardMetricCoverageTest (SPEC-0133): every registered metric must be on a dashboard. The design omitted the dashboard panel; add it to the design and plan.
- 2026-12-17 14:51 — autopilot on
- 2026-12-17 14:52 — design → plan
- 2026-12-17 14:52 — plan → implement
- 2026-12-17 14:57 — reopened at design: Independent review findings: an Error in the trial call leaves the circuit in TRIAL; an exception from the price client escapes before the transaction with no FAILED row; the prefetch runs before dedup and validation. Record the handling in the design.
- 2026-12-17 14:57 — autopilot on
- 2026-12-17 14:58 — design → plan
- 2026-12-17 14:58 — plan → implement
- 2026-12-17 15:17 — verify run: pass
- 2026-12-17 15:18 — implement → verify
- 2026-12-17 15:18 — verify → done
- 2026-12-17 15:18 — autopilot off
- 2026-12-25 08:56 — archived
