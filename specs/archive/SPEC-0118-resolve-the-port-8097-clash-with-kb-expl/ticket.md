---
id: SPEC-0118
title: Resolve the port 8097 clash with kb-explorer
type: fix
status: done
awaiting:
autopilot: false
modules: [mission-control, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-11
blocked_from:
blocked_reason:
---

# SPEC-0118 — Resolve the port 8097 clash with kb-explorer

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

mission-control and kb-explorer (knowledge-server) both use port 8097, so they cannot run side by side on one machine, and the OMS README, CLAUDE.md and the knowledge base give the same port for two different tools. Give each its own port, update every place that names it (compose, Vite or server config, READMEs, CLAUDE.md, oms-knowledge-base), and make the docs check catch a port documented for two services. Found in SPEC-0117.

## Log

- 2026-12-11 created
- 2026-12-11 09:35 — autopilot on
- 2026-12-11 09:38 — set modules = mission-control, oms-knowledge-base
- 2026-12-11 09:38 — proposal gate passed; awaiting human approval
- 2026-12-11 09:38 — proposal approved by Toni Badertscher
- 2026-12-11 09:38 — proposal → design
- 2026-12-11 09:41 — design → plan
- 2026-12-11 09:41 — blocked: Design ready for review: specs/changes/SPEC-0118-resolve-the-port-8097-clash-with-kb-expl/design.md. Unblock to continue with plan and implementation.
- 2026-12-11 10:33 — unblocked → plan
- 2026-12-11 10:33 — plan → implement
- 2026-12-11 10:37 — verify run: pass
- 2026-12-11 10:37 — implement → verify
- 2026-12-11 10:40 — verify run: pass
- 2026-12-11 10:41 — verify → done
- 2026-12-11 10:41 — autopilot off
- 2026-12-25 08:56 — archived
