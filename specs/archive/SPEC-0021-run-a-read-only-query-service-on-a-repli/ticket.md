---
id: SPEC-0021
title: Run a read-only query service on a replica
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-contracts, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-10-30
blocked_from:
blocked_reason:
---

# SPEC-0021 — Run a read-only query service on a replica

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Roadmap ticket D of the architecture review (oms-core/docs/architecture-review-2026-10-30.md, findings 10 and 11): add a query runtime profile that disables the Kafka listener, the outbox relay, Liquibase and the command endpoints, sets the datasource read-only and reports replication lag in health; add a PostgreSQL logical replica to docker-compose and run a second oms-core instance against it as the query service; complete the OpenAPI query spec with executions by order, order history by order and tree by root so the hidden controllers become part of the contract.

## Log

- 2026-10-30 created
- 2026-11-16 16:41 — Direction from SPEC-0052 (Toni, 2026-11-16): the replica should be a PostgreSQL LOGICAL replica whose publication does not replicate deletes, so it also holds orders archived (deleted) from the primary by SPEC-0052. It serves both CQRS read segregation and the archive. Sequencing between SPEC-0021 and SPEC-0052 to be settled in their proposals.
- 2026-11-29 14:02 — autopilot on
- 2026-11-29 14:07 — proposal gate passed; awaiting human approval
- 2026-11-29 14:50 — proposal approved by Toni Badertscher
- 2026-11-29 14:50 — proposal → design
- 2026-11-29 14:54 — blocked: Waiting for a human decision: a concurrent session is editing this ticket (ticket.md 15:50, .autopilot.json 15:54 on 2026-11-29, uncommitted proposal edits). Design not written to avoid collision. Unblock after deciding to pause autopilot or proceed.
- 2026-11-29 15:08 — unblocked → design
- 2026-11-29 15:08 — design → plan
- 2026-11-29 15:09 — plan → implement
- 2026-11-29 15:40 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-11-29 16:11 — verify run: pass
- 2026-11-29 16:12 — implement → verify
- 2026-11-29 16:12 — verify → done
- 2026-11-29 16:12 — autopilot off
- 2026-12-01 06:11 — archived
