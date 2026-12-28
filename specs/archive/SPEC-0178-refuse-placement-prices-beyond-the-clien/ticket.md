---
id: SPEC-0178
title: Refuse placement prices beyond the client's limit
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-contracts, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-27
blocked_from:
blocked_reason:
---

# SPEC-0178 — Refuse placement prices beyond the client's limit

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

draft the spec ticket for the placement price check

(Context the request refers to, from the assistant's report just before it: a placement can go beyond the client's price. With a client limit of 170, a trader can place at 175, or at market price. OMS only checks that a price is above zero.)

## Log

- 2026-12-27 created
- 2026-12-27 08:42 — proposal gate passed; awaiting human approval
- 2026-12-27 08:42 — proposal approved by Toni Badertscher
- 2026-12-27 08:42 — proposal → design
- 2026-12-27 14:21 — design gate passed; awaiting human approval
- 2026-12-27 14:23 — design approved by Toni Badertscher
- 2026-12-27 14:23 — design → plan
- 2026-12-28 10:04 — plan → implement
- 2026-12-28 10:17 — implement → verify
- 2026-12-28 10:58 — verify run: pass
- 2026-12-28 10:59 — verify → done
- 2026-12-28 11:33 — archived
