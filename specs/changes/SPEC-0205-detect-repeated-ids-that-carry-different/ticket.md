---
id: SPEC-0205
title: Detect repeated ids that carry different content
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-contracts, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2027-01-01
blocked_from:
blocked_reason:
---

# SPEC-0205 — Detect repeated ids that carry different content

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer asked: 'do we have any gaps around idempotence or dead letter handling?' and approved ('go ahead') a ticket for the third group of the answer, conflicting repeats: compare the content when an execId or commandId is reused, and dead-letter a mismatch. Today only the id is compared. A fill that reuses an execId with another quantity or price is acknowledged as already applied, with no alert, and a new fill that reuses a commandId the order already has is acknowledged as a duplicate, so a real fill is lost. A true repeat must still be acknowledged. Read in the code and not tested, so reproduce each with a failing test first. (Analysis 2027-01-01)

## Log

- 2027-01-01 created
- 2027-01-01 17:39 — set modules = oms-core, oms-contracts, oms-knowledge-base
- 2027-01-01 17:39 — proposal gate passed; awaiting human approval
- 2027-01-01 17:40 — proposal approved by Toni Badertscher
- 2027-01-01 17:40 — proposal → design
- 2027-01-02 07:31 — design gate passed; awaiting human approval
- 2027-01-02 07:35 — design approved by Toni Badertscher
- 2027-01-02 07:35 — design → plan
- 2027-01-02 07:39 — plan → implement
- 2027-01-02 08:14 — implement → verify
- 2027-01-02 09:07 — verify run: pass
- 2027-01-02 09:08 — verify → done
