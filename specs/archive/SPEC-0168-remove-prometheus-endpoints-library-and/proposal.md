# Proposal — SPEC-0168: Remove Prometheus endpoints, library and test image

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Metrics are pushed over OTLP to Alloy and stored in Mimir (SPEC-0032, SPEC-0033). No Prometheus
server runs and nothing in the stack scrapes `/actuator/prometheus`, but three services still carry
`micrometer-registry-prometheus`, five list the endpoint, and the integration tests pull a 440 MB
`prom/prometheus` image. The requester wants these leftovers gone. The remaining readers of the
endpoint are the load suite, `auth-smoke-test.ps1` and several integration tests, so they have to
move first. If nothing is done, two metric paths stay in place, with different metric names
(`oms_order_events_total` on the endpoint, `oms_order_events` in Mimir).

## What Changes

- **BREAKING** `/actuator/prometheus` disappears from every service. It breaks the load suite and
  `oms-core/scripts/auth-smoke-test.ps1`, both changed here, and anyone reading it by hand.
- The Prometheus registry library is removed from oms-core, oms-exchange-simulator and
  oms-price-service.
- The load suite takes its figures from Mimir, so a load run needs the observability stack.
- The alert rule tests run without the `prom/prometheus` image and cover the same rules.
- `cockpit.yaml` reads its tiles from Mimir (already edited in the working tree).
- Documentation describes Mimir and `/actuator/metrics` in place of the Prometheus endpoint.

## Scope

### In scope

- Build files, actuator exposure, tests, load suite, scripts, `cockpit.yaml`, CLAUDE.md, READMEs and
  current knowledge-base pages.

### Out of scope

- Names that other products define and that carry the metrics in use today: Alloy's `prometheus.*`
  components, Grafana's datasource type `prometheus`, Grafana's `/api/prometheus/…` paths, and
  Mimir's `/prometheus` URL prefix. Removing them would stop metrics, dashboards and alerts.
- `lgtm-smoke-test.ps1`'s check that no `prometheus` service exists.
- History: `specs/archive`, assessment reports, and the generated `openwiki/`.
- The cockpit's own code: ticket DC-0020 in developer-cockpit.

## Acceptance Criteria

- **AC-1** — Given each of oms-core (default and `query` profile), oms-streaming-service, oms-exchange-simulator, oms-price-service and oms-ui, when `/actuator/prometheus` is requested with sufficient rights, then the answer is 404.
- **AC-2** — Given the runtime classpath of every service, when its dependencies are resolved, then no `micrometer-registry-prometheus` or `io.prometheus` artifact is on it.
- **AC-3** — Given an operator token, when `/actuator/metrics` is requested on oms-core, then the answer is 200, and without the `oms-ops` role it is refused as today.
- **AC-4** — Given OTLP export is enabled, when an order is created, then the same `oms_*` metric names as before this change reach the OTLP endpoint.
- **AC-5** — Given the synthetic series of `rule-tests.yml`, when the alert rule tests run, then every OMS alert rule is shown to fire past its threshold and pending period and to stay quiet otherwise, and no `prom/prometheus` image is used.
- **AC-6** — Given Mimir holds the metrics of a load run, when the load suite reports, then it gives the same figures (SLA counts and p50/p95/p99, hop counts, outbox gauge) as before.
- **AC-7** — Given Mimir is unreachable, when the load suite starts, then it stops with a message naming the Mimir URL and reports no figures.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | load suite, auth smoke test, cockpit Monitoring tab |
| Knowledge base | infrastructure/observability.md, infrastructure/local-docker-stack.md, NFR-007, exchange-simulator.md, tools/developer-cockpit.md |

## Open Questions

- [resolved] Drop the alert rule tests together with the image? → assumption: no; keep the coverage and evaluate the rules against the Mimir image the stack already uses. The design confirms this is feasible.
- [resolved] May the load suite depend on the observability stack? → assumption: yes; Mimir is the only place left with the latency histograms.
