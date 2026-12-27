---
id: SPEC-0126
title: Run lint in the oms-ui verify commands
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-ui, spec-tooling, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-15
blocked_from:
blocked_reason:
---

# SPEC-0126 — Run lint in the oms-ui verify commands

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Follow-up from SPEC-0125: spec verify for oms-ui runs npm test and gradle check, but not npm run lint, so lint errors in oms-ui are not part of the verify evidence. Add lint to the oms-ui verify commands.

## Log

- 2026-12-15 created
- 2026-12-15 06:04 — autopilot on
- 2026-12-15 06:05 — proposal gate passed; awaiting human approval
- 2026-12-15 06:05 — proposal approved by Toni Badertscher
- 2026-12-15 06:05 — proposal → design
- 2026-12-15 06:05 — set modules = oms-ui, spec-tooling, oms-knowledge-base
- 2026-12-15 06:06 — design → plan
- 2026-12-15 06:06 — blocked: Design passed its gate; held for the requester to review design.md before planning (standing preference). Unblock to continue with plan; implement then runs without autopilot, since it edits specs/config.json and specs/tools.
- 2026-12-15 06:17 — unblocked → plan
- 2026-12-15 06:17 — plan → implement
- 2026-12-15 06:17 — autopilot off
- 2026-12-15 06:21 — verify run: pass
- 2026-12-15 06:21 — implement → verify
- 2026-12-15 06:24 — verify run: pass
- 2026-12-15 06:24 — verify → done
- 2026-12-25 08:56 — archived
