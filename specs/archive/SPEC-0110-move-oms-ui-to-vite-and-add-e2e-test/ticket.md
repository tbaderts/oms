---
id: SPEC-0110
title: Move oms-ui to Vite and add e2e test
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-ui]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0110 — Move oms-ui to Vite and add e2e test

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Move oms-ui from Create React App to Vite, and add one browser end-to-end test from order entry through fill to the blotter. Closes M-4 and M-7. (Review 2026-12-04, ticket 16)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:13 — proposal approved by Toni Badertscher
- 2026-12-05 06:13 — proposal → design
- 2026-12-05 06:22 — design → plan
- 2026-12-05 06:22 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:30 — plan → implement
- 2026-12-05 07:13 — verify run: pass
- 2026-12-05 07:13 — implement → verify
- 2026-12-05 07:33 — reopened at implement: reviewer: npm test intermittently exits 1 on an unhandled rejection from App.test.jsx after jsdom teardown
- 2026-12-05 07:37 — implement → verify
- 2026-12-05 07:37 — verify run: pass
- 2026-12-05 07:43 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
