# Design — SPEC-0118: Resolve the port 8097 clash with kb-explorer

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**mission-control's port.**
- `mission-control/src/server/config.ts` parses the environment with zod. `MC_PORT` is
  `z.coerce.number().int().default(8097)`, and `loadConfig()` returns it as `port`.
- `src/server/index.ts` passes `defaultOrigins(config.port)` to `createApp`.
- `src/server/api/routes.ts` declares `defaultOrigins(port = 8097, devPort = 5181)`. It builds the
  `http://{localhost,127.0.0.1}:{port,devPort}` origins that the POST guard accepts.
- Two more places hard-code 8097: the Vite dev proxy (`vite.config.ts`: `/mc` →
  `http://127.0.0.1:8097`, plus a comment) and `scripts/e2e-run.mjs` (the `--mc` default, plus its
  usage comment).

**Tests.**
- `test/server/api.test.ts` "refuses cross-site and non-JSON POSTs" accepts origin
  `http://127.0.0.1:8097` as the UI's own. It builds the app without `allowedOrigins`, so it uses
  the `defaultOrigins()` defaults.
- No test covers `loadConfig`. Vitest's node project includes `test/server/**/*.test.ts`.

**Docs that state the port.**
- mission-control: `mission-control/README.md` (the run commands, the `MC_PORT` row, the Origin
  paragraph).
- Root `README.md`, Modules table, mission-control row: `8097`.
- `oms-knowledge-base/tools/mission-control.md`, lines 36 and 165.
- kb-explorer's 8097 is stated in `CLAUDE.md`, `.github/copilot-instructions.md`, `cockpit.yaml`,
  and the knowledge-base pages `system-context.md`, `local-docker-stack.md`, `tools/kb-explorer.md`
  and `tools/knowledge-server.md`. These stay unchanged.
- `mission-control/docs/` (the design history) never names the port.

**The docs check.** `tools/docs-check/docs-check.mjs` → `checkRepo`:
- It checks the root README's sections, SVG count and module links.
- For each `services` module it compares the README's `| HTTP port |` row against `server.port` in
  `application.yml` (rule `PORT`, helper `serverPort`).
- Nothing compares ports across modules or against tools outside the repository.
- Tests copy the `test/fixtures/valid/` tree and apply edits (`check({...})`). The fixture's root
  README has a two-column Modules table (`| Module | Role |`).

The closest existing example is the `PORT` rule for service READMEs. It reads a default from a
module's config file and compares it with what the docs state. PORT-CLASH follows its shape.

## Approach

**1. mission-control defaults to 8099.**

| Place | Change |
|---|---|
| `src/server/config.ts` | Export `DEFAULT_PORT = 8099`. `MC_PORT` uses `.default(DEFAULT_PORT)` |
| `src/server/api/routes.ts` | `defaultOrigins(port = DEFAULT_PORT, devPort = 5181)`, imported from config |
| `vite.config.ts` | Proxy `/mc` → `http://127.0.0.1:8099`, and the comment. It stays a literal: the Vite config is not part of the server build, and one literal is simpler than an import across the tsconfig boundary |
| `scripts/e2e-run.mjs` | The `--mc` default and the usage comment → `http://127.0.0.1:8099` |

**2. Tests.**
- New `test/server/config.test.ts`:
  - `loadConfig({})` gives port 8099;
  - `loadConfig({ MC_PORT: '9123' })` gives port 9123;
  - `defaultOrigins()` equals the four 8099/5181 origins;
  - a new `test/repo` test reads `vite.config.ts` and `scripts/e2e-run.mjs` as text and asserts
    both target `http://127.0.0.1:8099` and never `8097` (AC-2).
- `api.test.ts`: the accepted origins become `http://localhost:5181` and `http://127.0.0.1:8099`.
  A new assertion checks that a POST from `http://127.0.0.1:8097` gets 403 (AC-1).

**3. Docs.** Every mission-control port statement becomes 8099:
- `mission-control/README.md`: the run commands, the `MC_PORT` default and the Origin paragraph;
- the root `README.md` Modules table;
- `oms-knowledge-base/tools/mission-control.md`, lines 36 and 165 (re-stamp `updated`);
- a SPEC-0118 entry in `oms-knowledge-base/log.md`.

**4. PORT-CLASH in `tools/docs-check`.** It runs inside the root-README block of `checkRepo`, after
MODULE-LINKS:
- **Parse the Modules table.** For each table row in `sectionText(md, 'Modules')`, the owner is the
  first cell's link text, and its ports are every number of 2 to 5 digits in the last cell that
  stands alone (`\b\d{2,5}\b`). Rows without a number (libraries, `—`) are skipped. A row may
  state several ports, such as oms-core's `8090 (8093 as oms-query)`; one owner may repeat its
  own port.
- **Add the reserved ports.** Config `ports.reserved` is an object of owner → port for tools that
  run beside the OMS: `{ "kb-server": 8091, "kb-explorer": 8097, "Grafana": 3000 }`.
- **Report clashes.** A port with more than one owner gives
  `err(rootFile, 'PORT-CLASH', 'port 8097 is stated for both mission-control and kb-explorer')`.
- **Compare with the configured default.** For each entry in `ports.modules`, an object of module →
  `{ file, pattern }`:
  - read the file and take the pattern's first capture group as the default port;
  - if the module's first port in the table differs, report
    `err(rootFile, 'PORT', 'the Modules table states 8097 for mission-control, but <file> defaults to 8099')`;
  - a missing file or pattern also gives `PORT`.
- **Configuration.** The real `docs-check.config.json` gets:

```json
"ports": {
  "reserved": { "kb-server": 8091, "kb-explorer": 8097, "Grafana": 3000 },
  "modules": {
    "mission-control": { "file": "mission-control/src/server/config.ts", "pattern": "DEFAULT_PORT\\s*=\\s*(\\d+)" }
  }
}
```

- **Fixture.** The valid fixture's Modules table gets a third column, Port:
  - `svc-a` 8095, `lib-a` library, `kb` —;
  - a new `tool-a` row with 8096, and a `tool-a/src/config.ts` containing `DEFAULT_PORT = 8096`;
  - the fixture config gets `ports.reserved: { "ext-ui": 8097 }` and a `ports.modules.tool-a`
    entry.

  MODULE-LINKS only demands links for modules named in `settings.gradle` and `specs/config.json`,
  so an extra `tool-a` row is harmless.
- **Rule documentation.** The tool's README rules table and the file's header comment list
  PORT-CLASH and the extended PORT.

```mermaid
flowchart LR
  T[root README Modules table] --> P[owner → ports]
  R[ports.reserved] --> P
  P -->|port with 2 owners| C[PORT-CLASH]
  M[ports.modules file + pattern] -->|default ≠ table port| X[PORT]
```

| What Changes (proposal) | Where |
|---|---|
| Default 8097 → 8099, `MC_PORT` still overrides | `config.ts` `DEFAULT_PORT`; `routes.ts` `defaultOrigins` |
| Proxy, e2e, tests, docs follow | `vite.config.ts`, `scripts/e2e-run.mjs`, `api.test.ts`, `config.test.ts`, the READMEs, the KB page |
| kb-explorer keeps 8097 | no edits to its references |
| PORT-CLASH rule | `docs-check.mjs`, `docs-check.config.json`, fixture, tests, README |

## Contract Changes

None — no OpenAPI or Avro change. mission-control's HTTP API paths are unchanged; only the default
listening port moves.

## Data & Persistence

None — mission-control's run store (`MC_DATA_DIR`) is unaffected.

## Events & Messaging

None — mission-control's Kafka consumers and the OMS topics are unchanged.

## Domain, State & Orchestration

None — no order state, pipeline or validation change.

## Alternatives & Decisions

- **Decision: move mission-control, not kb-explorer.** kb-explorer belongs to the general-purpose
  knowledge-server repository, and its 8097 is stated in eight places here and in that repository's
  compose file and smoke test. mission-control is in this repository and loopback-only.
  Rejected: moving kb-explorer, which is a change in another repository for an OMS-local problem.
- **Decision: 8099.** It is the next free port in the 809x block. Rejected: 8096, which compose
  uses for the Grafana MCP server.
- **Decision: reserved ports in the docs-check config, not parsed from the other repository.**
  Rejected: reading `../knowledge-server/docker-compose.yml`. CI checks out only this repository, so
  the check would pass or fail depending on what is cloned next to it.
- **Decision: a literal in `vite.config.ts`, not an import of `DEFAULT_PORT`.** The repo test
  (AC-2) pins the literal to 8099, so the two cannot drift silently. Rejected: importing server
  code into the Vite config, which couples the two tsconfig projects for one number.
- **Decision: compare only the first port of a row with the configured default.** It is the
  module's own port; later numbers in the cell describe variants, such as oms-query.
- No new dependency, and no build change (P-17).

## Risks & Mitigations

- **Someone's bookmark or script still uses 8097.** After the change it reaches kb-explorer, or
  nothing. The README and the KB page state the new port, `MC_PORT=8097` restores the old one, and
  the 403 for the 8097 origin makes a stale UI tab fail visibly.
- **PORT-CLASH false positives on numbers that are not ports.** Only the Modules table's last
  column is read, and today it holds only ports, `library` and `—`. The fixture test covers a
  multi-port cell.
- **A future module stated in the table without a `ports.modules` entry.** It is still
  clash-checked; only the default comparison needs the entry.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `mission-control/test/server/config.test.ts#defaults to port 8099 and MC_PORT overrides it`; `#default origins are the server on 8099 and the dev server`; `test/server/api.test.ts#refuses cross-site and non-JSON POSTs` | `loadConfig({}).port === 8099`; `MC_PORT=9123` gives 9123; the default origins are exactly the four 8099/5181 origins; a POST from `http://127.0.0.1:8099` passes the guard (409), and one from `http://127.0.0.1:8097` gets 403 |
| AC-2 | repo | `mission-control/test/repo/ports.test.ts#dev proxy and e2e script target 8099` | `vite.config.ts` and `scripts/e2e-run.mjs` contain `http://127.0.0.1:8099` and no `8097` |
| AC-3 | repo | `tools/docs-check/test/repo.test.mjs#the repository passes docs-check` (PORT-CLASH and PORT on the real tree); `mission-control/test/repo/ports.test.ts#mission-control docs state 8099` | The real root README states 8099 for mission-control, with no clash against kb-explorer 8097. `mission-control/README.md` and `oms-knowledge-base/tools/mission-control.md` contain no `8097` |
| AC-4 | unit | `tools/docs-check/test/docs-check.test.mjs#port clashes and module default ports` | Fixture edits: two rows with the same port give `PORT-CLASH` naming both owners; a row with a reserved port gives `PORT-CLASH` naming the reserved owner; a multi-port cell of one owner gives nothing; `tool-a`'s row differing from its `DEFAULT_PORT` gives `PORT`; a missing config file gives `PORT`; the CLI exits 1 on a clash |
| AC-5 | repo | `tools/docs-check/test/repo.test.mjs#the repository passes docs-check`; mission-control `npm run typecheck`, `npm test` | The real tree exits 0; all suites pass |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model change |
| P-03 | Never edit generated code | comply | No generated file touched |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No order state touched |
| P-06 | Kafka only through the transactional outbox | n/a | No publishing change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database schema |
| P-08 | Concurrency and idempotency are explicit | n/a | No concurrent path changed |
| P-09 | Commands and queries stay separate | n/a | No OMS command or query path changed |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changed |
| P-11 | Layering and conventions | comply | The default is a named constant in mission-control's config module, and the routes import it; the docs-check rule follows the existing PORT rule's shape |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | comply | The refused-origin path keeps its Problem+JSON 403; nothing else changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Each AC has a named test (Test Strategy), written red first |
| P-15 | Observability | n/a | No telemetry change |
| P-16 | Security | comply | The POST origin guard keeps its shape; only the default port in it moves, and a test proves the old origin is refused. Still loopback-only |
| P-17 | Simplicity and dependencies | comply | No new dependency or build change. One constant and one docs-check rule |
| P-18 | Modules build standalone | n/a | No Gradle change; mission-control stays a standalone npm project |
| P-19 | Documentation follows behaviour | comply | The mission-control README, the root README and `tools/mission-control.md` move to 8099, the KB log has an entry, and the docs-check README documents the new rule |

## Knowledge Base Updates

- `tools/mission-control.md`: the port is 8099 (the "What it is" paragraph and the run commands).
  Re-stamp `updated`.
- `log.md`: a SPEC-0118 entry saying that mission-control moved to 8099 and that the docs check
  catches port clashes.
