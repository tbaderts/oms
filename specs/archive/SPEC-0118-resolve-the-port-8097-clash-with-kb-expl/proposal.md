# Proposal — SPEC-0118: Resolve the port 8097 clash with kb-explorer

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

mission-control and kb-explorer both listen on port 8097, so they cannot run on one machine at the
same time:
- mission-control's server defaults to `MC_PORT` 8097 (`mission-control/src/server/config.ts`).
- kb-explorer is published on `UI_PORT` 8097 by the knowledge-server compose file.

Developers run both: the knowledge server is part of the OMS workflow (CLAUDE.md, MCP integration),
and mission-control is how load runs are done.

Whichever starts second fails to bind. Worse, mission-control's Vite dev proxy (`/mc` →
`127.0.0.1:8097`) silently talks to kb-explorer when that is the one listening.

The documentation repeats the clash. The root README's Modules table gives mission-control 8097,
while CLAUDE.md, `.github/copilot-instructions.md`, `cockpit.yaml` and four knowledge-base pages give
kb-explorer 8097. SPEC-0117 found this but left it for a separate ticket.

The docs check (`tools/docs-check`) did not catch it: it verifies each service README against its
own `application.yml`, but never compares ports across tools. If nothing changes, the next person
who runs both tools hits the clash, and nothing stops a new one from being documented.

## What Changes

- mission-control's default port moves from 8097 to **8099**. `MC_PORT` still overrides it.
- Every reference to mission-control's port follows:
  - the server default and its default allowed origins;
  - the Vite dev proxy;
  - the e2e script default;
  - the tests;
  - the mission-control README, the root README Modules table and the knowledge-base page
    `tools/mission-control.md`.
- kb-explorer keeps 8097. Its references stay as they are.
- `tools/docs-check` gets a **PORT-CLASH** rule:
  - the ports in the root README's Modules table, plus a configured list of tools that run beside
    the OMS (kb-server 8091, kb-explorer 8097, Grafana 3000), must not repeat;
  - mission-control's port in that table must equal the `MC_PORT` default in its config.

## Scope

### In scope

- mission-control's default port and every place that states it.
- The PORT-CLASH rule in `tools/docs-check`, its tests and its README.

### Out of scope

- Changing kb-explorer or anything in the knowledge-server repository.
- A general registry of every port in `docker-compose.yml`. Infrastructure ports (Postgres, Kafka,
  the LGTM stack) are fixed by their images, and no clash is known.

## Acceptance Criteria

- **AC-1** — Given mission-control started without `MC_PORT`, when its configuration is loaded, then
  the port is 8099. The default allowed origins are `http://localhost:8099`, `http://127.0.0.1:8099`
  and the dev server on 5181. A request from origin `http://127.0.0.1:8097` is refused. With
  `MC_PORT=9123`, the port is 9123.
- **AC-2** — Given the mission-control dev setup, when the Vite config and the e2e script are read,
  then the `/mc` proxy and the script's default `--mc` both target `http://127.0.0.1:8099`.
- **AC-3** — Given the live documentation, when it is searched for the port of mission-control, then
  every statement gives 8099. Live documentation means the READMEs, `CLAUDE.md`,
  `.github/copilot-instructions.md`, `cockpit.yaml` and `oms-knowledge-base/` except `log.md`.
  Where 8097 still appears, it refers to kb-explorer.
- **AC-4** — Given a fixture root README whose Modules table repeats a port, or uses a port from the
  configured list of tools beside the OMS, when the docs check runs, then it prints `PORT-CLASH`
  naming the file and both owners, and exits 1. Given a fixture where mission-control's port in the
  table differs from the `MC_PORT` default, the check reports `PORT` for mission-control.
- **AC-5** — Given the repository after this change, when `node tools/docs-check/docs-check.mjs`
  runs, then it exits 0, and `npm --prefix tools/docs-check test` and mission-control's
  `npm run typecheck` and `npm test` pass.

## Impact

| Area | Impact |
|---|---|
| Modules | mission-control, oms-knowledge-base (plus `tools/docs-check`) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | People with a bookmark or script for `http://127.0.0.1:8097`. The e2e script and the docs move with it, and `MC_PORT=8097` restores the old port |
| Knowledge base | `tools/mission-control.md`; a log.md entry |

## Open Questions

- [resolved] Which tool moves? → mission-control. It is in this repository and loopback-only.
  kb-explorer belongs to the general-purpose knowledge-server repository, and its 8097 is cited in
  more places.
- [resolved] Which port? → assumption: 8099, the next free port in the 809x block. Neither compose
  file nor any service default uses it. It is cheap to change.
