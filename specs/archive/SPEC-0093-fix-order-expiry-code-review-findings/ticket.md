---
id: SPEC-0093
title: Fix order expiry code-review findings
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-03
blocked_from:
blocked_reason:
---

# SPEC-0093 — Fix order expiry code-review findings

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Fix the 9 code-review findings on the SPEC-0089 order expiry change in oms-core: (1) open orders with a null expire_time never expire if the backfill fails or is disabled; (2) the start-up backfill can be undone by an in-flight full-row save of the same order; (3) end of day passes clock.instant() as the cutoff and can miss the day's DAY orders if it fires a few milliseconds early; (4) changeset 025 drops orders.tif_timestamp in the same release that removes the entity field, breaking instances on the previous build; (5) backfilled GOOD_TILL_CANCEL orders older than gtc-max-days are all expired on the first start-up after deploy (needs a business decision); (6) the backfill scans closed and historical rows and issues one autocommit UPDATE per row on the start-up thread; (7) a market order placed with its own time in force can get an expire time later than its client order's, and a GTD child skips the GTD validation; (8) the GTD future check uses processing time while the expire time is derived from the received time; (9) the expiry reason text no longer says why an order expired.

## Log

- 2026-12-03 created
- 2026-12-03 12:47 — autopilot on
- 2026-12-03 12:50 — blocked: Proposal drafted; two decisions needed (proposal.md -> Open Questions). F5: legacy GTC orders older than gtc-max-days -> (a) fresh window from the fill-in [proposed], (b) expire all at first poll, (c) short grace period. F4: tif_timestamp -> re-add in changeset 026 and drop later [proposed], or keep 025 and require stopping all instances. Record the choice with spec note, then unblock.
- 2026-12-03 13:04 — set modules = oms-core, oms-ui, oms-knowledge-base
- 2026-12-03 13:04 — Requester decisions (2026-12-03, in chat): GTC goes away - reject new GTC orders, keep the enum value in the contracts, remove GTC from the oms-ui order ticket, inside this ticket; open GTC orders expire at once (first poll); F4 tif_timestamp backward compatibility is not a concern, nor are existing (pre-SPEC-0089) orders.
- 2026-12-03 13:07 — unblocked → proposal
- 2026-12-03 13:07 — proposal gate passed; awaiting human approval
- 2026-12-03 13:07 — proposal approved by Toni Badertscher
- 2026-12-03 13:07 — proposal → design
- 2026-12-03 13:09 — design → plan
- 2026-12-03 13:10 — blocked: Design ready for review (design.md): backfill removed, null expire_time and every open GTC order due at once via one projection query that also gives the reason text; end of day uses the nearest scheduled cutoff; GTC refused in create and placement validation (enum kept); market order capped at min(own, client) and refused if already due; GTD checked against received time; oms-ui offers GTD instead of GTC. Unblock to continue with the plan.
- 2026-12-03 13:11 — unblocked → plan
- 2026-12-03 13:12 — plan → implement
- 2026-12-03 13:27 — Changeset 025's header comment still names ExpireTimeBackfill; left as is because applied changesets are immutable (policy P-07). The KB page documents the removal.
- 2026-12-03 13:54 — verify run: pass
- 2026-12-03 13:54 — implement → verify
- 2026-12-03 13:59 — blocked: Verify: reviewer blocking finding on AC-9. The approved AC says the expiry reason goes on the order's text and its EXP event, but the OMS never writes an expiry reason to the order (EXPIRE has ReasonEffect.NONE; order.text belongs to the client), so it is only in the EXP event's OrderExpireCmd.text and not in the published OrderMessage. This was so before SPEC-0089 too. Decide: (a) narrow AC-9 (and AC-1's text) to the EXP event's command text, as built; or (b) put the reason on the order, e.g. set rejectReason on EXPIRE (changes that field's meaning from 'latest refusal'), or another field. Also: may I update the OpenAPI descriptions in oms-contracts (description-only, stale gtc-max-days text; say GTC is refused)? That adds oms-contracts to the ticket. Everything else passes (spec verify PASS; review findings 3,5,6,7,8 fixed). Record the choice with spec note, then unblock.
- 2026-12-04 06:16 — Requester decision (2026-12-04, in chat): the expiry reason must not go to the order's text (that field holds client/broker instructions). A structured per-order notices field (jsonb: text, severity, type) is a separate feature: SPEC-0094. For SPEC-0093, AC-9 and AC-1's reason text are met by the EXP event's OrderExpireCmd.text, as built. The stale oms-contracts OpenAPI descriptions (finding 2) move to SPEC-0094, which touches oms-contracts anyway.
- 2026-12-04 06:16 — unblocked → verify
- 2026-12-04 06:33 — verify run: fail
- 2026-12-04 06:52 — verify run: pass
- 2026-12-04 06:52 — verify → done
- 2026-12-04 06:52 — autopilot off
- 2026-12-04 13:28 — archived
