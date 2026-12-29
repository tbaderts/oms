---
type: Reference
title: "Performance Measurements"
description: "Measured load baseline, create latency profile and outbox relay throughput of the OMS, the machine and settings behind each number, and how to run the load suite and take a new baseline."
tags: [performance, load-test, baseline, throughput, latency, benchmark]
aliases: [architecture/assessments/load-baseline-2026-11-08, architecture/assessments/load-baseline-2026-12-08, architecture/assessments/create-path-profile-2026-12-09, architecture/assessments/relay-throughput-2026-12, oms-core/docs/load-baseline-2026-11-08]
status: stable
updated: "2026-12-28T23:35:14Z"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:46:48Z" }
sources:
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/LoadSuiteRunnerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/LoadBaselineSummaryRunnerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/BaselineSummary.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/LimitingHopRule.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/Provenance.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/profile/CreatePathProfileRunnerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/profile/CreatePathComparisonRunnerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/OutboxRelayThroughputRunnerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/load/RelayThroughputRecordTest.java"
---
# Performance Measurements

The measured speed of the OMS and how to measure it again. Every number here comes from a
developer machine and is not a capacity figure for a deployment.

| Measurement | Date | Result |
|---|---|---|
| [Load baseline](#load-baseline), 5,000 orders | 2026-12-08 | 187 commands/s; OMS processing p99 153 ms |
| [Create path profile](#create-path-profile), 8 creates in flight for one account | 2026-12-09 | 137 ms median create, 78% of it waiting for the account's limit lock |
| [Outbox relay](#outbox-relay-throughput), batch size 500 | 2026-12 | 3,507 messages/s from a backlog |
| [Load at the target shape](#load-at-the-target-shape) | not yet measured | target: 200 orders and 1,000 executions per second |

## Load baseline

The current baseline is from 2026-12-08, commit `40f1007`. Each figure is the median of three
measured runs after a discarded warm-up.

| Orders | Commands/s | OMS processing p50 / p95 / p99 | Market round trip p50 / p95 / p99 |
|---|---|---|---|
| 500 | 138.67 | 104.95 / 159.38 / 198.13 ms | 81.45 / 145.40 / 193.87 ms |
| 5,000 | 187.18 | 85.30 / 115.06 / 153.09 ms | 49.91 / 87.26 / 114.48 ms |

**Conditions.**
- Load: MARKET BUY AAPL 100 for the account `load-account`, 8 creates in flight, one fill per order,
  the simulator's `fixed` fill model.
- Machine: Ryzen 7 6800H with 16 threads and 31 GB, Windows 11, Docker Desktop with 16 CPUs and
  15.2 GiB. The whole compose stack ran on it.

**What limits it.** No hop after the create does. The peak backlogs of the relay, the simulator and
the command consumer were 32, 0 and 14 messages at 500 orders, and 34, 0 and 14 at 5,000. The limit
is the client side: 8 creates in flight times the latency of a create. The
[create path profile](#create-path-profile) shows where that latency goes.

**Correction to the record.** The images of these runs held jars built on 2026-12-06. Only a
telemetry attribute differed from the commit named above. [Taking a baseline](#taking-a-baseline) has
the step that prevents this.

**Older reference.** `BaselineSummary` compares every new summary with the run of 2026-11-08:
79.25 commands/s and OMS processing p99 24.12 ms, on an uncommitted build that had no order trees.

**Comparing with a new run.** In these runs OMS processing ended inside the command's pipeline. It now
ends when the broker acknowledges the order's creation (`OrderSlaRecorder.recordPublished`), so it
includes the time in the outbox. A new figure is higher for that reason alone.

## Create path profile

This profile splits the latency of a create into its steps. It was taken on 2026-12-09, commit
`ad2308a`, on the machine of the load baseline, from the traces of 500 creates with 8 in flight and
200 creates with 1 in flight, all for one account.

| Step (median, ms) | 8 in flight | 1 in flight |
|---|---|---|
| Whole create | 137.26 | 58.92 |
| Wait for the account's limit lock | 107.35 | 0.74 |
| Sum of the account's open exposure | 0.63 | 0.35 |
| `ValidateOrderTask`, own time | 2.76 | 1.87 |
| `PersistOrderTask` | 1.74 | 1.04 |
| `PublishOrderEventTask` | 3.38 | 2.22 |
| After the processor returns | 8.84 | 5.92 |

- **Concurrent creates of one account queue.** The lock wait is 78% of the create. One account is the
  worst case: creates of different accounts do not wait for each other. This is
  [TD-26](technical-debt/technical-debt-register.md#open-debt).
- **A single create spends most of its time before the pipeline.** 42.57 of the 58.92 ms pass before
  the processor starts. The cause is not proven.

**Tools.** `CreatePathProfileRunnerTest` builds a profile from the traces of one load run, named by
`OMS_PROFILE_LOAD_REPORT`. `CreatePathComparisonRunnerTest` compares two profiles
(`OMS_PROFILE_COMPARE=<one in flight>,<eight in flight>`). `OMS_PROFILE_REPORT_DIR` says where the
reports go. Tempo is read at `OMS_PROFILE_TEMPO_URL`; set the trace sampling to 1.0 first.

## Outbox relay throughput

These figures say how fast one relay publishes a backlog: 20,900 staged rows, against PostgreSQL and
Kafka in Testcontainers, on a shared machine with 4 processors, in December 2026. The benchmark
drains the same backlog five times and reports the median.

| Relay | Batch size | Messages/s |
|---|---|---|
| Snapshots and executions read, and published rows deleted, one by one (before) | 100 | 311 and 527 (two runs) |
| Read with one query each per batch, deleted in one statement (today) | 100 | 1,144 and 1,173 (two runs) |
| Today | 250 | 2,676 |
| Today | 500 | 3,507 |

- **The default `OUTBOX_BATCH_SIZE` of 500 is the fastest size measured.** `RelayThroughputRecordTest`
  fails when the default and the recorded reports disagree. Sizes above 500 were not measured.
- **One busy order tree can delay the next batch**, because the relay waits for the whole batch. If
  that shows, lower the size.
- How the relay works is in [Outbox Message](../domain/model/outbox-message.md).

**Run it again** on a machine that does nothing else, one JVM per batch size:

```bash
cd oms-core && OMS_RELAY_BENCH=true OUTBOX_BATCH_SIZE=500 OMS_RELAY_BENCH_OUT=<file>.json \
  ./gradlew integrationTest --rerun --tests 'org.omslab.core.load.OutboxRelayThroughputRunnerTest'
```

The recorded reports are in `oms-core/src/test/resources/relay-throughput-2026-12`.

## Load at the target shape

Not yet measured. The target is 200 orders and 1,000 executions per second (SPEC-0144,
[TD-27](technical-debt/technical-debt-register.md#open-debt)). The run needs a larger machine than
the one the baseline was taken on.

Its result belongs in this section, in the form of the sections above: date, commit, machine, figures
and limiting hop. Its raw reports go to `architecture/performance-reports/load-target-<date>/` in the
knowledge base.

## Load suite

The load suite sends a fixed, repeatable order flow through oms-core while the simulator accepts and
fills, and writes a report. It is `LoadSuiteRunnerTest` in the test sources of oms-core. For runs at a
chosen rate with live charts, use [Mission Control](../tools/mission-control.md) instead.

It needs the running compose stack: oms-core with `KAFKA_ENABLED=true`, the exchange simulator with
`SIMULATOR_FILL_MODEL=fixed`, and Mimir with `OTLP_EXPORT_ENABLED=true`. The `random` model, the
compose default, makes a run invalid, because the suite expects a fixed number of fills per order.

```bash
cd oms-core && OMS_LOAD_SUITE=true ./gradlew test --rerun --tests 'org.omslab.core.load.LoadSuiteRunnerTest'
```

Keep `--rerun`: Gradle does not see the variables and would skip a second run as up to date.

Without `OMS_LOAD_SUITE=true` the test is skipped, so CI never runs it. A run does this:
1. It checks that Mimir answers and holds the metrics of the oms-core process under test, and waits
   up to 60 s until every backlog is zero.
2. It submits the MARKET orders over `POST /api/command/execute`, with a fixed number in flight.
3. It waits until every order is final (FILLED, CXL, REJ or CLOSED).
4. It reads the metrics again. Services push them every 15 s, so it waits up to 60 s until Mimir has
   as many observations as oms-core counts.
5. It closes every order, unless `OMS_LOAD_RETENTION=false`.

### What the load report holds

`LoadReportWriter` writes each run as `load-baseline-<timestamp>.md` and `.json`:
- **Throughput:** commands applied per second, from the first submit until the last order is final.
  It counts the creates over REST and the accepts and fills over Kafka.
- **Latency:** p50, p95 and p99 of the SLA timers of
  [Order SLA Monitoring](../capabilities/order-sla-monitoring.md), interpolated from the histogram
  buckets of this run only.
- **Backlog per hop:** rate, peak and end backlog of the outbox relay (`oms.outbox.pending`), the
  simulator (consumer lag on `oms_orders`) and the command consumer (lag on `commands`).
- **Limiting hop** (`LimitingHopRule`): the most downstream hop whose peak backlog is at least 10
  messages and at least 5% of what it processed. "None" means that the limit is upstream: creates in
  flight times create latency.
- **Write volume:** PostgreSQL WAL bytes in total and per order. It covers everything the database
  wrote meanwhile.
- **Provenance:** commit, clean tree or not, image ids and build times, host.

**A run is valid** only if the tree was clean and on `origin/main`, both images were built after the
commit, every order was FILLED, the commands applied match the orders, and the stack was idle at the
start. An invalid run names its reasons. Tokens are never written to a report.

### Load suite settings

All settings are environment variables. The defaults fit the compose stack.

| Variable | Default | Meaning |
|---|---|---|
| `OMS_LOAD_SUITE` | (unset) | `true` runs the suite |
| `OMS_LOAD_ORDERS` / `OMS_LOAD_CONCURRENCY` | 500 / 8 | orders submitted, creates in flight |
| `OMS_LOAD_FILL_SLICES` | 1 | set it to the simulator's `SIMULATOR_FILL_SLICES` |
| `OMS_LOAD_RUN_LABEL` | (unset) | label in the report; one that ends in `warmup` marks a discarded run |
| `OMS_LOAD_REPORT_DIR` | `build/load-reports` | where reports go |
| `OMS_LOAD_TIMEOUT_SECONDS` | 600 | longest wait for the orders to be final |
| `OMS_LOAD_SAMPLE_MS` | 500 | how often backlogs are sampled |
| `OMS_LOAD_RETENTION` | `true` | `false` leaves the orders unclosed after the run |
| `OMS_LOAD_RETENTION_PASS` | `false` | `true` also measures the archiving of the closed orders; needs the replica, and oms-core started with `OMS_RETENTION_CLOSED_ORDER_DAYS=0` and a short `OMS_RETENTION_INTERVAL_MS` (in `oms-core/.env`; the default of 10 minutes outlasts the timeout). oms-core then archives every closed order of the stack |
| `OMS_LOAD_SUMMARY` | (unset) | three `.json` reports, comma-separated, for `LoadBaselineSummaryRunnerTest` |

The endpoints:

| Variable | Default |
|---|---|
| `OMS_LOAD_BASE_URL` | `http://localhost:8090` |
| `OMS_LOAD_SIMULATOR_URL` | `http://localhost:8094` |
| `OMS_LOAD_MIMIR_URL` | `http://localhost:9009/prometheus` |
| `OMS_LOAD_DB_URL`, `_USER`, `_PASSWORD` | the compose primary |
| `OMS_LOAD_REPLICA_DB_URL`, `_USER`, `_PASSWORD` | the compose replica |
| `OMS_LOAD_KAFKA_BOOTSTRAP` | `localhost:9092` |
| `OMS_LOAD_SIM_GROUP` / `OMS_LOAD_ORDERS_TOPIC` | `exchange-simulator` / `oms_orders` |
| `OMS_LOAD_CORE_GROUP` / `OMS_LOAD_COMMANDS_TOPIC` | `orders-group` / `commands` |
| `OMS_LOAD_TOKEN_URI` | the token endpoint of the compose Keycloak |
| `OMS_LOAD_CLIENT_ID` / `_SECRET` | `oms-dev-tools`: creates and reads orders |
| `OMS_LOAD_OPS_CLIENT_ID` / `_SECRET` | `oms-ops-dev`: closes orders, reads the metrics |
| `OMS_LOAD_OPS_TOKEN` | (unset): an `oms-ops` token to use instead |

## Taking a baseline

A baseline is three valid runs of the same shape on a quiet machine, summarised by their medians.
Do this for each order count:

1. Commit and push the build. `git status` must show a clean tree on `origin/main`.
2. Build the jars: `./gradlew bootJar` in `oms-core` and in `oms-exchange-simulator`. Their
   Dockerfiles only copy a jar from `build/libs`. Without this step a new image holds an old jar, and
   the provenance check does not notice: it compares the image's build time, not its content.
3. Start a fresh stack. This deletes every volume of the stack: the primary, the archive replica with the only
   copy of archived orders, the price service's closes and end-of-day files, and Grafana's own data:
   `docker compose down -v && docker compose build --no-cache oms-core exchange-simulator && SIMULATOR_FILL_MODEL=fixed docker compose up -d`.
   Wait until oms-core and the simulator report `UP` on `/actuator/health`.
4. Run the suite four times with `OMS_LOAD_ORDERS=<n> OMS_LOAD_RETENTION=false`: first labelled
   `<n>-warmup`, then `<n>-run1`, `<n>-run2`, `<n>-run3`. Repeat a run that the report calls invalid.
5. Summarise the three runs:
   `OMS_LOAD_SUMMARY=<run1>.json,<run2>.json,<run3>.json ./gradlew test --rerun --tests 'org.omslab.core.load.LoadBaselineSummaryRunnerTest'`.
   It writes `baseline-summary-<orders>-<timestamp>.md` and refuses an invalid run, a warm-up, or
   anything but three runs.
6. Replace the figures in [Load baseline](#load-baseline), with date, commit and machine.

Compare a run only with a baseline of the same shape taken on the same machine.
