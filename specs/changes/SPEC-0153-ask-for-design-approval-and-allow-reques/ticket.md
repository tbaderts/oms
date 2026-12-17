---
id: SPEC-0153
title: Ask for design approval and allow requesting changes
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

# SPEC-0153 — Ask for design approval and allow requesting changes

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Design review shows as blocked, which is misleading. Ask for approval of the design like on the proposal: the ticket stops after the design gate as awaiting approval instead of being blocked by the agent. Give the requester a way to send a stage back with feedback (request changes) without the unblock-plus-note workaround. From the spec process analysis of 2026-12-17: 56 of 57 tickets since 1 December were held for design review through spec block, most of them shown red at the plan stage.

## Log

- 2026-12-17 created
