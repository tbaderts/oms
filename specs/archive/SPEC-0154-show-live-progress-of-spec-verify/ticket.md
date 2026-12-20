---
id: SPEC-0154
title: Show live progress of spec verify
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0154 — Show live progress of spec verify

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Verification often takes long and I do not see any status or feedback on where it is. While spec verify runs, and while the agent works through the later verify steps (AC tracing, policy review, independent review, write-up), the current step, the command that is running, the elapsed time and the expected duration can be read from the ticket folder and from spec status, so the cockpit and a terminal can show them. From the spec process analysis of 2026-12-17: spec verify runs each command synchronously into a log file and reports only at the end.

## Log

- 2026-12-17 created
- 2026-12-19 08:16 — autopilot on (session d3592ce4)
- 2026-12-19 08:18 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 08:18 — proposal gate passed; awaiting human approval
- 2026-12-19 08:24 — proposal approved by Toni Badertscher
- 2026-12-19 08:24 — proposal → design
- 2026-12-19 08:27 — design gate passed; awaiting human approval
- 2026-12-19 12:51 — design approved by Toni Badertscher
- 2026-12-19 12:51 — design → plan
- 2026-12-19 12:52 — plan → implement
- 2026-12-19 12:52 — autopilot off
- 2026-12-19 13:06 — verify run: pass
- 2026-12-19 13:06 — implement → verify
- 2026-12-19 13:10 — reopened at implement: Independent review: spec step accepts inherited names such as constructor; spec step after an interrupted run is never shown; docs claim the cockpit shows progress and that only verify and step write the file
- 2026-12-19 13:22 — verify run: pass
- 2026-12-19 13:22 — implement → verify
- 2026-12-19 13:24 — verify → done
- 2026-12-19 16:52 — archived
- 2026-12-20 06:31 — archived
