---
id: SPEC-0099
title: Redrive parked outbox rows and dead letters
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-ui]
approvals: []
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0099 — Redrive parked outbox rows and dead letters

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Add a redrive for parked outbox rows and dead-lettered commands to the admin API and the UI, so a stuck order can be released without editing the database by hand. Closes C-1. (Review 2026-12-04, ticket 5)

## Log

- 2026-12-04 created
