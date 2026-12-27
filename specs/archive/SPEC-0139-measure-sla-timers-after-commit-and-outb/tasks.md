# Tasks — SPEC-0139: Measure SLA timers after commit and outbox dwell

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
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Integration tests first: new `SlaTimerIntegrationTest` (AC-1 insert-delay trigger, AC-2 duplicate, AC-3 processing time with the relay stopped 1 s, AC-4 dwell per topic); run on today's code and record what fails (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/integration/SlaTimerIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.SlaTimerIntegrationTest'` fails on today's code (failures recorded in Notes)
- [x] **T-2** Bounded venue tag: `VenueResolverTest#metricTagIsAConfiguredVenueOtherOrTheDefault` first, then `VenueResolver.metricTag` (AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/calendar/VenueResolver.java, oms-core/src/test/java/org/example/oms/service/calendar/VenueResolverTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.calendar.VenueResolverTest'` passes
- [x] **T-3** SLA timers after commit with the venue tag: `OrderSlaRecorderTest#timeToAckIsRecordedAtCommit`, `#rollbackRecordsNothing`, `#timersAreTaggedWithTheResolvedVenue` first; then `OrderSlaRecorder` (after-commit recording, `stampReleased` stamps only, `recordPublished`, tags `leg` and `venue`); existing recorder, task and processor tests adjusted (AC-1, AC-2, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/sla/OrderSlaRecorder.java, oms-core/src/test/java/org/example/oms/service/sla/OrderSlaRecorderTest.java, oms-core/src/test/java/org/example/oms/service/command/tasks/SetOrderStateTaskTest.java, oms-core/src/test/java/org/example/oms/service/lifecycle/tasks/ApplyLifecycleActionTaskTest.java, oms-core/src/test/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessorTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.sla.*' --tests 'org.example.oms.service.command.tasks.SetOrderStateTaskTest' --tests 'org.example.oms.service.lifecycle.*'` passes
- [x] **T-4** Dwell and processing time in the relay: `OutboxRelayTest#dwellIsRecordedPerTopicFromCreatedAtToAck`, `#failedRowRecordsNoDwell`, `#rolledBackDrainRecordsNothing`, `#processingTimeRunsToTheAckOfTheCreation`, `#clientOrderAndLaterEventsRecordNoProcessingTime` first; then `OutboxRelay` (ack instants, after-commit recording, `oms.outbox.dwell{topic}`) (AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/service/OutboxRelay.java, oms-core/src/test/java/org/example/oms/service/OutboxRelayTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.OutboxRelayTest'` passes
- [x] **T-5** Orders by state: `OrderFlowMetricsTest#ordersByStateRunsOneGroupedQueryPerInterval`, `#missingStatesReadZero`, `#nonLeaderRunsNoQueryAndReportsNoValue`, `#leaderReportsTheCounts` first; then `OrderRepository.countGroupedByState`, `OrderFlowMetrics` (snapshot, refresh, leader only), the `oms.metrics.orders-by-state.refresh` setting and 1 s in the integration test properties (AC-6, AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/metrics/OrderFlowMetrics.java, oms-core/src/main/java/org/example/oms/repository/OrderRepository.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/service/metrics/OrderFlowMetricsTest.java, oms-core/src/test/java/org/example/oms/integration/OrderFlowMetricsIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/AbstractKafkaPostgresIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.metrics.OrderFlowMetricsTest'` passes
- [x] **T-6** Integration: `SlaTimerIntegrationTest`, `OrderFlowMetricsIntegrationTest` and the outbox and SLA integration classes pass (AC-1 … AC-7)
  - files: none
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.SlaTimerIntegrationTest' --tests 'org.example.oms.integration.OrderFlowMetricsIntegrationTest' --tests 'org.example.oms.integration.PointerOutboxIntegrationTest' --tests 'org.example.oms.integration.OutboxHoldIntegrationTest'` passes
- [x] **T-7** Dashboard and alert: SLA panel descriptions, outbox dwell panel, orders-by-state description, `oms-sla-latency` description, new rule test "processing time of about 500 ms alone fires" (AC-8)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-core/grafana/provisioning/alerting/oms-rules.yml, oms-core/src/test/resources/alerting/rule-tests.yml
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.integration.DashboardMetricCoverageTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.AlertRuleEvaluationTest' --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` pass
- [x] **T-8** Knowledge base and README: SLA monitoring, FR-030, NFR-006, observability (dwell, orders by state, runbook), README if it defines the timers, `log.md` (R-14, R-16, R-17 closed) (AC-8)
  - files: oms-knowledge-base/capabilities/order-sla-monitoring.md, oms-knowledge-base/capabilities/functional-requirements/FR-030-measure-order-latency.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-006-order-latency-measurement.md, oms-knowledge-base/infrastructure/observability.md, oms-core/README.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs --root .` report no errors
- [x] **T-10** Review round 1 fixes: `Leadership.heldAtLastCheck` (volatile view, no I/O, no lock taken) used by the orders-by-state gauge only when its cache has expired, cache dropped with leadership; the relay copies the acknowledged rows once before `apply` and records that copy; the integration test awaits the dwell counts; `SetOrderStateTask` comments; `cockpit.yaml` Mimir tile uses `max` with `service_name`; the SLA page notes the leader view (AC-4, AC-7). Tests first: `LeadershipTest#heldAtLastCheckFollowsHoldsWithoutTakingARole`, `OrderFlowMetricsTest#gaugeNeverTakesLeadership`, `#lostLeadershipDropsTheCache`, `OutboxRelayTest#lateAckAfterTimeoutIsNeitherDeletedNorRecorded`
  - files: oms-core/src/main/java/org/example/oms/service/leadership/Leadership.java, oms-core/src/main/java/org/example/oms/service/metrics/OrderFlowMetrics.java, oms-core/src/main/java/org/example/oms/service/OutboxRelay.java, oms-core/src/main/java/org/example/oms/service/command/tasks/SetOrderStateTask.java, oms-core/src/test/java/org/example/oms/service/leadership/LeadershipTest.java, oms-core/src/test/java/org/example/oms/service/metrics/OrderFlowMetricsTest.java, oms-core/src/test/java/org/example/oms/service/OutboxRelayTest.java, oms-core/src/test/java/org/example/oms/integration/SlaTimerIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderFlowMetricsIntegrationTest.java, cockpit.yaml, oms-knowledge-base/capabilities/order-sla-monitoring.md
  - verify: `./gradlew test --tests '*OrderFlowMetricsTest' --tests '*OutboxRelayTest' --tests '*OrderEventAppenderTest'` and `./gradlew integrationTest --tests '*SlaTimerIntegrationTest' --tests '*OrderFlowMetricsIntegrationTest' --tests '*.LeadershipTest'` pass
- [x] **T-9** Full verification (AC-1 … AC-8)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0139` exits 0

## Notes

T-1 is written first and run against today's code. T-2 precedes T-3 (the recorder uses the tag). T-3 precedes T-4 (the relay calls `recordPublished`).

T-1, seen failing on today's code (2026-12-17, 4 of 4):
- `timeToAckIncludesTheInsertAndCommit`: 38.6 ms recorded with the insert delayed 200 ms (the timer stops before the insert). A first run without a warm-up create passed on start-up cost alone, so the test now warms the path first.
- `rolledBackCreateRecordsNothing`: the duplicate create, rolled back, still recorded a `time_to_ack` (6 → 7).
- `processingTimeRunsToPublication`: 21.7 ms with the order held 1 s in the outbox.
- `dwellCoversTheTimeInTheOutbox`: no `oms.outbox.dwell` meter.

T-2, T-3: the new unit tests were written with their methods in one step; before the methods existed they were red only as a compile failure (as with SPEC-0137 and SPEC-0138). `OrderSlaRecorder.recordPublished` takes plain values (leg, exDestination, securityExchange, received, acknowledged) rather than the Avro `OrderMessage` the design sketched: the recorder stays free of Avro, and the relay reads the fields from the message. Existing tests that build the recorder pass a `VenueResolver` mock answering `XNAS`. T-3: `OrderSlaRecorderTest` 15/15, `SetOrderStateTaskTest` 1/1, lifecycle 225/225.

T-4: `OutboxRelayTest` 32/32 (5 new). The dwell timer's histogram is switched on in `application.yml` (`management.metrics.distribution.percentiles-histogram`), as for `oms.outbox.publish`, not in code.

T-5: `OrderFlowMetricsTest` 10/10 (5 new, one extra: `failedQueryReportsNoValue`; `ordersByStateReadsTheRepository` replaced by `leaderReportsTheCounts`). The refresh is also settable as `OMS_ORDERS_BY_STATE_REFRESH`.

T-7: the dwell p99 is a second query (B, in seconds) of the existing panel 9, retitled "Outbox oldest pending age and dwell p99", rather than a new panel: the outbox row has no free slot, and the two belong together. `DashboardMetricCoverageTest` 3/3, `AlertRuleEvaluationTest` 1/1 (with the new case), `AlertRulesProvisioningTest` 5/5.

T-8: `oms-core/README.md` does not define the SLA timers, so it is unchanged. okf-check 0 errors (102 warnings, all drift on pages this ticket does not touch), check-kb-refs 0, docs-check 0.

T-10 (review round 1): the new tests failed on the previous code (`lateAckAfterTimeoutIsNeitherDeletedNorRecorded`: 2 dwell records for 1 delete; `gaugeNeverTakesLeadership`: `holds(SCHEDULER)` called on every read). After the fix: OrderFlowMetricsTest 12/12, OutboxRelayTest 33/33, OrderEventAppenderTest 6/6, SetOrderStateTaskTest 1/1; SlaTimerIntegrationTest 4/4, LeadershipTest 5/5, OrderFlowMetricsIntegrationTest 5/5. The integration test first timed out: no scheduled job checks SCHEDULER in the tests, so it now calls `holds` in its await, as the expiry poll does (design D5). `cockpit.yaml` is outside the ticket's modules; it is changed because it consumes the metric.
