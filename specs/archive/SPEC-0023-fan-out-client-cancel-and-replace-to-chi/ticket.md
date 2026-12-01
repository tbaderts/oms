---
id: SPEC-0023
title: Fan out client cancel and replace to children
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

# SPEC-0023 — Fan out client cancel and replace to children

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Roadmap ticket F of the architecture review (oms-core/docs/architecture-review-2026-10-30.md, section 6, trees phase 2): a client cancel request sets the client order and every child with open quantity to PCXL in one transaction and stages one venue cancel request per child; each venue answer ripples up and the client order resolves when the last child has answered, with partial outcomes (some children cancelled, one rejected) kept as a first-class state; add OrderReplaceRequestCmd with PMOD and pending values following the same shape, where a quantity decrease within the unplaced quantity completes without a venue round trip.

## Log

- 2026-10-30 created
- 2026-11-30 05:46 — autopilot on
- 2026-11-30 05:48 — proposal gate passed; awaiting human approval
- 2026-11-30 05:56 — proposal approved by Toni Badertscher
- 2026-11-30 05:56 — proposal → design
- 2026-11-30 05:58 — design → plan
- 2026-11-30 05:58 — blocked: Design written and gate passed; held for the requester's design review (standing preference since SPEC-0022) before planning. Review specs/changes/SPEC-0023-fan-out-client-cancel-and-replace-to-chi/design.md, then unblock (or reopen design with notes).
- 2026-11-30 06:07 — unblocked → plan
- 2026-11-30 06:08 — plan → implement
- 2026-11-30 10:32 — verify run: fail
- 2026-11-30 10:33 — reopened at design: Independent review found semantics the design leaves open: placement while the client's cancel/replace is pending (F1); fan-out skips market orders with their own pending request yet they decide the outcome (F2); client quantity decrease ignores pending child increases (F3); a CLOSE of the last pending child never resolves the client (F4); a filled child's late refusal decides the client price by arrival order (F5); price replace on a MARKET order type (F7).
- 2026-11-30 10:34 — design → plan
- 2026-11-30 10:34 — blocked: Design reopened after the independent review; please review the new decisions in design.md before planning: D8 refuse placement while the client's cancel/replace is pending; D9 refuse a client cancel or price replace while any open market order has its own request pending; D10 a client quantity decrease must cover placeQty plus pending child increases; D11 any child event under a pending client may resolve it (fixes a CLOSE leaving it pending forever); D12 only a still-open child's refusal keeps the client's price; D13 no price on MARKET/STOP/MARKET_ON_CLOSE; D14 cancel-state and LIVE->FILLED changes checked against the machines. Also the AC-4 reading in §3 ('nothing is pending' = no open child awaiting an answer). Unblock to continue, or add a note with changes.
- 2026-11-30 10:37 — unblocked → plan
- 2026-11-30 10:37 — plan → implement
- 2026-11-30 11:13 — verify run: pass
- 2026-11-30 11:13 — implement → verify
- 2026-11-30 11:14 — verify → done
- 2026-11-30 11:14 — autopilot off
- 2026-12-01 06:11 — archived
