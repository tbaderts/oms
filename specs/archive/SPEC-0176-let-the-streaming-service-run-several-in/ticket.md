---
id: SPEC-0176
title: Let the streaming service run several instances
type: fix
status: done
awaiting:
autopilot: false
modules: [oms-streaming-service, oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-25
blocked_from:
blocked_reason:
---

# SPEC-0176 — Let the streaming service run several instances

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Every blotter gets every matching live event, whichever streaming service instance it is connected to. Today all instances would share one Kafka consumer group (streaming-service-group), so each event reaches only one instance and the blotters on the others silently miss it. One instance, as deployed now, is not affected. Either give each instance its own group, starting at latest, or state and enforce that only one may run. (Blotter filter review 2026-12-25)

## Log

- 2026-12-25 created
- 2026-12-27 08:59 — set modules = oms-streaming-service, oms-core, oms-knowledge-base
- 2026-12-27 08:59 — proposal gate passed; awaiting human approval
- 2026-12-27 09:37 — proposal approved by Toni Badertscher
- 2026-12-27 09:37 — proposal → design
- 2026-12-27 14:24 — design gate passed; awaiting human approval
- 2026-12-27 14:25 — design approved by Toni Badertscher
- 2026-12-27 14:25 — design → plan
- 2026-12-28 08:41 — plan → implement
- 2026-12-28 08:57 — implement → verify
- 2026-12-28 10:04 — verify run: pass
- 2026-12-28 10:04 — verify → done
- 2026-12-28 11:32 — archived
