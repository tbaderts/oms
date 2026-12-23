# Design — SPEC-0144: Run a load test shaped like the target

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Mission control today** (`mission-control/src/`):

- `shared/types.ts` holds the run configuration (`runConfig`, a zod schema: one `omsBaseUrl`, `rate`
  up to 200, `durationSec` up to 600, one `template` with one `account`) and the report
  (`RunSummary`).
- `server/run/LoadGenerator.ts` sends creates at a fixed rate whatever the response time, through one
  `OmsClient`, and flags a run as generator-limited below 95% of the configured rate.
- `server/run/Preflight.ts` refuses a run whose target host is not in `MC_ALLOWED_HOSTS`, then checks
  oms-core, Kafka and the Schema Registry.
- `server/run/RunEngine.ts` runs one run at a time and stores it through `RunStore` as `run.json`
  and `samples.ndjson`. `RunStore.readHead` reads a stored run only if its `config` still parses.
- `server/run/OrderTracker.ts` counts the executions it sees on `oms_order_executions`, but the
  report does not show the count.
- Mission control reads Mimir only in the AI investigation tools (`server/ai/tools.ts`,
  `MC_MIMIR_URL`). The report has no stack figures.

**The stack today** (root `docker-compose.yml`): one `oms-core` container on port 8090. Verified on
the running stack on 2026-12-19:

- Every figure the proposal names has a metric in Mimir:
  `oms_outbox_publish_count{topic}`, `pg_stat_database_xact_commit{service_name="postgres",datname="postgres"}`
  (Alloy's Postgres exporter, scraped every 15 s), `oms_limits_account_lock_bucket`,
  `oms_outbox_dwell_bucket{topic}` (declared in `application.yml`; the running image predates
  SPEC-0139, so it has no series yet), `kafka_consumergroup_lag{consumergroup="orders-group"}`,
  `oms_execution_processor_process_{count,sum}` and `oms_leadership_held{role}`.
  oms-core exports metrics every 15 s, with one series per instance (label `instance`).
- The command topic has 6 partitions and the listener runs one consumer per partition in group
  `orders-group`, so two instances share the partitions.
- Relay and scheduler leadership are shown at `/actuator/health/leadership`
  (`{"components":{"instanceRoles":{"details":{"outboxRelay":true,"scheduler":true}}}}`).
- 54 active accounts are seeded, each with a limit row (changelogs 027 and 028).
- The simulator's fixed fill model gives exactly `SIMULATOR_FILL_SLICES` fills per order; compose
  passes `SIMULATOR_FILL_MODEL` and `SIMULATOR_FILL_SLICES` through. The proposal's deferred
  question is answered: five fills per order need no simulator change.
- `docker exec oms-core java -XX:StartFlightRecording -version` starts a recording, so the JRE image
  can record with Java Flight Recorder. `pgbench` is in the `postgres` image.
- Host ports 8090 to 8094 and 8096 to 8099 are taken; 8095 is free.

**Closest examples.** The [load baseline of 2026-12-08](../../../oms-knowledge-base/architecture/assessments/load-baseline-2026-12-08.md)
and the [create path profile of 2026-12-09](../../../oms-knowledge-base/architecture/assessments/create-path-profile-2026-12-09.md)
for the run procedure, the recorded provenance and the committed reports.
`mission-control/test/repo/ports.test.ts` and `SchemaRegistrationConfigTest` for tests that read a
file of another folder (`../oms-knowledge-base/…`, `../docker-compose.yml`).

## Approach

Four parts, in this order. Parts 1 and 2 are code; parts 3 and 4 are the measurement and its
write-up, done after SPEC-0142 and SPEC-0143 are done (the proposal's resolved question). The plan's
first measurement task checks that both are `done` and stops if not.

### 1. Mission control: run shape and stack figures

**Configuration** (`shared/types.ts`, both fields optional, so stored runs and old clients still parse):

```ts
targets: z.array(z.url()).min(1).max(4).optional(),          // default: [omsBaseUrl]
accounts: z.array(z.string().min(1)).min(1).max(500).optional(), // default: [template.account]
```

`targetsOf(config)` and `accountsOf(config)` return the effective lists.

**Sending** (`LoadGenerator`): `client` becomes `clients` (one per target) and the options gain
`accounts`. For the order with sequence number `seq`:

- target index = `seq % targets`;
- account index = `floor(seq / targets) % accounts`.

The two indexes are taken from different digits of `seq` on purpose. With `seq % accounts` an even
number of accounts would pin every account to one instance, and the run would not show two instances
contending for one account's limit row. `onSend` reports the target index and the account.

**Preflight**: the allowlist check and the health check run for every target; the first target that
fails refuses the run, with the target named in the detail. Nothing is sent before.

**Engine** (`RunEngine`): `EngineDeps.client` is called once per target and every client is closed
at the end. The engine tallies sends per account and sends, creates and errors per target.

**Stack figures**: new `server/run/StackFigures.ts`, `stackFigures(mimirUrl, window)`, injected into
the engine as `EngineDeps.figures`. It sends instant queries to Mimir (`/api/v1/query`), evaluated at
the end of the send window with the send window's length `W` as range:

| Figure | Query | Unit |
|---|---|---|
| `relayPublishRate` | `sum(rate(oms_outbox_publish_count{service_name="oms-core"}[W]))` | messages/s |
| `relayPublishRateByTopic` | the same `sum by (topic)` | messages/s |
| `dbCommitRate` | `sum(rate(pg_stat_database_xact_commit{service_name="postgres",datname="postgres"}[W]))` | commits/s |
| `accountLockMs.p50`, `.p99` | `histogram_quantile(q, sum by (le) (rate(oms_limits_account_lock_bucket{service_name="oms-core"}[W])))` | ms |
| `outboxDwellMs[topic].p50`, `.p99` | `histogram_quantile(q, sum by (le, topic) (rate(oms_outbox_dwell_bucket{service_name="oms-core"}[W])))` | ms |
| `executionsAppliedRate` | `sum(rate(oms_execution_processor_process_count{service_name="oms-core",error="none"}[W]))` | executions/s |
| `commandLagMax` | `max_over_time(sum(kafka_consumergroup_lag{consumergroup="orders-group"})[W:15s])` | records |

- The account lock figure is the `oms.limits.account-lock` timer: the wait for the limit row's lock
  plus its re-read (SPEC-0116). There is no narrower metric.
- A query with an empty result, a `NaN` value or a failed request gives `null`. `null` means
  missing; it is never turned into 0. The database name and the consumer group are constants of the
  file, overridable by `MC_DB_NAME` and `MC_COMMAND_GROUP`.
- The engine saves the finished run at once, waits until `MC_FIGURES_SETTLE_MS` (default 45,000,
  three export intervals) after the end of sending, reads the figures and saves the run again with
  them. The run stays the active run meanwhile, so the next run cannot start inside the wait. Tests
  inject a zero wait.
- A send window shorter than two export intervals gives missing figures. That is stated in the
  report, next to the figures.

**Report** (`RunSummary`, every field optional; `formatVersion` stays 1):

```ts
sendEndedAt?: number;
executions?: number;                    // distinct executions seen
achievedExecutionRate?: number | null;  // executions seen before sendEndedAt ÷ send seconds
accounts?: { account: string; sent: number }[];
targets?: { baseUrl: string; sent: number; created: number; errors: number }[];
stack?: StackFigures;                   // the table above; null per missing figure
```

`OrderSample` gains optional `account` and `target`.

**UI**: `RunLauncher` gets two text fields, "Targets" and "Accounts" (comma or line separated, empty
means the single value as today). `RunResult` gets a "Stack figures" table, where a missing figure
shows "no data", and the spread per target and per account (minimum and maximum per account).

**Stepped run**: new `mission-control/scripts/target-run.mjs`. It reads a preset and a list of rates,
starts one run per rate through `POST /mc/runs`, waits for each to finish and for its figures, and
prints one table row per step. It stops after the first step that is not sustained. The preset is
new, `mission-control/presets/target-shape.json`: 50 of the seeded accounts, the two targets
`http://localhost:8090` and `http://localhost:8095`, MARKET BUY AAPL 100 on XSIM, 120 s per step,
completion timeout 120 s, `expectedFillsPerOrder: 5` and the rates 50, 100, 150, 200.

### 2. The two-instance option of the compose stack

A compose profile, so the default `docker compose up -d` starts what it starts today:

```yaml
  oms-core: &oms-core
    # … unchanged, plus:
    environment:
      JAVA_TOOL_OPTIONS: ${OMS_CORE_JAVA_TOOL_OPTIONS:-}

  oms-core-2:
    <<: *oms-core
    container_name: oms-core-2
    profiles: ["two-instances"]
    depends_on:
      oms-core:
        condition: service_healthy
    ports:
      - "8095:8090"
```

- `docker compose --profile two-instances up -d` starts both. The second starts after the first is
  healthy, so the first has migrated both databases before the second connects.
- Each instance gets its own `service.instance.id` from its host name, as today.
- `JAVA_TOOL_OPTIONS` is empty by default. The profile step of part 3 sets
  `OMS_CORE_JAVA_TOOL_OPTIONS` to start a flight recording.
- New `oms-core/scripts/two-instance-smoke-test.ps1` proves AC-4 on the running stack (exit 0 = AC-4
  holds), in the style of `lgtm-smoke-test.ps1`:
  1. both `/actuator/health` answer UP;
  2. exactly one of the two `/actuator/health/leadership` answers has `outboxRelay: true`;
  3. a create posted to each port answers 201 (token from `OmsAuth.psm1`);
  4. `kafka-consumer-groups --describe --group orders-group --members --verbose` in the `broker`
     container shows two hosts, each with at least one partition of the command topic;
  5. both orders reach `FILLED`, read back from the query API.

### 3. The documented run

Procedure, recorded in the assessment as the baselines record theirs:

1. Commit clean; `./gradlew bootJar` in oms-core and oms-exchange-simulator.
2. Fresh stack: `docker compose --profile two-instances down -v`, then
   `SIMULATOR_FILL_MODEL=fixed SIMULATOR_FILL_SLICES=5 docker compose --profile two-instances up -d --build`.
   **`down -v` deletes the local volumes; the task asks the maintainer before it runs** (D8).
3. `two-instance-smoke-test.ps1` exits 0. Mission control runs host-native (`npm run build && npm start`).
4. Warm-up: 20 orders/s for 60 s, discarded.
5. `node scripts/target-run.mjs presets/target-shape.json`: the steps 50, 100, 150 and 200 orders/s.
6. Copy each step's `run.json` to
   `oms-knowledge-base/architecture/assessments/load-target-<date>-reports/<runId>.json`
   (configuration, summary with stack figures, per-second series; no samples).

**A step is sustained** when all of these hold:

- it is not generator-limited, and the achieved order rate is at least 95% of the configured rate;
- it has no create error and no incomplete order: every order is `FILLED` within the completion
  timeout;
- `executionsAppliedRate` is at least 95% of the configured rate times `expectedFillsPerOrder`.

A generator-limited step is marked and not used for a conclusion (AC-5). The highest sustained rate
is the last sustained step; a stack that sustains 200 is reported as such, with no ceiling claimed
above it.

**The limiting hop of a step** is read from the figures by this table, first match first. The
assessment names the figures that decided it.

| Evidence in the step | Limiting hop |
|---|---|
| Create errors or time to ack rising with `hikaricp_connections_pending` above 0 | connection pool |
| Account lock p99 above half of the time-to-ack p99 | account limit lock |
| `commandLagMax` rising through the step while creates keep their rate | command consumption in oms-core |
| Market round trip (`marketSendTime` to first execution) rising, command lag flat | exchange simulator |
| Outbox dwell p99 rising while `relayPublishRate` stays below the event rate | outbox relay |
| `dbCommitRate` flat between two steps while the configured rate rose, none of the above | database commits |
| None | not limited at this step |

### 4. The write-cost profile

After the last step, on the same stack and data (D6). "A fill's time" is the mean of
`oms_execution_processor_process` (sum ÷ count) over the profile step.

| Cost (R-21) | How it is measured | Figure |
|---|---|---|
| Three serializations of the order | Java Flight Recorder on `oms-core`. Restart both instances with `OMS_CORE_JAVA_TOOL_OPTIONS=-XX:StartFlightRecording=settings=profile,dumponexit=true,filename=/tmp/oms-core.jfr`, run one 120 s step at the highest sustained rate, `docker compose stop oms-core`, `docker cp oms-core:/tmp/oms-core.jfr`. New `mission-control/scripts/write-cost-profile.mjs` reads `jfr print --events jdk.ExecutionSample --stack-depth 96` line by line and counts the samples whose stack holds `CommandDispatcher.dispatch` and, of those, `LoadedOrders.remember`, `LoadedOrders.toJson` and `OrderSnapshotCodec.encode` | samples × sample period ÷ fills applied by this instance, as ms per fill and as a share of a fill's time, per method |
| Update of every column | `pgbench` in the `postgres` container on two copies of `orders` filled with the run's orders: the update Hibernate sends for a fill against an update of only the columns a fill changes | difference in ms per statement, as a share of a fill's time |
| Indexes of `order_events` | `pgbench` inserting the run's fill events into a copy with every index and the `order_event_keys` trigger, against a copy with the primary key only | difference in ms per insert, as a share |
| `saveAndFlush`, statement by statement | `pgbench` sending the statements of one fill in one transaction one by one, against the same statements in one pipeline (`\startpipeline`) | difference in ms per fill, as a share. It is the most that batching can save, on a local network |

- The statements of a fill are captured once, on the quiet stack: `ALTER SYSTEM SET log_min_duration_statement = 0`
  and `pg_reload_conf()`, five orders at 1 order/s, `ALTER SYSTEM RESET` and reload, then the
  statements are read from `docker logs postgres`. The capture also gives the number of statements
  per fill, which the assessment states.
- The three `pgbench` comparisons are run by new `mission-control/scripts/write-cost-db.mjs`: schema
  `write_cost_profile` in the run's database, 8 clients, 30 s per variant, three repetitions with
  the variants alternating, the median reported, the schema dropped at the end.
- **Verdict rule.** A cost of 5% or more of a fill's time gets "change" and a spec ticket, filed
  with `spec new`; below 5% it gets "leave". The assessment may overrule the rule for one cost with
  a stated reason.

**The assessment** is `oms-knowledge-base/architecture/assessments/load-target-<date>.md`, type
`Assessment`, `point_in_time: true`, with these fixed parts, which the structure test reads:

- "Run configuration": commit, image ids, host, stack options, run ids.
- "Steps": one row per step with the configured and achieved orders/s and executions/s, relay
  publish rate, commit rate, account lock p50/p99, outbox dwell p50/p99 per topic, command lag,
  sustained (yes, no, or generator-limited) and limiting hop.
- A line `Highest sustained rate: <n> orders/s` and, when n is below 200, a line `Limiting hop: <hop>`.
- "Write costs": four rows with ms per fill, share and verdict; a "change" row names its ticket.
- "What carries over": what the development host does and does not say about a deployment.

## Contract Changes

None in `oms-contracts`. Mission control's own REST API (`POST /mc/runs`, `GET /mc/runs/:id`) gains
the optional request fields `targets` and `accounts` and the optional report fields listed above.
All are additive; a stored run without them is read and shown as today.

## Data & Persistence

None in oms-core: no entity, no changelog. The run uses the seeded accounts.

- Mission control's `run.json` gains optional fields; `formatVersion` stays 1.
- The profile creates the schema `write_cost_profile` on the development stack's database and drops
  it at the end. It is scratch data of a measurement, not part of the application schema.

## Events & Messaging

None — no event, message or topic changes. The second instance joins the existing consumer group
and competes for the existing relay leadership.

## Domain, State & Orchestration

None in oms-core. In mission control the run lifecycle keeps its states; a finished run is saved
once at its end and once more with its stack figures. A target off the allowlist refuses the run
with check `allowlist` before anything is sent, as today.

## Alternatives & Decisions

- **D1 — Accounts are a list of names, not a count.** oms-core has no API that lists accounts, the
  seeded names follow no pattern, and reference data is read-only. The preset carries 50 names, and a
  test checks each against `027-accounts.csv`. Rejected: a count with generated names, which would
  need 50 new seeded accounts and limit rows in oms-core for a measurement tool.
- **D2 — Round robin, not random.** The spread is exact (20 orders per account in AC-1) and a run is
  repeatable. Rejected: random choice, which needs a seed for the same result and widens the spread.
- **D3 — Stack figures are stored with the run.** The record stays complete after Mimir drops the
  series, and the assessment's reports are self-contained. Cost: the run stays active for the settle
  wait. Rejected: reading Mimir each time the report is opened.
- **D4 — A compose profile with a second service.** Rejected: `docker compose up --scale oms-core=2`,
  which needs a port range and gives up the fixed container name that scripts and dashboards use;
  and a load balancer, which the proposal rules out.
- **D5 — Measure the write costs from outside.** Flight Recorder for the serialization, `pgbench`
  comparisons for the three database costs. Rejected: timers inside oms-core, which change the hot
  path this ticket promises not to touch; `pg_stat_statements`, which changes the default stack's
  Postgres start and gives the time of a statement but not what the alternative would save.
- **D6 — "In the same run" means the same stack, commit and data.** The recording is its own step
  after the rate steps, so its overhead is not in their figures, and the database comparisons run
  right after it. The assessment says so.
- **D7 — A structure test for the assessment.** AC-5 to AC-7 are about a document; the test checks
  that the required parts are there and consistent with the committed reports. It cannot judge
  whether a named hop is the right one; the design review and the reviewer do.
- **D8 — The fresh stack needs the maintainer's go-ahead.** `down -v` deletes the local databases
  and Kafka data. The baselines did the same, but it is not an agent's decision.
- **D9 — The scripts live in mission control.** It is the test tool, its tests run under vitest, and
  the parser of the flight recording is tested there. The live stack check is a PowerShell script
  next to the other smoke tests in `oms-core/scripts/`.

No new dependency. The compose file gains one service under a profile and one environment variable.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The development host is the limit, not the system | The assessment records host, Docker resources and what carries over; generator-limited steps are void |
| Mission control's own consumer lags at 1,000 executions/s and under-counts | `executionsAppliedRate` comes from oms-core's metric; the sustained rule uses it, not the tracker's count |
| The last metric export is missing when the figures are read | The settle wait of three export intervals; a still missing figure is shown as missing |
| The flight recording slows the instance | It is a separate step; its throughput is not used for the ceiling |
| `ExecutionSample` is a sample of running Java threads, so the ms per fill is an estimate | The assessment states the sample count and period; the verdict rests on the order of magnitude |
| `pgbench` on a local network understates a round trip | Stated with the figure as the least a real network would cost |
| Load orders use accounts that tests name | Tests run on Testcontainers; the development database is rebuilt for the run anyway |
| `log_min_duration_statement` left on | The capture script resets it in a `finally` step and the smoke test of the run checks it is off |
| Alerts fire during the run | They go to `alert-sink`; the assessment lists the ones that fired |
| The second instance changes the default stack | It is behind a profile; `ComposeTwoInstanceOptionTest` asserts that no default service depends on it |

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `mission-control/test/server/LoadGenerator.test.ts` "spreads 1,000 orders over 50 accounts"; `RunEngine.test.ts` "reports sends per account" | every account is sent 20 orders, and with two targets every account is sent to both; the summary lists the counts |
| AC-2 | unit | `LoadGenerator.test.ts` "sends to two targets in turn"; `RunEngine.test.ts` "reports sends per target"; `Preflight.test.ts` (new) "refuses a second target off the allowlist"; `api.test.ts` "a target off the allowlist sends nothing" | each target gets 50% of the creates; the refusal names the target and no client is called |
| AC-3 | unit | `StackFigures.test.ts` (new) "reads every figure", "an empty result is missing, not 0", "a failed query is missing"; `RunEngine.test.ts` "stores the stack figures with the run"; `test/ui/RunResult.test.tsx` "shows no data for a missing figure" | the queries of the table, `null` for no data, the stored report and its display |
| AC-4 | unit + e2e | `oms-core` `ComposeTwoInstanceOptionTest#theSecondInstanceIsBehindAProfile` (new); `oms-core/scripts/two-instance-smoke-test.ps1` (new), its output kept as evidence | the compose definition; on the running stack: one relay leader, both accept REST commands, both hold command partitions |
| AC-5 | repo test | `mission-control/test/repo/targetAssessment.test.ts` (new) "every step row is complete and has its report" | the steps table has every required column filled, each run id has a committed report whose figures match the row, generator-limited steps are marked and carry no limiting hop |
| AC-6 | repo test | `targetAssessment.test.ts` "states the highest sustained rate and its limit" | the line is present, equals the last sustained step, and a rate below 200 has a limiting hop |
| AC-7 | repo test + unit | `targetAssessment.test.ts` "states a share and a verdict per write cost"; `test/server/writeCostProfile.test.ts` (new) "counts the samples per serialization" | four rows, each with a share and `change` or `leave`; every `change` names a ticket folder that exists in `specs/`; the parser on a recorded sample |
| AC-8 | tool | `node tools/okf-check/okf-check.mjs oms-knowledge-base`; `targetAssessment.test.ts` "the index lists the assessment" | the checker exits 0 and `assessments/index.md` links the page |

Also `test/repo/presets.test.ts` (new): the preset parses as a run configuration and every account
is an active row of `027-accounts.csv`. `RunStore.test.ts` gains "reads a run stored before
SPEC-0144".

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OpenAPI or Avro change; mission control's run schema is its own |
| P-02 | Specification before code, generated models only | comply | The run schema in `shared/types.ts` is extended first; no hand-written copy of a generated model |
| P-03 | Never edit generated code | n/a | No generated code involved |
| P-04 | Contracts evolve compatibly | comply | Mission control's request and report fields are optional additions; stored runs still parse |
| P-05 | Every state change is recorded in the event log | n/a | No state change is added |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing publishes; mission control only reads the two topics, as today |
| P-07 | Schema changes through new Liquibase changesets | n/a | No application schema change; the profile's scratch schema is created and dropped by its script on the development stack |
| P-08 | Concurrency and idempotency are explicit | n/a | No command handling changes; creates keep their `sessionId` and `clOrdId` identity |
| P-09 | Commands and queries stay separate | n/a | No API of oms-core changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changes |
| P-11 | Layering and conventions | comply | New code follows mission control's layout (`server/run`, `scripts`, `test/server`, `test/repo`) |
| P-12 | Jackson 3 only | n/a | No JSON code in Java; the compose test uses SnakeYAML as `SchemaRegistrationConfigTest` does |
| P-13 | Errors and validation follow the framework specs | comply | A refused target uses the existing preflight refusal; an invalid run configuration is refused by the zod schema as today |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Table above; the measured content is checked for structure and consistency (D7) |
| P-15 | Observability | comply | Reads existing metrics and adds none; the report names each query |
| P-16 | Security | comply | The allowlist applies to every target; tokens are fetched as today; the preset holds no secret; `JAVA_TOOL_OPTIONS` is empty unless set for the profile step |
| P-17 | Simplicity and dependencies | comply | No new dependency; one compose profile, three scripts, one preset |
| P-18 | Modules build standalone | comply | No build change; the two repo tests read files of sibling folders, as existing tests do |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/assessments/load-target-<date>.md` — new, the assessment.
- `oms-knowledge-base/architecture/assessments/index.md` — lists it.
- `oms-knowledge-base/tools/mission-control.md` — targets, accounts, stack figures, the stepped run
  and the profile scripts.
- `oms-knowledge-base/infrastructure/local-docker-stack.md` — the `two-instances` profile, port 8095,
  `OMS_CORE_JAVA_TOOL_OPTIONS`.
- `oms-knowledge-base/log.md` — R-22 and R-21 closed, follow-up tickets named.
- `mission-control/README.md` and the Docker section of `CLAUDE.md` — one line each on the new options.
