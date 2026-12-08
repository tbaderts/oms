# Verification — SPEC-0100: Provision alert rules for the OMS

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Test results: `oms-core/build/test-results/integrationTest/TEST-org.example.oms.integration.<class>.xml`
from the final `spec verify` run (`evidence/oms-core-1.log`). Live checks: `evidence/lgtm-smoke-test.log`
(`powershell -File oms-core/scripts/lgtm-smoke-test.ps1` on the compose stack rebuilt with this
ticket's files, ALL CHECKS PASS, exit 0).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Provisioned, non-editable rules in folder OMS for the eight conditions, each with severity, summary, description, runbook_url and dashboard link | Live: smoke `S100-AC-1` (rule uids = the file's 11 uids, one folder OMS shared with the dashboards, every rule `provenance: file`, severity, summary, description, runbook_url, `__dashboardUid__`, `__panelId__`). Container: `AlertingProvisioningContainerTest#rulesAreProvisionedReadOnlyInFolderOms` (Grafana at the compose tag 13.3.0; also contact point URL resolved from `OMS_ALERT_WEBHOOK_URL`, policy routes to `oms-webhook`) | PASS |
| AC-2 | Every queried metric is registered (by oms-core or the named service), datasource `oms-mimir`, routed to the contact point; an unknown metric fails | `AlertRulesProvisioningTest#everyRuleQueriesAKnownMetric`, `#everyRuleUsesMimirAndIsRoutedToTheContactPoint`, `#anUnknownMetricFailsTheCheck` (fixture with a selector and a bare unknown name, both reported), `#noRuleIsBothProvisionedAndDeleted`, `#everyRuleCarriesItsAnnotationsAndLinksAnExistingPanel` (5/5) | PASS |
| AC-3 | With no fault, every rule's query evaluates without error and every rule is Normal | Live: smoke `S100-AC-3` (each rule's query A through `/api/ds/query` on `oms-mimir` without error; every OMS rule `inactive` with health `ok`, or `nodata` only where `noDataState: OK`) | PASS |
| AC-4 | An undecodable command fires the dead-letter rule within 3 min with `service_name="oms-core"`, `severity="warning"`, and the webhook target receives it | Live: smoke `S100-AC-4` (one non-Avro record on `commands`; rule `OMS dead letters` `firing` with an alert labelled `service_name=oms-core`, `severity=warning` within the 180 s wait; `docker logs alert-sink` has a `[FIRING:1] OMS dead letters` POST) | PASS |
| AC-5 | Each rule fires when its series crosses the threshold for the pending period, and stays Normal otherwise | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed`: the Grafana rules converted mechanically to Prometheus rules and run by `promtool test rules` over `src/test/resources/alerting/rule-tests.yml` (outbox stuck 0 / parked, backlog 30 s / 90 s, lag 10 s / 45 s, `OUTBOX_RELAY` 1+0 / 0+0 / 1+1 / failover, oms-core present / absent 4 min, SLA ≈2.5 s and ≈500 ms / ≈100 ms / no orders, first-ever and later dead letter / flat counter, plus the three added rules). Mutation check: raising the backlog threshold to 120 made the case fail (tasks.md Notes) | PASS |
| AC-6 | After a file change and restart, Grafana matches the files (removed rule removed); UI edits refused | `AlertingProvisioningContainerTest#rulesFollowTheFilesAfterARestart` (rule removed and listed in `deleteRules`, one renamed; after a container restart the list equals the file, new title, removed uid 404), `#editingAProvisionedRuleIsRefused` (UI-style ruler POST answered 4xx, title unchanged). Removal relies on the `deleteRules` convention, which `AlertRulesProvisioningTest` now guards (uids pinned, retired uids must be under `deleteRules`) | PASS |
| AC-7 | okf-check passes; SLA capability, NFR-006, observability page and TD-10 name the rules and thresholds | `node tools/okf-check/okf-check.mjs oms-knowledge-base`: 0 errors (only pre-existing drift warnings). `order-sla-monitoring.md` (## Alerts, 1 s / 250 ms / 5 min provisional), NFR-006 (status and target), `infrastructure/observability.md` (## Alerts, rule table, one runbook per uid), TD-10 narrowed to `leg`, O-1 recorded as resolved; `grep -rni "no alert"` finds nothing | PASS |

## Goal Assessment

Goal: alert on stuck outbox rows, dead letters, replication lag, relay leadership and SLA breaches so
they are noticed without looking at a dashboard; close TD-10 and O-1.

- All five conditions have provisioned rules (plus backlog age, dead-letter publish failures and
  oms-core metrics absent), delivered to a configurable webhook. The live smoke run proves a real
  dead letter fires and reaches the sink.
- Leadership: the first review found the "more than one holder" case could not fire because
  every oms-core instance wrote the same Mimir series. oms-core now sets `service.instance.id`,
  so each instance has its own series (`instance` label, seen live). The promtool cases for 0, 2
  and failover hold for such series.
- TD-10's alerting half and O-1 are closed in the knowledge base; the `leg` half stays open as
  agreed in the proposal.
- Left out on purpose (proposal out of scope): a real paging channel (only the webhook hook-up
  and the local `alert-sink`), agreed SLA targets (limits are provisional and labelled so), the
  `leg` field, alerts for other health panels.
- Scope beyond the proposal, at the orchestrator's direction: three rules for the SPEC-0103/0104
  signals (calendar coverage, unknown venue, pre-trade refusals for missing reference data) and
  their two panels. They are additive, recorded in design.md, and covered by the same tests. The
  requester has not approved them explicitly; they can be dropped by moving their uids to
  `deleteRules`.

No material gap remains.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No OpenAPI or Avro change. |
| P-02 | Specification before code, generated models only | N/A | No API or message model. |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated*` touched. |
| P-04 | Contracts evolve compatibly | N/A | No contract change. |
| P-05 | Every state change is recorded in the event log | N/A | No order state change. |
| P-06 | Kafka only through the transactional outbox | N/A | No production Kafka code; the smoke test's poison record is test tooling via `kafka-console-producer`. |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change. |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling change. |
| P-09 | Commands and queries stay separate | N/A | No API change. |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transitions. |
| P-11 | Layering and conventions | PASS | SPEC-0038 pattern: provisioning under `oms-core/grafana/provisioning`, SnakeYAML parse test next to `GrafanaDashboardsTest`, live checks in `lgtm-smoke-test.ps1`. Test helpers in test sources only (`KnownMeters`, `TradingCalendarTestMeters`); no ArchUnit list changed. |
| P-12 | Jackson 3 only | PASS | New tests use `tools.jackson.databind`. |
| P-13 | Errors and validation follow the framework specs | N/A | No API errors. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Parse and evaluation tests written and seen red before the rules file; `TelemetryConfigurationTest` red before `service.instance.id`. Every AC maps to a test or a smoke check above. |
| P-15 | Observability | PASS | Alerts only on exported metrics; no new metric. `service.instance.id` adds the `instance` label; dashboards over database-wide gauges switched from `sum` to `max` so they do not multiply per instance. |
| P-16 | Security | PASS | Webhook URL from `OMS_ALERT_WEBHOOK_URL`, no secret in files; `alert-sink` publishes no port. |
| P-17 | Simplicity and dependencies | PASS | No Gradle dependency. New `alert-sink` container (`mendhak/http-https-echo:43`, pinned), test-only images `prom/prometheus:v3.5.0` and `grafana/grafana:<compose tag>`, and the `inputs.dir('grafana')` line in build.gradle are recorded in design.md Alternatives & Decisions (the gate's R10 WARNs). |
| P-18 | Modules build standalone | PASS | Tests run in oms-core's `integrationTest`; `AlertingProvisioningContainerTest` reads the Grafana tag from the root `docker-compose.yml` (monorepo file, as the design states). |
| P-19 | Documentation follows behaviour | PASS | observability.md, order-sla-monitoring.md, NFR-006, NFR-007, local-docker-stack.md, technical-debt-register.md and CLAUDE.md updated; okf-check 0 errors. |

## Independent Review

spec-reviewer, first pass (verdict MET on condition of fresh test evidence), findings:
1. [major] Leadership rule blind to two holders (no per-instance series). **Fixed**:
   `service.instance.id` resource attribute in oms-core's `application.yml`
   (`OMS_INSTANCE_ID` → `HOSTNAME` → `COMPUTERNAME`), asserted by `TelemetryConfigurationTest`;
   image rebuilt, `instance` label confirmed in Mimir.
2. [minor] Panels 17/19 used `increase()` and missed first occurrences. **Fixed**: same
   "now minus offset, or 0" form as the rules.
3. [minor] `deleteRules` convention unenforced. **Fixed**: `RULE_UIDS` pinned to the file,
   `RETIRED_UIDS` must appear under `deleteRules`.
4. [minor] Three rules beyond the proposal. **Kept**: added at the orchestrator's direction for the
   SPEC-0103/0104 metrics; recorded in design.md and flagged here and to the requester.
5. [minor] Metric extractor missed bare selectors. **Fixed**: extractor strips strings, selectors
   and groupings and takes every non-function identifier; fixture has a bare unknown name.
6. [minor] Smoke AC-4 check loose. **Fixed**: state regex anchored; sink check requires
   `[FIRING:n] OMS dead letters`.
7. [minor] Evidence missing at review time. **Resolved** by the final verify run (below).
8. [minor] O-1 not recorded as closed. **Fixed** in the technical-debt register.

Re-check pass (verdict MET, provisional on the final run): all eight confirmed resolved, plus
1. [major] Fix 1 made `sum` over database-wide gauges (`oms_orders_by_state`, `oms_outbox_pending`,
   `oms_outbox_stuck`, `oms_retention_eligible`) count every instance. **Fixed**: those panels in
   oms-overview and oms-pipeline use `max`; design.md corrected; `dashboard-panel-check.ps1
   -Minutes 420` against the live stack serving the `max` dashboards: 54 panels, 0 failed, 0
   unexpected empty (`evidence/dashboard-panel-check.log`; the window reaches back to the last
   smoke traffic, because the stack was idle for hours and the Tempo "Recent pipelines" panel is
   empty without recent traffic). `evidence/lgtm-smoke-test.log` predates this `max` change.

Final re-check pass: verdict MET, conditional on a passing final `spec verify` and this section;
one minor finding (panel-check evidence not on file) fixed as above.
2. [minor] `TelemetryConfigurationTest` only asserts non-blank. Accepted: it guards the config; the
   live Mimir `instance` label is the behavioural evidence.
3. [minor] verification.md and T-15 open. Resolved by this document and the final verify.
4. [minor, note] Host-name fallback starts new series on every container recreate. Accepted (rules
   use `last_over_time[1m]`, panels `max`); a stable `OMS_INSTANCE_ID` in compose is a follow-up.

## Automated Evidence

- `node specs/tools/spec.mjs verify SPEC-0100` — **PASS** at 2026-12-06T18:48Z
  (`evidence/last-run.json`, fingerprint `fab312d6524c5ee3`, the same code the final re-check
  reviewed).
  - Policy check (changes since merge-base 0d754745): PASS, 0 errors. The two R10/P-17 warnings
    (`docker-compose.yml`: the `alert-sink` service; `oms-core/build.gradle`: `inputs.dir('grafana')`)
    are recorded in design.md, Alternatives & Decisions.
  - oms-core `./gradlew check`: exit 0 after 893 s (`evidence/oms-core-1.log`).
    - Unit tests (`test`): 133 classes, 1046 tests, 0 failures, 0 errors, 1 skipped. This includes
      `AlertRulesProvisioningTest` and `TelemetryConfigurationTest`.
    - Integration tests (`integrationTest`): 106 classes, 502 tests, 0 failures, 0 errors. This
      includes `AlertRuleEvaluationTest`, `AlertingProvisioningContainerTest` and
      `GrafanaDashboardsTest`. No flaky test needed a re-run.
- Live stack: `dashboard-panel-check.ps1 -Minutes 420`: 54 panels, 0 failed, 0 unexpected empty
  (`evidence/dashboard-panel-check.log`). `lgtm-smoke-test.ps1` with `Check-Alerting`
  (`S100-AC-1`, `S100-AC-3`, `S100-AC-4`): `evidence/lgtm-smoke-test.log`, which predates the `max`
  panel change, as noted above.
- Three earlier verify runs did not complete. Two were killed when the orchestrating session ended
  (Gradle worker `EOFException`). The log of the third was overwritten. None left a failing test
  report.

## Follow-ups

- Choose and configure a real notification channel (set `OMS_ALERT_WEBHOOK_URL`); ops decision.
- Agree NFR-006 latency targets and replace the provisional SLA limits.
- Optionally set a stable `OMS_INSTANCE_ID` per oms-core instance in compose and deployments.
- Requester to confirm the three SPEC-0103/0104 rules stay in this ticket.
- The Leadership held stat panel shows `max by (role)`; a holder count (`sum by (role)` over
  `last_over_time`) would show two holders directly.

## Verdict

Verdict: GOAL MET
