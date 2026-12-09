# Proposal — SPEC-0116: Profile the order create path

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

[Load Baseline (2026-12-08)](../../../oms-knowledge-base/architecture/assessments/load-baseline-2026-12-08.md)
(SPEC-0101) found that no hop of the asynchronous leg limits throughput any more: the outbox relay,
the exchange simulator and the oms-core command consumer all stay below their backlog thresholds.
The limit is now the synchronous create path.

- **Cost per create.** `oms_order_oms_processing_time` grew from about 1.4 ms at the median on
  2026-11-08 to 85–105 ms on 2026-12-08: 104.95 ms at 500 orders, 85.30 ms at 5000. Its p99 went
  from 24.12 ms to 153–198 ms.
- **Throughput.** With 8 creates in flight, throughput is 8 ÷ the per-create latency, so this cost
  sets the order rate: 46–62 creates/s.
- **What changed.** Between the two dates the create path gained several features:
  - token authentication and roles (SPEC-0097, 0098);
  - rule-based validation with reference data (SPEC-0102);
  - pre-trade limits (SPEC-0103);
  - trading calendars (SPEC-0104);
  - entitlements (SPEC-0105);
  - projections, order trees, event-log partitioning and outbox leadership.

  Nobody knows which of them costs the time.

Without a breakdown, any tuning would be aimed at a guess. The create path is also what traders
wait on, so its latency matters beyond the load suite.

## What Changes

This is a **spike**: its deliverable is evidence and a written finding. It changes no production
behaviour.

- A point-in-time assessment page in `oms-knowledge-base/architecture/assessments/`. It breaks down
  where one order create spends its time, from the request through to the commit and the response.
  The breakdown is read from the Tempo traces of a load run: the entry span and the processor,
  `pipeline <name>` and `task <name>` spans below it.
- If a step between spans has no span of its own, so that a large share of the time is
  unattributed, the spike may add the smallest additive span or timer to cover it. That could be
  token validation or the transaction commit. This adds observability only, with no change in
  behaviour.
- No **BREAKING** changes. No API, Avro or table changes.

## Scope

### In scope

- Traces of the SPEC-0101 load shape on a committed build: 500 orders, concurrency 8, MARKET BUY
  AAPL 100, `load-account`, `XSIM`, 1 fill slice.
- A breakdown of the create path's median and p99 time by span, and the share left unattributed.
- A comparison with a single, unloaded create (concurrency 1), to separate per-create work from
  contention between concurrent creates.
- A recommendation naming the step or steps to tune first. The tuning itself goes to a follow-up
  ticket.

### Out of scope

- Tuning or changing any step of the create path.
- The asynchronous leg: SPEC-0101 found that it keeps up.
- Load shapes other than the two named above, and load suite changes beyond what reading the traces
  needs.
- Alert thresholds (SPEC-0100).

## Acceptance Criteria

- **AC-1** — Given the new assessment page, when its run configuration is read, then it gives the
  full commit sha measured (on `origin/main`, clean tree) and the trace query used to select the
  create traces.
- **AC-2** — Given the page, when the breakdown is read, then for concurrency 8 and concurrency 1 it
  lists each span below the create's entry span with its median and p99 duration, over at least 100
  create traces each. It also gives the unattributed time (entry span minus the sum of its direct
  children) as a median.
- **AC-3** — Given the breakdown, when the finding is read, then it names the span or spans that
  account for at least 50% of the concurrency-8 median create time. It also states whether their
  cost grows from concurrency 1 to 8, which shows contention.
- **AC-4** — Given any span or timer added for this spike, when `./gradlew check` is run in
  oms-core, then it passes. The new span appears in Tempo with no change to any existing span or
  metric name.
- **AC-5** — Given the knowledge base after the change, when
  `node tools/okf-check/okf-check.mjs oms-knowledge-base` is run, then it exits 0. The assessments
  index lists the new page, and `load-baseline-2026-12-08.md` links to it from its recommendation.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (at most additive spans or timers), oms-knowledge-base (new assessment page, index, link from the 2026-12-08 baseline) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | new `architecture/assessments/create-path-profile-<date>.md`; `architecture/assessments/index.md`; `architecture/assessments/load-baseline-2026-12-08.md` (link) |

## Open Questions

- [resolved] Read the traces with the Grafana MCP or the Tempo API directly? → assumption: the Tempo
  search API through `grafana_api_request` on
  `/api/datasources/proxy/uid/oms-tempo/api/search`, as CLAUDE.md notes, since
  `search_tempo_traces` returns nothing. The page names the query.
- [resolved] Does trace sampling drop create traces under load? → assumption: check the sampling
  configuration first. If it samples, take enough traces for AC-2's 100, and record the rate.
- [resolved] Does the spike open the tuning ticket? → assumption: no. The page ends with a
  recommendation, and the maintainer files the ticket.
