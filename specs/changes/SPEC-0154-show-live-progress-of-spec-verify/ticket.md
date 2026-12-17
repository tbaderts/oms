---
id: SPEC-0154
title: Show live progress of spec verify
type: feature
status: proposal
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: []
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
