---
id: SPEC-0164
title: Keep a duration history per verify command
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-19
blocked_from:
blocked_reason:
---

# SPEC-0164 — Keep a duration history per verify command

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Only each ticket's latest last-run.json is kept, so the expected time spec status shows lags when a command gets slower (31s estimated, 154s actual for the engine suite). A per-command history should keep the estimate current.

## Log

- 2026-12-19 created
- 2026-12-19 17:19 — proposal gate passed; awaiting human approval
- 2026-12-20 06:30 — proposal approved by Toni Badertscher
- 2026-12-20 06:30 — proposal → design
- 2026-12-26 18:22 — design gate passed; awaiting human approval
- 2026-12-26 18:27 — design approved by Toni Badertscher
- 2026-12-26 18:27 — design → plan
- 2026-12-26 18:56 — plan → implement
- 2026-12-26 19:06 — implement → verify
- 2026-12-27 07:35 — verify run: pass
- 2026-12-27 07:36 — verify run: pass
- 2026-12-27 07:36 — verify → done
- 2026-12-27 07:38 — archived
