---
id: SPEC-0161
title: Evaluate the spec-reviewer on seeded defects
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from:
blocked_reason:
---

# SPEC-0161 — Evaluate the spec-reviewer on seeded defects

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Do we need evals for our skills? The spec-reviewer is the one judge in the workflow that fails silently. Build a small eval from archived tickets with a known defect seeded into the change (a tautological assertion, an AC with no test, an edited applied changelog, a direct Kafka publish) that reports the catch rate and the false findings, to run when the reviewer prompt, the policies or the model change.

## Log

- 2026-12-17 created
- 2026-12-19 14:10 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:23 — proposal approved by Toni Badertscher
- 2026-12-19 14:23 — proposal → design
- 2026-12-19 15:40 — design gate passed; awaiting human approval
- 2026-12-19 16:46 — design approved by Toni Badertscher
- 2026-12-19 16:46 — design → plan
- 2026-12-19 17:08 — plan → implement
- 2026-12-26 17:31 — implement → verify
- 2026-12-26 18:17 — verify run: pass
- 2026-12-26 18:17 — verify → done
- 2026-12-26 18:28 — archived
