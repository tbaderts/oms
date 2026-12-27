---
id: SPEC-0124
title: Simulate realistic partial fills in the exchange simulator
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-exchange-simulator]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-14
blocked_from:
blocked_reason:
---

# SPEC-0124 — Simulate realistic partial fills in the exchange simulator

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

exchange-simulator creates fills for orders. as far as I can tell, it's always creating exactly 1 fill per order, but it would be more realistic and useful for testing if it created multiple fills. it doesn't need to be multiple fills for every oder, it can be a bit random and should mimick a stock exchange

## Log

- 2026-12-14 created
- 2026-12-14 15:06 — autopilot on
- 2026-12-14 15:08 — proposal gate passed; awaiting human approval
- 2026-12-14 15:08 — proposal approved by Toni Badertscher
- 2026-12-14 15:08 — proposal → design
- 2026-12-14 15:10 — design → plan
- 2026-12-14 15:10 — blocked: Design passed its gate; held for the requester to review design.md before planning (standing preference). Unblock to continue with plan and implementation.
- 2026-12-14 15:22 — unblocked → plan
- 2026-12-14 15:22 — plan → implement
- 2026-12-14 15:29 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-14 15:31 — verify run: pass
- 2026-12-14 15:31 — implement → verify
- 2026-12-14 15:32 — reopened at implement: Review finding: random-model price can land off the cent grid when the reference is just below 1.00 (e.g. 0.9999 + 2 ticks = 1.0001), violating AC-4's tick-grid clause
- 2026-12-14 15:33 — implement → verify
- 2026-12-14 15:35 — verify run: pass
- 2026-12-14 15:36 — verify → done
- 2026-12-14 15:36 — autopilot off
- 2026-12-25 08:56 — archived
