---
id: SPEC-0139
title: Measure SLA timers after commit and outbox dwell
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

# SPEC-0139 — Measure SLA timers after commit and outbox dwell

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The latency KPIs say what happens. oms.order.time_to_ack and oms.order.oms_processing_time are recorded after commit, and not for a create that fails. A new histogram oms.outbox.dwell measures, per topic, the time from an outbox row's created_at to its acknowledgement. oms_processing_time is defined as received to published, or renamed to what it measures. The SLA histograms are tagged with the resolved venue or OTHER, not the free exDestination string. Orders by state are read in one grouped query, cached for the export interval and run on one instance or on the replica. Dashboards and the SLA alert follow the new definitions. Closes R-14, R-16 and R-17. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 21:09 — autopilot on
- 2026-12-17 21:11 — proposal gate passed; awaiting human approval
- 2026-12-17 21:28 — proposal approved by Toni Badertscher
- 2026-12-17 21:28 — proposal → design
- 2026-12-17 21:30 — design → plan
- 2026-12-17 21:31 — blocked: Design ready for review (standing preference: hold designs for review). Key decisions D1-D7 in design.md: oms_processing_time recorded by the outbox relay at the broker ack of the creation row (eventId 1, not CLI); time_to_ack measured to commit via afterCommit; relay records after its claiming transaction commits; non-leader reports NaN for orders by state; every unknown venue tags OTHER. Unblock to continue with the plan.
- 2026-12-17 21:35 — unblocked → plan
- 2026-12-17 21:35 — plan → implement
- 2026-12-17 21:59 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-17 21:59 — reopened at design: Review findings: (1) relay can record dwell twice after a drain timeout; snapshot acknowledged once before apply. (2) orders-by-state gauge calls Leadership.holds(SCHEDULER) on every read: I/O, and it can take the SCHEDULER lock on an instance; use a non-acquiring, no-I/O view of the last check. (3) cockpit.yaml sums oms_orders_by_state, which NaN breaks. (4) readAt not reset with counts. (5) integration test waits on the outbox, not the recording. (6) stale SetOrderStateTask comment.
- 2026-12-17 21:59 — autopilot on
- 2026-12-17 22:00 — design → plan
- 2026-12-17 22:00 — plan → implement
- 2026-12-17 22:23 — verify run: pass
- 2026-12-17 22:24 — implement → verify
- 2026-12-17 22:24 — verify → done
- 2026-12-17 22:24 — autopilot off
- 2026-12-25 08:56 — archived
