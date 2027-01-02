# Verification — SPEC-0201: Bind local stack ports to localhost

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

`ComposePublishedPortsTest` ran in this verify run with 17 tests, none failed or skipped (evidence/oms-core-1.log).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Every published port is bound to `127.0.0.1` | `#everyPublishedPortIsBoundToLocalhost` reads the real file, `oms-core-2` included | PASS |
| AC-2 | An open port is reported with service and entry | `#anOpenPortIsReported` (7 cases), `#aServiceOnTheHostNetworkIsReported`; `#aPortOnLocalhostIsNotReported` for the opposite | PASS |
| AC-3 | The port numbers stay the same | `#theHostPortsAreThoseOfTheStackPage`. Recorded run, repeated by the reviewer: the same 24 host and container pairs before and after; `PGADMIN_PORT=5051` changes only pgAdmin | PASS |
| AC-4 | The scenarios pass over localhost, other addresses are refused | `npm run verify:stack`: 11 of 11 scenarios passed (evidence/stack-1.log). Recorded runs: 16 ports of running containers answered on `127.0.0.1` and were refused on 192.168.0.11, nine of them during this verify run. Not tried live: 5050, 7000, 8080, 8092, 8093, 8095, 8096, 9021; AC-1 covers their settings | PASS |
| AC-5 | The stack page says who can reach the ports | `#theStackPageSaysWhoCanReachThePorts`; the reviewer read the section. Recorded run: a container on `oms_app-net` reached `http://alloy:4318` (HTTP 200) | PASS |

"Recorded run" means a run outside `spec verify` on 2027-01-01, as the design declares (D4, D5).

## Goal Assessment

The goal asks to bind the local ports to localhost, so that people who try the public release are safer. All 24
published ports are bound to `127.0.0.1`, and a test that runs on every push keeps it that way.

Limits, all named on the stack page or in the design:
- Docker Engine before 28.0 on Linux does not fully protect ports on `127.0.0.1`.
- Existing containers keep open ports until they are created again, which deletes Kafka messages and telemetry.
- The proposal says that the knowledge server's telemetry is cut off on Linux. That applies to Docker Engine,
  not to Docker Desktop (D6). Docker Engine was not tried.
- Release 0.1.0 itself still has open ports; people get the change from `main` or the next release.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract is touched |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | No generated file is edited |
| P-04 | Contracts evolve compatibly | N/A | The contracts do not change |
| P-05 | Every state change is recorded in the event log | N/A | No state change |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No command or update path changes |
| P-09 | Commands and queries stay separate | N/A | No application code changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changes |
| P-11 | Layering and conventions | PASS | The new test is a sibling of `ComposeTwoInstanceOptionTest` |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | N/A | No API changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The rule, the page section and the host network case were each seen failing first; AC-3 and AC-4 also have a recorded run (D4, D5) |
| P-15 | Observability | PASS | Services send telemetry in-network, unchanged |
| P-16 | Security | PASS | 23 ports are closed to the network; no secrets in the diff |
| P-17 | Simplicity and dependencies | PASS | No dependency and no setting. The two R10 warnings are D1 and D3 |
| P-18 | Modules build standalone | PASS | No new dependency between modules; oms-core already reads repository files in its tests |
| P-19 | Documentation follows behaviour | PASS | Stack page, observability, TD-33 and the log are updated |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 5 |
| security-review | n/a: `spec step` printed "not required: no security-relevant path is changed" | 0 |
| acceptance-review | yes (verdict MET, provided that the scenario suite passes) | 2 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | `docker compose up -d` leaves an existing `oms-core-2` on its open port | fixed | The page names the command with the profile |
| F-2 | code-review | The steps for the knowledge server lose the network connection when the setting is changed last | fixed | Setting first, connection last |
| F-3 | code-review | The page does not say that creating the containers again deletes Kafka messages, schemas and telemetry | fixed | Warning on the page and in the log. It had already happened on this computer in T-5 |
| F-4 | code-review | Docker Engine before 28.0 lets the same network segment reach ports on `127.0.0.1` | fixed | Named on the page; confirmed in Docker's documentation, docs.docker.com/engine/network/port-publishing |
| F-5 | code-review | A service with `network_mode: host` passes the check | fixed | Reported by `openPorts`; new test `aServiceOnTheHostNetworkIsReported`, seen failing first |
| F-6 | acceptance-review | The page test ends with an index error for a correct port in the long form | fixed | `hostPort` reads `published`; new test `theHostPortIsReadFromBothForms`, seen failing first. The page no longer says that only the short form passes |
| F-7 | acceptance-review | The list of deleted data leaves out what was added in Keycloak's admin console | fixed | Added on the page, in the log and in the design |

## Automated Evidence

`evidence/last-run.json`, 2027-01-01 18:18 UTC: **pass**. Policy check: no errors; two R10 warnings, covered by D1
and D3.

| Module | Result |
|---|---|
| oms-core | `./gradlew check` exit 0: 1,526 unit tests (4 skipped) and 736 integration tests (1 skipped), no failures |
| stack | `npm run verify:stack` exit 0: 11 scenarios passed |
| oms-knowledge-base | 5 commands exit 0 |

## Follow-ups

- The broker, the schema registry, Keycloak, Loki, Mimir and Tempo have no volume, so every change of their compose
  settings deletes their data.
- The next release's changelog entry should say that the local ports are closed to the network.
- Knowledge server (`KS-nnnn`): a way to join the stack's network, for telemetry with Docker Engine on Linux.

## Verdict

Verdict: GOAL MET
