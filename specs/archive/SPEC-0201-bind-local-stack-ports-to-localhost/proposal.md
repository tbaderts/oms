# Proposal — SPEC-0201: Bind local stack ports to localhost

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

OMSLab is public since 0.1.0, so people who do not know the stack start it on their own computers.
`docker-compose.yml` publishes 24 ports, and 23 of them have no address, so Docker opens them on every
network interface. Anyone on the same network, for example in a café or an office, can then reach
PostgreSQL, Kafka, pgAdmin, Grafana and Keycloak. Their passwords are development defaults that stand in
this repository, Kafka needs none, and the price service answers without a token (TD-33). Docker adds its
own firewall rules, so a host firewall such as `ufw` often does not stop this.

Only `grafana-mcp` (8096) is bound to `127.0.0.1` today. The 0.1.0 changelog names the open ports as a
known limit and asks for a trusted network. If nothing changes, every new user has to read that line and
act on it.

## What Changes

- Every port that the local stack publishes is reachable from the same computer only. The port numbers
  stay the same, and so do all `localhost` addresses in the documentation, the scripts and the cockpit.
- **BREAKING** for anyone who opens the stack from another device, such as the UI on a phone: that
  connection is refused. An SSH tunnel still works.
- **BREAKING** for the knowledge server on Linux, only when its telemetry export is switched on (it is off
  by default, and off on the maintainer's computer). Its container sends to port 4318 of the host through
  the Docker bridge, which is not localhost. The knowledge base will say what to do instead.
- A test fails when someone adds a port that is open to the network.
- The change takes effect when the containers are created again (`docker compose up -d`).

## Scope

### In scope

- The published ports in the root `docker-compose.yml`, including the profile `two-instances`.
- A test for the rule, and the existing test that expects the old port text of `oms-core-2`.
- The knowledge base pages that describe the ports.

### Out of scope

- A setting that opens the ports again (see Open Questions).
- Passwords, encryption between the services, and the missing token checks (TD-33, TD-34).
- Services that run on the host with `./gradlew bootRun`: they choose their own address.
- The compose file of the knowledge server. It is in its own repository and needs its own ticket (`KS-nnnn`).
- The 0.1.0 entry in `CHANGELOG.md`: it stays true for that release. The entry for the next release is
  written when that release is made.

## Acceptance Criteria

- **AC-1** — Given the root `docker-compose.yml`, when the published ports of all services are read,
  those behind a profile included, then every one of them is bound to `127.0.0.1`.
- **AC-2** — Given a port entry without an address, with `0.0.0.0`, or in the long form without
  `host_ip`, when the same check reads it, then the check fails and names the service and the entry.
- **AC-3** — Given the changed file, when the host and container ports are compared with those before the
  change, then all 24 pairs are the same, and `PGADMIN_PORT` still sets the port of pgAdmin.
- **AC-4** — Given the running stack, when the scenario suite runs against the `localhost` addresses, then
  every scenario passes; and when a published port is opened through another address of the same computer,
  then the connection is refused.
- **AC-5** — Given the knowledge base, when a reader opens the page of the local stack, then it says that
  the ports are reachable from the same computer only, how to reach them from another device, and how a
  container outside the stack, such as the knowledge server, sends its telemetry.

## Impact

| Area | Impact |
|---|---|
| Modules | `stack` (docker-compose.yml), `oms-core` (tests only), `oms-knowledge-base` |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none. Kafka already advertises `localhost:9092` to clients on the host |
| Consumers (oms-ui, downstream) | none on the same computer: oms-ui, mission control, the cockpit and the scripts use `localhost` or `127.0.0.1`. Other devices, and the knowledge server's optional telemetry on Linux, lose access |
| Knowledge base | `infrastructure/local-docker-stack.md`, `infrastructure/observability.md` (knowledge server telemetry), `architecture/technical-debt/technical-debt-register.md` (TD-33: who can reach the ports), `log.md` |

## Open Questions

- [resolved] Does anyone need the stack from another device? → assumption: no. There is no setting to open
  the ports, because the UI would not work from another device anyway: its addresses and its sign-in name
  `localhost`. An SSH tunnel keeps them valid. A setting can be added later without breaking anything.
- [resolved] Should the knowledge server's telemetry keep working without a change there? → assumption: no.
  The only way in this repository is to leave port 4318 open, for an export that is off by default.
- [resolved] Only IPv4 (`127.0.0.1`), or also IPv6 (`::1`)? → assumption: IPv4 only, as `grafana-mcp` does
  today. A client that tries `::1` first is refused and then uses `127.0.0.1`.
