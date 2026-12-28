---
id: SPEC-0175
title: Filter a field on several values
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0175 — Filter a field on several values

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A trader can filter on several values of one field, for example all working orders: state is one of NEW, UNACK, LIVE. Today two state rules are ANDed, so the live stream matches nothing, while the snapshot keeps only the last rule. The Filter Builder offers a one-of choice for enum fields, and History, the snapshot and the live stream apply it the same way. Builds on the ticket that makes live filters match the snapshot's. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:37 — proposal approved by Toni Badertscher
- 2026-12-27 09:37 — proposal → design
- 2026-12-27 14:20 — design gate passed; awaiting human approval
- 2026-12-27 14:23 — design approved by Toni Badertscher
- 2026-12-27 14:23 — design → plan
- 2026-12-27 16:51 — plan → implement
- 2026-12-27 17:09 — implement → verify
- 2026-12-27 17:32 — verify run: fail
- 2026-12-27 17:40 — verify run: fail
- 2026-12-28 08:40 — verify run: pass
- 2026-12-28 08:41 — verify → done
- 2026-12-28 09:26 — archived
