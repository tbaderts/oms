# Design — SPEC-0092: Review streaming-service memory of past orders

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All of it is in `oms-streaming-service`.

- `service/KafkaEventStreamProvider.java`
  - `startConsuming()` decodes each `oms_orders` / `oms_executions` record and emits it into one of
    two hot sinks, `orderEventSink` and `executionEventSink`. Both are created with
    `Sinks.many().replay().limit(100)`. This is the memory: each new subscriber first receives the
    last 100 events of each sink, whatever their age.
  - `getOrderEventStream(filter)` / `getExecutionEventStream(filter)`:
    - **Live only:** `sink.asFlux().filter(filterPredicate)`, bounded per subscriber by
      `boundedForSubscriber` (`onBackpressureBuffer(maxPendingPerSubscriber, …, ERROR)`, metric
      `oms.streaming.subscriber.overflow{route}`, SPEC-0057).
    - **With snapshot:** `snapshotStream.concatWith(boundedForSubscriber(newLiveStream))`.
      - `snapshotStream` reads the rows from `OmsQueryClient`, records each order's `eventId` (or
        each fill's `orderVersion`) in a per-subscription map, and ends with `SNAPSHOT_END`.
      - `newLiveStream` drops a live event whose version is at or below the map's.
      - `concatWith` subscribes to the live sink only once the snapshot has completed. Events
        emitted during the snapshot read reach this subscriber only through the sink's replay of
        its last 100. That is the gap the replay was covering.
- `config/KafkaConfig.java`: the orders receiver uses the base `consumerProperties()` with
  `auto.offset.reset=earliest`. `executionReceiverOptions` overrides it with `latest` (SPEC-0071).
- `application.yml`: `streaming.buffer.replay-size` (`REPLAY_BUFFER_SIZE`) and
  `streaming.buffer.timeout-seconds` are not read by any code. The sink size is hard-coded.

**Closest example:** the current `getOrderEventStream` / `getExecutionEventStream`. The change keeps
their structure (filter predicate, per-subscription version map, `SNAPSHOT_END`,
`boundedForSubscriber`) and changes only when the live part is attached.

**Read:** `architecture/context/streaming-service.md`, `capabilities/real-time-streaming.md`,
`KafkaEventStreamProviderTest`, `KafkaConfigTest`.

## Approach

```mermaid
sequenceDiagram
    participant C as Client
    participant P as KafkaEventStreamProvider
    participant S as live sink (no replay)
    participant Q as oms-core query API
    C->>P: orders.stream (includeSnapshot)
    P->>Q: snapshot read starts
    P->>S: subscribe now (events buffered per subscriber)
    S-->>P: live events during the read (held)
    Q-->>P: snapshot rows
    P-->>C: SNAPSHOT rows, SNAPSHOT_END
    P-->>C: held live events, newer than the snapshot's versions
    S-->>P: later live events
    P-->>C: ...
```

**1. No replay** (proposal: "no event consumed before it subscribed")
- Both sinks become `Sinks.many().multicast().directBestEffort()`.
- An event goes to the subscribers present when it is emitted, and to nobody else.
- With no subscriber it is dropped. `tryEmitNext` returns `FAIL_ZERO_SUBSCRIBER`, which is ignored,
  as the current code ignores every emit result.
- Each subscriber's demand comes from its own `onBackpressureBuffer` in `boundedForSubscriber`,
  which requests unbounded upstream. So `directBestEffort` never drops an event for a subscriber
  that is connected. A slow client fills its own bounded buffer and is then cut off, as today.

**2. Attach live first, deliver after `SNAPSHOT_END`** (proposal: gap covered, any count)
- In the snapshot branch, `snapshotStream.concatWith(…)` becomes
  `Flux.mergeSequential(snapshotStream, boundedForSubscriber(liveStream, route))`.
  - `mergeSequential` subscribes to both sources at once, so the live sink is attached when the
    subscription starts.
  - It emits the second source's elements only after the first has completed, holding them
    meanwhile. They come out in arrival order.
  - The held events sit in `mergeSequential`'s prefetch queue, then in the subscriber's
    `onBackpressureBuffer`, so `streaming.subscriber.max-pending` bounds them. Past it the stream
    errors with the overflow metric, as for any slow subscriber.
- The version de-duplication moves **after** the merge: `.filter(event -> isSnapshotEvent(event) ||
  isNewer(event))`.
  - Applied before the merge, it would judge live events as they arrive, before the snapshot rows
    that set the versions have been read.
  - After the merge, every snapshot row has passed through `doOnNext` and been recorded before the
    first live event is judged.
  - `isSnapshotEvent` is true for `eventType` `SNAPSHOT` or `SNAPSHOT_END`, the values the snapshot
    branch itself sets, so live events, whose types are `UPDATE` or the FIX ExecType, are always
    judged.
  - The comparison rules (`seen == null || version > seen`, with the existing null handling) are
    unchanged.
- The filter predicate stays on the live source, as now, so a filtered-out event is never held.

**3. Orders start at `latest`** (proposal: a new consumer group starts at `latest`)
- In `KafkaConfig`, the base `consumerProperties()` sets `auto.offset.reset=latest`, used by both
  receivers.
- The execution-specific override in `executionReceiverOptions` is then redundant. It stays as a
  method, because the topic and its test use it, but without the override line.
- A group with committed offsets resumes from them, as before.

**4. Configuration clean-up**
- `application.yml` loses the `streaming.buffer` block (`replay-size`, `timeout-seconds`), which no
  code reads.
- No other file references `REPLAY_BUFFER_SIZE`. The root `docker-compose.yml` is checked in the
  plan and cleaned too if it sets it.

**5. Comments and javadoc**
- `KafkaEventStreamProvider`'s class javadoc and the sink comment state that no past events are
  held, and that the live part is attached before the snapshot is read.
- `KafkaConfig` explains `latest` for both topics.

Classes changed: `KafkaEventStreamProvider` (service layer) and `KafkaConfig` (config). No new
classes.

## Contract Changes

None. The RSocket routes, `StreamFilter`, `OrderEvent` and `ExecutionEvent` payloads, and all
OpenAPI and Avro contracts are unchanged. The order of events on the wire is the same: snapshot
rows, `SNAPSHOT_END`, then live events. Replayed old events no longer appear.

## Data & Persistence

None. The streaming service has no database, and oms-core is untouched.

## Events & Messaging

- **Topics and messages:** no new or changed ones. The streaming service consumes and does not
  produce, except dead letters, which are unchanged.
- **Consumer group:** `streaming-service-group` starts at `latest` on `oms_orders` when it has no
  committed offset. Existing deployments with committed offsets are unaffected.
- **Idempotency:** a Kafka redelivery that reaches a subscriber after its snapshot is still passed
  through, and the client upserts by key, as today (out of scope).
  - Duplicates inside the snapshot window are now judged against the snapshot's versions, so a
    redelivered event already in the snapshot is dropped.
- **Ordering:** live events reach each subscriber in the order the receiver emitted them.
  `mergeSequential` keeps the order within a source.

## Domain, State & Orchestration

None. No order state, state machine or validation is involved. The errors are unchanged:
- oms-core unreachable during the snapshot: the stream ends with that error.
- Subscriber overflow: `IllegalStateException` and the metric.

## Alternatives & Decisions

- **Decision: remove the replay rather than tune it.**
  - Rejected: a smaller or time-limited replay (`replay().limit(Duration)`). It still re-sends
    deleted orders inside the window, and still loses events when a snapshot read outlasts it.
  - Rejected: keeping the replay but filtering replayed events against the snapshot. Events for
    orders missing from the snapshot (the deleted ones, and the ones beyond the limit) cannot be
    told apart from new orders.
- **Decision: `Flux.mergeSequential(snapshot, live)` to attach live first.**
  - Rejected: subscribing a hand-made per-subscription `Sinks.many().unicast()` before the snapshot.
    It is more code doing what `mergeSequential` already does, with the same buffering.
  - Rejected: `live.replay()` / `cache()` per subscription. It keeps every event for the life of the
    subscription, unbounded.
- **Decision: `multicast().directBestEffort()` for the shared sinks.**
  - Rejected: `multicast().onBackpressureBuffer()`. It buffers up to 256 events while no one is
    subscribed and hands them to the first subscriber, which is a smaller version of the same
    memory. One slow subscriber would also stall all the others.
  - Rejected: `multicast().directAllOrNothing()`. It drops an event for everyone when one subscriber
    lacks demand.
  - Demand is always present here because `boundedForSubscriber` buffers per subscriber.
- **Decision: `latest` for both receivers in the base properties**, not a second per-topic override.
  It is one rule, matching the reason SPEC-0071 gave for executions: history comes from the
  snapshot.
- **Dependencies / build:** none added or changed (P-17).

## Risks & Mitigations

- **The overflow bound now also covers the snapshot read.**
  - A subscriber whose snapshot takes long while more than `max-pending` (10,000) matching events
    arrive is cut off with an error.
  - Before, such events were simply lost beyond the 100 replayed.
  - Acceptable and observable through the overflow metric. The blotter's Retry reloads. Covered by
    AC-7.
- **Events during the snapshot read are held in memory per subscriber.** Bounded by `max-pending`
  as above, and released when the subscriber cancels, because `mergeSequential` cancels both
  sources.
- **An event emitted while a subscriber is connecting can be missed by `directBestEffort`.** This is
  the same window as with any hot source.
  - The subscription is attached before the snapshot query is sent. `mergeSequential` subscribes
    the snapshot first, but the HTTP call is asynchronous, so the live subscription is in place
    long before rows return.
  - The snapshot's versions cover anything already committed.
- **A first start at `latest`** misses order messages published while the service was never running
  before. That history is in the snapshot by design.

## Test Strategy

All unit tests in `oms-streaming-service` (`./gradlew test`). They reuse the existing
`KafkaEventStreamProviderTest` harness: unicast record sinks, `ObjectDecoder`, mocked
`OmsQueryClient`, and `StepVerifier`.

To hold a snapshot "in progress", the test returns rows as
`Flux.just(rows…).delaySubscription(gate.asMono())`, where `gate` is a `Sinks.Empty<Void>`. It then
emits records, then calls `gate.tryEmitEmpty()`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | KafkaEventStreamProviderTest#consumedEventsForOrdersMissingFromTheSnapshotAreNotSent | Emit order X events, then subscribe with a snapshot that lacks X. Expect snapshot rows and `SNAPSHOT_END`, then no X event (`expectNoEvent`). A newly emitted Y event arrives. |
| AC-2 | unit | KafkaEventStreamProviderTest#consumedFillsMissingFromTheSnapshotAreNotSent | Same as AC-1 on `executions.stream` with a fill. |
| AC-3 | unit | KafkaEventStreamProviderTest#liveOnlySubscriberGetsNoEarlierEvents | For both routes, with `liveOnly()`: events emitted before subscribing never arrive, and one emitted after does. |
| AC-4 | unit | KafkaEventStreamProviderTest#orderEventsDuringTheSnapshotReadFollowSnapshotEnd | With the snapshot held by the gate, emit 150 order events newer than the snapshot's versions, then open the gate. Expect rows, `SNAPSHOT_END`, then all 150 in emission order. |
| AC-5 | unit | KafkaEventStreamProviderTest#fillsDuringTheSnapshotReadFollowSnapshotEnd | Same for fills: every fill emitted during the held snapshot and not in it follows `SNAPSHOT_END`. |
| AC-6 | unit | KafkaEventStreamProviderTest#eventsDuringTheSnapshotReadAtOrBelowItsVersionAreDropped | During the held snapshot, emit A@2, A@3 and A@4, where the snapshot shows A@3, and a fill at or below its snapshot version. Only A@4, and the newer fill, follow `SNAPSHOT_END`. The existing `snapshotDeduplicatesLiveEventsPerOrderByVersion` and `liveFillAtOrBelowTheSnapshotVersionIsNotEmitted` still pass. |
| AC-7 | unit | KafkaEventStreamProviderTest#overflowDuringTheSnapshotReadEndsTheStream | `maxPendingPerSubscriber` 5, held snapshot, emit 50 events, request nothing, then release. The stream errors with `IllegalStateException` and the overflow counter for `orders.stream` is 1. The existing `slowSubscriberOverflowEndsTheStream` and `subscriberThatKeepsUpIsNotCutOff` still pass. |
| AC-8 | unit | KafkaConfigTest#bothReceiversStartAtLatest | `receiverOptions("oms_orders", …)` and `executionReceiverOptions(…)` both have `auto.offset.reset=latest`. It replaces the "orders unchanged" assertion in `executionReceiverReadsOmsExecutionsFromLatest`. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched |
| P-02 | Specification before code, generated models only | n/a | No API or message change |
| P-03 | Never edit generated code | comply | Only hand-written classes in oms-streaming-service change |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No order state change; oms-core untouched |
| P-06 | Kafka only through the transactional outbox | n/a | The streaming service only consumes; no producer added |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | comply | Per-subscription version de-duplication kept and now also covers events during the snapshot read (AC-6); redelivery after the snapshot is still upserted by the client, as documented |
| P-09 | Commands and queries stay separate | comply | The snapshot still reads only the query API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions |
| P-11 | Layering and conventions | comply | Changes stay in the existing provider and config classes, in the existing structure |
| P-12 | Jackson 3 only | n/a | No JSON binding code touched |
| P-13 | Errors and validation follow the framework specs | comply | The existing stream errors (oms-core down, overflow) are unchanged; nothing swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | One named unit test per AC, written before the change (Test Strategy) |
| P-15 | Observability | comply | Overflow metric and WARN log unchanged and now also cover the snapshot window; SLF4J only |
| P-16 | Security | n/a | No input boundary, secrets or entitlements touched |
| P-17 | Simplicity and dependencies | comply | Reactor operators already on the classpath; dead config removed; no new dependency |
| P-18 | Modules build standalone | comply | Only oms-streaming-service changes; its `./gradlew check` runs in verify |
| P-19 | Documentation follows behaviour | comply | Both KB pages below are updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/context/streaming-service.md`
  - Holds nothing between subscriptions: no replay of past events.
  - The live part is attached before the snapshot read, and events from that window follow
    `SNAPSHOT_END`, de-duplicated against the snapshot.
  - Both receivers start at `latest` without a committed offset.
- `oms-knowledge-base/capabilities/real-time-streaming.md`
  - Replace "The live sink replays its last events to a new subscriber…" with the attach-first
    behaviour.
  - Note that the `max-pending` bound applies from subscription time.
