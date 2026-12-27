# Verification — SPEC-0118: Resolve the port 8097 clash with kb-explorer

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Default port 8099, `MC_PORT` overrides, default origins on 8099/5181, the 8097 origin refused | `test/server/config.test.ts#defaults to port 8099 and MC_PORT overrides it`, `#default origins are the server on 8099 and the dev server`; `test/server/api.test.ts#refuses cross-site and non-JSON POSTs`: 8099 and 5181 get 409, and 8097 gets 403 (evidence/mission-control-2.log) | PASS |
| AC-2 | The Vite `/mc` proxy and the e2e `--mc` default target 8099 | `test/repo/ports.test.ts#dev proxy and e2e script target 8099` (evidence/mission-control-2.log) | PASS |
| AC-3 | The live docs give 8099 for mission-control; any 8097 left is kb-explorer | `test/repo/ports.test.ts#mission-control docs state 8099`; the root README Modules row is checked by docs-check's PORT rule against `DEFAULT_PORT` (`node tools/docs-check/docs-check.mjs`: 0 errors). A grep for `8097` over the live docs finds only kb-explorer: CLAUDE.md:285, copilot-instructions:23, cockpit.yaml:100, system-context.md:52, local-docker-stack.md:52, kb-explorer.md:26, knowledge-server.md:51 | PASS |
| AC-4 | A repeated or reserved port gives `PORT-CLASH` naming the file and both owners, with exit 1; a table port that differs from `MC_PORT`'s default gives `PORT` | `tools/docs-check/test/docs-check.test.mjs#port clashes and module default ports` (`npm --prefix tools/docs-check test`: 15/15 pass). End to end, the real config run against a copy of the root README with the old `8097` row prints `[PORT]` (table 8097, config.ts default 8099) and `[PORT-CLASH]: port 8097 is stated for mission-control and kb-explorer`, and exits 1 | PASS |
| AC-5 | The real repo passes docs-check, its tests pass, and the mission-control typecheck and tests pass | `node tools/docs-check/docs-check.mjs`: 0 errors; docs-check tests 15/15, including `repo.test.mjs#the repository passes docs-check`; mission-control `npm run typecheck` exit 0 and `npm test` exit 0 (evidence/mission-control-1.log, -2.log) | PASS |

## Goal Assessment

Met. mission-control now listens on 8099 and kb-explorer keeps 8097, so both can run on one
machine. Every place that names mission-control's port follows:
- the server config and the routes' default origins;
- the Vite proxy and the e2e script;
- its README, the root README and the knowledge-base page.

The goal also names compose, but the root `docker-compose.yml` has no mission-control service: it
runs host-native, so there was nothing to change there. CLAUDE.md, copilot-instructions and
cockpit.yaml only name kb-explorer's 8097, which is correct and unchanged.

The docs check now catches a port stated for two owners in the root README's Modules table, and a
port that collides with kb-server, kb-explorer or Grafana. It checks only that table, the one place
listing every module's port. A port stated elsewhere in prose is not compared; that is left out on
purpose (see Follow-ups).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | PASS | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No order state touched |
| P-06 | Kafka only through the transactional outbox | N/A | No publishing change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database schema |
| P-08 | Concurrency and idempotency are explicit | N/A | No concurrent path changed |
| P-09 | Commands and queries stay separate | N/A | No OMS command or query path changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed |
| P-11 | Layering and conventions | PASS | `DEFAULT_PORT` is a named constant in config.ts, and routes.ts imports it (no cycle: config imports nothing from routes). `checkPorts` follows the existing rules' `err(file, rule, msg)` shape |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | PASS | The refused origin still answers Problem+JSON 403; the guard code is unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | config.test.ts, ports.test.ts and the PORT-CLASH test were run red first (4/4 and 2/15 failing for the expected reasons), then green |
| P-15 | Observability | N/A | No telemetry change |
| P-16 | Security | PASS | Still loopback-only. The origin allowlist keeps its shape, only its default port moves, and api.test proves the old 8097 origin is refused |
| P-17 | Simplicity and dependencies | PASS | No new dependency or build change; one constant and one docs-check rule |
| P-18 | Modules build standalone | N/A | No Gradle change; mission-control stays a standalone npm project |
| P-19 | Documentation follows behaviour | PASS | mission-control/README.md, the root README, `tools/mission-control.md` and log.md updated; the docs-check README and header document PORT-CLASH and the extended PORT |

## Independent Review

The spec-reviewer agent returned **MET**. It found every AC proven and every policy PASS or N/A, with
five minor findings and nothing blocking:
1. **The generated `openwiki/` pages still say 8097** (`quickstart.md:42`,
   `tools/mission-control-and-dev-tools.md:92,104`). Not fixed here: `openwiki/` is generated and
   agents never edit it. It is outside AC-3's live docs, and the OpenWiki workflow regenerates it
   after the commit. Recorded under Follow-ups.
2. **A row whose owner link is wrapped in formatting was skipped.** For example
   `**[x](x/)**`. Fixed: the owner pattern allows leading `*`, `_`, backticks and spaces. The new
   assertion is in `port clashes and module default ports`.
3. **Ranges and grouped numbers were dropped or misread.** For example `8099-8100` and
   `8,090`. Fixed: such a group is now reported as `PORT` ("state each port as a plain number").
   It has a test, and the cell format is documented in the README rule row.
4. **8096 (grafana-mcp) was not reserved.** Fixed: added to `ports.reserved` in the config, the
   README and the design. Ports stated in prose outside the Modules table are still not
   cross-checked. That is within the proposal's scope, and it is recorded under Follow-ups.
5. **verification.md was unfilled when the review ran.** Filled in now, with the docs-check
   results.

After the fixes: `npm --prefix tools/docs-check test` gave 15/15, `node tools/docs-check/docs-check.mjs`
reported 0 errors, and `spec verify` was re-run (see Automated Evidence).

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-11T10:40:57Z (after the review fixes), result pass, fingerprint 6cbaf4a5f13cfbce, modules
mission-control and oms-knowledge-base.
- Policy check (changes since main, merge-base a59fb790): PASS, no errors or warnings.
- mission-control `npm run typecheck`: exit 0 (evidence/mission-control-1.log).
- mission-control `npm test`: exit 0, 15 files and 48 tests (evidence/mission-control-2.log).
- oms-knowledge-base has no verify command.

`tools/docs-check` is not a spec module, so it was run separately: `npm --prefix tools/docs-check test`
gave 15/15 and `node tools/docs-check/docs-check.mjs` reported 0 errors.
`node tools/okf-check/okf-check.mjs oms-knowledge-base` reported 0 errors and 2 OMS-DRIFT warnings.
Both warnings come from the 2026-12-11 08:49 commit a59fb79, which predates this ticket and touches
neither page: `delivery/ci-cd.md` (build.yml) and `semantic-layer/knowledge-graph.md` (okf-check.mjs).

## Follow-ups

- The okf-check drift warnings on `delivery/ci-cd.md` and `semantic-layer/knowledge-graph.md`, from
  commit a59fb79, need those pages re-read and re-stamped. That fits SPEC-0121 (KB checks in verify).
- `openwiki/quickstart.md` and `openwiki/tools/mission-control-and-dev-tools.md` still give
  mission-control 8097 and warn about the clash. The scheduled OpenWiki update regenerates them
  after this change is committed; run it by hand if the wait matters.
- Ports stated in prose (CLAUDE.md's Monitoring section, the knowledge-base infrastructure pages) are
  not clash-checked. Extend PORT-CLASH only if a clash shows up there.

## Verdict

Verdict: GOAL MET
