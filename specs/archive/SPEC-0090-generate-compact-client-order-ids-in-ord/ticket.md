---
id: SPEC-0090
title: Generate compact client order ids in order entry
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-ui]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-03
blocked_from:
blocked_reason:
---

# SPEC-0090 — Generate compact client order ids in order entry

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

we need a more compact client order id for oms-ui order entry screen. adjust the test order id generator to produce a more compact, human friendly id. it needs to be unique, but the full uuid is an overkill

## Log

- 2026-12-03 created
- 2026-12-03 06:19 — autopilot on
- 2026-12-03 06:20 — proposal gate passed; awaiting human approval
- 2026-12-03 06:20 — proposal approved by Toni Badertscher
- 2026-12-03 06:20 — proposal → design
- 2026-12-03 06:21 — design → plan
- 2026-12-03 06:21 — blocked: Design ready for review: specs/changes/SPEC-0090-generate-compact-client-order-ids-in-ord/design.md (format UI-YYMMDD-XXXXXXXX, per-tab random base + counter). Unblock to continue with plan.
- 2026-12-03 06:24 — unblocked → plan
- 2026-12-03 06:25 — plan → implement
- 2026-12-03 06:28 — verify run: pass
- 2026-12-03 06:28 — implement → verify
- 2026-12-03 06:29 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-03 06:29 — reopened at implement: Reviewer: the Web Crypto branch of randomBase() is never run by a test (jsdom 16 has no crypto); add a test with a stub getRandomValues
- 2026-12-03 06:29 — autopilot on
- 2026-12-03 06:31 — verify run: fail
- 2026-12-03 06:31 — implement → verify
- 2026-12-03 06:31 — reopened at implement: spec verify failed: 4 oms-ui suites could not start (jest transform-cache ENOENT race, likely a parallel jest run); T-5 was ticked in error, re-running
- 2026-12-03 06:31 — autopilot on
- 2026-12-03 06:32 — verify run: pass
- 2026-12-03 06:32 — implement → verify
- 2026-12-03 06:33 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-03 06:33 — verify → done
- 2026-12-03 06:33 — autopilot off
- 2026-12-04 13:28 — archived
