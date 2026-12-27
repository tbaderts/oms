---
id: SPEC-0169
title: Remove blotter rows that leave the filter
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-streaming-service, oms-ui, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0169 — Remove blotter rows that leave the filter

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A live blotter shows only rows that match its filter. When an order's state changes in the backend so that it no longer matches (filter state = LIVE, order becomes FILLED), the row leaves the blotter. Today KafkaEventStreamProvider drops the non-matching update and sends nothing, so the row stays with its old state until the next subscribe. The same happens to any filtered field that changes, to an execution filtered on status APPLIED that is busted, and to a change that arrives while the snapshot is read. The stream must tell the client that a row it was sent has left the filter, with its version, and must not reveal orders the subscriber was never sent or is not entitled to. The blotter removes the row, also when paused or hidden, and an order that matches again comes back. Showing N of M stays right: an order that enters the filter by a state change is not counted in M today, so the bar reads Showing 2 of 1. FR-025 and the streaming docs state the rule. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:36 — proposal approved by Toni Badertscher
- 2026-12-27 09:36 — proposal → design
- 2026-12-27 09:40 — design gate passed; awaiting human approval
- 2026-12-27 10:17 — design approved by Toni Badertscher
- 2026-12-27 10:17 — design → plan
- 2026-12-27 10:18 — plan → implement
- 2026-12-27 10:28 — implement → verify
- 2026-12-27 10:52 — verify run: pass
- 2026-12-27 10:53 — verify → done
- 2026-12-27 12:04 — archived
