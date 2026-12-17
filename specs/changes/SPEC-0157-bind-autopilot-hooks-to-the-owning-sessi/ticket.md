---
id: SPEC-0157
title: Bind autopilot hooks to the owning session
type: fix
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

# SPEC-0157 — Bind autopilot hooks to the owning session

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I would like to run more in parallel; now I do many things sequentially to avoid conflicts. The Stop hook prompts every session about any ticket on autopilot, and the idle stops of a session that does not drive the ticket count as strikes that switch its autopilot off (seen on SPEC-0135 and on SPEC-0139 on 2026-12-17). Record which session drives an autopilot ticket, and let the Stop hook and the early edit block act only for that session.

## Log

- 2026-12-17 created
