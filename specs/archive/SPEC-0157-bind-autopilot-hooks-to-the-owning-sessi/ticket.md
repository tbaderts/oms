---
id: SPEC-0157
title: Bind autopilot hooks to the owning session
type: fix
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

# SPEC-0157 — Bind autopilot hooks to the owning session

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I would like to run more in parallel; now I do many things sequentially to avoid conflicts. The Stop hook prompts every session about any ticket on autopilot, and the idle stops of a session that does not drive the ticket count as strikes that switch its autopilot off (seen on SPEC-0135 and on SPEC-0139 on 2026-12-17). Record which session drives an autopilot ticket, and let the Stop hook and the early edit block act only for that session.

## Log

- 2026-12-17 created
- 2026-12-18 13:43 — autopilot on
- 2026-12-18 13:46 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-18 13:49 — proposal gate passed; awaiting human approval
- 2026-12-18 15:03 — proposal approved by Toni Badertscher
- 2026-12-18 15:03 — proposal → design
- 2026-12-18 15:07 — design gate passed; awaiting human approval
- 2026-12-18 15:13 — design approved by Toni Badertscher
- 2026-12-18 15:13 — design → plan
- 2026-12-18 15:14 — plan → implement
- 2026-12-18 15:53 — autopilot off
- 2026-12-18 16:04 — verify run: pass
- 2026-12-18 16:04 — implement → verify
- 2026-12-18 16:14 — reopened at implement: Independent review: a claim has no lifetime, so a session that only quoted the command can become the owner later; the Stop hook can undo a take-over; .autopilot.json is unguarded and not ignored in the sibling repositories; an owner is held first by an unowned ticket; documentation and test gaps
- 2026-12-18 16:23 — verify run: pass
- 2026-12-18 16:23 — implement → verify
- 2026-12-18 16:30 — verify run: pass
- 2026-12-18 16:30 — verify → done
- 2026-12-19 16:52 — archived
- 2026-12-19 16:59 — archived
- 2026-12-20 06:31 — archived
