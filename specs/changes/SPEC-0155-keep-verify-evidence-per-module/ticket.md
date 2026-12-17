---
id: SPEC-0155
title: Keep verify evidence per module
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

# SPEC-0155 — Keep verify evidence per module

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Verification takes long. A change in one module after a verify run makes the whole run stale, so every module runs again, oms-core included (median 7.7 minutes, 15 minutes at the 90th percentile). Keep the evidence fingerprint per module, so that spec verify re-runs only the modules that changed and their consumers, and run independent modules concurrently. From the spec process analysis of 2026-12-17: 371 verify runs for 137 tickets.

## Log

- 2026-12-17 created
