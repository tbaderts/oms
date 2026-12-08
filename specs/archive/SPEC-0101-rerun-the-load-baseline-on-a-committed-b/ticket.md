---
id: SPEC-0101
title: Rerun the load baseline on a committed build
type: spike
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-exchange-simulator, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0101 — Rerun the load baseline on a committed build

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Rerun the load suite on a committed build, three runs each at 500 and 5000 orders, and record which hop limits throughput: the outbox relay, the simulator or the command consumer. (Review 2026-12-04, ticket 7)

## Log

- 2026-12-04 created
- 2026-12-05 06:04 — proposal gate passed; awaiting human approval
- 2026-12-05 06:12 — proposal approved by Toni Badertscher
- 2026-12-05 06:12 — proposal → design
- 2026-12-05 06:22 — design → plan
- 2026-12-05 06:22 — blocked: design ready for human review
- 2026-12-05 06:28 — unblocked → plan
- 2026-12-05 06:31 — plan → implement
- 2026-12-08 11:50 — blocked: T-15: suite changes (T-2..T-14) ready for review; the requester must review, commit and push them to main before the measured runs (T-16+). Agents do not commit.
- 2026-12-08 12:23 — unblocked → implement
- 2026-12-08 14:20 — verify run: pass
- 2026-12-08 14:21 — implement → verify
- 2026-12-08 14:26 — verify run: pass
- 2026-12-08 14:27 — verify → done
- 2026-12-08 14:40 — archived
- 2026-12-08 14:51 — archived
