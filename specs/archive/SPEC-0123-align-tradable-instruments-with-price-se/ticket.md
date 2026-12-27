---
id: SPEC-0123
title: Align tradable instruments with price service search
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-14
blocked_from:
blocked_reason:
---

# SPEC-0123 — Align tradable instruments with price service search

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

oms-core exposes its instrument list through the query API, and oms-ui marks or filters price-service search results that oms-core will not accept. The deliberate split (the price service is the market-data source, oms-core is the authority on what may be traded) is recorded in the knowledge base and the technical-debt register. oms-core's instrument table is populated once from the price service's downloaded instruments.csv (about 14.5k Alpha Vantage LISTING_STATUS rows) through a new Liquibase changelog, so the tradable set is far more complete than the 33 seeded rows.

## Log

- 2026-12-14 created
- 2026-12-14 12:00 — autopilot on
- 2026-12-14 12:01 — proposal gate passed; awaiting human approval
- 2026-12-14 12:07 — proposal approved by Toni Badertscher
- 2026-12-14 12:07 — proposal → design
- 2026-12-14 12:10 — design → plan
- 2026-12-14 12:10 — blocked: Design written and gate passed; holding for the requester to review design.md before plan/implement (standing preference). Unblock to continue.
- 2026-12-14 12:18 — unblocked → plan
- 2026-12-14 12:19 — plan → implement
- 2026-12-14 12:58 — verify run: pass
- 2026-12-14 12:58 — implement → verify
- 2026-12-14 12:59 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-14 13:01 — verify → done
- 2026-12-14 13:01 — autopilot off
- 2026-12-25 08:56 — archived
