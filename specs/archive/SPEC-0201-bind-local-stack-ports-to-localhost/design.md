# Design — SPEC-0201: Bind local stack ports to localhost

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- `docker-compose.yml` has 24 entries under `ports:`, in 20 services. 23 are `"<host>:<container>"`, two of
  them without quotes (Grafana, Loki), and one is `"${PGADMIN_PORT:-5050}:80"`. Only `grafana-mcp` has an
  address: `"127.0.0.1:8096:8000"`. That entry is the pattern for the rest.
- Containers reach each other over the network `app-net` by service name. Published ports do not matter there.
- Everything on the host uses `localhost` or `127.0.0.1`: the root `cockpit.yaml`, mission control
  (`src/server/config.ts`), the scripts in `oms-core/scripts`, the browser addresses of oms-ui, the issuer
  of Keycloak, and Kafka's advertised listener `localhost:9092`.
- `oms-core/src/test/java/org/omslab/core/config/ComposeTwoInstanceOptionTest.java` reads the compose file
  with SnakeYAML and expects `8095:8090`. It is the closest example for the new test.
- The `test` task of oms-core does not declare `docker-compose.yml` as an input. After a change to that file
  alone, Gradle calls the test up to date and does not run it.
- `oms-core/src/test/…/OrderLifecyclePageTest` is the example for a test that reads a knowledge base page,
  with the page as a declared input.
- The knowledge server's container sends telemetry to `host.docker.internal:4318`. On Linux that is the
  address of the Docker bridge, so a port on `127.0.0.1` refuses it. Docker Desktop forwards it to localhost
  (corrected by D6: this holds on Linux too).

Pages read: `infrastructure/local-docker-stack.md`, `infrastructure/observability.md`, TD-33 in the
technical debt register, `delivery/testing.md`.

## Approach

| Change in the proposal | Where |
|---|---|
| Ports reachable from the same computer only | `docker-compose.yml`: `127.0.0.1:` in front of 23 entries, all in quotes; one comment at the top of `services:` with the rule and its test. `grafana-mcp`'s comment no longer calls its port an exception |
| A test that fails for an open port | New `ComposePublishedPortsTest` in `oms-core/src/test/java/org/omslab/core/config/` |
| The existing test | `ComposeTwoInstanceOptionTest` expects `127.0.0.1:8095:8090` |
| The tests run when the files change | `oms-core/build.gradle`: `docker-compose.yml` and `local-docker-stack.md` as inputs of `test` |
| What to do from another device, and for the knowledge server | Knowledge base pages, below |

`ComposePublishedPortsTest` has one helper, `openPorts(services)`. For every entry of every service it
returns `"<service>: <entry>"` unless the entry is bound to `127.0.0.1`:

- short form: the text starts with `127.0.0.1:`;
- long form (a map): `host_ip` is `127.0.0.1`;
- anything else, such as a bare number, is open;
- a service with `network_mode: host` is reported too, because it has no published ports (code review, F-5).

It reads the file directly, so services behind a profile are included and no Docker is needed.

## Contract Changes

None — no API and no message changes.

## Data & Persistence

No schema change. Creating the containers again keeps the volumes, and deletes what the services without a
volume hold (see Risks).

## Events & Messaging

None — topics and listeners stay. Kafka still listens on all addresses inside its container; only the
published port changes.

## Domain, State & Orchestration

None — no application code changes.

## Alternatives & Decisions

- **D1: `127.0.0.1` in every entry.** Rejected: a variable such as `OMS_BIND_ADDRESS` with localhost as the
  default. The approved proposal leaves a setting out. Rejected: a default address in Docker's daemon
  settings (`"ip": "127.0.0.1"`), which each user would have to set and which changes their other projects.
- **D2: the check is a unit test of oms-core.** It needs no Docker and runs on every push. Rejected: a tool
  in `tools/` with its own CI step; that is more to maintain for one rule, and oms-core already tests the
  compose file. Rejected: `docker compose config` as the source, which needs Docker and leaves services
  behind a profile out.
- **D3: two more inputs of oms-core's `test` task.** Without them the new test would not run after the
  change it is made for. This is a build change (rule R10) without a dependency.
- **D4: AC-3 compares the compose file with the page.** The test compares the host ports with the port column
  of the service table in `local-docker-stack.md`, which this ticket does not renumber. A list of ports in
  the test would only repeat the file. The container ports are compared once, in a recorded run of
  `docker compose config` before and after the change.
- **D5: the refused connection in AC-4 is a recorded run.** While the stack runs, every published port that
  is up is opened through `127.0.0.1` and through the computer's other addresses. Rejected: a test in the
  scenario suite. It would check what Docker does with an address that AC-1 already checks in the file.
- **D6 (changed during implementation): only Docker Engine cuts the knowledge server off, not Linux as such.**
  The proposal says "on Linux". The maintainer's Linux computer runs Docker Desktop, and there a container
  outside the stack still reached `host.docker.internal:4318` with the port on `127.0.0.1` (HTTP 200). The
  pages therefore name Docker Engine. That case follows from how Docker Engine publishes ports and was not
  tried, because this computer does not have it. The way through the network `oms_app-net` was tried and works.

## Risks & Mitigations

- **A client that uses another address of the host.** The search found only the knowledge server's telemetry.
  The page says how to connect it: join the network `oms_app-net` and send to `http://alloy:4318`.
- **A client that resolves `localhost` to `::1` first.** It is refused and then tries `127.0.0.1`. Java, Node
  and browsers do this. `grafana-mcp` has worked this way since SPEC-0038.
- **Running containers keep their old ports** until `docker compose up -d` creates them again. The page and
  the log say so.
- **Creating them again deletes data** (found by the code review, F-3): Kafka, the schema registry, Keycloak,
  Loki, Mimir and Tempo have no volume. This is so for every change of their settings, not only for this one. The page and
  the log warn about it. Volumes for these services are a change of their own.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `ComposePublishedPortsTest#everyPublishedPortIsBoundToLocalhost` | `openPorts` of the real file is empty, and the file has published ports at all |
| AC-2 | unit | `ComposePublishedPortsTest#anOpenPortIsReported` (parameterized) | `3000:3000`, `${PGADMIN_PORT:-5050}:80`, `0.0.0.0:80:80`, a bare number and the long form without `host_ip` are each reported with service and entry; `127.0.0.1:…` and the long form with it are not |
| AC-3 | unit, and a recorded run | `ComposePublishedPortsTest#theHostPortsAreThoseOfTheStackPage` | The host ports, with the default of `PGADMIN_PORT`, equal those in the page's table. Recorded: `docker compose --profile two-instances config` before and after gives the same 24 pairs, and `PGADMIN_PORT=5051` changes pgAdmin's port |
| AC-4 | e2e, and a recorded run | `npm run verify:stack` (all scenarios) | Every scenario passes over `localhost`. Recorded: through the computer's other addresses each open port is refused |
| AC-5 | unit | `ComposePublishedPortsTest#theStackPageSaysWhoCanReachThePorts` | The page has the section "Who can reach the ports" with `127.0.0.1`, an `ssh -L` command and `http://alloy:4318` |

`ComposeTwoInstanceOptionTest` keeps covering the second instance, with the new port text.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched |
| P-02 | Specification before code, generated models only | n/a | No API or message change |
| P-03 | Never edit generated code | comply | No generated file is edited |
| P-04 | Contracts evolve compatibly | n/a | The contracts do not change |
| P-05 | Every state change is recorded in the event log | n/a | No state change |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No command or update path changes |
| P-09 | Commands and queries stay separate | n/a | No application code changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changes |
| P-11 | Layering and conventions | comply | The test is a sibling of `ComposeTwoInstanceOptionTest` |
| P-12 | Jackson 3 only | n/a | No JSON code; the test uses SnakeYAML like its sibling |
| P-13 | Errors and validation follow the framework specs | n/a | No API changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The tests are written and seen failing before the compose file changes; AC-3 and AC-4 also have a recorded run (D4, D5) |
| P-15 | Observability | comply | The stack's telemetry stays in-network; the page covers the one sender outside it |
| P-16 | Security | comply | The change closes 23 ports to the network. Development passwords stay as they are |
| P-17 | Simplicity and dependencies | comply | No dependency and no setting; the build change is D3 |
| P-18 | Modules build standalone | comply | oms-core already reads files of the repository in its tests |
| P-19 | Documentation follows behaviour | comply | The pages below change in this ticket |

## Knowledge Base Updates

- `infrastructure/local-docker-stack.md`: new section "Who can reach the ports" (this computer only, SSH
  tunnel, containers outside the stack, create the containers again); `grafana-mcp` loses "(localhost only)",
  which now holds for all.
- `infrastructure/observability.md`: how the knowledge server reaches Alloy on Linux; the Grafana MCP server's
  port is no longer special.
- `architecture/technical-debt/technical-debt-register.md`: TD-33 says that the local ports are reachable from
  the same computer only.
- `log.md`: an entry for the change.
