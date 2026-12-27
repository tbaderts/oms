---
id: SPEC-0156
title: Review the diff before the full verify run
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

# SPEC-0156 — Review the diff before the full verify run

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

We should have a better way of doing code review, either with skills or the Claude Code built-in mechanism. Add a code review step (the built-in /code-review, and /security-review where auth or the command API is touched) next to the acceptance review of the spec-reviewer, record each finding as fixed or rejected in verification.md and gate on it. Run the reviews on the finished diff before the full spec verify run, so that a confirmed finding does not cost a second full run. From the spec process analysis of 2026-12-17: 60 of 137 tickets were sent back to implement by the reviewer after a verify run.

## Log

- 2026-12-17 created
- 2026-12-19 14:11 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-19 14:11 — proposal gate passed; awaiting human approval
- 2026-12-19 14:22 — proposal approved by Toni Badertscher
- 2026-12-19 14:22 — proposal → design
- 2026-12-19 14:57 — reopened at proposal: Design found a gap in scope: a plan's last task is 'Run spec verify' (spec-plan skill, tasks template), so the full run happens at the end of implement, before any review. The proposal now moves the full run to the verify stage and names the spec-plan skill and the tasks template in scope. No acceptance criterion changes.
- 2026-12-19 14:57 — proposal gate passed; awaiting human approval
- 2026-12-19 16:46 — proposal approved by Toni Badertscher
- 2026-12-19 16:46 — proposal → design
- 2026-12-19 17:02 — design gate passed; awaiting human approval
- 2026-12-19 17:02 — design approved by Toni Badertscher
- 2026-12-19 17:02 — design → plan
- 2026-12-19 17:11 — plan → implement
- 2026-12-26 09:30 — implement → verify
- 2026-12-26 09:47 — verify run: fail
- 2026-12-26 09:50 — verify run: pass
- 2026-12-26 09:51 — verify → done
- 2026-12-26 10:13 — archived
