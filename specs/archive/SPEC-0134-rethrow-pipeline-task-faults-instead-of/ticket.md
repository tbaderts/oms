---
id: SPEC-0134
title: Rethrow pipeline task faults instead of refusing commands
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

# SPEC-0134 — Rethrow pipeline task faults instead of refusing commands

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Stop treating a fault inside a pipeline task as a business refusal. A task result that carries an exception other than a duplicate command is a fault: every processor, the create processor included, rethrows it, so a Kafka command is retried or dead-lettered by the error policy and a REST command answers 500, not 400. A refusal stays a result with a message. A listener test shows that a task throwing QueryTimeoutException leaves the record unacknowledged. Log the failure once, in the orchestrator, and drop the catch-and-wrap blocks in the tasks. Closes R-1 and R-18. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 05:56 — autopilot on
- 2026-12-17 05:59 — proposal gate passed; awaiting human approval
- 2026-12-17 06:08 — proposal approved by Toni Badertscher
- 2026-12-17 06:08 — proposal → design
- 2026-12-17 06:14 — design → plan
- 2026-12-17 06:14 — blocked: Design ready for review before planning: see design.md (decisions D1-D8, the throw-site table and the test strategy). Unblock to continue with the plan, or add a note with changes.
- 2026-12-17 06:34 — unblocked → plan
- 2026-12-17 06:35 — plan → implement
- 2026-12-17 07:09 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-17 07:11 — verify run: pass
- 2026-12-17 07:11 — implement → verify
- 2026-12-17 07:26 — reopened at implement: Independent review: fix minor findings 2, 3, 5, 6, 7 (orchestrator fault outside a task still returned as a result; ERROR line lost the order id; constraint-name check untested on PostgreSQL; KB inaccuracies; cosmetics)
- 2026-12-17 07:43 — verify run: pass
- 2026-12-17 07:43 — implement → verify
- 2026-12-17 07:43 — verify → done
- 2026-12-17 07:43 — autopilot off
- 2026-12-25 08:56 — archived
