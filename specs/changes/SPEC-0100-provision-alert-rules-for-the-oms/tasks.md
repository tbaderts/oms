# Tasks — SPEC-0100: Provision alert rules for the OMS

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order.

## Tasks

- [ ] **T-1** Check the assumptions about earlier tickets before starting (AC-2, AC-7)
  - files: none (read only)
  - verify: recorded under Notes: (a) where SPEC-0107 put `DeadLetterMetrics` (package, and that `DEAD_LETTERS` / `DEAD_LETTERS_FAILED` and their tags are unchanged); (b) whether SPEC-0099 is done (redrive endpoints and oms-ui Redrive buttons exist) or not; (c) that `oms_outbox_stuck`, `oms_outbox_oldest_age`, `oms_leadership_held`, `oms_query_replication_lag`, `oms_order_time_to_ack`, `oms_order_oms_processing_time` are still registered under those names (grep for the meter names in oms-core); (d) that the `oms-overview` / `oms-pipeline` dashboards still have panels 6, 8, 9, 12 and `y: 47` is free next to Retention
- [ ] **T-2** Add the shared test helper `KnownMeters` and switch `GrafanaDashboardsTest` to it (AC-2)
  - files: oms-core/src/test/java/org/example/oms/testsupport/KnownMeters.java, oms-core/src/test/java/org/example/oms/integration/GrafanaDashboardsTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` passes (unchanged dashboards, behaviour preserved)
- [ ] **T-3** Write `AlertRulesProvisioningTest` (all four methods) and the fixture `unknown-metric-rules.yml`, see it fail because the alerting files do not exist (AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-core/src/test/resources/alerting/unknown-metric-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` fails only because `oms-core/grafana/provisioning/alerting/*.yml` are missing (red)
- [ ] **T-4** Add the contact point and the notification policy files (AC-2)
  - files: oms-core/grafana/provisioning/alerting/oms-contact-points.yml, oms-core/grafana/provisioning/alerting/oms-policies.yml
  - verify: both files parse with SnakeYAML and match the design §2 (receiver uid `oms-webhook`, `url: ${OMS_ALERT_WEBHOOK_URL}`, route `grafana_folder = OMS` → `oms-webhook`); `AlertRulesProvisioningTest` still red only on the rules file
- [ ] **T-5** Add `oms-rules.yml` with the eight rules from the design's rule table (group `oms`, folder OMS, `interval: 30s`, threshold only in `C`, `deleteRules: []`, runbook URLs to `https://github.com/tbaderts/oms/blob/main/oms-knowledge-base/infrastructure/observability.md#<uid>`, `__dashboardUid__`/`__panelId__` per table, SLA limits marked provisional) (AC-1, AC-2)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes (green)
- [ ] **T-6** Write `AlertRuleEvaluationTest` (generates a Prometheus rules file from `oms-rules.yml`, runs `promtool test rules` in a `prom/prometheus:v3.5.0` container, `@Tag("integration")`) and the fixture `rule-tests.yml` with every case of the design's AC-5 row (outbox stuck, backlog age, replication lag, leadership 1+0 / 0+0 / 1+1 / failover, metrics absent, SLA above / below / no orders, first-ever dead letter / flat counter); make it green, fixing rule expressions in `oms-rules.yml` if promtool shows a defect (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertRuleEvaluationTest.java, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/grafana/provisioning/alerting/oms-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest'` passes, and temporarily raising one threshold in a scratch copy makes the case fail (record under Notes)
- [ ] **T-7** Write `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms` (Grafana container at the compose tag read from `docker-compose.yml`, `@Tag("integration")`, `OMS_ALERT_WEBHOOK_URL=http://example.invalid/`) and make it green (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertingProvisioningContainerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes: eight uids, folder OMS, provenance `file`, severity/summary/description/runbook_url/`__dashboardUid__` present, contact point URL resolved from the environment
- [ ] **T-8** Add `AlertingProvisioningContainerTest#rulesFollowTheFilesAfterARestart` (modified rules file with one rule removed and listed in `deleteRules`, one title changed; restart; removed uid 404) and `#editingAProvisionedRuleIsRefused` (ruler-API update answered 4xx, rule unchanged) (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertingProvisioningContainerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes (all three methods)
- [ ] **T-9** Wire compose: `OMS_ALERT_WEBHOOK_URL=${OMS_ALERT_WEBHOOK_URL:-http://alert-sink:8080/}` on `grafana`, new service `alert-sink` (`mendhak/http-https-echo` pinned to a numbered tag, `HTTP_PORT=8080`, `app-net`, no published port), comment above `grafana` names the SPEC-0100 alerting provisioning (AC-1, AC-4)
  - files: docker-compose.yml
  - verify: `docker compose config --quiet` exits 0, and `docker compose config` shows `alert-sink` with no `ports` and the resolved `OMS_ALERT_WEBHOOK_URL` on `grafana`
- [ ] **T-10** Add `oms-overview` panels 16 "Query replication lag" (unit ms, threshold 30000) and 17 "Dead letters by service (5 min)" (two targets) at `y: 47`; add panel 17 to `$MayBeEmpty` in `dashboard-panel-check.ps1` (AC-1, AC-2)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-core/scripts/dashboard-panel-check.ps1
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes (both new panels' metrics accepted via `KnownMeters`; `__panelId__` 16/17 in the rules exist in the dashboard)
- [ ] **T-11** Add `Check-Alerting` to `lgtm-smoke-test.ps1` (results `S100-AC-1`, `S100-AC-3`, `S100-AC-4`, run after `Check-PipelineTelemetry`, AC-3 before AC-4, AC-3 waits up to 6 min, AC-4 pipes one non-Avro line into `commands` via `docker exec broker kafka-console-producer` and waits up to 180 s for `oms-dead-letters` firing with `service_name="oms-core"`, `severity="warning"` and a POST naming `OMS dead letters` in `docker logs alert-sink`); add `alert-sink` to `Wait-StackHealthy`; header lists SPEC-0100 (AC-1, AC-3, AC-4)
  - files: oms-core/scripts/lgtm-smoke-test.ps1
  - verify: with the stack rebuilt (`docker compose up -d --build`), `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` exits 0 with `S100-AC-1`, `S100-AC-3` and `S100-AC-4` PASS; and `powershell -File oms-core/scripts/dashboard-panel-check.ps1` exits 0
- [ ] **T-12** Update `infrastructure/observability.md`: new `## Alerts` section (files, `deleteRules` convention, contact point, `OMS_ALERT_WEBHOOK_URL`, `alert-sink`, policy-tree replacement note, rule table) and one runbook subsection per rule headed by its uid; outbox and dead-letter runbooks describe the SPEC-0099 redrive with an `oms-ops` token if T-1 found 0099 done, otherwise the read-only admin endpoints; NaN replication-lag note; Sources and dashboard list updated (AC-7)
  - files: oms-knowledge-base/infrastructure/observability.md
  - verify: the page has a `### <uid>` heading for each of the eight uids in `oms-rules.yml` (grep), matching every `runbook_url` anchor
- [ ] **T-13** Update the SLA capability, NFR-006, NFR-007 (if it lists observability capabilities), TD-10 (narrowed to the `leg` half) and `local-docker-stack.md` (`alert-sink`, `OMS_ALERT_WEBHOOK_URL`) (AC-7)
  - files: oms-knowledge-base/capabilities/order-sla-monitoring.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-007-observability.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/infrastructure/local-docker-stack.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` passes, and `grep -rni "no alert" oms-knowledge-base/capabilities oms-knowledge-base/infrastructure/observability.md` finds no remaining "no alerts" claim; the SLA page and NFR-006 name the provisional thresholds (1 s, 250 ms, 5 min)
- [ ] **T-14** Add one bullet to the `CLAUDE.md` Monitoring section for the OMS alert rules, `alert-sink` and `OMS_ALERT_WEBHOOK_URL` (AC-7)
  - files: CLAUDE.md
  - verify: `grep -n "OMS_ALERT_WEBHOOK_URL" CLAUDE.md` finds the bullet in the Monitoring section
- [ ] **T-15** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0100` exits 0

## Notes

- Order follows the design: no contracts or migration; tests before each provisioning file
  (P-14), then compose wiring, dashboards (observability), the live smoke check, docs, verify.
- The batch plan brief fixes two points this plan honours: the local webhook target is a new
  `alert-sink` container in compose (T-9), and runbook links point to GitHub `main` (T-5).
- SPEC-0099 is not planned yet (its P-06 exception awaits approval), although the implementation
  order puts it before this ticket. T-1 checks its state and T-12 takes the design's fallback
  (runbooks point at the read-only admin endpoints) if it is not done.
- T-11 needs the full compose stack running and rebuilt with this ticket's files (Docker on the
  host); it is a live check, not a unit test. No task needs a commit.
