---
id: SPEC-0196
title: Make mission-control's core ready for scenario tests
type: refactor
status: done
awaiting:
autopilot: false
modules: [mission-control, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-31
blocked_from:
blocked_reason:
---

# SPEC-0196 — Make mission-control's core ready for scenario tests

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

The maintainer asked for an architecture review of mission-control, and is considering 'to have more integration test capabilities added there, as it already has a lot of useful stuff that would help that, including kafka interface and fault injection framework'. The review found defects and a core that only knows load runs. Fix these first: live snapshots block the load generator, a run that fails to save disappears, events can be missed at the Kafka subscribe, the one-run lock and the Kafka and OMS clients serve load runs only, layers import each other, and docs/ describes an abandoned design. Keep the architecture: a local server with a browser UI, not Electron.

## Log

- 2026-12-31 created
- 2026-12-31 12:40 — proposal gate passed; awaiting human approval
- 2026-12-31 13:02 — proposal approved by Toni Badertscher
- 2026-12-31 13:02 — proposal → design
- 2026-12-31 13:03 — autopilot on (session 54b92a6f)
- 2026-12-31 13:04 — design gate passed; awaiting human approval
- 2026-12-31 13:05 — design approved by Toni Badertscher
- 2026-12-31 13:05 — design → plan
- 2026-12-31 13:05 — plan → implement
- 2026-12-31 13:51 — implement → verify
- 2026-12-31 14:23 — verify run: pass
- 2026-12-31 14:24 — verify → done
- 2026-12-31 14:24 — autopilot off
- 2027-01-01 08:06 — archived
