---
id: SPEC-0202
title: Add fault injection to the scenario suite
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

# SPEC-0202 — Add fault injection to the scenario suite

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer asked: 'create the fault injection ticket', and earlier wanted 'more integration test capabilities' in mission-control, 'including kafka interface and fault injection framework'. It is the follow-up of SPEC-0200 described as: fault injection, meaning a broker outage, a held database lock, and lost or repeated venue messages. The Software Factory page lists the same three under stage 1. Earlier tickets left these to it: busts and corrections by the venue, and wrong or duplicate messages (SPEC-0200, out of scope); Mission Control surviving a broker outage during a run (SPEC-0196, out of scope).

## Log

- 2027-01-01 created
- 2027-01-01 17:33 — autopilot on (session 54b92a6f)
- 2027-01-01 17:34 — proposal gate passed; awaiting human approval
- 2027-01-01 17:34 — proposal approved by Toni Badertscher
- 2027-01-01 17:34 — proposal → design
- 2027-01-01 17:37 — set modules = oms-contracts, oms-core, oms-exchange-simulator, mission-control, oms-knowledge-base
- 2027-01-01 17:37 — design gate passed; awaiting human approval
- 2027-01-01 17:39 — design approved by Toni Badertscher
- 2027-01-01 17:39 — design → plan
- 2027-01-01 17:39 — plan → implement
- 2027-01-01 18:06 — blocked: Waits for SPEC-0201 to be committed: its verification uses this checkout and the local stack, and about 1.5 GB of memory is free. The change is drafted outside the repository. Ends when SPEC-0201 is committed; no decision is needed.
- 2027-01-02 07:46 — unblocked → implement
- 2027-01-02 08:10 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2027-01-02 08:25 — implement → verify
- 2027-01-02 09:51 — verify run: fail
- 2027-01-02 10:25 — verify run: pass
- 2027-01-02 10:26 — verify → done
