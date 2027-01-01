---
id: SPEC-0199
title: Publish OMSLab 0.1.0 as a first release
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base, spec-tooling, mission-control]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2027-01-01
blocked_from:
blocked_reason:
---

# SPEC-0199 — Publish OMSLab 0.1.0 as a first release

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

OMSLab is a public showcase. Draft the ticket for the first release and the README status note: tag v0.1.0 with release notes, and a short status note in the README that says what it is and isn't: experimental, simulated venue, not for live trading.

## Log

- 2027-01-01 created
- 2027-01-01 09:08 — set modules = oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base, spec-tooling
- 2027-01-01 09:08 — proposal gate passed; awaiting human approval
- 2027-01-01 09:33 — autopilot on (session b1ae6ad2)
- 2027-01-01 09:41 — proposal approved by Toni Badertscher
- 2027-01-01 09:41 — proposal → design
- 2027-01-01 09:43 — design gate passed; awaiting human approval
- 2027-01-01 10:06 — design approved by Toni Badertscher
- 2027-01-01 10:06 — design → plan
- 2027-01-01 10:06 — plan → implement
- 2027-01-01 10:19 — implement → verify
- 2027-01-01 10:28 — set modules = oms-contracts, oms-kafka-errors, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base, spec-tooling, mission-control
- 2027-01-01 10:43 — verify run: fail
- 2027-01-01 10:47 — verify run: pass
- 2027-01-01 10:48 — verify → done
- 2027-01-01 10:48 — autopilot off
- 2027-01-01 17:28 — archived
