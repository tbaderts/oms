---
id: SPEC-0085
title: Add Kubernetes tab for Docker Desktop cluster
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

# SPEC-0085 — Add Kubernetes tab for Docker Desktop cluster

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

for the kubernetes tab, we could do a first simple version and interface with the docker kubernetes cluster/installation

## Log

- 2026-12-01 created
- 2026-12-01 08:04 — autopilot on
- 2026-12-01 08:05 — set modules = developer-cockpit, oms-knowledge-base
- 2026-12-01 08:05 — proposal gate passed; awaiting human approval
- 2026-12-01 09:44 — proposal approved by Toni Badertscher
- 2026-12-01 09:44 — proposal → design
- 2026-12-01 09:46 — design → plan
- 2026-12-01 09:46 — blocked: design ready for review: design.md (kubectl via execFile like DockerService; k8s:* IPC; context saved in personal settings); unblock to plan and implement
- 2026-12-01 10:29 — unblocked → plan
- 2026-12-01 10:30 — plan → implement
- 2026-12-01 10:39 — verify run: pass
- 2026-12-01 10:39 — implement → verify
- 2026-12-01 10:41 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-01 10:42 — reopened at implement: review: kubernetesContext/kubectlPath stripped by ConfigService.load on restart (AC-6), and the failure reason is hidden once data is kept (AC-7)
- 2026-12-01 10:46 — verify run: pass
- 2026-12-01 10:46 — implement → verify
- 2026-12-01 10:48 — verify → done
- 2026-12-02 11:41 — archived
