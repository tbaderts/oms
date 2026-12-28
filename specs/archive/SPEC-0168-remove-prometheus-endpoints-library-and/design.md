# Design — SPEC-0168: Remove Prometheus endpoints, library and test image

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Export.** The services push metrics through `micrometer-registry-otlp`, which
  `spring-boot-starter-opentelemetry` brings. `micrometer-registry-prometheus` in
  `oms-core/build.gradle`, `oms-exchange-simulator/build.gradle` and `oms-price-service/build.gradle`
  only serves `/actuator/prometheus`. It is the only source of `io.prometheus` artifacts on
  oms-core's runtime classpath. oms-streaming-service and oms-ui list the endpoint in
  `management.endpoints.web.exposure.include` but have no registry for it.
- **Load suite.** `LoadSuiteRunnerTest` scrapes oms-core before and after a run, and every 500 ms for
  the outbox gauges, and scrapes the simulator before and after. `PrometheusSnapshot` parses the text
  and computes the SLA quantiles from bucket deltas.
- **Alert rules.** `AlertRuleEvaluationTest` converts `oms-rules.yml` and runs
  `promtool test rules` from `prom/prometheus:v3.5.0` on `alerting/rule-tests.yml` (53 cases,
  72 assertions, 21 rules).
- **Other readers.** `auth-smoke-test.ps1`, `OutboxHoldIntegrationTest`, `PreTradeLimitIntegrationTest`,
  `OperatorAccessIntegrationTest`, `SimulatorMetricsIntegrationTest`, `PriceServiceKafkaIntegrationTest`
  and `PriceServiceApiTest`.
- **Closest examples.** `verifyNoSpringKafka` in `oms-streaming-service/build.gradle` (classpath rule),
  `AlertingProvisioningContainerTest` (container at the version compose runs), `HopSamplerTest`.
- **Read.** `infrastructure/observability.md`, `architecture/context/exchange-simulator.md` §8, NFR-007.

## Approach

1. **Library and endpoint.** Remove the three dependencies, and `prometheus` from the exposure lists of
   the five services (and `application-query.yml`). `/actuator/metrics` stays, with the same role rule.
   With OTLP export off, Spring Boot falls back to its in-memory registry, so `/actuator/metrics` works
   on a host-native run.
2. **Classpath rule.** Each of the five services gets a `verifyNoPrometheus` Gradle task, wired into
   `check`, written like `verifyNoSpringKafka`: it fails when group `io.prometheus` or module
   `micrometer-registry-prometheus` is on `runtimeClasspath`.
3. **Load suite: two sources.**
   - `ActuatorMetrics` (new, `load/`) reads one meter from `/actuator/metrics/{name}?tag=k:v` and
     returns `COUNT` or `VALUE`. It serves every counter and gauge: `oms.commands.consumed`,
     `oms.outbox.publish` (`COUNT`, optionally `topic`), `oms.outbox.pending`, `oms.outbox.oldest.age`,
     and the simulator's `simulator.orders.received`, `simulator.acks`, `simulator.executions`. The
     values are live, so 500 ms sampling keeps its meaning. A 404 is 0 in the "before" reading, because
     a counter may not be registered yet, and an error in the "after" reading.
   - `MimirHistograms` (new, `load/`) reads the cumulative buckets of the four SLA timers with the
     instant query `sum by (le) (<timer>_bucket{service_name="oms-core"})` against `OMS_LOAD_MIMIR_URL`
     (default `http://localhost:9009/prometheus`). Buckets are in milliseconds.
   - Mimir lags by up to one 15 s push. Before and after the run the suite waits, at most 60 s, until
     each timer's `+Inf` bucket equals that timer's `COUNT` from `/actuator/metrics`. If it does not,
     the suite fails with both numbers instead of reporting partial percentiles.
   - `PrometheusSnapshot` becomes `HistogramSnapshot`: the bucket delta, count and quantile code stays
     as it is, the text parser goes. The two "source" texts in the report name the new sources.
   - At the start, before any order is sent, the suite queries Mimir once. A failure stops the run with
     a message naming `OMS_LOAD_MIMIR_URL` and its value.
4. **Alert rules on Mimir.** `AlertRuleEvaluationTest` keeps the rule conversion and `rule-tests.yml`,
   and replaces promtool with `RuleCaseEvaluator` (new, test code):
   - one `grafana/mimir` container at the tag in `docker-compose.yml`, with `mimir-config.yml` copied in
     and `multitenancy_enabled: true`, so each case has its own tenant;
   - each case's series are pushed as OTLP JSON gauges to `/otlp/v1/metrics`, with timestamps from
     45 minutes ago, so a 22-minute case needs no waiting;
   - each assertion runs the rule's expression as a range query at the 30 s evaluation interval; the rule
     fires at `eval_time` when the expression has returned that series at every step for at least `for`;
   - the firing label sets are compared with `exp_alerts`.
5. **Scripts and tests.** `auth-smoke-test.ps1` reads `oms.api.authentication.failures` from
   `/actuator/metrics`. The listed tests assert on `/actuator/metrics/{name}`.
6. **Text.** Comments, CLAUDE.md, `oms-core/README.md` and the knowledge-base pages below.

## Contract Changes

None — actuator endpoints are not part of the OpenAPI contracts, and no message changes.

## Data & Persistence

None — no table, entity or migration is touched.

## Events & Messaging

None — no event, topic or consumer changes.

## Domain, State & Orchestration

None — no state, task or validation changes. `/actuator/prometheus` answers 404 to an operator; other
callers get 401 or 403 as on every actuator path that is not open.

## Alternatives & Decisions

- **Decision: evaluate the alert rules on Mimir** — tried on 2026-12-26 with a script against
  `grafana/mimir:3.2.7`: all 72 assertions agree with the expected results in `rule-tests.yml`, for all
  21 rules, in about 3 s after an 18 s start. With the comparison inverted 50 assertions fail, and with
  `for` multiplied by four 11 fail. Rejected: dropping the tests (thresholds would be unproven);
  keeping promtool (the image is what the goal removes); Mimir's own ruler (it evaluates in real time,
  so the cases would take over 20 minutes).
- **Decision: the load suite reads counters and gauges from `/actuator/metrics` and only histograms
  from Mimir** — this narrows the proposal's "takes its figures from Mimir". Rejected: everything from
  Mimir, because one value every 15 s cannot replace 500 ms outbox samples. Rejected: everything from
  `/actuator/metrics`, because it has no histogram buckets, so no percentiles.
- **Decision: names that stay** — Alloy's `prometheus.*` components, Grafana's datasource type and
  `/api/prometheus` paths, Mimir's `/prometheus` prefix, and `$ObsoleteServices` in
  `lgtm-smoke-test.ps1`, as scoped in the proposal.
- **Build change:** three dependencies removed, none added.
- **Changed during implementation: missing figures no longer cost the load report.** After the code review,
  because oms-core registers these meters on first use: a run whose creates are all refused would have lost
  the reasons that SPEC-0101 records. A meter that is missing after the run, or a histogram that does not
  match oms-core's count in time, is now an invalid reason in the report, and the test fails after writing it.
- **Changed during implementation: the histograms are read from one instance.** The suite finds the oms-core
  under test in Mimir by `process_start_time` and filters on its `instance` label. An instance that has gone
  or a second one no longer disturbs the counts, and an oms-core that exports nothing stops the run before
  the first order. Before the run the wait is 6 minutes, longer than Mimir returns an ended series.

## Risks & Mitigations

- **The pending period is our own code, not Prometheus's.** The 53 cases include pending, reset and
  missing-sample cases. The evaluator gets unit tests of its own, including one that must fail.
- **Percentiles change unit from seconds to milliseconds.** The report already prints milliseconds; the
  conversion is removed and `HistogramSnapshotTest` fixes the unit.
- **A renamed meter would read as zero.** A 404 after the run is an error, not 0.
- **Load figures cannot be compared on this laptop.** AC-6 is proven with recorded responses; a
  measured run is left to SPEC-0144, which waits for another machine.
- **Someone reads the endpoint by hand.** CLAUDE.md and `observability.md` name the replacements.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | OperatorAccessIntegrationTest#prometheusEndpointIsGone (oms-core, default and `query`) | 404 with an ops token |
| AC-1 | integration | SimulatorMetricsIntegrationTest#prometheusEndpointIsGone, PriceServiceApiTest#prometheusEndpointIsGone | 404 |
| AC-1 | integration | ActuatorEndpointsTest#prometheusEndpointIsGone (new in oms-streaming-service and oms-ui) | 404, and `/actuator/metrics` 200 |
| AC-2 | build | `verifyNoPrometheus`, part of `./gradlew check` in the five services | no such artifact on `runtimeClasspath` |
| AC-3 | integration | OperatorAccessIntegrationTest#metricsAndRebuildNeedOps | 401 without a token, 403 for a client, 200 for ops |
| AC-4 | integration | OtlpExportIntegrationTest#orderMetricsReachTheEndpoint (oms-core) | `oms.order.events` and `oms.order.time_to_ack` arrive at the mock receiver |
| AC-5 | integration | AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed | all cases hold and every provisioned rule has a firing case |
| AC-5 | unit | RuleCaseEvaluatorTest | pending, reset, missing samples, wrong labels, a case that must fail |
| AC-6 | unit | ActuatorMetricsTest, MimirHistogramsTest, HistogramSnapshotTest, LoadReportWriterTest | recorded responses give the counts, p50/p95/p99, hop counts and gauge of the same run read the old way |
| AC-7 | unit | MimirHistogramsTest#unreachableMimirStopsTheRunNamingTheUrl | message names the URL; the check comes before the first order |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract changes |
| P-02 | Specification before code, generated models only | n/a | no API or message change |
| P-03 | Never edit generated code | n/a | generated code is not touched |
| P-04 | Contracts evolve compatibly | n/a | no Avro or OpenAPI change; the removed actuator endpoint is marked BREAKING in the proposal |
| P-05 | Every state change is recorded in the event log | n/a | no order state change |
| P-06 | Kafka only through the transactional outbox | n/a | no publishing change |
| P-07 | Schema changes through new Liquibase changesets | n/a | no schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | no write path change |
| P-09 | Commands and queries stay separate | n/a | no command or query code change |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no transitions |
| P-11 | Layering and conventions | comply | new classes are test helpers in the existing `load` and `integration` packages; the Gradle rule copies `verifyNoSpringKafka` |
| P-12 | Jackson 3 only | comply | the new helpers parse JSON with `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | n/a | no API error changes; actuator refusals keep the existing handlers |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | every AC has a test or a build rule, written before the removal; see Test Strategy |
| P-15 | Observability | comply | metrics keep going over OTLP under the same names (AC-4); alert rules stay tested (AC-5) |
| P-16 | Security | comply | `/actuator/metrics` keeps the `oms-ops` rule (AC-3); no secret is added |
| P-17 | Simplicity and dependencies | comply | three dependencies and one image removed, nothing added |
| P-18 | Modules build standalone | comply | `./gradlew check` runs in each of the five services on its own |
| P-19 | Documentation follows behaviour | comply | pages listed below; `openwiki/` is not edited |

## Knowledge Base Updates

- `infrastructure/observability.md`: endpoint paragraphs, load suite source, cockpit tiles, how the alert rules are tested.
- `infrastructure/local-docker-stack.md`: the operator actuator endpoints.
- `architecture/context/exchange-simulator.md` §8: counters, load suite steps, `OMS_LOAD_MIMIR_URL`.
- `architecture/patterns/logging-and-tracing.md`, `capabilities/actors/operations-user.md`, NFR-007: endpoint mentions.
- `capabilities/order-sla-monitoring.md`, `architecture/concepts/event-streaming.md`, `domain/concepts/execution-reporting.md`, `domain/concepts/post-trade-analytics.md`, `framework/exception-handling.md`, `delivery/skill-profiles.md`, `delivery/software-architecture-methodology.md`: name Mimir, or PromQL for queries.
- `tools/developer-cockpit.md`: the Monitoring tiles read Mimir; the parser reference goes (DC-0020).
- `log.md`: one entry.
