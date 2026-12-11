---
type: Assessment
title: "Load Baseline (2026-12-08)"
description: "Load baseline on committed main 40f1007: three runs each at 500 and 5000 orders after a warm-up, with per-hop figures of the asynchronous leg and the limiting-hop finding."
tags: [performance, load-test, baseline, latency, kafka, outbox]
status: stable
updated: "2026-12-09T16:00:00Z"
point_in_time: true
---
# Load Baseline — 2026-12-08

This is the current load baseline of the order flow, measured on a committed build (SPEC-0101). It
supersedes [Load Baseline (2026-11-08)](load-baseline-2026-11-08.md), which had no commit behind it and a
single run. Every figure here was produced by `LoadSuiteRunnerTest` and
`LoadBaselineSummaryRunnerTest`; see [Exchange Simulator](../context/exchange-simulator.md),
section 8. The JSON reports of every run and both summaries are committed next to this page in
`load-baseline-2026-12-08-reports/`.

**Finding in one line.** The asynchronous leg (outbox relay → `oms_orders` → exchange simulator
→ `commands` → oms-core command consumer) is **not** the limit any more: no hop builds a
significant backlog at either order count. The limit sits upstream of the leg: 8 creates in flight
times the synchronous create latency. OMS processing p99 rose from 24 ms to 153–198 ms, while the market round trip
fell from seconds to about 0.1–0.2 s.

## Run configuration

| Setting | Value |
|---|---|
| Commit | `40f1007928f3fd2b02a6d81049f4b6afa505639a` on `origin/main`, committed 2026-12-08T12:23:46Z ("test(oms-core): per-hop load evidence and provenance for the baseline rerun (SPEC-0101)") |
| Working tree | clean (`git status --porcelain` empty) in every run, recorded by the suite |
| 500-order stack | oms-core image `sha256:7f8bb7b59bffef5ec542f69d04688df6cea8df4930d8f02f2117329b0d1c0dac`, created 2026-12-08T13:10:05Z; simulator image `sha256:a82c36778cc88e15d15ac88ef68168475f258df68b20ea12b3eb7b60db4cb81e`, created 2026-12-08T13:09:58Z |
| 5000-order stack | oms-core image `sha256:2ba7ca9d6b787f1bcc6e29af7196a44f896eb3fa098ff869ac2353c641f8c891`, created 2026-12-08T13:14:10Z; simulator image `sha256:27f4406d7a845cea287bff08a8e77b58e06408b8c7e669e06d227c176dc5732d`, created 2026-12-08T13:14:01Z |
| Stack | root `docker compose`, started fresh per order count: `down -v`, `build --no-cache oms-core exchange-simulator`, `up -d` |
| Shape | MARKET BUY AAPL 100 per order (`US0378331005`), account `load-account`, venue `XSIM`, concurrency 8, 1 fill slice |
| Simulator | `SIMULATOR_FILL_SLICES=1`, `SIMULATOR_FILL_DELAY=0ms` |
| Suite settings | `OMS_LOAD_CONCURRENCY=8`, `OMS_LOAD_FILL_SLICES=1`, `OMS_LOAD_RETENTION=false`, `OMS_LOAD_SAMPLE_MS` 500 (default); `OMS_LOAD_TIMEOUT_SECONDS=900` for 5000 orders (a ceiling only; the longest run took 136 s) |
| Account limits (SPEC-0103) | `load-account`: max order qty 10,000,000; max order notional 1,000,000,000; max open exposure 10,000,000,000,000 USD (seeded by `028-seed-account-limits`) |
| Venue session (SPEC-0104) | `XSIM` as a 24-hour, every-day venue: zone America/New_York, end of day 17:00, no non-trading days (`SPRING_APPLICATION_JSON` in `docker-compose.yml`) |
| Tokens | client `oms-dev-tools` (role `oms-client`) for creates and queries; client `oms-ops-dev` (role `oms-ops`) for `/actuator/prometheus`. The simulator's actuator is open |
| Host | AMD Ryzen 7 6800H (16 threads), 31.2 GB RAM, Windows 11 Home, Docker Desktop 29.9.3 (16 CPUs, 15.2 GiB): the same host class as 2026-11-08 |

## Results — 500 orders

| Run | Report | Duration (s) | Throughput (commands/s) | Commands applied | FILLED / submitted | OMS processing p50 / p95 / p99 (ms) | Market round trip p50 / p95 / p99 (ms) |
|---|---|---|---|---|---|---|---|
| 500-warmup (discarded) | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131144.json), `oms-core/build/load-reports/load-baseline-20261208-131144.md` | 25.17 | 59.58 | 1500 | 500 / 500 | 238.61 / 573.71 / 2028.18 | 193.55 / 3310.70 / 4533.58 |
| 500-run1 | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131220.json), `oms-core/build/load-reports/load-baseline-20261208-131220.md` | 11.05 | 135.74 | 1500 | 500 / 500 | 108.06 / 169.17 / 198.13 | 82.06 / 145.40 / 201.33 |
| 500-run2 | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131244.json), `oms-core/build/load-reports/load-baseline-20261208-131244.md` | 10.82 | 138.67 | 1500 | 500 / 500 | 104.95 / 159.38 / 223.70 | 81.45 / 147.64 / 193.87 |
| 500-run3 | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131307.json), `oms-core/build/load-reports/load-baseline-20261208-131307.md` | 9.23 | 162.53 | 1500 | 500 / 500 | 87.22 / 135.82 / 173.99 | 74.48 / 129.18 / 167.77 |
| **Median** | [summary JSON](load-baseline-2026-12-08-reports/baseline-summary-500-20261208-131339.json) | 10.82 | **138.67** | 1500 | 500 / 500 | 104.95 / 159.38 / **198.13** | 81.45 / 145.40 / 193.87 |
| Spread (max − min, % of median) | | | 26.79 (19.3%) | 0 | 0 | 20.84 (19.9%) / 33.35 (20.9%) / 49.71 (25.1%) | 7.59 (9.3%) / 18.45 (12.7%) / 33.55 (17.3%) |

## Results — 5000 orders

| Run | Report | Duration (s) | Throughput (commands/s) | Commands applied | FILLED / submitted | OMS processing p50 / p95 / p99 (ms) | Market round trip p50 / p95 / p99 (ms) |
|---|---|---|---|---|---|---|---|
| 5000-warmup (discarded) | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131549.json), `oms-core/build/load-reports/load-baseline-20261208-131549.md` | 136.43 | 109.94 | 15000 | 5000 / 5000 | 122.72 / 378.14 / 583.56 | 75.36 / 486.85 / 2475.57 |
| 5000-run1 | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131818.json), `oms-core/build/load-reports/load-baseline-20261208-131818.md` | 83.84 | 178.91 | 15000 | 5000 / 5000 | 90.12 / 132.51 / 157.15 | 56.00 / 101.57 / 131.90 |
| 5000-run2 | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-131953.json), `oms-core/build/load-reports/load-baseline-20261208-131953.md` | 80.14 | 187.18 | 15000 | 5000 / 5000 | 85.30 / 115.06 / 153.09 | 49.91 / 87.26 / 114.48 |
| 5000-run3 | [JSON](load-baseline-2026-12-08-reports/load-baseline-20261208-132124.json), `oms-core/build/load-reports/load-baseline-20261208-132124.md` | 79.82 | 187.92 | 15000 | 5000 / 5000 | 84.17 / 111.54 / 134.22 | 49.30 / 86.80 / 109.91 |
| **Median** | [summary JSON](load-baseline-2026-12-08-reports/baseline-summary-5000-20261208-132313.json) | 80.14 | **187.18** | 15000 | 5000 / 5000 | 85.30 / 115.06 / **153.09** | 49.91 / 87.26 / 114.48 |
| Spread (max − min, % of median) | | | 9.00 (4.8%) | 0 | 0 | 5.95 (7.0%) / 20.97 (18.2%) / 22.93 (15.0%) | 6.70 (13.4%) / 14.76 (16.9%) / 21.98 (19.2%) |

Percentiles come from each run's histogram bucket deltas (precision: the bucket bounds).

## Final states

Every run, warm-ups included, ended with every order FILLED: 500/500 and 5000/5000. No create was
refused, no order was REJ, CXL or still open at the end. Every run was valid on the first attempt,
so no run was replaced. Each run's Kafka commands applied equal FILLED × (1 accept + 1 fill), and
each started on an idle stack (all three backlogs at 0).

## Asynchronous leg per hop

Sources, for every run:
- **Outbox relay.** The rate is Δ `oms_outbox_publish_*_count` over all topics, from oms-core's
  `/actuator/prometheus`. The backlog is the gauge `oms_outbox_pending`, sampled every 500 ms.
- **Exchange simulator.** The rate is Δ `simulator_orders_received_total` from the simulator's
  `/actuator/prometheus`. The backlog is the lag of consumer group `exchange-simulator` on
  `oms_orders`, read with a Kafka AdminClient on `localhost:9092` every 500 ms.
- **oms-core command consumer.** The rate is Δ `oms_commands_consumed_total`, all outcomes. The
  backlog is the lag of group `orders-group` on `commands`, read the same way.

Rates are over the run's duration (first submit to last terminal order). The significance threshold
of each hop is max(10, 5% of what it processed).

| Run | Relay: processed, rate (msg/s), peak / end backlog | Simulator: processed, rate, peak / end lag | Consumer: processed, rate, peak / end lag | Verdict |
|---|---|---|---|---|
| 500-run1 | 2500, 226.23, 34 / 0 | 500, 45.25, 3 / 0 | 1000, 90.49, 14 / 0 | none |
| 500-run2 | 2500, 231.12, 32 / 0 | 500, 46.22, 0 / 0 | 1000, 92.45, 12 / 0 | none |
| 500-run3 | 2500, 270.88, 30 / 0 | 500, 54.18, 0 / 0 | 1000, 108.35, 14 / 0 | none |
| **500 median** | 2500, 231.12, **32** / 0 (threshold 125) | 500, 46.22, **0** / 0 (threshold 25) | 1000, 92.45, **14** / 0 (threshold 50) | **none** |
| 5000-run1 | 25000, 298.18, 37 / 0 | 5000, 59.64, 0 / 0 | 10000, 119.27, 14 / 0 | none |
| 5000-run2 | 25000, 311.96, 28 / 0 | 5000, 62.39, 0 / 0 | 10000, 124.78, 16 / 0 | none |
| 5000-run3 | 25000, 313.19, 34 / 0 | 5000, 62.64, 0 / 0 | 10000, 125.28, 12 / 0 | none |
| **5000 median** | 25000, 311.96, **34** / 0 (threshold 1250) | 5000, 62.39, **0** / 0 (threshold 250) | 10000, 124.78, **14** / 0 (threshold 500) | **none** |

Supporting figures:
- **Outbox.** The relay published 5 rows per order: 3 to `oms_orders`, 1500 of the 2500 per 500
  orders, and 2 to other topics. The oldest pending row was never older than 0.17 s (peak
  `oms_outbox_oldest_age_seconds` 0.09–0.17 s per run).
- **Simulator.** It sent 1 ack and 1 fill per order (`simulator_acks_total`,
  `simulator_executions_total`).
- **Warm-ups.** The discarded warm-ups did show backlogs: 500-warmup with relay 205, simulator 37
  and consumer 110; 5000-warmup with 213, 37 and 116. Those are cold-start effects, and the
  measured runs do not repeat them. On its own figures the rule named the oms-core command
  consumer for the 500-order cold start (relay 205 ≥ 125, simulator 37 ≥ 25, consumer 110 ≥ 50),
  and "none" for the 5000-order warm-up.

## Finding

**Rule** (`LimitingHopRule`, applied to the median per-hop figures of the three measured runs):
a hop's backlog is significant when its peak ≥ max(10, 5% of the messages it processed). The
limiting hop is the most downstream hop with a significant backlog, so every hop after it stays
below its threshold. If no hop has one, the asynchronous leg kept up and the limit is the
submitting client: its creates in flight times the synchronous create latency, upstream of the
leg. The code prints this case as "the limit is the submitting client".

**Verdict: no asynchronous hop is the limit; the synchronous create path limits**, at both order
counts. The rule names none of the three hops (verdict "none"), and the requester accepted this as
the finding on 2026-12-08.
- **500 orders.** The median peaks are 32, 0 and 14, against thresholds of 125, 25 and 50.
- **5000 orders.** The median peaks are 34, 0 and 14, against thresholds of 1250, 250 and 500.
- **Agreement.** All six per-run verdicts agree. The limiting hop does not differ between the two
  counts.

So the proposal's three candidates, the outbox relay, the exchange simulator and the oms-core
command consumer, are all ruled out. The verdict does not rest only on the 5% share of the
threshold. At the 10-message floor alone, the relay peaks (28–37) and the consumer peaks (12–16)
would count. But the measured backlogs show no queueing:
- **No growth with the order count.** The peaks are the same at 500 and at 5000 orders.
- **Within the in-flight window.** They stay inside what 8 orders in flight put on the leg at once:
  8 × 5 outbox rows = 40, and 8 × 2 commands = 16.
- **No waiting.** The oldest pending outbox row never waited more than 0.17 s.

The limit therefore sits upstream of the leg: the suite's 8 creates in flight times the latency of
one synchronous create. The figures below are **upper bounds and an inference, not a measurement**.
The run's duration runs from the first submit to the last terminal order. It also includes the
suite's poll phase, one sequential GET per open order with 200 ms pauses, which starts only after
every create has returned. The submit phase is not timed on its own.
- **500 orders.** 500 orders in 10.82 s is at least 46.2 creates/s. That gives at most about 173 ms
  per create, as the client saw it.
- **5000 orders.** 5000 in 80.14 s is at least 62.4 creates/s, at most about 128 ms per create.
- **Inside oms-core.** The `oms_order_oms_processing_time` median of 85–105 ms suggests that most of
  that time is spent inside oms-core.

Timing the submit phase separately, and splitting the create's time by span, is the job of the
follow-up SPEC-0116. The leg downstream of the create drains each order in about 0.1–0.2 s (market
round trip p99), with at most a few dozen messages queued anywhere.

## Comparison with 2026-11-08

The same host class and the same shape (500 orders, concurrency 8, 1 fill slice) as
[Load Baseline (2026-11-08)](load-baseline-2026-11-08.md). That baseline was one cold-start run,
while this one is a median of three warmed runs.

| Figure | 2026-11-08 | 2026-12-08 median (500) | Change | Spread of the three runs | Change exceeds spread |
|---|---|---|---|---|---|
| Throughput (commands/s) | 79.25 | 138.67 | +75.0% | 19.3% | yes |
| `oms_order_oms_processing_time` p99 (ms) | 24.12 | 198.13 | +721.4% | 25.1% | yes |

The comparison is computed by `BaselineSummary.compare()` from the committed medians and spreads,
against the constants 79.25 and 24.12. It appears in the summary Markdown, not in the summary JSON,
so recompute it from the 500-order summary JSON: (138.67 − 79.25) / 79.25 = +75.0%, and
(198.13 − 24.12) / 24.12 = +721.4%.

Both changes are far outside the run-to-run spread:
- **Throughput rose**, because the asynchronous leg no longer queues: the 2026-11-08 market round
  trip was 9 s at the median, now it is 81 ms.
- **OMS processing p99 rose about eightfold**, so each create costs much more inside oms-core than
  it did then. On 2026-11-08 the leg was the bottleneck and the create path was nearly free (p50
  1.4 ms). Now the create path is the bottleneck (p50 85–105 ms) and the leg keeps up.

Between the two dates the command path gained bearer-token authentication and role checks
(SPEC-0097, SPEC-0098), rule-based validation with reference data (SPEC-0102), pre-trade limits
(SPEC-0103), trading calendars (SPEC-0104), entitlements (SPEC-0105), projections, order trees,
event-log partitioning and outbox leadership. This spike did not measure which of these adds the
create latency.

## Recommendation

Do not scale the relay, the simulator or the consumer: none of them is the limit. Profile the
synchronous create path first, to see where its 85–105 ms p50 goes; that is the follow-up ticket
SPEC-0116, "Profile the order create path", filed at the proposal stage. The pipeline and task spans in Tempo (`pipeline <name>`,
`task <name>`) per order are the place to start. Candidates, not yet evidence:
- per-request token validation;
- the reference-data and limit reads of validation;
- contention between the 8 concurrent creates on the single `load-account`.

**Profiled (2026-12-09).** [Create Path Profile (2026-12-09)](create-path-profile-2026-12-09.md) (SPEC-0116)
measured it: at concurrency 8 the create waits a median 107 ms of 137 ms for the `FOR UPDATE` lock on
`load-account`'s limit row, a wait that grows with concurrency.

**Correction (2026-12-09).** The images of these runs were built from oms-core and simulator jars
of 2026-12-06, because `docker compose build` copies the prebuilt jar and does not run Gradle. So
the runs did not strictly measure `40f1007`. The only oms-core main-code change in between is
`91ea3eb` (SPEC-0100): one telemetry resource attribute, no behaviour. The figures on this page stand
and are not changed. Details: [Procedure problems](create-path-profile-2026-12-09.md#procedure-problems).

To find where the asynchronous leg itself saturates, a later baseline would need more creates in
flight. This spike kept concurrency 8 by design, so that is a shape change for its own ticket.

## How it was measured

For each order count, on a quiet machine:
1. `git fetch`, then a clean tree at `40f1007` on `origin/main`.
2. `docker compose down -v`, `docker compose build --no-cache oms-core exchange-simulator`,
   `docker compose up -d`, then wait until oms-core and the simulator report `/actuator/health` UP.
3. Run `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest' --rerun`
   four times, with labels `<n>-warmup`, `<n>-run1`, `<n>-run2` and `<n>-run3`. Each run had
   `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=<n> OMS_LOAD_CONCURRENCY=8 OMS_LOAD_FILL_SLICES=1 OMS_LOAD_RETENTION=false OMS_LOAD_RUN_LABEL=<label>`,
   plus `OMS_LOAD_TIMEOUT_SECONDS=900` for 5000 orders.
4. Summarise with `OMS_LOAD_SUMMARY=<the three measured .json> ./gradlew test --tests 'org.example.oms.load.LoadBaselineSummaryRunnerTest' --rerun`.

Each run's report checks its own validity (provenance, 100% FILLED, consistent Kafka commands,
idle at start), and the summary refuses any invalid run or warm-up. The differences in method from
2026-11-08 are the warm-up, the median of three runs, and the suite's own sampling: one oms-core
scrape and two Kafka offset reads every 500 ms.
