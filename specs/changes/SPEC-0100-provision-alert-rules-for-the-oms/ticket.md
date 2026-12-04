---
id: SPEC-0100
title: Provision alert rules for the OMS
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-core]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0100 — Provision alert rules for the OMS

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Provision Grafana alert rules for stuck outbox rows, dead letters, replication lag, relay leadership and SLA breaches, so these are noticed without someone looking at a dashboard. Closes TD-10 and O-1. (Review 2026-12-04, ticket 6)

## Log

- 2026-12-04 created
