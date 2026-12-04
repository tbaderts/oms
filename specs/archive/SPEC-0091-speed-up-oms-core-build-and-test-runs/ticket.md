---
id: SPEC-0091
title: Speed up oms-core build and test runs
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-core, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-03
blocked_from:
blocked_reason:
---

# SPEC-0091 — Speed up oms-core build and test runs

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

A gradle buildAll of oms now takes over 14 minutes. Go for options 2 and 4: (2) shorten the real-time waits in the test config (retry window, backoff, leader lease, broker timeouts) so the slow integration tests get faster without changing what they prove; (4) split integrationTest from test, so a quick buildAll runs only unit tests while spec verify and CI still run everything.

## Log

- 2026-12-03 created
- 2026-12-03 07:35 — autopilot on
- 2026-12-03 07:37 — proposal gate passed; awaiting human approval
- 2026-12-03 07:45 — proposal approved by Toni Badertscher
- 2026-12-03 07:45 — proposal → design
- 2026-12-03 07:48 — reopened at proposal: Design analysis: only ~77 s of the 313 s in the 50 slow tests is cuttable waiting (early-exit positive lookups, DeadLetterReader deadline, quiet windows); the rest is extra instance contexts, replay, migrations and real concurrency. AC-6's 160 s target is not reachable without context reuse (out of scope); revise to 240 s.
- 2026-12-03 07:48 — proposal gate passed; awaiting human approval
- 2026-12-03 07:50 — proposal approved by Toni Badertscher
- 2026-12-03 07:50 — proposal → design
- 2026-12-03 07:52 — design → plan
- 2026-12-03 07:52 — blocked: Design passed its gate; held for the requester to review design.md before planning (standing preference). Unblock to continue with the plan.
- 2026-12-03 07:53 — unblocked → plan
- 2026-12-03 07:54 — plan → implement
- 2026-12-03 07:54 — autopilot switched off: no progress after 2 continuation prompts at stage implement
- 2026-12-03 08:28 — blocked: AC-7 missed by 7 s: integrationTest wall 727 s vs <= 720 s (baseline test task 828 s). All other ACs pass (unit test 16 s, slow-50 238 s <= 240, all 1026 baseline cases ran, no failures). No cuttable waiting is left: remaining sleeps watch slower mechanisms (R2/R3), and 367 s of the 727 s is per-class Spring context/container startup, which only context reuse (out of scope) would shorten. Decision needed: accept 727 s by revising AC-7 (e.g. <= 750 s, reopen proposal), or widen scope to context reuse.
- 2026-12-03 09:36 — unblocked → implement
- 2026-12-03 09:40 — reopened at proposal: Requester decision: relax AC-7 to <= 750 s. Measured integrationTest 727 s vs 720 s (baseline 828 s); the remaining 367 s is per-class context startup, out of scope.
- 2026-12-03 09:40 — proposal gate passed; awaiting human approval
- 2026-12-03 09:48 — proposal approved by Toni Badertscher
- 2026-12-03 09:48 — proposal → design
- 2026-12-03 09:48 — design → plan
- 2026-12-03 09:48 — plan → implement
- 2026-12-03 10:01 — verify run: pass
- 2026-12-03 10:45 — verify run: pass
- 2026-12-03 10:46 — implement → verify
- 2026-12-03 10:46 — verify → done
- 2026-12-04 13:28 — archived
