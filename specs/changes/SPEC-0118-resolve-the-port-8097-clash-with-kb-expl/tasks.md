# Tasks — SPEC-0118: Resolve the port 8097 clash with kb-explorer

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write config.test.ts (default 8099, MC_PORT override, default origins) red, then add `DEFAULT_PORT = 8099` to config.ts and use it in routes.ts `defaultOrigins` (AC-1)
  - files: mission-control/test/server/config.test.ts, mission-control/src/server/config.ts, mission-control/src/server/api/routes.ts
  - verify: `npm --prefix mission-control test -- test/server/config.test.ts` passes
- [x] **T-2** Update api.test.ts: accepted origins are localhost:5181 and 127.0.0.1:8099, and a POST from 127.0.0.1:8097 gets 403 (AC-1)
  - files: mission-control/test/server/api.test.ts
  - verify: `npm --prefix mission-control test -- test/server/api.test.ts` passes
- [x] **T-3** Write test/repo/ports.test.ts red (proxy, e2e default and mission-control docs on 8099, no 8097), then move vite.config.ts and scripts/e2e-run.mjs to 8099 (AC-2)
  - files: mission-control/test/repo/ports.test.ts, mission-control/vite.config.ts, mission-control/scripts/e2e-run.mjs
  - verify: `npm --prefix mission-control test -- test/repo/ports.test.ts` passes the proxy and e2e cases
- [x] **T-4** Move the mission-control docs to 8099: mission-control/README.md, the root README Modules row, oms-knowledge-base/tools/mission-control.md (re-stamp updated), and a SPEC-0118 entry in log.md (AC-3)
  - files: mission-control/README.md, README.md, oms-knowledge-base/tools/mission-control.md, oms-knowledge-base/log.md
  - verify: `npm --prefix mission-control test -- test/repo/ports.test.ts` passes, `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors, and `grep -rn 8097` over the live docs shows only kb-explorer references
- [x] **T-5** Write the PORT-CLASH fixture tests red, then extend the fixture (Port column, tool-a row and config, ports block) and implement PORT-CLASH plus the module-default PORT check in docs-check.mjs (AC-4)
  - files: tools/docs-check/test/docs-check.test.mjs, tools/docs-check/test/fixtures/valid/**, tools/docs-check/docs-check.mjs
  - verify: `npm --prefix tools/docs-check test` passes, including "port clashes and module default ports"
- [x] **T-6** Add the ports block to the real docs-check.config.json and document PORT-CLASH and the extended PORT in the tool's README and header comment (AC-3, AC-5)
  - files: tools/docs-check/docs-check.config.json, tools/docs-check/README.md, tools/docs-check/docs-check.mjs
  - verify: `node tools/docs-check/docs-check.mjs` exits 0 and `npm --prefix tools/docs-check test` passes
- [x] **T-7** Run mission-control's typecheck and full test suite (AC-5)
  - files: —
  - verify: `npm --prefix mission-control run typecheck` and `npm --prefix mission-control test` pass
- [x] **T-8** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5)
  - verify: `node specs/tools/spec.mjs verify SPEC-0118` exits 0

## Notes

- tools/docs-check is not a spec module, so its tests run in T-5 and T-6 and are recorded in verification.md.
