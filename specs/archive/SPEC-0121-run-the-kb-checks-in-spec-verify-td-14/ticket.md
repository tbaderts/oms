---
id: SPEC-0121
title: Run the KB checks in spec verify (TD-14)
type: chore
status: done
awaiting:
autopilot: false
modules: [oms-knowledge-base, spec-tooling]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-11
blocked_from:
blocked_reason:
---

# SPEC-0121 — Run the KB checks in spec verify (TD-14)

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Close TD-14: spec verify for oms-knowledge-base runs nothing, so a ticket can pass verify with a broken knowledge base. Add okf-check, its tests, check-kb-refs and the new tools/docs-check (with its tests) to the oms-knowledge-base verify list in specs/config.json. Also fix specs/templates/design.md, whose example still names the removed OrderAcceptCommandProcessor. Both files are gate configuration, so a human applies the change; the ticket prepares and verifies it. Found in SPEC-0117.

## Log

- 2026-12-11 created
- 2026-12-11 12:21 — autopilot on
- 2026-12-11 12:23 — proposal gate passed; awaiting human approval
- 2026-12-11 12:30 — proposal approved by Toni Badertscher
- 2026-12-11 12:30 — proposal → design
- 2026-12-11 12:31 — design → plan
- 2026-12-11 12:31 — blocked: Design ready for review: specs/changes/SPEC-0121-run-the-kb-checks-in-spec-verify-td-14/design.md. Unblock to continue with plan and implementation (it will block once more for you to apply gate-config.patch).
- 2026-12-11 12:31 — unblocked → plan
- 2026-12-11 12:31 — plan → implement
- 2026-12-11 12:33 — blocked: Apply the gate config (agents cannot edit specs/config.json or specs/templates): run 'git apply specs/changes/SPEC-0121-run-the-kb-checks-in-spec-verify-td-14/gate-config.patch' from the repository root, then unblock. The patch adds the five KB checks to oms-knowledge-base's verify and fixes the design template's example.
- 2026-12-11 13:51 — unblocked → implement
- 2026-12-11 13:52 — blocked: Unblocked, but the gate config patch is still not applied (git apply --check still succeeds; specs/config.json and specs/templates are unchanged, kb-gate.test.mjs 2/4). Run 'git apply specs/changes/SPEC-0121-run-the-kb-checks-in-spec-verify-td-14/gate-config.patch' from the repository root, then unblock. Agents cannot apply it.
- 2026-12-11 13:53 — unblocked → implement
- 2026-12-11 13:56 — verify run: fail
- 2026-12-11 13:57 — verify run: fail
- 2026-12-11 13:58 — blocked: spec verify: the 5 oms-knowledge-base commands pass, but spec-tooling fails 2/31: spec.test.mjs tests 21-22 (SPEC-0086 AC-4/5) see specs/templates/design.md differ from the installed copies in developer-cockpit and knowledge-server. The template is an engine file, so the patch must be propagated. Agents cannot write the sibling repos' gate config, and sessions are active there. When those repos are quiet, run: node specs/tools/spec.mjs install C:/data/workspace/developer-cockpit && node specs/tools/spec.mjs install C:/data/workspace/knowledge-server ; then unblock. I will re-run verify.
- 2026-12-11 14:01 — unblocked → implement
- 2026-12-11 14:02 — verify run: pass
- 2026-12-11 14:02 — implement → verify
- 2026-12-11 14:04 — autopilot switched off: no progress after 2 continuation prompts at stage verify
- 2026-12-11 14:06 — verify run: pass
- 2026-12-11 14:06 — verify → done
- 2026-12-11 14:06 — autopilot off
- 2026-12-25 08:56 — archived
