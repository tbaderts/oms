---
id: SPEC-0120
title: Remove the architecture review leftovers (TD-17)
type: refactor
status: done
awaiting:
autopilot: false
modules: [oms-contracts, oms-core, oms-price-service, oms-streaming-service, oms-ui, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-11
blocked_from:
blocked_reason:
---

# SPEC-0120 — Remove the architecture review leftovers (TD-17)

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Close TD-17 in the technical-debt register: the OpenAPI generator runs with useSpringBoot3 true on Spring Boot 4 builds (oms-contracts, oms-core, oms-price-service); oms-core/src/main/resources/test.txt and oms-streaming-service/src/main/resources/static/test.html ship test files in production jars; oms-core's build uses the deprecated $buildDir. Use the generator's Boot 4 setting (or record why Boot 3 output is right), move or delete the test files, use layout.buildDirectory, and mark TD-17 resolved.

## Log

- 2026-12-11 created
- 2026-12-11 11:39 — autopilot on
- 2026-12-11 11:42 — set modules = oms-contracts, oms-core, oms-price-service, oms-streaming-service, oms-ui, oms-knowledge-base
- 2026-12-11 11:42 — proposal gate passed; awaiting human approval
- 2026-12-11 11:47 — proposal approved by Toni Badertscher
- 2026-12-11 11:47 — proposal → design
- 2026-12-11 11:48 — design → plan
- 2026-12-11 11:48 — blocked: Design ready for review: specs/changes/SPEC-0120-remove-the-architecture-review-leftovers/design.md. Unblock to continue with plan and implementation.
- 2026-12-11 11:48 — unblocked → plan
- 2026-12-11 11:49 — plan → implement
- 2026-12-11 12:11 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-11 12:14 — verify run: pass
- 2026-12-11 12:14 — implement → verify
- 2026-12-11 12:19 — verify run: pass
- 2026-12-11 12:19 — verify → done
- 2026-12-11 12:19 — autopilot off
- 2026-12-25 08:56 — archived
