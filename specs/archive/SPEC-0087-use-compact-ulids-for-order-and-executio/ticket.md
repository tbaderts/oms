---
id: SPEC-0087
title: Use compact ULIDs for order and execution ids
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-exchange-simulator, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-02
blocked_from:
blocked_reason:
---

# SPEC-0087 — Use compact ULIDs for order and execution ids

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

order and execution have long primary keys and incosistent naming (ORD-). I'm thinking of using a more compact way of UUID in the form of ulid

## Log

- 2026-12-02 created
- 2026-12-02 11:45 — autopilot on
- 2026-12-02 11:49 — set modules = oms-core, oms-exchange-simulator, oms-knowledge-base
- 2026-12-02 11:49 — proposal gate passed; awaiting human approval
- 2026-12-02 12:17 — proposal approved by Toni Badertscher
- 2026-12-02 12:17 — proposal → design
- 2026-12-02 12:21 — design → plan
- 2026-12-02 12:21 — blocked: Design passed its gate; holding for the requester to review design.md before planning (key choices: deterministic hash-derived simulator execIds D3, new ulid-java dependency in oms-exchange-simulator D4, static OrderIds utility D5). Unblock to continue.
- 2026-12-02 12:22 — unblocked → plan
- 2026-12-02 12:22 — plan → implement
- 2026-12-02 12:52 — verify run: pass
- 2026-12-02 13:11 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-02 13:20 — verify run: pass
- 2026-12-02 13:21 — implement → verify
- 2026-12-02 13:21 — verify → done
- 2026-12-02 13:21 — autopilot off
- 2026-12-04 13:27 — archived
