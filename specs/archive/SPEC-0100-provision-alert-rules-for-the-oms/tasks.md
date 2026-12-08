# Tasks — SPEC-0100: Provision alert rules for the OMS

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order.

## Tasks

- [x] **T-1** Check the assumptions about earlier tickets before starting (AC-2, AC-7)
  - files: none (read only)
  - verify: recorded under Notes: (a) where SPEC-0107 put `DeadLetterMetrics` (package, and that `DEAD_LETTERS` / `DEAD_LETTERS_FAILED` and their tags are unchanged); (b) whether SPEC-0099 is done (redrive endpoints and oms-ui Redrive buttons exist) or not; (c) that `oms_outbox_stuck`, `oms_outbox_oldest_age`, `oms_leadership_held`, `oms_query_replication_lag`, `oms_order_time_to_ack`, `oms_order_oms_processing_time` are still registered under those names (grep for the meter names in oms-core); (d) that the `oms-overview` / `oms-pipeline` dashboards still have panels 6, 8, 9, 12 and `y: 47` is free next to Retention
- [x] **T-2** Add the shared test helper `KnownMeters` and switch `GrafanaDashboardsTest` to it (AC-2)
  - files: oms-core/src/test/java/org/example/oms/testsupport/KnownMeters.java, oms-core/src/test/java/org/example/oms/integration/GrafanaDashboardsTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` passes (unchanged dashboards, behaviour preserved)
- [x] **T-3** Write `AlertRulesProvisioningTest` (all four methods) and the fixture `unknown-metric-rules.yml`, see it fail because the alerting files do not exist (AC-2)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-core/src/test/resources/alerting/unknown-metric-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` fails only because `oms-core/grafana/provisioning/alerting/*.yml` are missing (red)
- [x] **T-4** Add the contact point and the notification policy files (AC-2)
  - files: oms-core/grafana/provisioning/alerting/oms-contact-points.yml, oms-core/grafana/provisioning/alerting/oms-policies.yml
  - verify: both files parse with SnakeYAML and match the design §2 (receiver uid `oms-webhook`, `url: ${OMS_ALERT_WEBHOOK_URL}`, route `grafana_folder = OMS` → `oms-webhook`); `AlertRulesProvisioningTest` still red only on the rules file
- [x] **T-5** Add `oms-rules.yml` with the eight rules from the design's rule table, plus the three SPEC-0103/0104 rules of design Alternatives & Decisions ("Changed during implementation") (group `oms`, folder OMS, `interval: 30s`, threshold only in `C`, `deleteRules: []`, runbook URLs to `https://github.com/tbaderts/oms/blob/main/oms-knowledge-base/infrastructure/observability.md#<uid>`, `__dashboardUid__`/`__panelId__` per table, SLA limits marked provisional) (AC-1, AC-2)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes (green)
- [x] **T-6** Write `AlertRuleEvaluationTest` (generates a Prometheus rules file from `oms-rules.yml`, runs `promtool test rules` in a `prom/prometheus:v3.5.0` container, `@Tag("integration")`) and the fixture `rule-tests.yml` with every case of the design's AC-5 row (outbox stuck, backlog age, replication lag, leadership 1+0 / 0+0 / 1+1 / failover, metrics absent, SLA above / below / no orders, first-ever dead letter / flat counter, and for the three added rules: calendar coverage 200 → none / 20 → firing, first unknown venue → firing / flat → none, `no_limits` refusal → firing / `order_qty` refusal → none); make it green, fixing rule expressions in `oms-rules.yml` if promtool shows a defect (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertRuleEvaluationTest.java, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/grafana/provisioning/alerting/oms-rules.yml
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest'` passes, and temporarily raising one threshold in a scratch copy makes the case fail (record under Notes)
- [x] **T-7** Write `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms` (Grafana container at the compose tag read from `docker-compose.yml`, `@Tag("integration")`, `OMS_ALERT_WEBHOOK_URL=http://example.invalid/`) and make it green (AC-1)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertingProvisioningContainerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes: the eleven uids, folder OMS, provenance `file`, severity/summary/description/runbook_url/`__dashboardUid__` present, contact point URL resolved from the environment
- [x] **T-8** Add `AlertingProvisioningContainerTest#rulesFollowTheFilesAfterARestart` (modified rules file with one rule removed and listed in `deleteRules`, one title changed; restart; removed uid 404) and `#editingAProvisionedRuleIsRefused` (ruler-API update answered 4xx, rule unchanged) (AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/AlertingProvisioningContainerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes (all three methods)
- [x] **T-9** Wire compose: `OMS_ALERT_WEBHOOK_URL=${OMS_ALERT_WEBHOOK_URL:-http://alert-sink:8080/}` on `grafana`, new service `alert-sink` (`mendhak/http-https-echo` pinned to a numbered tag, `HTTP_PORT=8080`, `app-net`, no published port), comment above `grafana` names the SPEC-0100 alerting provisioning (AC-1, AC-4)
  - files: docker-compose.yml
  - verify: `docker compose config --quiet` exits 0, and `docker compose config` shows `alert-sink` with no `ports` and the resolved `OMS_ALERT_WEBHOOK_URL` on `grafana`
- [x] **T-10** Add `oms-overview` panels 16 "Query replication lag" (unit ms, threshold 30000) and 17 "Dead letters by service (5 min)" (two targets) at `y: 47`, and 18 "Trading calendar coverage (days)" and 19 "Unknown venues and pre-trade data refusals (15 min)" at `y: 54`; add panels 17 and 19 to `$MayBeEmpty` in `dashboard-panel-check.ps1` (AC-1, AC-2)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-core/scripts/dashboard-panel-check.ps1
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes (both new panels' metrics accepted via `KnownMeters`; `__panelId__` 16–19 in the rules exist in the dashboard)
- [x] **T-11** Add `Check-Alerting` to `lgtm-smoke-test.ps1` (results `S100-AC-1`, `S100-AC-3`, `S100-AC-4`, run after `Check-PipelineTelemetry`, AC-3 before AC-4, AC-3 waits up to 6 min, AC-4 pipes one non-Avro line into `commands` via `docker exec broker kafka-console-producer` and waits up to 180 s for `oms-dead-letters` firing with `service_name="oms-core"`, `severity="warning"` and a POST naming `OMS dead letters` in `docker logs alert-sink`); add `alert-sink` to `Wait-StackHealthy`; header lists SPEC-0100 (AC-1, AC-3, AC-4)
  - files: oms-core/scripts/lgtm-smoke-test.ps1
  - verify: with the stack rebuilt (`docker compose up -d --build`), `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` exits 0 with `S100-AC-1`, `S100-AC-3` and `S100-AC-4` PASS; and `powershell -File oms-core/scripts/dashboard-panel-check.ps1` exits 0
- [x] **T-12** Update `infrastructure/observability.md`: new `## Alerts` section (files, `deleteRules` convention, contact point, `OMS_ALERT_WEBHOOK_URL`, `alert-sink`, policy-tree replacement note, rule table) and one runbook subsection per rule headed by its uid; outbox and dead-letter runbooks describe the SPEC-0099 redrive with an `oms-ops` token if T-1 found 0099 done, otherwise the read-only admin endpoints; NaN replication-lag note; Sources and dashboard list updated (AC-7)
  - files: oms-knowledge-base/infrastructure/observability.md
  - verify: the page has a `### <uid>` heading for each of the eleven uids in `oms-rules.yml` (grep), matching every `runbook_url` anchor
- [x] **T-13** Update the SLA capability, NFR-006, NFR-007 (if it lists observability capabilities), TD-10 (narrowed to the `leg` half) and `local-docker-stack.md` (`alert-sink`, `OMS_ALERT_WEBHOOK_URL`) (AC-7)
  - files: oms-knowledge-base/capabilities/order-sla-monitoring.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-007-observability.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/infrastructure/local-docker-stack.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` passes, and `grep -rni "no alert" oms-knowledge-base/capabilities oms-knowledge-base/infrastructure/observability.md` finds no remaining "no alerts" claim; the SLA page and NFR-006 name the provisional thresholds (1 s, 250 ms, 5 min)
- [x] **T-14** Add one bullet to the `CLAUDE.md` Monitoring section for the OMS alert rules, `alert-sink` and `OMS_ALERT_WEBHOOK_URL` (AC-7)
  - files: CLAUDE.md
  - verify: `grep -n "OMS_ALERT_WEBHOOK_URL" CLAUDE.md` finds the bullet in the Monitoring section
- [x] **T-15** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0100` exits 0

## Notes

- 2026-12-06: three rules added for the SPEC-0103/0104 metrics (design, Alternatives & Decisions, "Changed during implementation"); T-5, T-6, T-7, T-10 and T-12 widened accordingly. AC-1's eight rules are unchanged.
- During T-3/T-5: `AlertRulesProvisioningTest` got a fifth method, `everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel` (severity, summary, description, runbook URL to GitHub main with the uid anchor, and `__dashboardUid__`/`__panelId__` naming an existing panel). That made T-5 depend on the T-10 dashboard panels, so the panel JSON of T-10 was written before T-5 ran green. `KnownMeters` also registers the SPEC-0104 coverage gauge and unknown-venue counter through the test helper `org.example.oms.service.calendar.TradingCalendarTestMeters` (their registration methods are package-private). Annotation templates keep `{{ $values.A }}` / `{{ $labels.x }}` as written: `AlertingProvisioningContainerTest` showed Grafana 13.3 does not expand them (an escaped `$$values` stayed literal), while `${OMS_ALERT_WEBHOOK_URL}` in the contact point is expanded.
- T-6 (2026-12-06): `AlertRuleEvaluationTest` green on the first run, no rule needed a fix. Mutation check: raising `oms-outbox-backlog-age` from `gt 60` to `gt 120` in the rules file made promtool fail "backlog age of 90 s for 3 min fires" (exp 1 alert, got none); restored. That check showed `integrationTest` stayed UP-TO-DATE after an edit under `oms-core/grafana/`, which no task declared as an input, so `oms-core/build.gradle` now declares `inputs.dir('grafana')` on `integrationTest` (one line; no new dependency or task). Alert names in promtool are the uids with `-` as `_`.
- T-7/T-8 (2026-12-06): the ruler API answers its group GET with 202; the test accepts any 2xx. The UI-style ruler POST of an edited provisioned rule is refused with 4xx and the title is unchanged.
- T-11 (2026-12-06): stack updated with `docker compose up -d grafana alert-sink` (no image of ours changed). Two fixes found by the first runs: PS 5.1 returns a JSON array from `Invoke-RestMethod` as one object (unrolled through the pipeline now), and `Check-Dashboards` (S38-AC-5) required data from every oms-overview Mimir target, which the lazily registered `kafka_dead_letters*` and `oms_trading_calendar_unknown_venue` cannot give on a healthy stack, so it skips those targets (they are on the panel check's may-be-empty list). Final run: ALL CHECKS PASS, exit 0, including dashboard-panel-check.ps1 (`evidence/lgtm-smoke-test.log`).
- T-1 findings (2026-12-06): (a) SPEC-0107 put `DeadLetterMetrics` in `oms-kafka-errors`, package `org.example.kafka.errors`; `DEAD_LETTERS = "kafka.dead.letters"`, `DEAD_LETTERS_FAILED = "kafka.dead.letters.failed"`, tags unchanged; Mimir has no `kafka_dead_letters*` series yet (lazy). (b) SPEC-0099 is done: `RedriveController` (`POST /api/command/admin/outbox/messages/{id}/redrive`, `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive`), oms-ui `RedriveAction` in the Outbox and Dead letters views, KB `domain/interfaces/command-api.md` "Redrive (operator actions)". (c) `oms.outbox.stuck`, `oms.outbox.oldest.age` (`OutboxRelay`), `oms.leadership.held` (`LeadershipMetrics`), `oms.query.replication.lag` (`ReplicationLagMetrics`), `oms.order.time_to_ack`, `oms.order.oms_processing_time` (`OrderSlaRecorder`) unchanged and present in Mimir. New since the design: `oms_pretrade_limit_refusals{limit}` (0103; no `_total` in Mimir), `oms_trading_calendar_coverage_days{venue}` (0104), `oms_trading_calendar_unknown_venue{venue}` (0104, lazy). oms-query also exports `oms_leadership_held` (always 0), so the `service_name="oms-core"` filter is required. (d) `oms-overview` panels 6, 8, 9, 12 exist; Retention (15) is at `y: 47, x: 0, w: 12`, the right half is free.

- Order follows the design: no contracts or migration; tests before each provisioning file
  (P-14), then compose wiring, dashboards (observability), the live smoke check, docs, verify.
- The batch plan brief fixes two points this plan honours: the local webhook target is a new
  `alert-sink` container in compose (T-9), and runbook links point to GitHub `main` (T-5).
- SPEC-0099 is not planned yet (its P-06 exception awaits approval), although the implementation
  order puts it before this ticket. T-1 checks its state and T-12 takes the design's fallback
  (runbooks point at the read-only admin endpoints) if it is not done.
- T-11 needs the full compose stack running and rebuilt with this ticket's files (Docker on the
  host); it is a live check, not a unit test. No task needs a commit.
