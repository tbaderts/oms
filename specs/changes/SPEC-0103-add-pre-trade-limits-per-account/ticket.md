---
id: SPEC-0103
title: Add pre-trade limits per account
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-price-service]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0103 — Add pre-trade limits per account

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Add pre-trade limits per account for order size, notional and open exposure, so an order beyond its account limits is refused at creation. Depends on the validation rules ticket and on the price service. Closes C-2. (Review 2026-12-04, ticket 9)

## Log

- 2026-12-04 created
