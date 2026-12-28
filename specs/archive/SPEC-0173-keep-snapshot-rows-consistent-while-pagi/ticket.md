---
id: SPEC-0173
title: Keep snapshot rows consistent while paging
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

# SPEC-0173 — Keep snapshot rows consistent while paging

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A snapshot of more than one page (500 rows) misses no matching order and never shows an older version of a row over a newer one, while orders change during the read. Today pages are read by offset. When an order leaves the filter between two pages, the rows behind it move up and one is skipped until its next event. When an order is created, a row moves to the next page and is read twice; RowStore keeps the first, older read, and the live update that would correct it is dropped as already seen. RowStore also lets a redelivered older live event replace a newer row. Consider paging by id instead of offset, and a version check in RowStore. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — set modules = oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:37 — proposal approved by Toni Badertscher
- 2026-12-27 09:37 — proposal → design
- 2026-12-27 14:17 — design gate passed; awaiting human approval
- 2026-12-27 14:22 — design approved by Toni Badertscher
- 2026-12-27 14:22 — design → plan
- 2026-12-27 15:07 — plan → implement
- 2026-12-27 15:21 — implement → verify
- 2026-12-27 16:31 — verify run: pass
- 2026-12-27 16:32 — verify → done
- 2026-12-27 16:46 — archived
