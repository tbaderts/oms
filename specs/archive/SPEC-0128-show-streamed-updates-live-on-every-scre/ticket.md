---
id: SPEC-0128
title: Show streamed updates live on every screen
type: feature
status: done
awaiting:
autopilot: false
modules: [oms-ui, oms-streaming-service, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-15
blocked_from:
blocked_reason:
---

# SPEC-0128 — Show streamed updates live on every screen

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Follow-up from SPEC-0125: the ui should be reactive, meaning that any updates streamed for any domain object would be seen immediately on the screen (e.g. the order detail, its Executions tab and an open execution detail). History is excluded, as the event log is not streamed.

## Log

- 2026-12-15 created
- 2026-12-15 08:01 — autopilot on
- 2026-12-15 08:03 — set modules = oms-ui, oms-streaming-service, oms-knowledge-base
- 2026-12-15 08:03 — proposal gate passed; awaiting human approval
- 2026-12-15 08:04 — proposal approved by Toni Badertscher
- 2026-12-15 08:04 — proposal → design
- 2026-12-15 08:06 — design → plan
- 2026-12-15 08:06 — blocked: Design ready for review (design.md): per-dialog live subscriptions via a shared useLiveSubscription hook, rootOrderId added to the streamed execution DTO and filters. Unblock to continue with the plan.
- 2026-12-15 08:07 — unblocked → plan
- 2026-12-15 08:08 — plan → implement
- 2026-12-15 08:18 — verify run: pass
- 2026-12-15 08:18 — implement → verify
- 2026-12-15 08:19 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-15 08:21 — reopened at implement: Review finding 1: an Executions tab opened while the stream is unavailable never reloads on its first subscription, so fills made meanwhile are missed (AC-6). Also minor findings 3-6.
- 2026-12-15 08:25 — verify run: fail
- 2026-12-15 08:27 — verify run: pass
- 2026-12-15 08:27 — implement → verify
- 2026-12-15 08:28 — verify → done
- 2026-12-15 08:29 — autopilot off
- 2026-12-25 08:56 — archived
