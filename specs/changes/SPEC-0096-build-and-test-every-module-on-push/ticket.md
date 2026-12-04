---
id: SPEC-0096
title: Build and test every module on push
type: chore
status: blocked
awaiting:
autopilot: false
modules: [spec-tooling, oms-knowledge-base, oms-price-service]
approvals: [proposal]
owner: Toni Badertscher
created: 2026-12-04
blocked_from: implement
blocked_reason: T-7 still has no GitHub run: unblocked at 15:41 without a note, and origin/main is still 8738b3f with the SPEC-0096 files uncommitted. Either commit + push main and start one manual 'build' run, then unblock with the sha; or unblock with the note 'commit and push' and I will commit the six files as 'ci: build and test every module on push (SPEC-0096)', push main (incl. SPEC-0095's 8 commits) and ask you only for the manual run.
---

# SPEC-0096 — Build and test every module on push

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Build and unit-test every module on push to main, with the integration tests nightly or on a label, so a broken module is found without someone running its checks by hand. Closes TD-13. (Review 2026-12-04, ticket 2)

## Log

- 2026-12-04 created
- 2026-12-04 13:35 — autopilot on
- 2026-12-04 13:36 — set modules = spec-tooling, oms-knowledge-base, oms-price-service
- 2026-12-04 13:36 — proposal gate passed; awaiting human approval
- 2026-12-04 13:37 — proposal approved by Toni Badertscher
- 2026-12-04 13:37 — proposal → design
- 2026-12-04 13:39 — design → plan
- 2026-12-04 13:39 — blocked: Design ready for review (design.md): one workflow build.yml with per-module jobs (gradle x6, npm x2, node x2) on every push, plus an oms-core integrationTest job nightly/manual/labelled PR; JDK 25 via setup-java, caching via setup-gradle; workflow test in specs/tools/ci-workflow.test.mjs using okf-check's js-yaml; TD-13 row deleted per register convention. Unblock to continue to plan.
- 2026-12-04 13:47 — unblocked → plan
- 2026-12-04 13:47 — plan → implement
- 2026-12-04 13:47 — blocked: T-1: the PreToolUse hook denies creating specs/tools/ci-workflow.test.mjs while SPEC-0096 is on autopilot (tooling is protected). The design and AC-1..3 put the workflow test there so spec-tooling's verify (node --test) runs it. Options: (a) run 'node specs/tools/spec.mjs autopilot SPEC-0096 off' and unblock; I continue the ticket stage by stage without autopilot, as designed. (b) note 'move test' when unblocking; I reopen the proposal to move the test to tools/ci/ (run by the CI workflow and by hand at verify, not by spec verify unless specs/config.json gains a module, which is also protected). Recommend (a). Nothing written yet.
- 2026-12-04 14:02 — autopilot off
- 2026-12-04 14:03 — unblocked → implement
- 2026-12-04 14:07 — verify run: pass
- 2026-12-04 14:07 — blocked: T-7 needs real GitHub runs. Please review and commit the change (.github/workflows/build.yml, specs/tools/ci-workflow.test.mjs, specs/tools/spec.test.mjs, oms-price-service/gradlew mode, oms-knowledge-base/delivery/ci-cd.md, technical-debt-register.md), push main (this also pushes SPEC-0095's 8 archive commits), then start one manual run of 'build' from the Actions tab. Unblock with a note giving the pushed sha; I then run check-runs.mjs for AC-4..AC-6.
- 2026-12-04 15:41 — unblocked → implement
- 2026-12-04 15:41 — blocked: T-7 still has no GitHub run: unblocked at 15:41 without a note, and origin/main is still 8738b3f with the SPEC-0096 files uncommitted. Either commit + push main and start one manual 'build' run, then unblock with the sha; or unblock with the note 'commit and push' and I will commit the six files as 'ci: build and test every module on push (SPEC-0096)', push main (incl. SPEC-0095's 8 commits) and ask you only for the manual run.
