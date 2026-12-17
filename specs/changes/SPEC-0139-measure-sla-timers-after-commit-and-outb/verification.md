# Verification — SPEC-0139: Measure SLA timers after commit and outbox dwell

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests named here ran and passed in the `spec verify` of 2026-12-17 22:23 UTC
(`evidence/oms-core-1.log`): 1,301 unit tests (4 skipped, none of them this ticket's) and 553
integration tests, with no failures.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `time_to_ack` is recorded after commit and includes the insert | `SlaTimerIntegrationTest#timeToAckIncludesTheInsertAndCommit`: a 200 ms insert trigger; the old code gave 38.6 ms, the new code ≥ 200 ms. `OrderSlaRecorderTest#timeToAckIsRecordedAtCommit` | PASS |
| AC-2 | A create that fails records nothing | `SlaTimerIntegrationTest#rolledBackCreateRecordsNothing`: duplicate clOrdId; the old code went from 6 to 7. `OrderSlaRecorderTest#rollbackRecordsNothing` | PASS |
| AC-3 | `oms_processing_time` = received → broker ack of the creation | `SlaTimerIntegrationTest#processingTimeRunsToPublication` (≥ 1,000 ms with the relay held 1 s; the old code gave 21.7 ms; a CLI create adds no count); `OutboxRelayTest#processingTimeRunsToTheAckOfTheCreation`, `#clientOrderAndLaterEventsRecordNoProcessingTime`; `OrderSlaRecorderTest#publishedRecordsOmsProcessingTime` | PASS |
| AC-4 | `oms.outbox.dwell{topic}` from `created_at` to ack | `SlaTimerIntegrationTest#dwellCoversTheTimeInTheOutbox` (the old code had no such meter); `OutboxRelayTest#dwellIsRecordedPerTopicFromCreatedAtToAck`, `#failedRowRecordsNoDwell`, `#rolledBackDrainRecordsNothing`, `#lateAckAfterTimeoutIsNeitherDeletedNorRecorded` | PASS |
| AC-5 | SLA timers tagged with the resolved venue or `OTHER` | `VenueResolverTest#metricTagIsAConfiguredVenueOtherOrTheDefault`; `OrderSlaRecorderTest#timersAreTaggedWithTheResolvedVenue` | PASS |
| AC-6 | One grouped query per refresh; missing states read 0 | `OrderFlowMetricsTest#ordersByStateRunsOneGroupedQueryPerInterval`, `#missingStatesReadZero`; `OrderFlowMetricsIntegrationTest#ordersByStateMatchesTheOrdersTable` | PASS |
| AC-7 | A non-leader runs no query and reports no value | `OrderFlowMetricsTest#nonLeaderRunsNoQueryAndReportsNoValue`, `#leaderReportsTheCounts`, `#gaugeNeverTakesLeadership`, `#lostLeadershipDropsTheCache`; `LeadershipTest#heldAtLastCheckFollowsHoldsWithoutTakingARole` | PASS |
| AC-8 | Dashboards and the SLA alert follow the new definitions | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed` (new case: processing time of about 500 ms alone fires); `DashboardMetricCoverageTest#everyRegisteredMetricIsOnADashboard` (`oms_outbox_dwell` is on panel 9); `AlertRulesProvisioningTest` 5/5 | PASS |

## Goal Assessment

The goal, part by part:

- **`time_to_ack` and `oms_processing_time` are recorded after commit, and not for a create that
  fails.**
  - `time_to_ack` is recorded in `afterCommit` (AC-1, AC-2).
  - `oms_processing_time` is recorded by the relay after its own transaction commits, so a rolled-back
    create never reaches it.
- **`oms.outbox.dwell` per topic.** It is added, and counted once per committed delete (AC-4).
- **`oms_processing_time` is defined as received to published.** This was chosen over a rename
  (D1) and is measured to the broker's ack of the creation row (AC-3).
- **Venue tag.** The tag is the resolved venue or `OTHER`; the free `exDestination` string is gone
  (AC-5).
- **Orders by state.**
  - It is one grouped query, cached for the export interval, read on one instance (the scheduler
    leader) (AC-6, AC-7).
  - The goal's "or on the replica" alternative was not taken (D5).
- **Dashboards and the SLA alert.**
  - The panel descriptions are updated and the dwell p99 is on panel 9.
  - The alert description is updated, and a new rule test shows processing time alone fires it
    (AC-8).
  - `cockpit.yaml`'s Mimir tile, a consumer outside the modules, now uses `max`.
- **R-14, R-16 and R-17** are closed in `log.md`.

Left out on purpose or accepted:

- If no instance runs any scheduler job, the orders-by-state metric has no value anywhere. This is
  documented in D5 and on the SLA page. By default the expiry poll runs on every instance.
- The persisted `ackTime` stays earlier than the metric's end point (D2); the SLA page says so.

The requester would agree the goal is met: each KPI now measures what its name says.

## Policy Review

Reviewed against the diff since the merge base dd5bbc0. The working tree also holds the
uncommitted SPEC-0137 and SPEC-0138 changes; only SPEC-0139's additions are judged here.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | PASS | Reads the generated `msg.OrderMessage` (`eventId`, `leg`, `orderReceivedTime`); no hand-written model |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` changed |
| P-04 | Contracts evolve compatibly | N/A | No API or Avro change |
| P-05 | Every state change is recorded in the event log | N/A | No state change added; metrics only |
| P-06 | Kafka only through the transactional outbox | PASS | Nothing new publishes; the relay only records after its existing sends |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change; the grouped count is a JPQL query on existing columns |
| P-08 | Concurrency and idempotency are explicit | PASS | Timers are recorded after commit (D2, D3). One copy of the acknowledged rows serves both the deletes and the recording, so a late ack is never recorded twice (review round 1). The snapshot holder is `synchronized`. The leader view is a volatile read that takes no lock or role |
| P-09 | Commands and queries stay separate | PASS | The gauge reads through `OrderRepository` on the command side's metrics path, as before; no new query API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed; `SetOrderStateTask` calls the recorder as before |
| P-11 | Layering and conventions | PASS | The recorder, relay and metrics stay in their packages. The venue tag comes from `VenueResolver`, and leadership from `Leadership` |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | PASS | A failed grouped query is logged at WARN and reports `NaN`; the gauge never throws into the exporter (`failedQueryReportsNoValue`) |
| P-14 | Test first, every AC proven by an automated test | PASS | T-1 and T-10 tests failed on the old code first (tasks.md notes); every AC is traced above |
| P-15 | Observability | PASS | New `oms.outbox.dwell` histogram is on a dashboard. Tags are bounded: venue is configured MICs plus `OTHER`, topic comes from configuration. The alert description and runbook are updated |
| P-16 | Security | N/A | No input, auth or secret handling changed |
| P-17 | Simplicity and dependencies | PASS | No new dependency (D7). The cache is a timestamp and a map |
| P-18 | Modules build standalone | PASS | `./gradlew check` in oms-core passes (evidence/oms-core-1.log) |
| P-19 | Documentation follows behaviour | PASS | Updated: `order-sla-monitoring.md`, FR-030, NFR-006, `observability.md` (metrics and the SLA runbook), and `log.md` (R-14, R-16, R-17 closed). okf-check, check-kb-refs and docs-check pass |

## Independent Review

The spec-reviewer agent ran two rounds.

**Round 1** returned "MET pending verify" with 7 findings. All were handled: the design was
reopened (D3, D5), and the fixes are task T-10.

1. **The relay could record a late ack without deleting its row, then record it again on resend.**
   Fixed: one copy of the acknowledged rows serves both the deletes and the recording.
   `OutboxRelayTest#lateAckAfterTimeoutIsNeitherDeletedNorRecorded` failed first (2 records for
   1 delete).
2. **Major: the gauge called `Leadership.holds(SCHEDULER)` on every read.** That does I/O and can
   take the role. Fixed: a new `Leadership.heldAtLastCheck`, a volatile read, called only when the
   cache has expired. Proven by `#gaugeNeverTakesLeadership` and `LeadershipTest#heldAtLastCheck…`.
3. **`cockpit.yaml` summed the gauge, and a `NaN` would break the sum.** Fixed: the tile now uses
   `max by (state)` with `service_name`.
4. **`readAt` was not reset with the counts.** Fixed: the leader check runs at cache expiry, and a
   lost role drops the counts for one refresh. Proven by `#lostLeadershipDropsTheCache`.
5. **The integration test waited on an empty outbox, not on the recording.** Fixed: it now awaits
   the dwell counts themselves.
6. **Stale `SetOrderStateTask` comments.** Fixed.
7. **Scope note: SPEC-0138 hunks share files.** Noted for the commit split (see Follow-ups).

**Round 2** returned MET with no finding above minor. Two minor notes remain:

- The SLA page says the instance that held the role "at its last scheduled check". The view is in
  fact refreshed by every `holds()`, including the relay's 200 ms check. The page's statement is
  true (the relay check is also scheduled) but undersells how current the view is. Left as is.
- With Kafka disabled, an old leader whose session died keeps reporting true counts until its next
  scheduler check. `max` makes this harmless. No change.

## Automated Evidence

`evidence/last-run.json`, run at 2026-12-17T22:23:13Z, result pass, fingerprint `6fd2a3de5764af35`.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-core | `./gradlew check` | 0 | 966 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 2 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 25 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 2 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 s |

The policy check passed with no errors or warnings, on changes since the merge base dd5bbc0e.

## Follow-ups

- **Commit split.** SPEC-0137, SPEC-0138 and SPEC-0139 are all uncommitted, and they share files:
  `CommandDispatcher`, `application.yml`, `oms-overview.json`, `observability.md`, `log.md`.
  - SPEC-0138's panel 19 query C and its `circuit:` block belong to SPEC-0138's commit.
- **Outside the modules.** `cockpit.yaml` (repository root) changed in this ticket as a consumer of
  the metric.

## Verdict

Verdict: GOAL MET
