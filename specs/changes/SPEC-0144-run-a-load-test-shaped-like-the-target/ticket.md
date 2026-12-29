---
id: SPEC-0144
title: Run a load test shaped like the target
type: spike
status: blocked
awaiting:
autopilot: false
modules: [mission-control, oms-core, oms-knowledge-base]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-17
blocked_from: implement
blocked_reason: Load test (T-8 to T-13) needs a machine with about 8 GB for Docker; the maintainer chose to skip it on this laptop and run it later on another setup
---

# SPEC-0144 — Run a load test shaped like the target

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Measure the ceilings that are only reasoned today. Run the load suite with many accounts, several fills per order and two or more oms-core instances, towards 200 orders and 1,000 executions per second, and record the relay rate, the commit rate, the account lock wait and the outbox dwell in a dated assessment. In the same run, profile the write cost per event (three serializations of the order, no dynamic update, the indexes of order_events, saveAndFlush) and say which of them is worth changing. The SLA timer ticket (R-14) comes first, or the run cannot show outbox delay. Closes R-22 and R-21. (Review 2026-12-16)

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:21 — proposal approved by Toni Badertscher
- 2026-12-19 14:21 — proposal → design
- 2026-12-19 15:35 — design gate passed; awaiting human approval
- 2026-12-19 16:45 — design approved by Toni Badertscher
- 2026-12-19 16:45 — design → plan
- 2026-12-19 17:09 — plan → implement
- 2026-12-25 08:40 — blocked: Load test (T-8 to T-13) needs a machine with about 8 GB for Docker; the maintainer chose to skip it on this laptop and run it later on another setup
- 2026-12-28 22:42 — SPEC-0184 removed oms-knowledge-base/architecture/assessments and the type Assessment. The result of this ticket goes into a section of architecture/performance-measurements.md, its reports into architecture/performance-reports/load-target-<date>/. The design (step 6, The assessment, Knowledge Base Updates) and T-9 and T-11 still name the old folder: change them when the ticket is unblocked. Findings R-21 and R-22 are TD-27 in the debt register.
