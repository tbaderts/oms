---
id: SPEC-0200
title: Add a control API to the exchange simulator
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-exchange-simulator, mission-control, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2027-01-01
blocked_from:
blocked_reason:
---

# SPEC-0200 — Add a control API to the exchange simulator

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer asked: 'create the simulator control API ticket'. It is the follow-up of SPEC-0198 described as: lets a scenario tell the venue to reject, delay or partially fill a given order; new scenarios and some of the fault injection depend on it. The Software Factory page describes it as: the exchange simulator has no control interface; a REST interface would let a scenario tell it to reject, delay, partially fill or cancel a given order.

## Log

- 2027-01-01 created
- 2027-01-01 10:07 — autopilot on (session 54b92a6f)
- 2027-01-01 10:09 — proposal gate passed; awaiting human approval
- 2027-01-01 11:17 — proposal approved by Toni Badertscher
- 2027-01-01 11:17 — proposal → design
- 2027-01-01 11:19 — design gate passed; awaiting human approval
- 2027-01-01 11:20 — design approved by Toni Badertscher
- 2027-01-01 11:20 — design → plan
- 2027-01-01 11:21 — plan → implement
- 2027-01-01 11:34 — implement → verify
- 2027-01-01 11:43 — set modules = oms-contracts, oms-core, oms-exchange-simulator, mission-control, oms-knowledge-base
- 2027-01-01 12:26 — verify run: pass
- 2027-01-01 12:27 — verify → done
- 2027-01-01 12:27 — autopilot off
- 2027-01-01 17:32 — archived
