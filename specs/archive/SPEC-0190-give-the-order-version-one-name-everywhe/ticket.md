---
id: SPEC-0190
title: Give the order version one name everywhere
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator, oms-ui, mission-control, oms-knowledge-base, spec-tooling]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-30
blocked_from:
blocked_reason:
---

# SPEC-0190 — Give the order version one name everywhere

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I'm not happy about the naming around txnr, version, eventid etc. we need to clean this up, regardless of if it's breaking contracts etc. we will fx the consumers as well, existing db content can be dumped, as this is a development enviroment only. field names should have a clear semantic meaning, there should be no duplication or confusion with multiple names relating to the same concern

## Log

- 2026-12-30 created
- 2026-12-30 12:25 — proposal gate passed; awaiting human approval
- 2026-12-30 12:41 — proposal approved by Toni Badertscher
- 2026-12-30 12:41 — proposal → design
- 2026-12-30 18:14 — reopened at proposal: Maintainer asked on 2026-12-30 to add the removal of the unused index idx_order_events_root_order_id
- 2026-12-30 18:14 — proposal gate passed; awaiting human approval
- 2026-12-30 18:17 — proposal approved by Toni Badertscher
- 2026-12-30 18:17 — proposal → design
- 2026-12-30 23:07 — design gate passed; awaiting human approval (policy exceptions: P-04)
- 2026-12-31 07:39 — design approved by Toni Badertscher
- 2026-12-31 07:39 — design → plan
- 2026-12-31 07:40 — plan → implement
- 2026-12-31 10:05 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator, oms-ui, mission-control, oms-knowledge-base, spec-tooling
- 2026-12-31 10:23 — implement → verify
- 2026-12-31 11:29 — verify run: fail
- 2026-12-31 12:18 — verify run: pass
- 2026-12-31 12:19 — verify → done
- 2027-01-01 08:05 — archived
