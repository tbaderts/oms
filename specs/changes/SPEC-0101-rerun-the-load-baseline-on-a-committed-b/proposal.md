# Proposal — SPEC-0101: Rerun the load baseline on a committed build

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The only recorded load baseline,
[Load Baseline (2026-11-08)](../../../oms-knowledge-base/architecture/assessments/load-baseline-2026-11-08.md),
has two known defects, both stated on the page itself:

- **No provenance.** It measured an image built from an uncommitted working tree, which already held
  in-progress SPEC-0048 outbox changes (`OutboxNudge`, relay leadership). No commit reproduces it, so
  no later change can be compared against it honestly.
- **No diagnosis.** It found that throughput (79 commands/s end to end, OMS processing p99 about
  24 ms) is bounded by the asynchronous leg: outbox relay → `orders` topic → exchange simulator →
  commands topic → oms-core command consumer. It did not find which of those hops limits it. The
  architecture review's estimate of about 500 messages/s per outbox instance is not reached, and
  nobody knows why.
- **Noise.** It is one cold-start run. A second run on the same stack moved throughput by about 30%
  and OMS-side percentiles by about 5×, so a single run cannot separate a regression from noise.

The 2026-12-04 review (ticket 7) asks for the rerun. Since 2026-11-08 the command path has also
changed a lot: projections, order trees, event-log partitioning, outbox leadership, and, by the time
this ticket runs, the review's own tickets SPEC-0097..0111. Without a fresh, reproducible baseline,
nobody can tell whether those changes cost throughput. Nor can anyone decide whether to scale the
relay, the simulator or the consumer. SPEC-0100's SLA alert thresholds would also be guesses.

Doing nothing leaves performance claims about the OMS resting on an unreproducible number. Any future
tuning would also be aimed at an unidentified hop.

## What Changes

This is a **spike**: its deliverable is evidence and a written finding. It changes no production
behaviour.

- A new point-in-time assessment page in `oms-knowledge-base/architecture/assessments/` records:
  - the commit sha and image digests measured;
  - three measured runs (after one discarded warm-up run) at each of 500 and 5000 orders, with
    their median;
  - per-hop measurements of the asynchronous leg;
  - a named limiting hop (outbox relay, exchange simulator or oms-core command consumer), with the
    evidence for it.
- The load suite's report (`LoadSuiteRunnerTest` / `LoadReportWriter`, oms-core **test scope only**)
  also records the per-hop figures this needs, if the current report cannot show them. Today it has
  only end-to-end throughput, SLA-timer percentiles and WAL bytes. It also records the git commit
  and whether the tree was clean.
- If a hop exposes no metric that shows its own rate or backlog, that hop gets the smallest
  observability addition needed (a counter or timer). That could be a timer around the exchange
  simulator's order handling. This is additive metrics only, with no change in behaviour.
- The knowledge base points at the new baseline:
  - the assessments index lists it;
  - the "Load Suite" section of `architecture/context/exchange-simulator.md` names it as the current
    baseline;
  - the 2026-11-08 page's provenance note says it has been superseded.
- No **BREAKING** changes. No API, Avro or table changes.

## Scope

### In scope

- One discarded warm-up run, then three measured runs at 500 orders and three at 5000 orders. Every
  run uses the existing shape otherwise: MARKET BUY AAPL 100, concurrency 8, 1 fill slice,
  `SIMULATOR_FILL_DELAY=0ms`. Each order count runs against a freshly started root `docker compose`
  stack whose oms-core and exchange-simulator images are built from one clean, committed `main`
  revision.
- Per-hop measurement of the asynchronous leg during each run, enough to compare each hop's rate and
  backlog:
  - outbox relay: rows published per second, `oms_outbox_pending`, `oms_outbox_oldest_age`,
    `oms_outbox_publish_*`;
  - exchange simulator: orders received and acks or fills sent per second, and consumer lag on the
    `orders` topic;
  - oms-core command consumer: commands consumed per second, and consumer lag on the commands topic.
- A written finding naming the limiting hop, with the rule used to decide it and the numbers that
  satisfy that rule.
- Test-scope changes to the load suite and report, and additive metrics where a hop has none, as
  described above.
- Knowledge-base updates: the new assessment page, the assessments index, the exchange-simulator
  "Load Suite" section, and the superseded note on the 2026-11-08 page.

### Out of scope

- **Fixing or tuning the limiting hop.** No relay batch size, partition count, consumer concurrency
  or simulator change aimed at speed. The finding feeds a follow-up ticket, which this spike
  recommends but does not create.
- Load shapes other than the two named: no rate-controlled runs, no Mission Control runs, no limit
  orders, no multi-slice fills, no multi-instance oms-core.
- Making the load suite part of CI or `./gradlew check`. It stays gated by `OMS_LOAD_SUITE=true`.
- Alert rules or SLA thresholds derived from these numbers. That is SPEC-0100, which may use this
  page as input.
- Authentication, roles, entitlements, pre-trade limits and trading sessions themselves (SPEC-0097,
  0098, 0105, 0103, 0104). This spike only configures the suite so its orders pass them; see
  Open Questions.
- The command-path refactors that change what is measured (SPEC-0106, 0107, 0108). They are expected
  to be done before this runs; this spike measures, it does not change them.
- Reproducing the 2026-11-08 figures or explaining the difference from them beyond one comparison
  table.

## Acceptance Criteria

- **AC-1** — Given the new assessment page, when its run configuration is read, then it gives a full
  40-character commit sha that exists on `origin/main`, states the working tree was clean, and gives
  the oms-core and exchange-simulator image digests. Each image's build time is later than that
  commit's time.
- **AC-2** — Given the new assessment page, when its results are read, then for each of 500 and 5000
  orders it lists one warm-up run marked discarded and exactly three measured runs. Each measured run
  gives:
  - throughput in commands/s;
  - commands applied;
  - orders ending FILLED out of orders submitted;
  - p50, p95 and p99 of `oms_order_oms_processing_time` and `oms_order_market_round_trip`.

  The page also gives the median of the three runs for each of those figures. Each measured run
  links to its report file in `build/load-reports/`.
- **AC-3** — Given any measured run on the page, when its final order states are read, then every
  submitted order is terminal. Any order not FILLED is counted by state with its reason (for example
  REJ from validation or limits). A run where fewer than 100% of orders are FILLED is marked invalid
  and is replaced by a rerun, not counted among the three.
- **AC-4** — Given each measured run, when the per-hop section is read, then for each of the three
  hops it reports:
  - the hop's processed rate in messages/s over the run;
  - its input backlog at its peak and at the end of the run: outbox pending rows for the relay,
    consumer lag on `orders` for the simulator, consumer lag on the commands topic for oms-core.

  Each figure names the metric or command it was read from.
- **AC-5** — Given the per-hop figures, when the finding section is read, then it names exactly one
  limiting hop for each order count (outbox relay, exchange simulator or oms-core command consumer),
  or states that the limiting hop differs between the two counts. It also states the decision rule
  used, for example "the most upstream hop whose input backlog grows while every hop after it has a
  near-zero backlog". The page quotes the median per-hop numbers that satisfy that rule.
  - **Outcome accepted (requester decision 2026-12-08).** The rule named no hop at either count. The
    accepted AC-5 outcome is "no asynchronous hop is the limit; the synchronous create path limits".
    This satisfies AC-5 as long as the page states it, quotes the rule, and gives the median per-hop
    numbers showing every hop below its threshold.
- **AC-6** — Given the 500-order medians and the 2026-11-08 baseline, when the comparison table is
  read, then it shows throughput and OMS-processing p99 side by side with the change in percent. It
  also states whether the change exceeds the run-to-run spread of the three new runs.
- **AC-7** — Given the knowledge base after the change, when
  `node tools/okf-check/okf-check.mjs oms-knowledge-base` is run, then it exits 0, and all three of
  these hold:
  - the assessments index lists the new page;
  - the exchange-simulator "Load Suite" section names it as the current baseline;
  - the 2026-11-08 page says it is superseded by it.
- **AC-8** — Given any production-code change made for per-hop observability, when
  `./gradlew check` is run in that module, then it passes. The new metric also appears on that
  service's `/actuator/prometheus` with no change to any existing metric's name or tags.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (load-suite test code; at most additive metrics), oms-exchange-simulator (at most one additive metric, only if its hop has none), oms-knowledge-base (new assessment page and three page updates) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none; the existing `orders` and commands topics are only observed (consumer lag) |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | new `architecture/assessments/load-baseline-<run date>.md`; `architecture/assessments/index.md`; `architecture/context/exchange-simulator.md` §8; `architecture/assessments/load-baseline-2026-11-08.md` (superseded note) |

## Open Questions

- [resolved] When does this run relative to the other review tickets? → assumption: last, after
  SPEC-0107, 0106, 0108, 0109, 0102, 0103, 0111, 0104, 0097, 0099, 0098, 0105 and 0100 are done and
  committed, on a quiet machine with no other session building or running containers. The baseline
  then describes the command path as it stands after the review.
- [resolved] After SPEC-0097 and SPEC-0098, `POST /api/command/execute` needs a token with the client
  role, and the simulator's acks and fills need the venue role. → assumption: those tickets keep the
  load suite and the simulator working, with a token for the suite and the venue identity for the
  simulator. If they do not, this spike adds only test-scope token configuration to the suite and
  records that in the run configuration. It does not weaken security to make the run pass.
- [resolved] After SPEC-0102, 0103 and 0104, orders can be rejected for unknown instrument or
  account, pre-trade limits, or a closed venue session. 5000 × 100 AAPL from one account may exceed
  a limit, and a run at night may fall outside the session. → assumption: the run uses the default
  configuration of those features, with a test account whose limits allow the whole run, AAPL in
  reference data, and an open session for the venue (configured or overridden for the run). Rejects
  invalidate the run (AC-3); they are not measured as throughput. The page records the exact
  account, limit and session settings used.
- [resolved] Same host as 2026-11-08? → assumption: run on the same host class (AMD Ryzen 7 6800H,
  31 GB, Windows 11, Docker Desktop) if available, and record the host either way. If the host
  differs, the AC-6 comparison is labelled "different host, indicative only".
- [resolved] How is consumer lag read, given there is no lag metric in the stack today? →
  assumption: sample it during the run from the Kafka client metrics if they are exposed, otherwise
  with `kafka-consumer-groups --describe` against the compose broker. The method is chosen in the
  design; the page names the source (AC-4).
- [resolved] Does the 5000-order run fit the suite's default 600 s timeout? → assumption: at about
  80–100 commands/s, 15,000 commands take about 150–190 s, so it fits. If not, the run raises
  `OMS_LOAD_TIMEOUT_SECONDS` and records the value.
- [resolved] Does the spike open the follow-up ticket for the limiting hop? → assumption: no. The
  page ends with a recommendation; creating the ticket is the maintainer's call.
- [resolved 2026-12-08] What if no hop of the asynchronous leg has a significant backlog? → requester
  decision 2026-12-08: AC-5's outcome is then "no asynchronous hop is the limit; the synchronous
  create path limits". The maintainer asked for the follow-up ticket "Profile the order create
  path" to be filed at the proposal stage. That supersedes the previous item's "no ticket" for
  this case only.
