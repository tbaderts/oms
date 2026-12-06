---
id: SPEC-0112
title: Scope the spec hook block to its own ticket
type: fix
status: proposal
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: []
owner: Toni Badertscher
created: 2026-12-06
blocked_from:
blocked_reason:
---

# SPEC-0112 — Scope the spec hook block to its own ticket

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The spec hook's early-stage edit block (hookPreTool in spec.mjs) applies one autopilot ticket's pre-plan block to every module edit in the whole repository, so a session working another ticket in another module is blocked. Scope the block to the ticket's own modules, so parallel sessions on different tickets are not blocked by each other. From SPEC-0088 and SPEC-0089 follow-ups.

## Log

- 2026-12-06 created
