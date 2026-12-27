---
id: SPEC-0162
title: Handle file failures safely in the engine
type: fix
status: done
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-19
blocked_from:
blocked_reason:
---

# SPEC-0162 — Handle file failures safely in the engine

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

spec archive writes its 'archived' log line before it moves the folder, so a failed move (EPERM while the cockpit holds the folder) leaves a stray 'archived' line in ticket.md for every attempt; log it only after the move succeeds. Also, if writing a verify log header throws after the log was opened, the file descriptor is not closed; close it.

## Log

- 2026-12-19 created
- 2026-12-19 17:15 — proposal gate passed; awaiting human approval
- 2026-12-19 17:16 — proposal approved by Toni Badertscher
- 2026-12-19 17:16 — proposal → design
- 2026-12-19 17:23 — reopened at proposal: The Why and AC-5 were wrong about verify: a log that cannot be written already fails only its module and the run still writes evidence (runModule catches it). Only the unclosed descriptor is a defect. AC-5 and AC-6 are corrected.
- 2026-12-19 17:23 — proposal gate passed; awaiting human approval
- 2026-12-20 06:30 — proposal approved by Toni Badertscher
- 2026-12-20 06:30 — proposal → design
- 2026-12-20 06:33 — autopilot on (session d3592ce4)
- 2026-12-20 06:35 — design gate passed; awaiting human approval
- 2026-12-20 06:37 — design approved by Toni Badertscher
- 2026-12-20 06:37 — design → plan
- 2026-12-20 06:37 — plan → implement
- 2026-12-20 06:48 — autopilot off
- 2026-12-20 06:48 — Autopilot off at the requester's choice: the tooling block stops edits under specs/tools while the ticket is on autopilot. Stages and gates continue by hand.
- 2026-12-20 06:58 — verify run: pass
- 2026-12-20 06:58 — implement → verify
- 2026-12-20 06:58 — verify run: pass
- 2026-12-20 07:06 — verify run: pass
- 2026-12-20 07:07 — verify → done
- 2026-12-25 08:56 — archived
