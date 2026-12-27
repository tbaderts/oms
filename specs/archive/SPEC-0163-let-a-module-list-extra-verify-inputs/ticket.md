---
id: SPEC-0163
title: Let a module list extra verify inputs
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-19
blocked_from:
blocked_reason:
---

# SPEC-0163 — Let a module list extra verify inputs

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A module's fingerprint does not cover files outside its folders that its commands read, such as specs/config.json for spec-tooling, so a change there does not re-run the module and --all is the only answer. A per-module inputs list in config should close this gap.

## Log

- 2026-12-19 created
- 2026-12-19 17:19 — proposal gate passed; awaiting human approval
- 2026-12-20 06:30 — proposal approved by Toni Badertscher
- 2026-12-20 06:30 — proposal → design
- 2026-12-20 07:21 — design gate passed; awaiting human approval
- 2026-12-24 11:38 — design approved by Toni Badertscher
- 2026-12-24 11:38 — design → plan
- 2026-12-24 11:45 — plan → implement
- 2026-12-24 11:55 — verify run: fail
- 2026-12-24 11:58 — verify run: pass
- 2026-12-24 11:58 — implement → verify
- 2026-12-24 12:00 — verify → done
- 2026-12-25 08:56 — archived
