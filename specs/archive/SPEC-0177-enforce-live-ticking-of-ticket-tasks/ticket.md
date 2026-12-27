---
id: SPEC-0177
title: Enforce live ticking of ticket tasks
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-27
blocked_from:
blocked_reason:
---

# SPEC-0177 — Enforce live ticking of ticket tasks

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I noticed that claude doesn't always update progress of spec tickets and I don't see how we progress in developer-cockpit. Create the ticket to enforce ticking: have the hook refuse a command that both ticks boxes in tasks.md and runs spec advance, because the written rule alone (skill and saved memory) did not stop agents from ticking in batches at the end.

## Log

- 2026-12-27 created
- 2026-12-27 08:02 — proposal gate passed; awaiting human approval
- 2026-12-27 08:06 — proposal approved by Toni Badertscher
- 2026-12-27 08:06 — proposal → design
- 2026-12-27 08:08 — design gate passed; awaiting human approval
- 2026-12-27 08:17 — design approved by Toni Badertscher
- 2026-12-27 08:17 — design → plan
- 2026-12-27 08:17 — plan → implement
- 2026-12-27 08:17 — blocked: Session: waits for the commit of SPEC-0165 by the other session. Both change hookPreTool and its line reader in specs/tools/spec.mjs. Nothing is needed from the maintainer; this session continues once that commit is on main.
- 2026-12-27 09:06 — unblocked → implement
- 2026-12-27 09:16 — implement → verify
- 2026-12-27 09:50 — verify run: pass
- 2026-12-27 09:50 — verify → done
- 2026-12-27 10:19 — archived
