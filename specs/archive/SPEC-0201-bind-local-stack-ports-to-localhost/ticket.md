---
id: SPEC-0201
title: Bind local stack ports to localhost
type: fix
status: done
awaiting:
autopilot: false
modules: [stack, oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2027-01-01
blocked_from:
blocked_reason:
---

# SPEC-0201 — Bind local stack ports to localhost

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Bind the local ports to localhost. The local stack publishes nearly all its ports on every network interface; binding them to localhost is safer for people who try the public release.

## Log

- 2027-01-01 created
- 2027-01-01 17:29 — autopilot on (session b1ae6ad2)
- 2027-01-01 17:30 — set modules = stack, oms-core, oms-knowledge-base
- 2027-01-01 17:30 — proposal gate passed; awaiting human approval
- 2027-01-01 17:31 — proposal approved by Toni Badertscher
- 2027-01-01 17:31 — proposal → design
- 2027-01-01 17:31 — design gate passed; awaiting human approval
- 2027-01-01 17:33 — design approved by Toni Badertscher
- 2027-01-01 17:33 — design → plan
- 2027-01-01 17:33 — plan → implement
- 2027-01-01 17:38 — implement → verify
- 2027-01-01 18:18 — verify run: pass
- 2027-01-01 18:18 — verify → done
- 2027-01-01 18:19 — autopilot off
- 2027-01-01 18:52 — archived
