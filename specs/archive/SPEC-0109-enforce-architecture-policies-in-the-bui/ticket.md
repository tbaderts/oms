---
id: SPEC-0109
title: Enforce architecture policies in the build
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0109 — Enforce architecture policies in the build

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Add architecture tests for policies P-06, P-09, P-10 and P-11 and a coverage report to the build, and port JsonHelper to Jackson 3, so these policies fail the build instead of relying on review. Closes TD-1 and C-8. (Review 2026-12-04, ticket 15)

## Log

- 2026-12-04 created
- 2026-12-05 06:03 — set modules = oms-core, oms-knowledge-base
- 2026-12-05 06:03 — proposal gate passed; awaiting human approval
- 2026-12-05 06:13 — proposal approved by Toni Badertscher
- 2026-12-05 06:13 — proposal → design
- 2026-12-05 06:24 — design → plan
- 2026-12-05 06:24 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:30 — plan → implement
- 2026-12-05 11:05 — verify run: pass
- 2026-12-05 11:05 — implement → verify
- 2026-12-05 11:08 — reopened at implement: Reviewer: P-06 rule misses DeadLetterSender publishing port and whole kafka.errors package is allowed; P-10 setter/cancelState/method-reference paths lack fixtures
- 2026-12-05 11:09 — implement → verify
- 2026-12-05 11:22 — verify run: pass
- 2026-12-05 11:23 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
