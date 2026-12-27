---
id: SPEC-0137
title: Write refused command log rows after rollback
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0137 — Write refused command log rows after rollback

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A refused or failed command uses one database connection, not two. The dispatcher runs the command in a TransactionTemplate and writes the REFUSED or FAILED command-log row after that transaction has ended, so the order lock is released first and a nearly used-up pool cannot make refusing threads wait on each other. Closes R-2. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 12:56 — autopilot on
- 2026-12-17 12:57 — proposal gate passed; awaiting human approval
- 2026-12-17 13:18 — proposal approved by Toni Badertscher
- 2026-12-17 13:18 — proposal → design
- 2026-12-17 13:21 — design → plan
- 2026-12-17 13:21 — blocked: Design ready for review (standing preference: hold designs). Key points: CommandDispatcher runs the command in a TransactionTemplate and writes REFUSED/FAILED rows after it ends; CommandLogWriter unchanged; open-in-view left on (D6) because a log write with no active transaction reuses the request's held connection. Unblock to continue, or add a note with changes.
- 2026-12-17 13:40 — unblocked → plan
- 2026-12-17 13:41 — plan → implement
- 2026-12-17 13:57 — reopened at design: Independent review: if the rollback after a refusal fails, the REFUSED row is lost (D5 covered only failures). Extend D5 to refusals; align AC-1's test with the proposal (OrderAcceptCmd) and assert the Kafka refusal is acknowledged; KB and README wording.
- 2026-12-17 13:57 — autopilot on
- 2026-12-17 13:58 — design → plan
- 2026-12-17 13:58 — plan → implement
- 2026-12-17 14:19 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-17 14:21 — verify run: pass
- 2026-12-17 14:21 — implement → verify
- 2026-12-17 14:22 — verify → done
- 2026-12-17 14:22 — autopilot off
- 2026-12-25 08:56 — archived
