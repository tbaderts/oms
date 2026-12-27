---
id: SPEC-0166
title: Keep double-dash words in free-text notes
type: fix
status: done
awaiting:
autopilot: false
modules: [spec-tooling]
approvals: [proposal, design]
owner: Toni Badertscher
created: 2026-12-19
blocked_from:
blocked_reason:
---

# SPEC-0166 — Keep double-dash words in free-text notes

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

request-changes, block and note drop a --word from unquoted free text; the text should be kept as written.

## Log

- 2026-12-19 created
- 2026-12-19 17:15 — proposal gate passed; awaiting human approval
- 2026-12-19 17:16 — proposal approved by Toni Badertscher
- 2026-12-19 17:16 — proposal → design
- 2026-12-19 17:25 — design gate passed; awaiting human approval
- 2026-12-20 06:30 — design approved by Toni Badertscher
- 2026-12-20 06:30 — design → plan
- 2026-12-20 07:10 — plan → implement
- 2026-12-20 07:20 — verify run: pass
- 2026-12-20 07:20 — implement → verify
- 2026-12-20 07:20 — verify run: pass
- 2026-12-24 11:45 — verify run: pass
- 2026-12-24 11:48 — verify → done
- 2026-12-25 08:56 — archived
