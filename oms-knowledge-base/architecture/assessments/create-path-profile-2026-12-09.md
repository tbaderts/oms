---
type: Assessment
title: "Create Path Profile (2026-12-09)"
description: "Where one order create spends its time, from Tempo spans at concurrency 8 and 1 on committed main ad2308a: at concurrency 8 the wait for the account's limit-row lock is 78% of the create and grows 146-fold from concurrency 1; at concurrency 1 most of the create is spent before the controller, during request intake."
tags: [performance, load-test, profiling, tracing, latency, pre-trade-limits, locking]
status: stable
updated: "2026-12-09T17:00:00Z"
point_in_time: true
---
# Create Path Profile — 2026-12-09

This page breaks down where one order create spends its time, measured from Tempo spans (SPEC-0116).
It follows the [Load Baseline (2026-12-08)](load-baseline-2026-12-08.md), which found that the
synchronous create path, not the asynchronous leg, limits throughput.
- **Source of the figures:** `CreatePathProfileRunnerTest` and `CreatePathComparisonRunnerTest`, run
  over the load runs of `LoadSuiteRunnerTest`.
- **Reports:** all JSON is committed next to this page, as listed in [Reports](#reports).

**Finding at concurrency 8.** A create waits a median **107.35 ms of 137.26 ms (78.2%)** for the
`FOR UPDATE` lock on its account's limit row (`limits account-lock`). That wait is 0.74 ms at
concurrency 1, so it **grows** 146-fold with concurrency. That is contention between creates of the
one load account, not work per create.

**Finding at concurrency 1.** The dominant time is something else: a median **42.57 ms of 58.92 ms
falls before the processor starts**.
- It comes before the controller takes `receivedTime`, during request intake and binding.
- The OMS's own processing is about 6 ms p50.
- The cause is not shown.

## Run configuration

| Setting | Value |
|---|---|
| Commit | `ad2308a45b52f4fed66dfaadad1d36d02678013a` on `origin/main`, committed 2026-12-09T14:29:07Z ("feat(oms-core): limit-check spans and create-path profiling tooling (SPEC-0116)"); working tree clean in every run |
| Jars | `./gradlew bootJar` in `oms-core` and `oms-exchange-simulator` at that commit, before the image build (see [Procedure problems](#procedure-problems)) |
| Stack | root `docker compose`, fresh: `down -v`, `build --no-cache` of oms-core and the exchange simulator, `up -d` |
| Images | oms-core `sha256:351912d4fc76c8911d046779caaed434fb04fbef6a9626c4a76b5aca5456e960`, created 2026-12-09T14:41:55Z; simulator `sha256:b9d39091f6dc7…`, created 2026-12-09T14:41:44Z (full ids in the load reports) |
| Shape | as the 2026-12-08 baseline: MARKET BUY AAPL 100, account `load-account`, venue `XSIM`, 1 fill slice, `OMS_LOAD_RETENTION=false` |
| Runs | `profile-warmup` (500 orders, concurrency 8, discarded), `profile-c8` (500 orders, concurrency 8), `profile-c1` (200 orders, concurrency 1), back to back on one stack |
| Validity | every run valid by the suite's own check (provenance, 100% FILLED, consistent Kafka commands, idle at start); `invalidReasons` empty |
| Tracing | sampling 1.0 in compose; traces read from Tempo on `localhost:3200` |
| TraceQL | `{ resource.service.name = "oms-core" && name = "http post /api/command/execute" } >> { name = "pipeline OrderCreationPipeline" }` |
| Creates profiled | `profile-c8`: 500 of 511 traces found (see [Traces of the next run](#traces-of-the-next-run)); `profile-c1`: 200 of 200 |
| Host | Windows 11, 16 processors, Docker Desktop 29.9.3: the host class of the 2026-12-08 baseline |

## The load runs

| Run | Orders | Concurrency | Duration (s) | Commands/s | Time to ack p50 / p99 (ms) | OMS processing p50 / p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|
| `profile-c8` | 500 | 8 | 11.25 | 133.39 | 115.94 / 193.87 | 115.94 / 193.87 |
| `profile-c1` | 200 | 1 | 13.38 | 44.85 | 5.96 / 10.59 | 6.00 / 10.79 |

At concurrency 8, throughput and the OMS processing p99 match the 2026-12-08 baseline's 500-order
runs (138.67 commands/s, p99 198.13 ms). So the new spans did not change the picture.

The OMS processing time runs from `receivedTime`, the first line of
`CommandController.executeCommand`, to `SetOrderStateTask`. At concurrency 1 it is 6 ms p50, against
a 58.92 ms median create span.

## Summary of where a create spends its time

Medians in ms, of self time unless the row says duration. Self time is a span's duration minus the
time its child spans cover, so the self times of one create add up to its entry span. Every span has
its own row, with duration and self time, in [Per span](#per-span).

| | c8 median | c8 p99 | c1 median | c1 p99 |
|---|---:|---:|---:|---:|
| **Create (entry span duration)** | **137.26** | **222.91** | **58.92** | **83.71** |
| `limits account-lock` (self) | **107.35** | 173.86 | 0.74 | 1.89 |
| `secured request` (self): before the processor starts | 1.64 | 43.72 | **42.57** | 47.95 |
| `secured request` (self): after the processor ends | 8.84 | 22.03 | 5.92 | 15.31 |
| `task PublishOrderEventTask` (self) | 3.38 | 10.48 | 2.22 | 3.66 |
| `task ValidateOrderTask` (self: rules, reference data) | 2.76 | 8.38 | 1.87 | 3.14 |
| `task PersistOrderTask` (self) | 1.74 | 7.91 | 1.04 | 2.30 |
| `limits open-exposure` (self) | 0.63 | 3.53 | 0.35 | 0.57 |
| Unattributed (entry span self) | 0.23 | 1.12 | 0.17 | 0.40 |

The two gap rows come from the profiler's "Around the processor" figures. Each is computed per create:
- **Before:** from the start of `secured request` to the start of `OrderCreateCommandProcessor#process`.
- **After:** from the processor's end to the end of `secured request`.

Their medians need not add up to the self time of `secured request` (10.91 ms at concurrency 8,
48.75 ms at concurrency 1).

## Verdict (AC-3)

Ranked by median self time, the shortest list of spans reaching half the median create:

| Profile | Named span | Median self | Share of the median create |
|---|---|---:|---:|
| concurrency 8 | `limits account-lock` | 107.35 ms | 78.2% of 137.26 ms |
| concurrency 1 | `secured request` self time (42.57 ms of it before the processor) | 48.75 ms | 82.7% of 58.92 ms |

From concurrency 1 to 8, on median self time:

| Span | c1 (ms) | c8 (ms) | Ratio | Delta (ms) | Trend |
|---|---:|---:|---:|---:|---|
| `limits account-lock` | 0.74 | 107.35 | 145.63 | 106.61 | **grows** |

A span **grows** when its self time at concurrency 8 is at least twice that at concurrency 1 and at
least 1 ms more. Growth means contention between concurrent creates.

## Reading

### The lock wait is contention on one account

The suite sends every create for `load-account`.
- `PreTradeLimitService.openExposure` takes `SELECT … FOR UPDATE` on that account's `account_limit`
  row in `ValidateOrderTask`.
- The transaction keeps the lock through persist, publish and the commit after the processor.
- Taking the lock takes 0.74 ms when nobody else holds it. At concurrency 8 the creates queue on it.

An inference from the figures, not a measurement:
- 500 creates in 11.25 s is 22.5 ms per create in series.
- That fits a lock that serializes the creates of one account and is held about 22.5 ms each.
- A median wait of 107 ms is then about 5 other holders ahead in the queue of 7.

The other steps are cheap: the exposure sum (0.63 ms), the price call and the rules. Real order flow
spread over many accounts would contend much less, so this shape is the worst case for the lock, by
design of the suite.

### At concurrency 1 the time is before the controller

Per create, 42.57 ms (median, p99 47.95 ms) passes between the start of `secured request` and the
start of the processor. Only 5.92 ms passes after the processor ends.

Inside that window, the controller takes `receivedTime` first. The OMS processing time starts there
and is 6 ms p50, which is about the processor's own duration (8.97 ms median, including persist and
publish). So almost all of the 42.57 ms is spent before `executeCommand` runs: reading the request
body, binding it to a `Command` and `@Valid`. No span covers that part. The account lock is not
taken yet, so this time does not serialize creates.

The cause is **unproven**.
- A steady ~40 ms per request looks like a TCP timer effect between the load client and oms-core,
  such as Nagle's algorithm on the client meeting a delayed acknowledgement on the server, while the
  body waits for its last segment. That fits two facts:
  - the gap is almost constant at concurrency 1;
  - at concurrency 8 it is 1.64 ms at the median but 43.72 ms at p99, so it still hits a few
    requests.
- Neither a client nor a server cause is shown. It could also be in the client's request building,
  or in the server's body read.

Two consequences follow:
- At concurrency 1 the create span overstates the server's own work per create. About 43 of its
  59 ms is waiting at intake.
- The concurrency-1 throughput (44.85 commands/s) is bound by that wait more than by the OMS.

At concurrency 8 the intake gap is small at the median, and the lock dominates.

The time after the processor (5.92 ms at concurrency 1, 8.84 ms at concurrency 8) covers
`CommandDispatcher.dispatch`'s commit, during which the account lock is still held, the command log
and the response. It has no span of its own.

## Per span

One row per span path, from the profile JSON: the median and p99 of duration and of self time, in
ms, nearest rank over the creates the path appears in. `E` stands for the entry span
`http post /api/command/execute`. `P` stands for
`E > secured request > OrderCreateCommandProcessor#process > pipeline OrderCreationPipeline`.

### Concurrency 8 (500 creates)

| Span path | Traces | Median | p99 | Median self | p99 self |
|---|---:|---:|---:|---:|---:|
| `E` | 500 | 137.26 | 222.91 | 0.23 | 1.12 |
| `E > security filterchain before` | 500 | 1.26 | 4.83 | 0.59 | 2.23 |
| `E > security filterchain before > authenticate bearertoken` | 500 | 0.60 | 2.25 | 0.60 | 2.25 |
| `E > security filterchain before > authorize request` | 500 | 0.05 | 0.46 | 0.05 | 0.46 |
| `E > secured request` | 500 | 135.32 | 221.46 | 10.91 | 53.49 |
| `E > secured request > OrderCreateCommandProcessor#process` | 500 | 122.59 | 189.78 | 0.41 | 4.16 |
| `P` | 500 | 122.04 | 189.24 | 0.11 | 1.04 |
| `P > task CheckExpectedVersionTask` | 500 | 0.03 | 0.17 | 0.03 | 0.17 |
| `P > task ValidateOrderTask` | 500 | 115.62 | 183.27 | 2.76 | 8.38 |
| `P > task ValidateOrderTask > http get` | 500 | 3.19 | 19.69 | 1.42 | 9.74 |
| `P > task ValidateOrderTask > http get > http get /api/market-data/quotes/{symbol} [oms-price-service]` | 500 | 1.68 | 8.20 | 1.68 | 8.20 |
| `P > task ValidateOrderTask > limits account-lock` | 500 | 107.35 | 173.86 | 107.35 | 173.86 |
| `P > task ValidateOrderTask > limits open-exposure` | 500 | 0.63 | 3.53 | 0.63 | 3.53 |
| `P > task AssignOrderIdTask` | 500 | 0.11 | 1.32 | 0.11 | 1.32 |
| `P > task AssignExpireTimeTask` | 500 | 0.06 | 0.84 | 0.06 | 0.84 |
| `P > task SetOrderStateTask` | 500 | 0.13 | 2.15 | 0.13 | 2.15 |
| `P > task PersistOrderTask` | 500 | 1.74 | 7.91 | 1.74 | 7.91 |
| `P > task PublishOrderEventTask` | 500 | 3.38 | 10.48 | 3.38 | 10.48 |
| `E > security filterchain after` | 500 | 0.12 | 0.55 | 0.12 | 0.55 |

### Concurrency 1 (200 creates)

| Span path | Traces | Median | p99 | Median self | p99 self |
|---|---:|---:|---:|---:|---:|
| `E` | 200 | 58.92 | 83.71 | 0.17 | 0.40 |
| `E > security filterchain before` | 200 | 0.87 | 1.73 | 0.37 | 0.67 |
| `E > security filterchain before > authenticate bearertoken` | 200 | 0.46 | 1.13 | 0.46 | 1.13 |
| `E > security filterchain before > authorize request` | 200 | 0.04 | 0.11 | 0.04 | 0.11 |
| `E > secured request` | 200 | 57.56 | 82.70 | 48.75 | 60.59 |
| `E > secured request > OrderCreateCommandProcessor#process` | 200 | 8.97 | 16.48 | 0.30 | 0.61 |
| `P` | 200 | 8.70 | 15.94 | 0.07 | 0.17 |
| `P > task CheckExpectedVersionTask` | 200 | 0.04 | 0.10 | 0.04 | 0.10 |
| `P > task ValidateOrderTask` | 200 | 4.97 | 9.30 | 1.87 | 3.14 |
| `P > task ValidateOrderTask > http get` | 200 | 1.93 | 3.43 | 0.95 | 1.79 |
| `P > task ValidateOrderTask > http get > http get /api/market-data/quotes/{symbol} [oms-price-service]` | 200 | 0.99 | 1.64 | 0.99 | 1.64 |
| `P > task ValidateOrderTask > limits account-lock` | 200 | 0.74 | 1.89 | 0.74 | 1.89 |
| `P > task ValidateOrderTask > limits open-exposure` | 200 | 0.35 | 0.57 | 0.35 | 0.57 |
| `P > task AssignOrderIdTask` | 200 | 0.06 | 0.20 | 0.06 | 0.20 |
| `P > task AssignExpireTimeTask` | 200 | 0.04 | 0.18 | 0.04 | 0.18 |
| `P > task SetOrderStateTask` | 200 | 0.10 | 0.19 | 0.10 | 0.19 |
| `P > task PersistOrderTask` | 200 | 1.04 | 2.30 | 1.04 | 2.30 |
| `P > task PublishOrderEventTask` | 200 | 2.22 | 3.66 | 2.22 | 3.66 |
| `E > security filterchain after` | 200 | 0.10 | 0.28 | 0.10 | 0.28 |

### Around the processor

| Gap inside `secured request` | c8 median | c8 p99 | c1 median | c1 p99 |
|---|---:|---:|---:|---:|
| Before the processor (intake, binding, controller) | 1.64 | 43.72 | 42.57 | 47.95 |
| After the processor (dispatch commit, command log, response) | 8.84 | 22.03 | 5.92 | 15.31 |

## Traces of the next run

The first pass of the concurrency-8 profile counted 511 creates for a 500-order run.
- **What the 11 were:** the first 11 creates of `profile-c1`.
- **Why they got in:** the search window runs 10 s past the run, to allow for Alloy batching, and
  `profile-c1` started within that slack.
- **The fix:** the runner now keeps only the creates whose entry span starts within the run, and uses
  the slack for the search alone.
- **Effect on the profiles:** concurrency 8 profiles 500 creates, and 11 traces are counted as
  dropped. Concurrency 1 is unchanged at 200.
- **Effect on the figures:** at concurrency 8 the median create went from 136.69 to 137.26 ms. The
  p99s and the verdict stayed the same.

## Procedure problems

Two problems in the planned procedure surfaced while measuring. They are recorded because they also
touch the 2026-12-08 baseline.

1. **Only oms-core was rebuilt.** The design's step rebuilt only the oms-core image. The load suite
   then rejected the runs, because the exchange simulator's image predated the commit. Both images
   were rebuilt.
2. **The images held old jars.** Both Dockerfiles `COPY` a prebuilt `build/libs/*-SNAPSHOT.jar`,
   and `docker compose build` does not run Gradle. The jars present were built 2026-12-06 13:29,
   local time.
   - The first runs that looked valid therefore ran old code, without the new spans.
   - The provenance check passed them anyway. It compares the image's creation time with the commit
     time, not what the jar contains.
   - Those runs were discarded and are not committed.
   - The runs on this page are from fresh jars, built with `./gradlew bootJar` in both modules at
     `ad2308a` before the image build. The new spans in every profiled trace confirm it.

**What this means for the 2026-12-08 baseline.**
- Its images were built from the same 2026-12-06 jar, so "measured on a committed build" was not
  strictly true.
- Between that jar and the baseline's commit, the only change to oms-core's main code is `91ea3eb`
  (SPEC-0100). It adds one telemetry resource attribute, `service.instance.id`, and no behaviour.
- So the baseline's figures stand.

One loose end remains. The baseline's traces already carry `service.instance.id` set to the
container id, and neither Alloy nor compose sets it. So either Spring Boot sets it by default, or the
baseline's jar did include `91ea3eb`. The jar has since been rebuilt, so this cannot be checked any
more. Either way, the difference is that one attribute.

## Recommendation

These are proposals for the tuning ticket that follows, not decisions:
1. **Shorten or remove the hold on the account row.** At concurrency 8 the lock is the point where
   the creates of one account queue.
   - Option: take the lock as late as possible in the transaction, so other work runs outside it.
   - Option: replace `SELECT … FOR UPDATE` plus the exposure sum with a single conditional update of
     a running exposure on `account_limit`.
   - Either way, SPEC-0103's pre-trade limit semantics must still hold under concurrency.
   - A load shape spread over several accounts would show realistic contention next to this worst
     case.
2. **Find the intake delay before tuning anything for it.**
   - Add a span from the start of `secured request` to the controller: request body read, binding,
     validation.
   - Or check the load client's HTTP settings, such as Nagle and how it sends the body, against one
     request captured on the wire.
   - Until then, figures at concurrency 1 measure the client-server exchange as much as the OMS.
3. **Span the 6–9 ms after the processor.** A span around `CommandDispatcher.dispatch`'s commit and
   the command log would show how much of the account-lock hold is the commit.

A follow-up from the measurement itself:

4. **Prove which code a run measured.**
   - The provenance check should compare the git SHA in the jar's build info with the commit, or the
     image build should run Gradle itself.
   - The procedure must rebuild both the oms-core and the simulator jars and images.

## How it was measured

On a quiet machine, at `ad2308a`, clean and on `origin/main`:
1. `./gradlew bootJar` in `oms-core` and in `oms-exchange-simulator`.
2. `docker compose down -v`, then `docker compose build --no-cache` of oms-core and the exchange
   simulator, then `docker compose up -d`. Wait until oms-core's `/actuator/health` is UP and
   Tempo's `/ready` answers `ready`.
3. From `oms-core`, run `./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun`
   three times. Every run has `OMS_LOAD_SUITE=true OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false`,
   plus:
   - `profile-warmup`: `OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8`;
   - `profile-c8`: `OMS_LOAD_ORDERS=500 OMS_LOAD_CONCURRENCY=8`;
   - `profile-c1`: `OMS_LOAD_ORDERS=200 OMS_LOAD_CONCURRENCY=1`.
4. After 30 s, profile each measured run:
   `OMS_PROFILE_LOAD_REPORT=<the run's .json> ./gradlew test --tests 'org.example.oms.profile.CreatePathProfileRunnerTest' --rerun`.
5. Compare the two profiles:
   `OMS_PROFILE_COMPARE=<c1 profile .json>,<c8 profile .json> ./gradlew test --tests 'org.example.oms.profile.CreatePathComparisonRunnerTest' --rerun`.

The profile runner does the following:
- searches Tempo with the TraceQL above, over [start − 2 s, start + duration + 10 s];
- splits the search window whenever a search returns the limit;
- fetches every trace;
- keeps the creates whose entry span starts within [start, start + duration];
- refuses fewer than 100 creates;
- computes self time from the union of child intervals, and the gaps around the processor per create.

The profiles and the comparison were regenerated from the same Tempo traces after the in-run filter
was added.

## Reports

In `create-path-profile-2026-12-09-reports/`:
- load runs:
  - [`load-baseline-20261209-144342.json`](create-path-profile-2026-12-09-reports/load-baseline-20261209-144342.json) (`profile-warmup`)
  - [`load-baseline-20261209-144409.json`](create-path-profile-2026-12-09-reports/load-baseline-20261209-144409.json) (`profile-c8`)
  - [`load-baseline-20261209-144429.json`](create-path-profile-2026-12-09-reports/load-baseline-20261209-144429.json) (`profile-c1`)
- profiles:
  - [`create-path-profile-profile-c8-20261209-144409.json`](create-path-profile-2026-12-09-reports/create-path-profile-profile-c8-20261209-144409.json)
  - [`create-path-profile-profile-c1-20261209-144429.json`](create-path-profile-2026-12-09-reports/create-path-profile-profile-c1-20261209-144429.json)
- comparison: [`create-path-comparison-20261209-150840.json`](create-path-profile-2026-12-09-reports/create-path-comparison-20261209-150840.json)
