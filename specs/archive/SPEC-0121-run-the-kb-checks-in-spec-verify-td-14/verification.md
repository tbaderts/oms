# Verification — SPEC-0121: Run the KB checks in spec verify (TD-14)

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | KB verify list names the five checks | `kb-gate.test.mjs` "the oms-knowledge-base verify list is the KB checks" (deep-equal with `KB_CHECKS`), run inside `npm --prefix ../tools/docs-check test` in evidence/last-run.json | PASS |
| AC-2 | Each command exits 0 in the module folder | evidence/last-run.json: the five `oms-knowledge-base` commands, cwd `oms-knowledge-base`, all exit 0; `kb-gate.test.mjs` "the fast checks pass from the module folder" | PASS |
| AC-3 | A broken KB fails the configured okf-check | `kb-gate.test.mjs` "a broken knowledge base fails okf-check": a temp copy with a broken internal link exits non-zero with `OKF-LINK` | PASS |
| AC-4 | Template examples exist, no `OrderAcceptCommandProcessor` | `kb-gate.test.mjs` "the design template names only classes that exist": it was red before the patch and is green after it. The installed copies in developer-cockpit and knowledge-server match (`spec.test.mjs` SPEC-0086 AC-4/5 pass in the spec-tooling run) | PASS |
| AC-5 | Own verify ran the KB commands; TD-14 resolved; ci-cd.md names them | evidence/last-run.json (2026-12-11T14:06:49Z, result pass); the register's TD-14 row is removed and a Resolved paragraph added; `delivery/ci-cd.md` verify row lists the five commands. okf-check and docs-check pass on both pages | PASS |

## Goal Assessment

The goal is met. `spec verify` for oms-knowledge-base used to run nothing. It now runs okf-check, its tests, check-kb-refs, docs-check and the docs-check tests, so a ticket that breaks the knowledge base fails verify (AC-3 shows a broken link failing). The design template no longer names the removed processor. As the goal asked, a human applied both gate-config changes from `gate-config.patch`; the ticket prepared and verified them.

Two side effects, both handled:
- The template is an engine file, so the change was also installed into developer-cockpit and knowledge-server (`spec install`, run by the human).
- The KB checks now run for every ticket that lists oms-knowledge-base. That is intended, and it adds about 15 s to those verifies.

Left out on purpose: making the template's example repository-neutral. The old example was already OMS-specific in the sibling repos too; see Follow-ups.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contracts touched |
| P-02 | Specification before code, generated models only | N/A | No models; the gate change was specified in proposal and design first |
| P-03 | Never edit generated code | PASS | No generated files in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contracts |
| P-05 | Every state change is recorded in the event log | N/A | No domain state |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | Read-only checks; the AC-3 test works on its own temp copy |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No order state |
| P-11 | Layering and conventions | PASS | The test follows the docs-check `node:test` layout in `tools/docs-check/test/` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No API errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | `kb-gate.test.mjs` was red first (2/4); all five ACs trace to it or to verify evidence |
| P-15 | Observability | N/A | Tooling only |
| P-16 | Security | PASS | No secrets; the commands run local node scripts only |
| P-17 | Simplicity and dependencies | PASS | No new dependency; existing tools reused. The P-17 warnings in the policy check concern build files changed by SPEC-0119/0120 (uncommitted in the same tree), not this ticket |
| P-18 | Modules build standalone | PASS | The commands use paths relative to the module folder, and the tools are unchanged |
| P-19 | Documentation follows behaviour | PASS | ci-cd.md, the technical-debt register and log.md updated; okf-check and docs-check pass |

## Independent Review

The spec-reviewer found every AC proven and no blocking findings. Its findings and what happened to them:

1. **[major] The log and register claimed more than the change delivers. Fixed.** They said a ticket "that touches the knowledge base" can no longer pass verify with it broken. But `spec verify` runs only the modules a ticket declares (`spec.mjs` builds the list from `meta.modules` and `impacts`). SPEC-0119, for example, edits `log.md` while declaring only oms-streaming-service. Both texts now say "a ticket whose modules include `oms-knowledge-base`". The remaining gap is a follow-up.
2. **[minor] ci-cd.md listed `repo:specs/config.json` twice in `sources`. Fixed:** the new entry is removed.
3. **[minor] `specs/tools/ci-workflow.test.mjs` still special-cases oms-knowledge-base and cites TD-14. Follow-up.** It is harmless, and the file is protected spec tooling, so a human has to edit it.
4. **[minor] The evidence fingerprint covers only the `oms-knowledge-base/` folder.** Changes to `tools/okf-check`, `tools/docs-check` or `specs/config.json` don't make the evidence stale. This is an engine limitation that predates this ticket. Follow-up.
5. **[minor] One template comment line is now about 120 characters, against the usual 100-character wrap. Accepted:** it is cosmetic, and fixing it would mean another human edit to gate config plus a re-install into both sibling repos.
6. **[minor] The ci-cd.md CI table's `node` row now lists the `docs` job, which no AC covers. Accepted:** it is an accurate correction to the page this ticket already edits, and it matches `.github/workflows/build.yml`.

## Automated Evidence

evidence/last-run.json, run 2026-12-11T14:06:49Z, result **pass**, modules oms-knowledge-base and spec-tooling:

| Module | Command | Exit |
|---|---|---|
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 |
| spec-tooling | `node --test` | 0 |

Policy check: no errors. The only warnings are P-17 on build files that SPEC-0119/0120 changed, which are not part of this ticket.

An earlier run (14:00Z) failed spec-tooling 2/31, because the template copies in the sibling repos were out of date. It passed after the human ran `spec install` for both repos.

## Follow-ups

- A ticket that edits files under `oms-knowledge-base/` without declaring the module still skips the KB checks. SPEC-0119 is a live case. Either add a policy rule that warns or errors when KB files change without the module declared, or add `oms-knowledge-base` to the other modules' `impacts`. Needs a ticket: it is spec tooling and policy, so a human approves it.
- `specs/tools/ci-workflow.test.mjs`: drop the hard-coded `oms-knowledge-base` special case and its TD-14 comment. This is a human edit, because spec tooling is protected.
- The evidence fingerprint could also hash a module's tool inputs (`tools/okf-check`, `tools/docs-check`, `specs/config.json`), so that changes there make the evidence stale.

- The design template's example path is OMS-specific (`oms-core/...`), but `spec install` copies the template into developer-cockpit and knowledge-server. A neutral example, or a per-repository one, would suit those repos better. This predates the ticket.

## Verdict

Verdict: GOAL MET
