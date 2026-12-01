---
id: SPEC-0022
title: Model market order legs with upward rippling
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-exchange-simulator, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-10-30
blocked_from:
blocked_reason:
---

# SPEC-0022 — Model market order legs with upward rippling

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Roadmap ticket E of the architecture review (oms-core/docs/architecture-review-2026-10-30.md, section 6, trees phase 1): populate leg, parentOrderId and rootOrderId; add an OrderPlaceCmd that creates a MKT child order for at most the unplaced quantity of a CLI client order; lock the root row first in every command that touches a tree member; ripple placement, fills, venue rejects and cancels from the market order to the client order inside the transaction of the market order, maintaining placeQty, cumQty and leavesQty as the quantity-calculation paper defines; record root_order_id, caused_by_order_id, caused_by_version and correlation_id on order_events; add leg to OrderMessage.avsc; make the exchange simulator act only on orders with leg MKT.

## Log

- 2026-10-30 created
- 2026-11-07 12:48 — The root-first lock comes from SPEC-0048 and the causation and correlation columns from SPEC-0049; design against both.
- 2026-11-29 16:30 — autopilot on
- 2026-11-29 16:33 — proposal gate passed; awaiting human approval
- 2026-11-29 16:36 — proposal approved by Toni Badertscher
- 2026-11-29 16:36 — proposal → design
- 2026-11-29 16:42 — design approved by Toni Badertscher
- 2026-11-29 16:43 — reopened at proposal: clear the design approval recorded at 16:42 on the empty design template, at the requester's request, so the written design gets a real review; proposal unchanged since its 16:36 approval
- 2026-11-29 16:43 — proposal gate passed; awaiting human approval
- 2026-11-29 16:43 — proposal approved by Toni Badertscher
- 2026-11-29 16:43 — proposal → design
- 2026-11-29 16:48 — design → plan
- 2026-11-29 16:48 — blocked: Design written and gate passed; held at the requester's request (2026-11-29) for a human review of design.md before planning, since specs/config.json requires no design approval. Review specs/changes/SPEC-0022-model-market-order-legs-with-upward-ripp/design.md, then unblock (or reopen design with notes).
- 2026-11-29 16:56 — unblocked → plan
- 2026-11-29 16:57 — plan → implement
- 2026-11-30 04:29 — reopened at design: implementation found that orders carry no avgPx (only executions do), while design §4 and AC-6 store the client order's avgPx; the design must add orders.avg_px, Order.avgPx and its exposure (OrderDto, OrderMessage) before implementing the ripple
- 2026-11-30 04:29 — design → plan
- 2026-11-30 04:29 — plan → implement
- 2026-11-30 05:24 — verify run: fail
- 2026-11-30 05:42 — verify run: pass
- 2026-11-30 05:43 — implement → verify
- 2026-11-30 05:43 — verify → done
- 2026-11-30 05:43 — autopilot off
- 2026-12-01 06:11 — archived
