---
id: SPEC-0139
title: Measure SLA timers after commit and outbox dwell
type: fix
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: []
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
