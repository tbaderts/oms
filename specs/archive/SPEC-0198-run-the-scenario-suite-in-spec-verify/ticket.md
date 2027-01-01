---
id: SPEC-0198
title: Run the scenario suite in spec verify
type: feature
status: done
awaiting:
autopilot: false
modules: [mission-control, spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2027-01-01
blocked_from:
blocked_reason:
---

# SPEC-0198 — Run the scenario suite in spec verify

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer asked: 'create the ticket for the stack verify module'. It is the follow-up of SPEC-0197 described as: a stack verify module, which makes spec verify run the scenarios; today someone has to start them by hand. Because the LoadGenerator timing test fails while the stack is running, this ticket also has to decide the order in which the two run. The Software Factory page names it as a stack verify module in specs/config.json, so that a failing scenario fails spec verify.

## Log

- 2027-01-01 created
- 2027-01-01 08:40 — set modules = mission-control, spec-tooling, oms-knowledge-base
- 2027-01-01 08:40 — autopilot on (session 54b92a6f)
- 2027-01-01 08:42 — proposal gate passed; awaiting human approval
- 2027-01-01 08:42 — proposal approved by Toni Badertscher
- 2027-01-01 08:42 — proposal → design
- 2027-01-01 08:47 — design gate passed; awaiting human approval
- 2027-01-01 08:47 — design approved by Toni Badertscher
- 2027-01-01 08:47 — design → plan
- 2027-01-01 08:48 — plan → implement
- 2027-01-01 09:08 — implement → verify
- 2027-01-01 09:45 — verify run: fail
- 2027-01-01 09:49 — verify run: pass
- 2027-01-01 09:50 — verify → done
- 2027-01-01 09:50 — autopilot off
- 2027-01-01 10:06 — archived
