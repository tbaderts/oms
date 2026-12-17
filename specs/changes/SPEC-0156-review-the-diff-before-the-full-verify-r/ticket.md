---
id: SPEC-0156
title: Review the diff before the full verify run
type: feature
status: proposal
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: []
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
