# Design — SPEC-0198: Run the scenario suite in spec verify

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Modules of a run.** `verifyModules` in `specs/tools/spec.mjs` takes the ticket's modules and, one level deep, the
  modules their `impacts` name. A module waits until every module of the run whose `impacts` name it has ended. Modules
  with the same `lock` never run together in one checkout, also across runs. `heavy` holds a module for all worktrees.
  A result is reused while the module's files, its `inputs` and its commands are unchanged.
- **The scenarios.** `npm run test:stack` in mission-control first calls `checkStack`
  (`test/stack/support/preflight.ts`), which names every service that does not answer. It looks once, for 10 s.
- **The images.** `oms-core`, `exchange-simulator` and `price-service` in `docker-compose.yml` copy
  `build/libs/*-SNAPSHOT.jar`. Only `bootJar` writes it. oms-core depends on `alloy`, and with it on Loki, Mimir and
  Tempo, which do not fit in the Docker VM next to the scenarios.
- **CI.** `specs/tools/ci-workflow.test.mjs` fails for a module without a job in `build.yml` and for a verify command
  that CI does not run.
- **Closest examples:** `oms-core/scripts/reset-databases.mjs` (drives Compose), and
  `mission-control/test/server/scriptsFailedRun.test.ts` (a stand-in `docker` on the `PATH`).
- **Read:** `delivery/testing.md`, `delivery/software-factory.md`, `delivery/ci-cd.md`,
  `infrastructure/local-docker-stack.md`, `specs/README.md`.

**Measured** on 2027-01-01 on the maintainer's laptop, with only the databases running and the jars already built:

| Step | Time |
|---|---|
| `bootJar` of the three services, up to date | 28 s |
| Images | 4 s |
| Start, until oms-core is healthy | 115 s |
| Scenarios, 7 of 7 passed | 15 s |
| Stop | 15 s |
| **Total** | **about 3 minutes** |

The containers held the jars just built (same SHA-256). All eight used about 3 GB of the 4.7 GB.

## Approach

Configuration decides when the stack runs; one command in mission-control does the work. The spec engine is not changed.

### 1. The module, in `specs/config.json`

```json
"stack": {
  "cwd": "mission-control",
  "verify": ["npm run verify:stack"],
  "lock": "gradle",
  "heavy": true,
  "inputs": ["docker-compose.yml", "build.gradle", "settings.gradle", "gradlew", "gradle", "oms-contracts", "oms-kafka-errors", "oms-core",
             "oms-exchange-simulator", "oms-price-service"]
}
```

- `"stack"` is added to the `impacts` of oms-contracts, oms-kafka-errors, oms-core, oms-exchange-simulator,
  oms-price-service and mission-control. This brings it into their tickets (AC-1) and puts it after them (AC-6, AC-8).
- mission-control gets `"lock": "gradle"`, so that a second run in the same checkout cannot start its tests while the
  stack is up (AC-6).
- `heavy` keeps two worktrees from using the same containers and ports (AC-6).
- `cwd` makes all of mission-control, scenarios included, part of the module's files (AC-7).

### 2. The command, `npm run verify:stack`

It is `node --import tsx test/stack/support/verifyStack.ts`. The steps are in `StackVerification.ts` next to it, which gets what it
calls (Docker, Gradle, the suite, the checks, the clock) as an argument, so that tests can replace it.

```mermaid
flowchart TD
  A[Read which services run] --> B{Docker answers, no load run,<br/>no oms-core-2?}
  B -- no --> X[Say why, exit 1]
  B -- yes --> C[Build the jars, then the images]
  C -- fails --> X
  C --> D[Start databases, Kafka, Keycloak]
  D --> E[Start Schema Registry, price service, simulator, oms-core]
  E --> F{checkStack finds nothing<br/>within 5 minutes?}
  F -- no --> L[Name the services, show their last log lines] --> R
  F -- yes --> G[npm run test:stack] --> R[Restore, exit]
```

1. **Look.** `docker compose ps --status running` gives the services that run before. The command ends here,
   with nothing changed, when Docker does not answer, when a load run is active (`checkNoActiveRun`, exported from
   `preflight.ts`), when `oms-core-2` runs (it would take commands with older code), or when a service runs with other settings than
   Compose would use now (D13). The same look follows the build,
   and its answer is what step 6 restores (D10).
2. **Build.** The jars of earlier builds are deleted (D11). Then `./gradlew :oms-core:bootJar :oms-exchange-simulator:bootJar :oms-price-service:bootJar` in the root, then
   `docker compose build` of the three. A failed build has changed no container (AC-4, AC-5).
3. **Start in two steps.** `docker compose up -d --no-deps --no-build` first for `postgres`, `postgres-replica`, `broker`
   and `keycloak`. When `pg_isready` succeeds in both databases and the broker answers, for `schema-registry` and the three
   services (D9). `--no-deps`
   leaves the observability stack alone. Compose replaces a container whose image changed, running or not (AC-3).
4. **Wait.** `checkStack` is repeated every 3 s until it finds nothing, for at most 5 minutes. When a container of the
   eight has ended, the wait ends at once. On failure it prints the services and the last 40 log lines of each of them.
5. **Run.** `npm run test:stack`; its exit code becomes the command's.
6. **Restore, always.** `docker compose stop -t 30` for the services that did not run before, and
   `docker compose up -d --no-deps --no-build` for those of the eight that did. Nothing calls `down`, `rm` or `-v`.

**Ctrl-C.** SIGINT, SIGTERM and SIGHUP (a closed terminal) end the current step and go to step 6; further signals are ignored until it is done.
The Docker calls of step 6 run in a process group of their own, so that the terminal's Ctrl-C does not reach them. The
exit code is 130, 143 or 129. Another run waits until the command has ended (D15).

**Worktrees.** Compose derives its project name from the folder, and a second project cannot create a container named
`oms-core`. The command therefore passes `-p` with the name of the main checkout's folder, found with
`git rev-parse --git-common-dir`. In a worktree it also passes `--project-directory` with the main checkout and `-f` with the
worktree's `docker-compose.yml`: the images and the Compose file are the ticket's, the `.env` files and mounted folders
are those of the main checkout (D12).

### 3. The CI exception, in `ci-workflow.test.mjs`

`LOCAL_ONLY`, a map from module to reason with the one entry `stack`. Both checks skip its modules, and a test pins the
map to exactly this entry, so that another module cannot be added unnoticed.

## Contract Changes

None — no OpenAPI or Avro file changes.

## Data & Persistence

None — no schema change. oms-core applies the checkout's Liquibase changelogs to the local database when it starts, as
with any start of the stack.

## Events & Messaging

None — the scenarios send the commands they send today.

## Domain, State & Orchestration

None — no OMS code changes. The command's exit codes: 0 all scenarios passed; 1 a scenario, a build or the start failed;
129, 130 and 143 interrupted.

## Alternatives & Decisions

- **D1 — `spec verify` starts and stops the stack.** Rejected: requiring a running stack. It may hold old code, and it
  disturbs `LoadGenerator.test.ts` in the same run.
- **D2 — Order through `impacts` and `lock`.** Rejected: a new engine setting such as `exclusive`. The engine is shared
  with two other repositories, and the existing settings give the order.
- **D3 — mission-control joins the lock `gradle`.** Its tests no longer run beside a Gradle module, which costs their
  duration (under a minute) in a run with both. It also gives the timing test a quieter machine. The name stays, because
  a lock has one name and renaming it would touch every Gradle module.
- **D4 — Every image is built every time.** Rejected: comparing the age of image and code. Gradle and Docker already
  skip what is unchanged, in about 30 s together, and a comparison of our own could be wrong.
- **D5 — The command is TypeScript in mission-control, run with `tsx`**, which is already a development dependency. It
  reuses `checkStack`. Rejected: a script in `specs/tools`, which would have to repeat the checks. No new dependency.
- **D6 — The local database is used**, as approved in the proposal. Rejected: a second Compose project with its own
  volumes; its ports and memory collide with the first.
- **D7 — All scenarios run each time.** They take 15 s of 3 minutes, so choosing some saves nothing.
- **D8 — `stack` also runs for a change that touches only the UI or a document of mission-control.** The engine decides
  by module. Rejected: leaving mission-control out, because then a changed scenario would not be run.
- **D9 — Changed during implementation: the Schema Registry starts after the broker answers**, not together with it. In the
  first live run its container ended, because it waits only 40 s for Kafka and the laptop was busy. Rejected: a longer
  limit in `docker-compose.yml`, which would change the stack for everyone and only move the limit.
- **D10 — Changed after the code review: the stack is looked at again after the build.** A build can take minutes, and a
  load run or a service started meanwhile must be respected.
- **D11 — Changed after the code review: old jars are deleted before the build.** `bootJar` keeps the jar of an earlier
  version, and the image would take it. When a new version no longer matches the Dockerfile's pattern, the image build now
  fails instead of packing old code. Rejected: passing the jar's name to the image build, which needs the version.
- **D12 — Changed after the code review: a worktree uses the main checkout's settings.** With its own, Compose recreates a
  running Keycloak, because the path of its mounted folder differs, and leaves it bound to a folder that is deleted
  later. The cost: a ticket in a worktree that changes `oms-core/.env` or the Keycloak realm is not tested with that
  change. Compared on 2027-01-01 with `docker compose config --hash '*'`: equal for all 21 services.
- **D13 — Changed after the code review: a service that runs with other settings ends the command before it starts.** An
  example is `SIMULATOR_FILL_MODEL=fixed` for load runs: Compose would recreate the container with the defaults, and no
  restore could bring the setting back. The hashes of `docker compose config --hash` are compared with the label of each
  running container. Rejected: going on with a warning, which nobody reads in an evidence log.
- **D14 — The stack can run beside oms-core's integration tests of another worktree.** AC-6 promises rest only within one
  checkout. `heavy` has no resource that two modules share, and adding one is an engine change (D2). Documented in
  `testing.md`, and a follow-up for when worktrees are in regular use.
- **D15 — Changed after the code review: the command holds a lock of its own**, the local port 28198, for as long as it
  runs. The queue of `spec verify` watches the shell that it started. That shell ends with SIGTERM or a closed terminal, and
  the next run would begin while this one still stops services. The port holds back another `stack` only: after such an end,
  tests of mission-control or a Gradle module can start while the services are still stopping (about 20 s). At worst the
  timing test fails once. Closing this needs an engine change (D2). The lock also covers a run started by hand and a second
  clone. Rejected: a file with the process id, which two waiting runs can take over together and which outlives a crash;
  and calling Node without npm, because the shell stays in between.
- **D16 — Changed after the code review: settings of the shell do not count.** `MC_*` except the port, `SIMULATOR_*`,
  `OMS_TOKEN_URI` and `OMS_CORE_JAVA_TOOL_OPTIONS` are removed, so that an export for a load run cannot change the scenarios. The
  client secrets for the checks and the scenarios come from `docker compose config --environment`, because Keycloak gets
  them from the root `.env`, which Node would parse differently.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The start fails for lack of memory because observability containers run | The message names the services that do not answer; `testing.md` says what to stop. The command stops no container it did not start |
| A run killed with SIGKILL leaves containers running | The next run treats them as running before. `testing.md` has the command to stop them |
| The new code does not start, and its container ran before | Restore tries to start it again. It cannot bring back the old code; the message names the service |
| A new layer of about 110 MB per changed oms-core jar stays on the disk | As with every rebuild today. `docker image prune` removes them; the command does not |
| An edited, already applied changelog stops oms-core | Its log lines are printed. The reset script is named in `testing.md` |
| The base images or the Gradle cache need the network | Only when they are not on the machine yet; then the build fails and says so |

## Test Strategy

New files: `mission-control/test/server/stackVerification.test.ts` (steps with replaced calls, and the real command with
a stand-in `docker`, `npm` and `gradlew`), and `specs/tools/stack-module.test.mjs` (OMS only; `spec install` does not
copy it). The latter runs the real engine in a throwaway repository with this repository's `impacts`, `lock`, `heavy`
and `inputs`, and a recorder as every verify command.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | engine | `stack-module.test.mjs` "the modules of the order flow bring in the stack" | `stack` is in the run for each of the six modules alone, and not for the others |
| AC-2 | engine + unit | `stack-module.test.mjs` "a failing stack fails the run"; `stackVerification.test.ts` "a failing scenario is the exit code" | exit 1 and `stack: fail` in `last-run.json`; the suite's output, which names the scenario, reaches the log |
| AC-3 | unit + live | `stackVerification.test.ts` "builds jars and images before it starts anything"; live run with an older image, container running and stopped | the order of the calls and the services named; SHA-256 of the jar in the container equals `build/libs` |
| AC-4 | unit | `stackVerification.test.ts` "Docker does not answer", "a build fails", "a service does not become ready", "a container ends" | exit 1, the cause or service in the output, the suite never called |
| AC-5 | unit + process | `stackVerification.test.ts` "stops only what it started" (passed, failed, not ready), "Ctrl-C restores" with the real command | the services stopped and started again; no `down`, `rm` or `-v` in any call |
| AC-6 | engine | `stack-module.test.mjs` "the stack runs alone", "a second run waits for the stack", "two worktrees take turns" | no overlap of the recorded times |
| AC-7 | engine | `stack-module.test.mjs` "an unchanged stack is reused" | reused when unchanged; runs again after a change to a service, a scenario, or `docker-compose.yml` |
| AC-8 | live | `spec verify SPEC-0198` itself, started with only PostgreSQL running | `evidence/last-run.json`: mission-control and `stack` pass in one run |

Also: `ci-workflow.test.mjs` "only the stack is left out of CI".

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | None is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No OMS code changes |
| P-06 | Kafka only through the transactional outbox | n/a | No OMS code changes |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | `lock` and `heavy` keep runs apart; restoring twice has no further effect |
| P-09 | Commands and queries stay separate | n/a | No OMS code changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No OMS code changes |
| P-11 | Layering and conventions | comply | The command sits with the suite's support files and reuses `checkStack` |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | comply | No API; every failure is printed with its cause and ends non-zero |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; AC-8 is proven by the ticket's own verify run |
| P-15 | Observability | comply | Each step prints its name and duration into the evidence log |
| P-16 | Security | comply | No secrets; the scenarios use the documented development clients. Service names are constants, so no input reaches a shell |
| P-17 | Simplicity and dependencies | comply | No dependency, no engine change (D2, D5) |
| P-18 | Modules build standalone | comply | The Gradle builds are unchanged |
| P-19 | Documentation follows behaviour | comply | See below |

## Knowledge Base Updates

- `delivery/testing.md` — `spec verify` runs the scenarios: for which modules, what it starts and stops, what to do when
  it fails.
- `delivery/ci-cd.md` — the row `stack` in the table of verify commands, and the second exception to the CI rule.
- `delivery/spec-driven-development.md` — the stack module and its place in the order.
- `delivery/software-factory.md` — the `stack` verify module is built.
- `tools/mission-control.md` — `npm run verify:stack`.
- `log.md` — an entry for the day.

Outside the knowledge base: `specs/project.md` (how long a verification takes) and `mission-control/README.md`.
`specs/README.md` stays as it is: the two sibling repositories have the same file, and a test compares them. Who has which
`lock` and `heavy` in OMS is in `delivery/spec-driven-development.md`.
