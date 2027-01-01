---
id: SPEC-0195
title: Resolve the open CodeQL findings
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-streaming-service, oms-knowledge-base, spec-tooling]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-31
blocked_from:
blocked_reason:
---

# SPEC-0195 — Resolve the open CodeQL findings

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Create a spec ticket for the CodeQL findings: assess the 13 open CodeQL alerts of 2026-12-30 (11 high, 2 medium: CSRF protection turned off in oms-core and oms-streaming-service, string sanitization and slow regular expressions in specs/tools, tools/docs-check, tools/okf-check and tools/ci-status, and missing permissions in the spec-gates workflow), fix each one that is a real problem and dismiss each one that is not with a written reason, so that GitHub shows no open CodeQL alert from this list and the tests of the changed modules still pass.

## Log

- 2026-12-31 created
- 2026-12-31 07:41 — autopilot on (session 6eef8658)
- 2026-12-31 07:43 — proposal gate passed; awaiting human approval
- 2026-12-31 08:06 — proposal approved by Toni Badertscher
- 2026-12-31 08:06 — proposal → design
- 2026-12-31 08:08 — design gate passed; awaiting human approval
- 2026-12-31 08:16 — design approved by Toni Badertscher
- 2026-12-31 08:16 — design → plan
- 2026-12-31 08:16 — plan → implement
- 2026-12-31 08:40 — implement → verify
- 2026-12-31 10:27 — verify run: fail
- 2026-12-31 10:31 — verify run: pass
- 2026-12-31 10:32 — verify run: pass
- 2026-12-31 10:32 — verify → done
- 2026-12-31 10:32 — autopilot off
- 2027-01-01 08:06 — archived
