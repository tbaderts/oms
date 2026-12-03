---
id: SPEC-0084
title: Show Docker image build age and freshness
type: feature
status: done
awaiting:
autopilot: false
modules: [developer-cockpit, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-01
blocked_from:
blocked_reason:
---

# SPEC-0084 — Show Docker image build age and freshness

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

for docker, I would like to see when the image was last built/updated, so I don't run on stale/oudated images and also display if I'm running the latest avaliable version

## Log

- 2026-12-01 created
- 2026-12-01 07:31 — autopilot on
- 2026-12-01 07:33 — set modules = developer-cockpit, oms-knowledge-base
- 2026-12-01 07:33 — proposal gate passed; awaiting human approval
- 2026-12-01 07:35 — proposal approved by Toni Badertscher
- 2026-12-01 07:35 — proposal → design
- 2026-12-01 07:37 — design → plan
- 2026-12-01 07:37 — blocked: design ready for review: design.md (DockerFreshness: inspect + image inspect each refresh, compose config + git cached 60 s per project); unblock to plan and implement
- 2026-12-01 07:45 — unblocked → plan
- 2026-12-01 07:46 — plan → implement
- 2026-12-01 07:53 — verify run: pass
- 2026-12-01 07:53 — implement → verify
- 2026-12-01 07:54 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-01 07:57 — verify run: pass
- 2026-12-01 07:58 — verify → done
- 2026-12-01 07:58 — autopilot off
- 2026-12-02 11:41 — archived
