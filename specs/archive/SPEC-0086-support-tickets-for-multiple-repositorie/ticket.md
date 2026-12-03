---
id: SPEC-0086
title: Support tickets for multiple repositories
type: feature
status: done
awaiting:
autopilot: false
modules: [spec-tooling, developer-cockpit, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-01
blocked_from:
blocked_reason:
---

# SPEC-0086 — Support tickets for multiple repositories

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

maybe we do a follow ticket to address this in the spec driven process. so that we have oms, developer-cockpit & knowledge-server tickets. maybe we have to do something in developer-cockpit as well that let's us select which github repo we are targeting

## Log

- 2026-12-01 created
- 2026-12-01 08:36 — autopilot on
- 2026-12-01 08:38 — set modules = developer-cockpit, oms-knowledge-base
- 2026-12-01 08:38 — proposal gate passed; awaiting human approval
- 2026-12-01 09:44 — proposal approved by Toni Badertscher
- 2026-12-01 09:44 — proposal → design
- 2026-12-01 09:50 — design → plan
- 2026-12-01 09:50 — blocked: design ready for review: design.md (idPrefix + hooks.deny in config, spec install/--check, generic skills + specs/project.md, DC/KS repos, cockpit workspace selector with relaunch). NOTE: implementing it edits specs/tools and specs/config.json, which the hook denies while any ticket is on autopilot; the implement stage needs autopilot off for all oms tickets
- 2026-12-01 10:29 — unblocked → plan
- 2026-12-01 10:40 — plan → implement
- 2026-12-01 10:40 — blocked: plan done; implementation edits specs/tools, specs/templates and specs/config.json, which the hook denies while any oms ticket is on autopilot. Waiting for SPEC-0085 to finish, then an interactive go-ahead: unblock and say to start, and autopilot is switched off for SPEC-0086 (T-1)
- 2026-12-01 10:49 — unblocked → implement
- 2026-12-01 10:52 — autopilot off
- 2026-12-01 11:11 — set modules = spec-tooling, developer-cockpit, oms-knowledge-base
- 2026-12-01 11:13 — verify run: pass
- 2026-12-01 11:13 — implement → verify
- 2026-12-01 11:19 — reopened at proposal: review: AC-9 cannot be met as worded. The oms developer-cockpit module entry can only be removed once no unarchived ticket lists it: SPEC-0083..0086 do, and spec ci re-gates unarchived tickets. Rewording AC-9 to that condition, for re-approval.
- 2026-12-01 11:20 — proposal gate passed; awaiting human approval
- 2026-12-01 12:02 — proposal approved by Toni Badertscher
- 2026-12-01 12:02 — proposal → design
- 2026-12-01 12:02 — design → plan
- 2026-12-01 12:02 — plan → implement
- 2026-12-01 12:02 — implement → verify
- 2026-12-01 12:04 — verify run: pass
- 2026-12-01 12:06 — reopened at implement: review: evidence fingerprint hashes module names, not module cwd; spec-tooling (specs/tools), developer-cockpit (../developer-cockpit) and the cockpit repo's own module (cwd .) are never covered, so stale evidence goes undetected
- 2026-12-01 12:07 — implement → verify
- 2026-12-01 12:09 — verify run: pass
- 2026-12-01 12:10 — reopened at implement: review round 3: fingerprint by cwd alone dropped oms-ui's Java backend (cwd oms-ui/frontend, verify also runs gradle in oms-ui); hash the module-name folder and the cwd
- 2026-12-01 12:11 — implement → verify
- 2026-12-01 12:13 — verify run: pass
- 2026-12-01 12:14 — verify → done
- 2026-12-02 11:41 — archived
