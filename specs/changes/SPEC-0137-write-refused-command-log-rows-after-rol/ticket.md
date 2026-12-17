---
id: SPEC-0137
title: Write refused command log rows after rollback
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

# SPEC-0137 — Write refused command log rows after rollback

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A refused or failed command uses one database connection, not two. The dispatcher runs the command in a TransactionTemplate and writes the REFUSED or FAILED command-log row after that transaction has ended, so the order lock is released first and a nearly used-up pool cannot make refusing threads wait on each other. Closes R-2. (Review 2026-12-16)

## Log

- 2026-12-17 created
