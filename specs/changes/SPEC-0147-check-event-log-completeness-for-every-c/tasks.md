# Tasks — SPEC-0147: Check event log completeness for every changed order

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write `EventLogCoverageIntegrationTest#existingKeysHaveNoRecordedAtAndNewOnesDo` failing (new class in `org.example.oms.integration`, scheduler off as in `EventLogReconcilerIntegrationTest`: a key written before the changelog has `recorded_at` null, a key inserted by the trigger after it has a value). Then add the changelog with the next free number (the tag changeset; the column added without a default, the default `now()` set afterwards, the index `idx_order_event_keys_recorded_at`; the rollback) and include it in `db.changelog-master.yaml`, without a context (AC-4)
  - files: oms-core/src/main/resources/db/changelog/033-order-event-keys-recorded-at.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/test/java/org/example/oms/integration/EventLogCoverageIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventLogCoverageIntegrationTest' --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-2** Write `EventLogCoverageIntegrationTest#consistentOrdersAreCoveredAndCounted`, `#aTxNrAheadOfTheEventsIsInconsistent`, `#aMissingVersionIsAGap`, `#archivedOrdersAreNotReported` and `#keysWithoutAnOrderRowAreInconsistent` failing, calling the check directly for one time slice. Then add `EventLogCoverageCheck` in `service/reconciliation` with the statement of the design for one slice `[from, to)` on `JdbcTemplate`, returning the covered count and the findings (order id, `txNr`, highest and lowest version, number of keys, each marked inconsistent, gap or both), the findings parsed with `tools.jackson` (AC-1, AC-2, AC-3, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogCoverageCheck.java, oms-core/src/test/java/org/example/oms/integration/EventLogCoverageIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventLogCoverageIntegrationTest'` passes
- [x] **T-3** Write `EventLogCoverageIntegrationTest#anOrderNotChangedSinceTheLastRunIsNotRead`, `#theFirstRunLooksBack` and `#aLongLookBackRunsInSlices` failing (the last one: keys spread over 35 minutes with a 10-minute window give four statements, and a failure injected in the third leaves the watermark at the end of the second). Then add the watermark and the slices to `EventLogCoverageCheck`: the database's `now()`, `from` = watermark less overlap or now less look-back, slices of at most the window, the watermark moved after each good slice and forgotten on `reset()`. Add the settings `oms.reconciliation.coverage.lookback` (`1h`), `overlap` (`2m`), `window` (`10m`) and `max-logged` (`20`) to `application.yml` with their comments (AC-4, AC-6, AC-9)
  - files: oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogCoverageCheck.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/integration/EventLogCoverageIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventLogCoverageIntegrationTest'` passes
- [x] **T-4** Write `EventLogReconcilerTest#withoutLeadershipItRunsNothingAndReportsZero` (new unit class: no interaction with `JdbcTemplate` and the repositories, both gauges 0) failing, and extend the tests of T-2 to assert the gauges, the counter `oms.event_log.covered` and the WARN lines through `reconcile()`. Then make `EventLogReconciler.reconcile()` call the coverage check before the sample, set the two gauges once per run to the distinct orders found by either check, count `oms.event_log.covered`, give `Result` the field `covered`, log each finding at WARN in the two formats of the design up to `max-logged` plus the "more findings" line, and change the run's INFO line. Without the leadership it sets both gauges to 0 and resets the watermark (AC-1, AC-2, AC-3, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/reconciliation/EventLogReconciler.java, oms-core/src/test/java/org/example/oms/service/reconciliation/EventLogReconcilerTest.java, oms-core/src/test/java/org/example/oms/integration/EventLogCoverageIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.reconciliation.EventLogReconcilerTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.EventLogCoverageIntegrationTest' --tests 'org.example.oms.integration.EventLogReconcilerIntegrationTest'` pass
- [x] **T-5** Add `EventLogCoverageIntegrationTest#aCommandCommittingDuringTheCheckIsNotReported` (commands applied on a second thread while `reconcile()` runs in a loop: no finding in any run, every order covered by the end) and `#twentyThousandOrdersInOneStatement` (20,000 orders with four keys each written with `generate_series`: the check returns within 5 seconds, one statement names `order_event_keys` and none names `order_events`). They should pass on the code of T-2 to T-4; fix what they find (AC-5, AC-9)
  - files: oms-core/src/test/java/org/example/oms/integration/EventLogCoverageIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventLogCoverageIntegrationTest'` passes
- [x] **T-6** Add the cases `event log inconsistent fires`, `event log gap fires`, `event log clean stays quiet` and `event log finding resolves` to `rule-tests.yml`, add `oms-event-log-inconsistent` to `RULE_UIDS` and write `AlertRulesProvisioningTest#eventLogRuleHasItsRunbookHeading`, all failing. Then add the rule `oms-event-log-inconsistent` to `oms-rules.yml` with the expression, `for: 0s`, severity, states and annotations of the design, and the runbook heading `oms-event-log-inconsistent` in `observability.md` (the full section is written in T-8) (AC-10, AC-11)
  - files: oms-core/grafana/provisioning/alerting/oms-rules.yml, oms-core/src/test/resources/alerting/rule-tests.yml, oms-core/src/test/java/org/example/oms/integration/AlertRulesProvisioningTest.java, oms-knowledge-base/infrastructure/observability.md
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest' --tests 'org.example.oms.integration.AlertingProvisioningContainerTest'` passes
- [x] **T-7** Add the series of `oms_event_log_covered_total` to panel 13 of the `oms-overview` dashboard (AC-1)
  - files: oms-core/grafana/dashboards/oms-overview.json
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` passes
- [x] **T-8** Update the knowledge base and CLAUDE.md: `domain/model/order-event.md` (the `recorded_at` column of the keys, the set-based check, what it covers and that a row changed without an event is left to the sample, the cost of one more index entry per event), `FR-052-reconcile-event-log.md` and `capabilities/event-sourcing-and-replay.md` (every order that got an event is checked), `infrastructure/observability.md` (`oms.event_log.covered`, the alert in the alert table, the runbook section with where to find the order ids and that a finding is reported by one run, the four settings), `architecture-review-2026-12-16.md` and `log.md` (R-10 closed), the alert list in CLAUDE.md's Monitoring section (AC-11)
  - files: oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/capabilities/functional-requirements/FR-052-reconcile-event-log.md, oms-knowledge-base/capabilities/event-sourcing-and-replay.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md, oms-knowledge-base/log.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-9** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0147` exits 0

## Notes

- The changelog takes the next free number when T-1 is done; `032` assumes two changelogs of other
  open tickets have landed. The file name, the changeset ids and the tag carry the same number.
- SPEC-0143 adds a third sampled check to `EventLogReconciler`. This ticket is implemented after
  it in the oms-core lane; T-4 keeps that check.
- The changelog is `033`: `031` and `032` were taken by SPEC-0143 and SPEC-0146.
- **Deviation from the design, a failed run.** The design ends the run at a failed slice and leaves the gauges as
  they were, but its watermark has then passed the good slices, whose findings would never be reported. The
  check returns what it found together with the failure; the reconciler logs it, still samples, and throws the
  failure at the end. A failed run can raise the gauges but not lower them.
- **Deviation from the design, the replica.** The default `now()` is a changeset of its own with
  `context: primary` (independent review): replication fills a column missing from an incoming row with the
  subscriber's default, so a key written before the primary's migration and applied after the replica's could
  have differed and kept its order from being archived.
- **Deviation from the design, the statement.** The design joins `orders`. On tables not yet analysed Postgres
  took `orders` for one row and the 20,000-order test ran into the 30 s statement timeout. The row's version
  is read with a subquery per order instead (0.23 s for the same test). `orders.order_id` has no
  unique constraint, so an order with two rows is reported as inconsistent with `txNr=null`
  (`anOrderWithTwoRowsIsInconsistent`).
- T-6: `eventLogRuleHasItsRunbookHeading` was not written. The existing
  `AlertRulesProvisioningTest#everyRunbookUrlPointsToAHeadingOfObservability` checks it for every rule.
- T-7: panel 13 drew the two gauges with `increase()`, which shows a change and not the number. They
  are now drawn as they are.
- T-8: `architecture-review-2026-12-16.md` is a point-in-time page and is not rewritten; `log.md` records that
  R-10 is closed, as for the other findings.
