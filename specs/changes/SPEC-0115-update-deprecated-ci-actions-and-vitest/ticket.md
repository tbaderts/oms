---
id: SPEC-0115
title: Update deprecated CI actions and vitest config
type: chore
status: proposal
awaiting:
autopilot: false
modules: [spec-tooling, mission-control]
approvals: []
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0115 — Update deprecated CI actions and vitest config

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

GitHub flags the build workflow's actions as deprecated (setup-java@v4, and checkout, setup-node, upload-artifact and setup-gradle running on Node 20), and mission-control's vitest config uses the deprecated environmentMatchGlobs. Move to the current major versions and to test.projects, with the build workflow still green on push. From SPEC-0096 follow-ups.

## Log

- 2026-12-06 created
