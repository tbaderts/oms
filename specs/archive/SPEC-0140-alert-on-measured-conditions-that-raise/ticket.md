---
id: SPEC-0140
title: Alert on measured conditions that raise none
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0140 — Alert on measured conditions that raise none

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Each condition that oms-core measures and an operator must act on raises an alert: commands refused or failed by type (oms.commands.consumed), a command-log row that could not be written (oms.command_log.write_failures), the command consumer falling behind (consumer group lag), a growing outbox backlog (oms.outbox.pending) and end-of-day failures (oms.end-of-day.failures). Each rule has a threshold, a runbook entry in observability.md and a rule test. The event-log gauges get their alert with the completeness check (R-10). Closes R-15. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-17 10:15 — From the verification of SPEC-0135 (2026-12-17): oms-dead-letters sums by service and topic, so its notification cannot say that a dead letter is a refused venue fact, further facts while it fires raise nothing new, and it resolves five minutes after the last one. Consider a rule on kafka_dead_letters{exception="VenueFactRefusedException"} here.
- 2026-12-17 11:54 — From SPEC-0136: no alert covers lock timeouts or pool timeouts yet. Signals that exist: oms_commands_consumed_total{outcome="failed"}, hikaricp_connections_pending, hikaricp_connections_timeout_total, command_log rows FAILED with reason 'lock timeout'. The operator section is observability.md, 'Database waits: lock, statement and pool timeouts'.
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:18 — proposal approved by Toni Badertscher
- 2026-12-19 14:18 — proposal → design
- 2026-12-19 14:54 — reopened at proposal: Design found that the ACs name four series with the Prometheus suffix _total; Mimir stores the OTLP-exported counters without it (oms_commands_consumed, oms_command_log_write_failures, oms_end_of_day_failures, hikaricp_connections_timeout), as the existing rules and dashboards read them. Names corrected in AC-1, AC-2, AC-3, AC-5 and AC-6; nothing else changes.
- 2026-12-19 14:54 — proposal gate passed; awaiting human approval
- 2026-12-19 16:45 — proposal approved by Toni Badertscher
- 2026-12-19 16:45 — proposal → design
- 2026-12-19 17:02 — design gate passed; awaiting human approval
- 2026-12-19 17:02 — design approved by Toni Badertscher
- 2026-12-19 17:02 — design → plan
- 2026-12-19 17:09 — plan → implement
- 2026-12-24 13:48 — verify run: pass
- 2026-12-24 13:49 — implement → verify
- 2026-12-24 13:49 — verify → done
- 2026-12-25 08:56 — archived
