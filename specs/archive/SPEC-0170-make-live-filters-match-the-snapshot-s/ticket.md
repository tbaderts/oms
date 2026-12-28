---
id: SPEC-0170
title: Make live filters match the snapshot's
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0170 — Make live filters match the snapshot's

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

One filter selects the same rows in the snapshot (oms-core's search) and in the live stream (FilterService). Today they differ. Equals on a number compares text, so orderQty = 100 never matches a live 100.00000000; equals on a time fails for the format the UI sends (.000Z). Text equals ignores case live but not in the search. cashOrderQty is offered in the Filter Builder but is not on the streamed order, so every live event is dropped. An unknown field is ignored by the search but matches nothing live, with a warning per event. A second condition on the same field and operator, and OR, are lost in the snapshot query. A BETWEEN without an upper bound is ignored by the search but applied live. A live bust carries execType H while the stored fill keeps its own type. Decide one meaning for each, refuse at subscribe what cannot be evaluated the same way on both sides, and pin it with one shared set of cases run against both. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:36 — proposal approved by Toni Badertscher
- 2026-12-27 09:36 — proposal → design
- 2026-12-27 10:54 — design gate passed; awaiting human approval
- 2026-12-27 11:44 — design approved by Toni Badertscher
- 2026-12-27 11:44 — design → plan
- 2026-12-27 11:45 — plan → implement
- 2026-12-27 13:30 — implement → verify
- 2026-12-27 14:24 — verify run: fail
- 2026-12-27 14:25 — verify run: pass
- 2026-12-27 14:26 — verify → done
- 2026-12-27 14:28 — archived
