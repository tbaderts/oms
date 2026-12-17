---
id: SPEC-0152
title: Publish OpenWiki content to the GitHub wiki
type: chore
status: blocked
awaiting:
autopilot: true
modules: [oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-17
blocked_from: verify
blocked_reason: AC-8 needs the live wiki. To unblock: (1) create any first page in the repo's Wiki tab, (2) commit and push this ticket's files to main, (3) let 'OpenWiki Wiki Publish' run (it triggers on the push; or run it manually). Then unblock; I check https://github.com/tbaderts/oms/wiki and finish verification. AC-1..AC-7 pass, review findings fixed.
---

# SPEC-0152 — Publish OpenWiki content to the GitHub wiki

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

setup a Github Wiki Publish Action for the oms openwiki content. I would like to get the openwiki stuff into a github wiki

## Log

- 2026-12-17 created
- 2026-12-17 10:41 — autopilot on
- 2026-12-17 10:42 — set modules = oms-knowledge-base
- 2026-12-17 10:42 — proposal gate passed; awaiting human approval
- 2026-12-17 10:43 — proposal approved by Toni Badertscher
- 2026-12-17 10:43 — proposal → design
- 2026-12-17 10:45 — design → plan
- 2026-12-17 10:45 — blocked: Design ready for review: design.md (converter in tools/docs-check, git push with GITHUB_TOKEN, flat section-page names). Unblock to continue with the plan.
- 2026-12-17 10:56 — unblocked → plan
- 2026-12-17 10:56 — plan → implement
- 2026-12-17 11:00 — verify run: pass
- 2026-12-17 11:00 — implement → verify
- 2026-12-17 11:03 — reopened at implement: Independent review: bare relative wiki links may break on the /wiki root view; emit absolute <repo>/wiki/<Page> links. Also: root-relative links, token via extraheader, strict closing fences, deeper fixture, document unsupported link forms.
- 2026-12-17 11:05 — verify run: pass
- 2026-12-17 11:05 — implement → verify
- 2026-12-17 11:05 — blocked: AC-8 needs the live wiki. To unblock: (1) create any first page in the repo's Wiki tab, (2) commit and push this ticket's files to main, (3) let 'OpenWiki Wiki Publish' run (it triggers on the push; or run it manually). Then unblock; I check https://github.com/tbaderts/oms/wiki and finish verification. AC-1..AC-7 pass, review findings fixed.
