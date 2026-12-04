# Verification — SPEC-0092: Review streaming-service memory of past orders

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `oms-streaming-service` and ran in `./gradlew check` (evidence/oms-streaming-service-1.log;
reports in `oms-streaming-service/build/test-results/test/`, no `<failure>` or `<skipped>` in any of
the 20 suites).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Order consumed earlier, missing from the snapshot, not sent | `KafkaEventStreamProviderTest#consumedEventsForOrdersMissingFromTheSnapshotAreNotSent`: X@1, X@2 emitted before subscribing; snapshot holds A only; expects `SNAPSHOT A 1`, `SNAPSHOT_END 1`, 300 ms of silence, then the post-subscription `UPDATE Y 1` as the very next event. Failed before the change with `actual value: UPDATE X 1`. | PASS |
| AC-2 | Fill consumed earlier, missing from the snapshot, not sent | `KafkaEventStreamProviderTest#consumedFillsMissingFromTheSnapshotAreNotSent`: same shape for `executions.stream`; failed before with `actual value: F X/E9 AAPL`. | PASS |
| AC-3 | Live-only subscriber gets no earlier events, does get later ones | `KafkaEventStreamProviderTest#liveOnlySubscriberGetsNoEarlierEvents`: both routes; earlier events never arrive, the next event is the one emitted after subscribing. Failed before with `actual value: UPDATE X 1`. | PASS |
| AC-4 | 150 order events during the snapshot read follow `SNAPSHOT_END`, in order | `KafkaEventStreamProviderTest#orderEventsDuringTheSnapshotReadFollowSnapshotEnd`: snapshot rows held behind a gate (`delaySubscription`), 150 events emitted, gate opened; `expectNextSequence` of all 150 in emission order after `SNAPSHOT_END`, then silence. | PASS |
| AC-5 | Fills during the snapshot read follow `SNAPSHOT_END` | `KafkaEventStreamProviderTest#fillsDuringTheSnapshotReadFollowSnapshotEnd`: same with 150 fills. | PASS |
| AC-6 | Events during the read at or below the snapshot version dropped | `KafkaEventStreamProviderTest#eventsDuringTheSnapshotReadAtOrBelowItsVersionAreDropped`: snapshot A@3 (held); A@2, A@3, A@4 during the read → only `UPDATE A 4`; fills: A/E1@3 dropped, A/E2@4 sent. Existing `snapshotDeduplicatesLiveEventsPerOrderByVersion` and `liveFillAtOrBelowTheSnapshotVersionIsNotEmitted` also pass. | PASS |
| AC-7 | Overflow during the snapshot read ends the stream and is counted | `KafkaEventStreamProviderTest#overflowDuringTheSnapshotReadEndsTheStream`: `maxPendingPerSubscriber` 5, demand 0, 50 events during the held read → `IllegalStateException`, `oms.streaming.subscriber.overflow{route=orders.stream}` = 1. Existing `slowSubscriberOverflowEndsTheStream` and `subscriberThatKeepsUpIsNotCutOff` pass. | PASS |
| AC-8 | Orders receiver options have `auto.offset.reset=latest` | `KafkaConfigTest#bothReceiversStartAtLatest`: both `receiverOptions("oms_orders", …)` and `executionReceiverOptions(…)` are `latest`. Failed before with `expected: <latest> but was: <earliest>`. `StreamErrorPolicyIntegrationTest` (real Kafka, 7 tests) passes with the orders receiver at `latest`. | PASS |

## Goal Assessment

The goal asked three things: why the streaming service seems to remember past orders, why that
memory exists, and whether it is needed.

- **What it was:** the two live sinks were `Sinks.many().replay().limit(100)`. Every new
  subscription first received the last 100 order and 100 execution events, deleted orders included.
  - The per-subscription de-duplication only drops events for orders the snapshot shows, so those
    events reached the blotter.
  - The orders receiver also started a fresh consumer group at `earliest`, refilling that buffer
    from the topic's history.
- **Why it existed:** to cover events published while a snapshot is read, because the live stream
  was attached only after the snapshot.
- **Is it needed:** no. Attaching the live stream first covers the same window without keeping
  anything between subscriptions and without the cap of 100. The proposal, the `proposal.md` Why
  section and both KB pages record this answer.

The behaviour the requester saw is fixed: after cleaning the tables, a reloaded blotter shows only
what the database holds (AC-1, AC-2, AC-3).

**Left out on purpose** (proposal → Out of scope / deferred question):
- A blotter that stays open during a cleanup keeps its rows until it reloads. Fixing that needs a
  reset signal from oms-core.
- Kafka topic contents are untouched. They no longer matter for new subscribers, because both
  receivers start at `latest` and nothing is replayed.

## Policy Review

Against `git diff` of the working tree (base main @ 1368243) plus the ticket folder.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract file touched |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | Only hand-written sources, tests, config and KB pages changed |
| P-04 | Contracts evolve compatibly | N/A | No contract change; RSocket payloads unchanged |
| P-05 | Every state change is recorded in the event log | N/A | No order state change; oms-core untouched |
| P-06 | Kafka only through the transactional outbox | N/A | No producer added; policy check (R04) passes |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database |
| P-08 | Concurrency and idempotency are explicit | PASS | Version de-duplication kept and extended to events held during the snapshot read (AC-6); per-subscription map is a `ConcurrentHashMap`, judged after `mergeSequential` serialises the two sources |
| P-09 | Commands and queries stay separate | PASS | The snapshot still comes only from the query API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transitions |
| P-11 | Layering and conventions | PASS | Changes stay inside `KafkaEventStreamProvider` and `KafkaConfig`, same structure; a `SNAPSHOT` constant replaces two literals |
| P-12 | Jackson 3 only | N/A | No JSON binding touched; R03 passes |
| P-13 | Errors and validation follow the framework specs | PASS | oms-core-down error still ends the stream (`snapshotFailsWhenOmsCoreFails` passes); overflow error unchanged; nothing swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC test was run red before its implementation (failure messages above) and green after |
| P-15 | Observability | PASS | Overflow WARN log and counter unchanged and now cover the snapshot window (AC-7); no `System.out` (R08 passes) |
| P-16 | Security | N/A | No secrets, input boundaries or entitlements touched |
| P-17 | Simplicity and dependencies | PASS | No dependency or build change; Reactor operators already in use; dead `streaming.buffer` config removed |
| P-18 | Modules build standalone | PASS | `oms-streaming-service` `./gradlew check` exit 0 |
| P-19 | Documentation follows behaviour | PASS | `architecture/context/streaming-service.md` and `capabilities/real-time-streaming.md` updated; okf-check 0 errors |

## Independent Review

spec-reviewer verdict: **MET**. Every AC is PROVEN by its named test, all policies are PASS or N/A,
and there is no material goal gap. Its checks of the Reactor behaviour found no problem:
- `directBestEffort` is safe, because each subscriber's `onBackpressureBuffer` requests unbounded.
- `mergeSequential` subscribes the live source eagerly, at subscribe time, before the async
  snapshot query.
- Error mode is IMMEDIATE, and cancel reaches both sources.
- The version map's writes are visible before live events are judged.

oms-ui does not rely on the replay.

Its five findings, all minor:

1. **`spring.kafka.consumer.auto-offset-reset: earliest` left in application.yml.** No code reads
   it, but it contradicted the change. **Fixed:** set to `latest`, with a note that `KafkaConfig`
   sets it itself.
2. **`mergeSequential`'s default prefetch (32) lets a subscriber hold `max-pending` + 32 events.**
   **Accepted and documented** in `capabilities/real-time-streaming.md`. It is negligible against
   10,000. Making the bound exact (prefetch 1) would add a per-element request round for every live
   event, which is not worth it.
3. **The first verify run reused up-to-date test results.** **Fixed:** the configuration change
   invalidated them, and the final `spec verify` ran `:test` in full (67 s).
4. **The generated OpenWiki page `openwiki/services/streaming-service.md` and its claims, and the
   old `oms-streaming-service/ANALYSIS.md`, still describe the replay.** Not hand-editable (P-19)
   or out of scope. **Moved to Follow-ups.**
5. **verification.md unfilled.** **Fixed** (this document).

## Automated Evidence

`evidence/last-run.json`, from the final `spec verify` after the last change, result **pass**.
- Policy check on changes since main (merge-base 1368243): no errors or warnings.
- `oms-streaming-service`, `./gradlew check`: exit 0 after 67 s.
  - `:test` executed rather than up to date (evidence/oms-streaming-service-1.log).
  - 20 suites, 85 tests, no failures or skips, including `StreamErrorPolicyIntegrationTest`
    (7 tests, Testcontainers Kafka).
- `node tools/okf-check/okf-check.mjs oms-knowledge-base`: 0 errors. The warnings are pre-existing
  drift notices on other pages.

## Follow-ups

- Optional: a reset signal so that an open blotter drops rows when the OMS tables are cleaned
  (deferred in the proposal; it needs a new event from oms-core).
- Regenerate OpenWiki after the commit. `openwiki/services/streaming-service.md` and its claims
  still describe the 100-event replay.
- `oms-streaming-service/ANALYSIS.md` was already outdated before this ticket and also describes
  the replay. Mark it historical or delete it.

## Verdict

Verdict: GOAL MET
