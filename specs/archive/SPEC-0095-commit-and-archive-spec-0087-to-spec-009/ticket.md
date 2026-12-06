---
id: SPEC-0095
title: Commit and archive SPEC-0087 to SPEC-0094
type: chore
status: done
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from:
blocked_reason:
---

# SPEC-0095 — Commit and archive SPEC-0087 to SPEC-0094

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Commit and archive SPEC-0087 to SPEC-0094, one commit per ticket, so the 76 changed files in the working tree are no longer at risk and later work lands on a clean main. (Review 2026-12-04, ticket 1)

## Log

- 2026-12-04 created
- 2026-12-04 11:23 — autopilot on
- 2026-12-04 11:23 — blocked: Goal overtaken: the changes of SPEC-0087..0094 were committed and pushed to origin/main on 2026-12-04 in 0ece945 'expire time bug fixes' and 8738b3f 'bug fixes', not one commit per ticket. A per-ticket split now needs a history rewrite and force-push of main, which CLAUDE.md forbids. What remains is archiving the 8 done tickets (spec archive each, one chore commit). Decision needed: withdraw this ticket and archive with /spec-archive per ticket, or reopen with the goal narrowed to 'archive SPEC-0087..0094'.
- 2026-12-04 11:24 — unblocked → proposal
- 2026-12-04 11:25 — set modules = spec-tooling, oms-knowledge-base
- 2026-12-04 11:25 — proposal gate passed; awaiting human approval
- 2026-12-04 11:48 — proposal approved by Toni Badertscher
- 2026-12-04 11:48 — proposal → design
- 2026-12-04 11:49 — design → plan
- 2026-12-04 11:49 — blocked: Design ready for review (design.md): one archive commit per ticket in id order, local only; drift fixes for state-store.md and message-api.md in the SPEC-0088 commit; AC-5 read as 'no OMS-DRIFT on the 13 KB pages the designs list'; checks in check-archive.mjs. Unblock to continue to plan.
- 2026-12-04 13:23 — unblocked → plan
- 2026-12-04 13:23 — plan → implement
- 2026-12-04 13:25 — blocked: T-2: spec archive SPEC-0087 fails with EPERM on the folder rename because the developer cockpit (electron, C:\data\workspace\developer-cockpit) is running and holds specs/changes. ticket.md reverted; nothing archived or committed. T-1 done (check-archive.mjs red as expected). Close the cockpit, then unblock to continue.
- 2026-12-04 13:27 — unblocked → implement
- 2026-12-04 13:29 — verify run: pass
- 2026-12-04 13:29 — implement → verify
- 2026-12-04 13:30 — verify run: pass
- 2026-12-04 13:31 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-04 13:34 — verify run: pass
- 2026-12-04 13:34 — verify → done
- 2026-12-04 13:34 — autopilot off
- 2026-12-05 13:52 — archived
