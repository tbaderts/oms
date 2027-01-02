---
id: SPEC-0204
title: Handle reused order ids and registry outages correctly
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2027-01-01
blocked_from:
blocked_reason:
---

# SPEC-0204 — Handle reused order ids and registry outages correctly

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer asked: 'do we have any gaps around idempotence or dead letter handling?' and approved ('go ahead') a ticket for the second group of the answer, wrongly handled commands: TD-35 and TD-36. TD-35: a create whose orderId already exists counts as a concurrency failure, so over Kafka it is retried without end and blocks its partition, and over REST it gets a retryable 409; refuse it as a final refusal, also when the id belongs to an archived order. TD-36: a valid command is dead-lettered at once when the schema registry refuses the connection and the schema is not cached yet; retry it like any other outage. Both were read in the code and not tested, so reproduce each with a failing test first. (Analysis 2027-01-01)

## Log

- 2027-01-01 created
- 2027-01-01 17:39 — proposal gate passed; awaiting human approval
- 2027-01-01 17:40 — proposal approved by Toni Badertscher
- 2027-01-01 17:40 — proposal → design
- 2027-01-01 18:55 — design gate passed; awaiting human approval
- 2027-01-02 05:53 — design approved by Toni Badertscher
- 2027-01-02 05:53 — design → plan
- 2027-01-02 05:54 — plan → implement
- 2027-01-02 06:10 — implement → verify
- 2027-01-02 07:08 — verify run: pass
- 2027-01-02 07:08 — verify → done
