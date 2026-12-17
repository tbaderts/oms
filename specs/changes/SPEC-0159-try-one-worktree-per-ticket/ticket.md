---
id: SPEC-0159
title: Try one worktree per ticket
type: spike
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

# SPEC-0159 — Try one worktree per ticket

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

I would like to be able to run more in parallel; now I do many things sequentially to avoid conflicts or clashes. Find out whether implementing and verifying each ticket in its own git worktree, on a short-lived local branch that is rebased and fast-forwarded onto main, lets several oms-core tickets run at once with their own build output, evidence, diff and commit. Pilot it on two or three tickets and report what it needs (ticket ids and spec list across worktrees, the cockpit view, landing order, Liquibase changelog numbers and shared files, disk space and machine load) and whether to adopt it, including the change to the Git Workflow in CLAUDE.md.

## Log

- 2026-12-17 created
