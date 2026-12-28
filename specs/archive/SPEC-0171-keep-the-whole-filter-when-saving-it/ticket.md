---
id: SPEC-0171
title: Keep the whole filter when saving it
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-ui, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0171 — Keep the whole filter when saving it

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A blotter filter comes back exactly as it was applied, after a page reload and when switching between Live and History. Today filterUtils saves only field, operator and value. A BETWEEN loses its upper bound, and the search then ignores the condition altogether, so the blotter shows unfiltered rows. Two rules on the same field and operator collapse into one. A change of only the upper bound is not noticed by the other blotter. Filters already saved in the old form still load. In the Filter Builder, removing a rule and adding one gives two rules the same id, so editing one edits both, and a reopened date rule shows an empty value. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — set modules = oms-ui, oms-knowledge-base
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:37 — proposal approved by Toni Badertscher
- 2026-12-27 09:37 — proposal → design
- 2026-12-27 14:14 — design gate passed; awaiting human approval
- 2026-12-27 14:15 — design approved by Toni Badertscher
- 2026-12-27 14:15 — design → plan
- 2026-12-27 14:27 — plan → implement
- 2026-12-27 14:36 — implement → verify
- 2026-12-27 14:54 — verify run: pass
- 2026-12-27 14:55 — verify → done
- 2026-12-27 15:40 — archived
