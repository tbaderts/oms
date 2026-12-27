---
id: SPEC-0132
title: Replace ag-grid column filters with stream filters
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-15
blocked_from:
blocked_reason:
---

# SPEC-0132 — Replace ag-grid column filters with stream filters

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

for oms-ui, disable the filters in ag-grid, as the community version only support client side filtering. we use the filters feature/button with filters applied on the data stream coming from backend. in the filters, we also want to have the ability of filtering for today, without having to apply range

## Log

- 2026-12-15 created
- 2026-12-15 14:11 — autopilot on
- 2026-12-15 14:12 — set modules = oms-ui, oms-knowledge-base
- 2026-12-15 14:13 — proposal gate passed; awaiting human approval
- 2026-12-15 14:40 — proposal approved by Toni Badertscher
- 2026-12-15 14:40 — proposal → design
- 2026-12-15 14:42 — design → plan
- 2026-12-15 14:42 — blocked: Design ready for review (design.md): Today resolved in the UI at buildQueryParams/convertToStreamFilter; column filters off via ColumnConfigService + default col defs; Fills grid keeps filters; DateFilterModule dropped. Unblock to continue with the plan.
- 2026-12-15 14:55 — unblocked → plan
- 2026-12-15 14:55 — plan → implement
- 2026-12-15 15:04 — verify run: pass
- 2026-12-15 15:04 — implement → verify
- 2026-12-15 15:06 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-15 15:09 — verify run: pass
- 2026-12-15 15:10 — verify → done
- 2026-12-15 15:10 — autopilot off
- 2026-12-25 08:56 — archived
