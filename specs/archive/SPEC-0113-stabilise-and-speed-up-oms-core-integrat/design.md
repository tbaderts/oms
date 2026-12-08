# Design — SPEC-0113: Stabilise and speed up oms-core integration tests

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

All paths below are under `oms-core/src/test/java/org/example/oms/integration/` unless they say
otherwise. Line numbers are those of the working tree on 2026-12-06.

## Context

### How the integration suite runs today

- `integrationTest` runs every `@Tag("integration")` class in **one fork, one class at a time**
  (`oms-core/build.gradle` lines 198–216, 2 GB heap). Spring's context cache keeps up to 32 contexts.
  Spring Framework 7.0.8 pauses a cached context that is not in use and restarts it on reuse. oms-core
  relies on that already: `Leadership` (`src/main/.../service/leadership/Leadership.java` lines 45–51)
  gives up its roles when its context is paused, so a paused context neither drains the outbox nor
  holds a leadership lock.
- `AbstractKafkaPostgresIntegrationTest` starts one Postgres and one Kafka per JVM (lines 46–62,
  138–142). Its `@DynamicPropertySource registerCommonProperties` (lines 193–203) registers the
  shared properties. A subclass can ask for a **world of its own** through `isolate(name, topic)`
  (lines 188–191): database `oms_<name>` in the same container (`isolatedDatabaseUrl`, lines
  150–165), its own command topic and, by convention, its own consumer group.
- `AbstractFillFlowIntegrationTest` adds order and fill helpers. Its 15 s `TIMEOUT` (line 41) bounds
  `awaitUntil` (lines 147–156, `Thread.sleep(100)` at 153). `send` waits 10 s for the broker
  (line 131). `@BeforeEach setUpCommands` (lines 52–55) builds a new command producer for every test
  through `TestCommands.commandTemplate` (`TestCommands.java` lines 79–83). That method creates a new
  `DefaultKafkaProducerFactory` and never closes it.
- `AbstractArchiveIntegrationTest` waits 60 s for replication (`REPLICATION_TIMEOUT`, line 66,
  `Thread.sleep(100)` at line 74) and sleeps 5 ms in `closedFilledOrder` (line 45).
- `TestWindows` (SPEC-0091) defines `SETTLE` 500 ms, `QUIET` 1 s and `CATCH_UP` 30 s, and the
  `QuietWatch` helper. Its rule R3 still allows a fixed "few more polls" sleep of `QUIET`.

### The baseline: 49 cached contexts

`baseline-2026-12-06-context-starts.txt` lists one cached-context start per distinct context. Each
start is caused by one of the following:

| Group | Contexts | Classes (cause of the separate context) |
|---|---|---|
| Default world | 1 | `LoggingConfigTest` and about 50 more classes with no own configuration |
| Kafka-off, own Postgres container | 12 | `CommandLog` (`@MockitoSpyBean CommandLogRepository`), `DuplicateCommand`, `EventSourcing`, `ExecutionLifecycle`, `OrderCommandQuery`, `OrderEventQuery`, `OrderLifecycle`, `OrderRepositoryTree`, `OrderSpecifications`, `OrderTreeQuery`, `QuerySearchVersion` (`@MockitoSpyBean OrderEventRepository`), `replay.ReplayHarness`. Each declares its own `@DynamicPropertySource` pointing at its own `@Container`, with `kafka.enabled=false` |
| Kafka-off, upgrade from a seeded tag | 7 | `CommandIdBackfillMigration`, `ExecutionInstrumentMigration`, `ExecutionLifecycleMigration`, `OrderTreeMigration`, `OutboxDeadLetterMigration`, `PartitionMigration`, `UnifiedOrderVersionMigration`. Each migrates its own container to a tag and seeds legacy rows before Spring starts |
| Kafka-off, fresh schema | 1 | `LiquibaseMigration` (asserts a freshly migrated, empty database) |
| Kafka-off, isolated database | 3 | `FillWriteSet` (`writeset`, SQL counter, statistics, pool 3), `PooledSequence` (`pooled`, SQL counter, pool 3), `OutboxClaim` (`claim`) |
| Kafka, default database with a spy | 3 | `Projection` (spy `OrderExecutionProjection`), `OutboxRedrive` (spy `MessagePublisher`), `OutboxDeadLetter` (spies `MessagePublisher`, `OutboxDeadLetterPublisher`) |
| Kafka, isolated world | 15 | `isolate(...)`: `CommandAuthorization` (authz), `CommandErrorPolicy` (policy, spy `CommandDispatcher`), `CommandRetryBudget` (budget, spy `CommandDispatcher`), `DeadLetterReader` (dlt_reader), `EventLogReconciler` (reconcile, sample sizes), `EventMetadata` (metadata), `ExpectedVersion` (expected), `OutboxInspector` (outbox_inspector), `OutboxNudge` (nudge, `@TestPropertySource` poll 10 s and batch 5), `PipelineTracing` (pipeline_tracing, `@Import` and tracing properties), `PointerOutbox` (pointer), `ProjectionSchemaEvolution` (schema), `QueryProfile` (query_profile), `SnapshotUpcast` (snapshot_upcast), `TwoInstance` (two) |
| Kafka, archive world | 4 | `archiveWorld(...)`: `Replica` (replica_it), `RetentionJob` (retention_it), `QueryServiceReplica` (query_replica), `RetentionLeadership` (retention_lead, retention properties) |
| Kafka, other properties | 3 | `OtlpExport` (OTLP exporter and its own topic), `PreTradeLimitPriceService` (`@TestPropertySource` stub off, price-service URL), `PerVenueEndOfDay` (`@TestPropertySource` calendars, shared with `TradingCalendarIntegrationTest`) |

The 18 programmatic instances (`Started GradleWorkerMain`) are `SecondInstance`, `QueryInstance` and
`ReplayTarget` contexts that tests start on purpose: 7 in `TwoInstance`, 4 in `ReplayHarness`, and 1
each in `OperatorAccess`, `OrderVersionTwoInstance`, `OutboxHoldTwoInstance`, `QueryProfile`,
`QueryServiceReplica`, `RetentionLeadership` and `TradingCalendar`.

### Why the five classes fail under load

The test-case timings in the baseline TSV show that the classes pass in about 1 s per test when the
machine is idle. Reading the sources gives four root causes, most of them shared:

1. **Consumers that read a shared topic from its beginning, against a short wall-clock deadline.**
   The outbound topics (`orders`, `oms_executions`, `oms_order_executions`) are shared by every world.
   By the time a class late in the alphabet runs, they hold the records of every earlier class. A
   consumer started at `earliest` must deserialize that whole backlog before it reaches the record
   it waits for. This explains why the failures happen in a full run and not alone.
2. **A cold, leaked command producer per test.** `setUpCommands` creates a new idempotent producer
   for every test of the about 40 fill-flow classes and never closes it. Each first `send` pays for
   metadata and `InitProducerId` under the inherited `max.block.ms` of 10 s
   (`src/main/resources/application.yml` line 93), and the `.get(10, SECONDS)` adds a 10 s bound.
   The leaked producers (several hundred sender threads by the end of a run) add to the load.
3. **Fixed deadlines and fixed sleeps** that are generous idle and tight under load.
4. **A precondition left to chance** in `contentionLeavesNothingDeadLettered`.

## Approach

There are four parts, all in oms-core test sources, scripts and the knowledge base:

- **A.** One shared condition-wait helper and the `TestWindows` constants.
- **B.** A root-cause fix per flaky class.
- **C.** Context reuse, through shared "worlds".
- **D.** The load harness and the measurement script.

```mermaid
flowchart LR
  subgraph support["test support (org.example.oms.integration)"]
    TW[TestWindows<br/>PATIENT, REPLICATION, QUIET, SETTLE, ...]
    AW[Await<br/>until / holdsFor<br/>the one Thread.sleep]
    TC[TestConsumers<br/>atEnd / first / collect / readFor / count]
    CMD[TestCommands<br/>one command producer per JVM]
  end
  subgraph worlds["context worlds (bases)"]
    DEF[AbstractKafkaPostgresIntegrationTest<br/>default world]
    SPY[AbstractSpiedWorldIntegrationTest]
    ISO[AbstractSharedWorldIntegrationTest]
    ARC[AbstractSharedArchiveWorldIntegrationTest]
    OFF[AbstractKafkaOffIntegrationTest]
    SQL[AbstractSqlCountingIntegrationTest]
  end
  AW --> TW
  TC --> AW
  worlds --> AW
  H[scripts/integration-load-harness.ps1] -->|gradlew integrationTest --tests| worlds
  R[scripts/integration-run-report.mjs] -->|reads| X[(build/test-results/integrationTest/*.xml)]
```

### A. Waiting: `Await`, `TestConsumers` and `TestWindows` (AC-3, AC-7)

**`TestWindows`** keeps `SETTLE`, `QUIET` and `QuietWatch`, and gains named constants. Every wait in the
named classes and their support uses one of them:

| Constant | Value | Use |
|---|---|---|
| `PATIENT` | 60 s | Deadline of every positive wait: a command applied, a record published, a leader elected. It returns as soon as the condition holds, so it costs time only on failure (proposal OQ 4). |
| `REPLICATION` | 120 s | Deadline of every wait on the archive replica, initial table sync included. Replaces `REPLICATION_TIMEOUT` (60 s) and the 15 s heartbeat waits. |
| `CATCH_UP` | 60 s (was 30 s) | How long a `QuietWatch` reader may take to catch up |
| `SETTLE` | 500 ms | Unchanged (R1) |
| `QUIET` | 1 s | Unchanged (R2): a watched "nothing happens" window |
| `HEARTBEAT_QUIET` | 2 s | Twice the replica heartbeat's 1 s interval (R2), for the window in `ReplicaIntegrationTest` |
| `POLL_STEP` | 100 ms | The step between two evaluations of a condition |
| `GTD_LEAD` | 5 s | How far ahead of its creation a GTD order in `TwoInstance` is due |
| `HANDOVER` | 10 s | SPEC-0048's promise, asserted on the relay handover only: from the old leader's release of the lock (its `close()` has returned) to the new instance holding leadership (D12) |
| `NUDGE_POLL_MS` | `600_000L` (a compile-time constant) | The relay poll interval of the nudge world: 10 times `PATIENT`, so a publication within `PATIENT` cannot be the poll |

Rule R3 is replaced by: *"a negative window is watched with `Await.holdsFor`, never slept through"*.
R1 and R2 stay.

**`Await`** is a new package-private final class with two methods. It holds the only
`Thread.sleep(` in the named classes and their support, in one private `pause()`:

```java
/** Polls until the condition holds; fails naming the condition and the deadline. */
static void until(String what, Duration within, BooleanSupplier condition) throws InterruptedException
// on timeout: AssertionError("Timed out after " + within + " waiting for: " + what)

/** Watches that the condition holds for the whole window; fails at once when it breaks. */
static void holdsFor(String what, Duration window, BooleanSupplier stillTrue) throws InterruptedException
// on a break: AssertionError("Stopped holding after " + elapsed + " of the " + window + " window: " + what)
```

`until` evaluates the condition once more after the deadline before it fails, so a slow last
evaluation cannot cause a false timeout. Both methods measure time with `System.nanoTime()`.

**`TestConsumers`** is a new package-private final class. It replaces the hand-written polling loops
in the named classes:

- `atEnd(ConsumerFactory<Object,Object>, String topic)` subscribes a consumer with a random group and
  Avro values. It waits with `Await.until(..., PATIENT, ...)` until partitions are assigned, then calls
  `position()` on every assigned partition. Its position is therefore fixed at the topic's end before
  the test acts, and it never reads the backlog (root cause 1).
- `first(consumer, Predicate<Object>, String what)` returns the first matching value within `PATIENT`.
- `collect(consumer, Predicate<Map<K,List<V>>> done, ...)` reads until `done` holds within `PATIENT`,
  then `SETTLE` more (R1).
- `readFor(consumer, window)` reads for a window and returns everything it read.
- `count(String topic, Predicate<ConsumerRecord> which)` counts the matching records on a topic from
  its beginning. It assigns the partitions explicitly and returns 0 when the topic does not exist.

Every positive deadline in these methods is `PATIENT`. The `consumer.poll(...)` timeouts inside them
are poll timeouts (`POLL_STEP`), not deadlines (AC-3).

**`TestCommands.commandTemplate`** returns one `KafkaTemplate` per JVM for each producer
configuration, kept in a `ConcurrentHashMap`. Its factory is destroyed by a JVM shutdown hook. The
configuration adds `max.block.ms = PATIENT`, `delivery.timeout.ms = PATIENT` and
`request.timeout.ms = PATIENT / 2` (Kafka requires the delivery timeout to cover the request
timeout; the application's error-policy window is a 4 s delivery timeout, which a send under load
outlasts). These are this test producer's only; the application's producer and `application.yml`
are unchanged. The template stays the same object across tests and classes, so
the producer is warm after its first send and nothing leaks (root cause 2). The other callers
(`CommandListenerKafka`, `ExchangeWorkflow`, `OrderExecutionPublication`, `OtlpExport`,
`PreTradeLimitKafka`) benefit without change.

**Support classes:**

| Class | Change |
|---|---|
| `AbstractFillFlowIntegrationTest` | `TIMEOUT = TestWindows.PATIENT` (kept as an alias for the about 40 subclasses). `awaitUntil(condition, description)` delegates to `Await.until(description, PATIENT, condition)`. `send` waits `.get(PATIENT)`. `setUpCommands` takes the shared template. |
| `AbstractArchiveIntegrationTest` | `awaitReplicated` uses `Await.until(orderId + " replicated", REPLICATION, ...)`. `REPLICATION_TIMEOUT` is removed. The `Thread.sleep(5)` (line 45) becomes `Await.until("the clock passed the fill", PATIENT, () -> Instant.now().isAfter(filledAt))`, where `filledAt` is read before `endOfDayService.run(Instant.now())`. That keeps its purpose: end of day must run strictly after the fill. |
| `AbstractKafkaPostgresIntegrationTest` | `createOutboundTopics` waits `.get(PATIENT)` (line 173) |

### B. Per flaky class: root cause and fix

| Class | Root cause (file:line) | Fix |
|---|---|---|
| **OutboxNudge** | **(a)** `subscribedToOrders` starts at `earliest` (`OutboxNudgeIntegrationTest.java:107`), so `eventIds` must read every earlier class's `orders` records within the literal 5 s (lines 72 and 99). The measured `elapsedMs < 1_000` (lines 68, 73, 76) includes that backlog and the consumer's pace, so it is a wall-clock bound that fails under load. **(b)** The 10 s poll (line 37) is too close to any load-tolerant deadline to tell the nudge from the poll. **(c)** `createLiveOrder` uses the cold producer (root cause 2). | `TestConsumers.atEnd(consumerFactory, "orders")` opened before the commit. `eventIds` becomes `TestConsumers.collect(...)` with `PATIENT` and `SETTLE`. `@TestPropertySource(properties = {"kafka.outbox.poll-interval-ms=" + TestWindows.NUDGE_POLL_MS, "kafka.outbox.batch-size=5"})`. The `< 1 s` assertion is replaced by a structural one: after the records arrived, `assertTrue(System.currentTimeMillis() - applicationContext.getStartupDate() < NUDGE_POLL_MS)`. The relay polls once at start-up and next only `NUDGE_POLL_MS` later, so every record seen before then was published by the nudge, not by the poll. `backlogLargerThanABatchDrainsInOneGo` keeps its "all twelve, in order" assertion. Its message says "before the next poll" instead of "within 5 s". |
| **Replica** | **(a)** The heartbeat waits (`awaitReplicaHeartbeatAfter`, `ReplicaIntegrationTest.java:101-110`) use the inherited `awaitUntil`, which is bounded by the fill-flow `TIMEOUT` of 15 s, not by the replication budget. A new subscription's initial sync of `replication_heartbeat` under load takes longer than that. **(b)** `Thread.sleep(2000)` (line 81) is a negative window that is slept through. **(c)** `closedFilledOrder` waits 15 s for each of LIVE, FILLED, CLOSED and outbox drained (`AbstractArchiveIntegrationTest.java:42-49`), with the cold producer. | Heartbeat waits use `Await.until(..., TestWindows.REPLICATION, ...)`. Line 81 becomes `Await.holdsFor("the replica's heartbeat table stays empty before the refresh", TestWindows.HEARTBEAT_QUIET, () -> replicaHeartbeats() == 0)`, followed by the existing assertion. The support fixes in A give `closedFilledOrder` `PATIENT` and a warm producer. The class moves to the shared archive world (C). |
| **TwoInstance** `#exactlyOneRelayLeaderAndTakeover` | **(a)** `subscribed` starts at `earliest` (`TwoInstanceIntegrationTest.java:479`), so `awaitPublished` (lines 152 and 164) reads the whole shared `orders` topic within 10 s. **(b)** One 10 s budget (lines 160–164) covers the follower taking the lock, the cold start of its brand-new producer and reading the backlog. **(c)** `waitFor(..., Duration.ofSeconds(10))` for the first leader (line 146) is a fresh context's first poll under load. **(d)** `Thread.sleep(1_000)` (line 153). | Consumers come from `TestConsumers.atEnd`. `awaitPublished` becomes `TestConsumers.first(..., PATIENT)`. Both leadership waits use `Await.until(..., PATIENT, ...)`. Line 153 becomes `Await.holdsFor("the first instance stays the only relay leader and the follower drains nothing", QUIET, () -> relayLeader(first) && !relayLeader(follower) && drains(follower) == 0.0)`. The takeover is split (D12): `stopped` is taken when `first.close()` has returned, so the lock is released. The test then waits with `Await.until(..., PATIENT, ...)` for `relayLeader(follower)` and asserts `handover <= TestWindows.HANDOVER` (10 s), with the measured handover in the message. Only the end-to-end part (the follower's first send and the record read) uses `PATIENT`. |
| **TwoInstance** `#contentionLeavesNothingDeadLettered` | **(a) Chance.** Lines 330–333 assert that *some* order's event ids came out of version order. That holds only if the two instances' pooled-lo blocks of `order_event_seq` (`OrderEvent.java:52-55`, allocation size 50) interleave on one order during the concurrent phase, which depends on scheduling. **(b) Backlog.** `recordsByOrder` (lines 502–514) reads all three outbound topics from `earliest` within 30 s, and line 364 reads `oms_executions` from `earliest` again, once per order (11 times). **(c) A vacuous check.** `deadLetters("commands-two.DLT")` (line 319) reads a topic nothing writes to. The command DLT is `<topic>.oms-core.DLT` (`oms-kafka-errors` `DeadLetters`, line 62). The topic is never created, so the count is always 0. **(d)** Literal deadlines: 60 s at line 306, 3 s at line 545, and `awaitUntil` at 15 s (line 312). | **(a) Deterministic interleaving.** Before the concurrent phase, the test creates one more live order, `interleaved` (account `ACC-INTERLEAVE`, quantity 50). It applies fills of 10 to it alternately through this context's `CommandDispatcher` and the second instance's (`CommandOrigin.rest`), at most 4 fills, until `eventIdsOutOfVersionOrder(interleaved)` holds. Then it asserts that precondition outright. Why this always works: each instance draws event ids from its own block of 50, and the two blocks are disjoint. In the alternating sequence A, B, A, B, A, B, one of the pairs (B then A, or A then B) is descending unless the writer has crossed into a new block above the other's; in 3 writes each, an instance crosses at most once, so 6 writes cannot all rise (4 could: corrected on review, see "Changed during implementation (T-20)"). The order is added to `all`, so every ordering assertion runs on an order known to be out of order. `hot` and `spread` are unchanged (1000 = 50 Kafka + 50 direct fills of 10). The chance assertion at lines 330–333 is replaced by this precondition. **(b)** Three `TestConsumers.atEnd` consumers (`orders`, `oms_executions`, `oms_order_executions`) are opened before any order is created. `recordsByOrder` collects from them until the expected counts arrive (`PATIENT`), then `SETTLE` more. The execution check at line 364 reuses the `oms_executions` records already collected. **(c)** `deadLetters` reads `DeadLetters`-derived `commands-two.oms-core.DLT` through `TestConsumers.count` and is watched: `Await.holdsFor("nothing on " + dlt, QUIET, () -> count(dlt) == 0)` (D14). **(d)** `PATIENT` everywhere. |
| **TwoInstance** (the other tests) | `fill.get(30, SECONDS)` (line 124) and `allOf(...).get(30, SECONDS)` (line 211). `dueAt = now + 3 s` (line 198) is shared by three creations: under load a creation can arrive after the due time and be refused (SPEC-0089). `waitFor(..., 15 s)` (lines 203–204 and 255). `Thread.sleep(QUIET)` (lines 205 and 256). | `PATIENT` for every future and wait. Each GTD order is due `Instant.now().plus(GTD_LEAD)`, computed just before its own creation. Line 205 becomes `Await.holdsFor("at most one instance expires orders", QUIET, () -> expired(a) == 0 \|\| expired(b) == 0)`. Line 256 becomes `Await.holdsFor("at most one instance samples", QUIET, () -> sampled(a) == 0 \|\| sampled(b) == 0)`. `waitFor` (lines 467–475, `Thread.sleep(100)`) is deleted in favour of `Await.until`. |
| **PointerOutbox** | **(a)** Kafka send timeouts in a full run: `createLiveOrder` sends `OrderAcceptCmd` through a new, leaked producer under `.get(10, SECONDS)` (`AbstractFillFlowIntegrationTest.java:54, 131`), root cause 2. That hits the 3 tests that create orders while other classes' producers have leaked. **(b)** `subscribed` (lines 393–403) uses `latest` without fixing the position, so the reset to the end can happen after the test's own record was produced. **(c)** `Thread.sleep(QUIET)` (line 266). **(d)** Hand-written `awaitRecord` and `records` loops (lines 405–424). | A gives the shared warm producer and `PATIENT`. `subscribed` becomes `TestConsumers.atEnd`, and `awaitRecord` and `records` become `TestConsumers.first` and `readFor(…, QUIET)`. Line 266 becomes `Await.holdsFor("the row behind the broken pointer stays unattempted", QUIET, () -> attempts(behindId) == 0)`. The class moves to the default world (C), and its `relay.stop()` and `relay.start()` still act on the only active relay there. |
| **Projection** | **(a)** `fill_writesOneViewRowMatchingItsOrderExecution` sends a Kafka fill through the cold producer (line 75, root cause 2), the reported send timeout. **(b)** `consumeUntil` (lines 149–166) reads `oms_order_executions` from `earliest` within the 15 s `TIMEOUT`, through the whole run's backlog. | A gives the warm producer and `PATIENT`. `consumeUntil` becomes a `TestConsumers.atEnd` consumer opened before the two fills, then `collect(... size == 2 ..., PATIENT)` with `SETTLE`, so a duplicate still shows in the existing `assertEquals(2, …)`. The class moves to the spied world (C). |

### C. Context reuse (AC-4)

Each **world** is one set of context-shaping configuration, declared once in a base class, so every
class in it has the same `MergedContextConfiguration` and shares one cached context. A class in a
world declares **no** `@DynamicPropertySource`, `@TestPropertySource`, `@MockitoSpyBean`,
`@MockitoBean`, `@Import` or `@ActiveProfiles` of its own. Spring keys the dynamic-property
customizer by the set of declaring methods, so methods inherited from one base share a key.

Spring runs `@DynamicPropertySource` methods subclass first and the top base last, and
`registerCommonProperties` reads `isolate(...)`. A world base that sits below
`AbstractKafkaPostgresIntegrationTest` can therefore call `isolate` from its own
`@DynamicPropertySource`, as subclasses do today.

**Worlds after the change (22 cached contexts, baseline 49):**

| # | World (base) | Classes | Configuration | Was |
|---|---|---|---|---|
| 1 | default (`AbstractKafkaPostgresIntegrationTest`, `AbstractFillFlowIntegrationTest`) | today's default classes, plus `CommandAuthorization`, `EventMetadata`, `ExpectedVersion`, `PointerOutbox`, `ProjectionSchemaEvolution` and `QueryProfile`, each with its `isolate` method removed | unchanged | 7 |
| 2 | spied (`AbstractSpiedWorldIntegrationTest extends AbstractFillFlowIntegrationTest`) | `Projection`, `OutboxRedrive`, `OutboxDeadLetter`, `CommandErrorPolicy`, `CommandRetryBudget` | `isolate("spied", "commands-spied")`, group `oms-spied`; package-private `@MockitoSpyBean` fields `commandDispatcher`, `messagePublisher`, `deadLetterPublisher`, `projection` | 5 |
| 3 | shared (`AbstractSharedWorldIntegrationTest extends AbstractFillFlowIntegrationTest`) | `DeadLetterReader`, `OutboxInspector`, `SnapshotUpcast` | `isolate("shared", "commands-shared")`, group `oms-shared` | 3 |
| 4 | archive (`AbstractSharedArchiveWorldIntegrationTest extends AbstractArchiveIntegrationTest`) | `Replica`, `RetentionJob`, `QueryServiceReplica` | `archiveWorld(registry, "archive")`; the three per-class `@AfterAll dropSubscription` calls are removed | 3 |
| 5 | Kafka-off (`AbstractKafkaOffIntegrationTest`, public) | the 12 Kafka-off classes listed above, plus `OutboxClaim` | database `oms_kafka_off` in the shared container (`isolatedDatabaseUrl`), `kafka.enabled=false`, `ddl-auto=validate`; protected `@MockitoSpyBean CommandLogRepository commandLogRepository` and `OrderEventRepository orderEventRepository`; their own `@Container` fields are removed | 13 |
| 6 | SQL-counting (`AbstractSqlCountingIntegrationTest`) | `FillWriteSet`, `PooledSequence` | database `oms_sqlcount`, `kafka.enabled=false`, `SqlCounter` statement inspector, `generate_statistics=true`, pool size 3 | 2 |
| 7–22 | unchanged, one each | `OutboxNudge`, `TwoInstance`, `EventLogReconciler`, `PipelineTracing`, `OtlpExport`, `PreTradeLimitPriceService`, `PerVenueEndOfDay` (+ `TradingCalendar`), `RetentionLeadership`, `LiquibaseMigration` and the 7 upgrade tests | their own configuration, as today | 16 |

Total: 6 + 16 = **22 contexts** (49 − 27). The AC allows 25, so there is a margin of 3.

**Why each merge keeps what the tests prove.** A class was isolated for one or more of these reasons.
The table gives what each reason becomes:

| Isolation reason (from the class javadoc) | Why it is safe after the change |
|---|---|
| "This context is the relay or scheduler leader of its world" (`PointerOutbox`, `ProjectionSchemaEvolution`) | Classes run one at a time, and Spring 7 pauses every other cached context, so `Leadership` released its locks there. The active context therefore leads its world. To make a regression of this loud, each class that moved for this reason asserts `leadership.holds(Role.OUTBOX_RELAY)` in a `@BeforeEach`, as `OutboxNudge` already does. |
| "The expiry job acts on every due order in the database" (`CommandAuthorization`, `EventMetadata`) | Expiring other classes' leftover due orders does not affect these classes, and `EndOfDayIntegrationTest` already runs end of day in the default world. `CommandAuthorization`'s `count(*) from orders` before and after (lines 156–161) stays sound: no other writer runs while a class runs. |
| "Its DLT and command log hold only its commands" (`ExpectedVersion`, `CommandRetryBudget`, `CommandErrorPolicy`) | Their reads are already keyed by order id or by record key. Literal topic names (`ExpectedVersion` line 125 `"commands-expected.DLT"`, `CommandRetryBudget` lines 66 and 84, `CommandErrorPolicy` line 59) are replaced by the context's `${kafka.command-topic}` and `DeadLetters`' naming. That also corrects `ExpectedVersion`'s vacuous DLT name (D14). |
| "Its spied dispatcher is the only consumer of its command topic" (`CommandErrorPolicy`, `CommandRetryBudget`) | The spied world has its own command topic and consumer group. While a spied-world class runs, only that context consumes `commands-spied`. Spies reset after each test (`MockReset.AFTER`). |
| "Its dead-letter topic holds exactly the records it produced" (`DeadLetterReader`, `recordsOn(DLT) == 3`) | In the shared world it is the only class that dead-letters commands. `OutboxInspector` and `SnapshotUpcast` dead-letter no commands. `COMMANDS` becomes the injected command topic. |
| Whole-outbox summary compared with the gauges (`OutboxInspector`) | Both sides read the same database at the same moment, so leftover rows count on both sides alike. `SnapshotUpcast` waits until its outbox rows are drained (line 304). `DeadLetterReader` stages no outbox rows that would stay. |
| "Projection rebuilds read every order's events" (`SnapshotUpcast`) | It goes to the shared world, not the default one. It is kept away from `EventLogReconciler`, whose absolute gauges could sample the legacy rows `SnapshotUpcast` writes, and from the default world's 8 `ProjectionRebuild` tests. |
| A query instance on the class's own primary (`QueryProfile`) | The query instance is pointed at the default database. The counts before and after (lines 119–158) are stable, and `pg_stat_activity` and `pg_locks` are filtered by `QueryInstance.APPLICATION_NAME`. |
| Kafka-off classes with their own container | Each class already wipes what it asserts on at `@BeforeEach` (`EventSourcing` 118–122, `OrderLifecycle` 103–105, `OrderSpecifications` 49, `OrderTreeQuery` 71, `OrderRepositoryTree` 50, `ReplayHarness` 93), or uses ids of its own. The fixed ids (`ORD-ES-1`, `ORD-LIFE-1`, `ORD-A`, `ORD-B`, `ORD-VER-1`, `ORD-VER-NONE`) do not collide. `OutboxClaim` gains `@BeforeEach outboxRepository.deleteAll()`. That states its precondition ("no relay claims anything but the test") explicitly: Kafka is off in this world, so there is no relay. `ReplayHarness` reaches the container through a public accessor on the base, because it is in package `replay`. |
| `FillWriteSet` and `PooledSequence` | Both already need the SQL counter and a pool of 3. `generate_statistics=true` is added for both: `PooledSequence` does not read the statistics. |
| Archive classes, one subscription each | The three share subscription `oms_history_archive`. Each asserts on its own order ids. `RetentionJob` already archives "whatever earlier tests left eligible" first (line 181), and `QueryServiceReplica` re-enables the subscription in `finally` (line 114). The per-class drops existed to free workers for later worlds; with fewer worlds that is no longer needed. |

**What stays separate, and why.**

- **`OutboxNudge`**: its poll interval is the subject of the test.
- **`TwoInstance`**: its second instance consumes the world's topic for the whole class.
- **`EventLogReconciler`**: absolute gauges over a random sample.
- **`PipelineTracing`** and **`OtlpExport`**: exporter beans and endpoints.
- **`PreTradeLimitPriceService`**: the reference-price stub is off.
- **`PerVenueEndOfDay`**: venue calendars, shared with `TradingCalendar`.
- **`RetentionLeadership`**: a retention schedule on two instances.
- **`LiquibaseMigration`**: asserts a freshly migrated, empty database.
- **The 7 upgrade tests**: each seeds legacy rows at a different tag before Spring starts.

**Container starts.** `LiquibaseMigration` and the 7 upgrade tests also stop starting their own
Postgres containers. Each takes a fresh database in the shared container,
`isolatedDatabaseUrl("mig_<name>")`, created empty once per JVM, and migrates it to its tag there.
This does not change their context count. It does remove their container starts from the wall time,
in addition to the 13 the Kafka-off world removes.

**The 18 programmatic instances** are unchanged, and none are added. They are what the
multi-instance tests are about. `QueryProfile`'s `QueryInstance` now reads the default database, and
`ReplayHarness`'s 4 `ReplayTarget`s use fresh databases in the shared container (`freshDatabase()`
through the accessor). The count stays 18, and AC-4 caps it at the baseline.

**The cache size** stays at Spring's default of 32: 22 contexts fit, so no context is evicted and
started again.

### D. Load harness and measurement script (AC-1, AC-2, AC-4, AC-5, AC-6)

**`oms-core/scripts/integration-load-harness.ps1`** follows `test-split-check.ps1`'s style.

- **Parameters:** `-Classes` (default: the five named classes, fully qualified), `-Tests` (one
  `--tests` filter that replaces `-Classes`), `-Runs` (default 5), `-Spinners` (default 8, the
  requester's load of 2026-12-08: 8 of the reference laptop's 16 logical processors), `-Out` (default `oms-core/build/load-harness/<UTC stamp>`).
- **Load:** it starts `-Spinners` hidden `node -e "for(;;){}"` processes, one busy-spinning thread each,
  and checks that they are alive before the first run.
- **Runs:** for each run it calls `gradlew -p oms-core integrationTest --rerun --tests <each>`, then
  reads `build/test-results/integrationTest/TEST-*.xml`. It records the Gradle exit code and the
  tests, failures, errors and skipped counts. It copies the XML to `<Out>/run-<n>/` and checks that
  every spinner is still alive.
- **Pass/fail:** a run passes only if:
  - Gradle exited 0;
  - every requested class or method has results;
  - there are more than 0 tests, with 0 failures, 0 errors and 0 skipped;
  - every spinner stayed alive.
- **Output:** a PASS/FAIL line per run and `<Out>/summary.tsv`. The spinners are stopped in `finally`.
  The exit code is 0 only if every run passed.
- **AC-1:** `powershell -File oms-core/scripts/integration-load-harness.ps1`
- **AC-2:** `... -Tests 'org.example.oms.integration.TwoInstanceIntegrationTest.contentionLeavesNothingDeadLettered' -Runs 10`

**`oms-core/scripts/integration-run-report.mjs`** follows `test-split-report.mjs`'s style.

- **Arguments:** `--results` (default `oms-core/build/test-results/integrationTest`), `--baseline`
  (the ticket's TSV), `--context-limit 25`, `--instance-limit 18`, `--wall-limit 720`, and
  `--list-contexts`.
- It reads every `TEST-*.xml` and prints PASS or FAIL for each check:
  - **Context starts.** It counts the lines matching `Started (\S+) in ([\d.]+) seconds` in each
    suite's `system-out`. A `GradleWorkerMain` line is a programmatic instance; any other name is a
    cached context. Each count must be at most its limit (AC-4).
  - **Wall time.** From the earliest suite `timestamp` to the latest `timestamp + time` (AC-5).
  - **Baseline cases.** Every baseline `class` and `test` ran exactly once, with no `failure`,
    `error` or `skipped` (AC-6). Extra cases are listed as information only.
  - **No automatic retry.** `oms-core/build.gradle` has no `org.gradle.test-retry`,
    `retry {`/`maxRetries` or `rerunFailingTestsCount`. `oms-core/src/test/**` has no
    `@RetryingTest` and no `junit-pioneer` (AC-6).
- The exit code is 0 only if every check passes.
- It is a new script and does not extend `test-split-report.mjs`, because that script's baseline
  format (`class#method\tseconds`) and limits belong to SPEC-0091 and stay valid as they are.

### What-Changes mapping

| Proposal bullet | Where |
|---|---|
| The five classes and their helpers wait on conditions; no `Thread.sleep`; `TestWindows` deadlines; watched quiet windows | A, B; checked by `WaitDisciplineTest` |
| `contentionLeavesNothingDeadLettered` sets up the interleaving | B, TwoInstance (a) |
| Classes share contexts | C |
| Load harness | D, `integration-load-harness.ps1` |
| Measurement script | D, `integration-run-report.mjs` |
| `delivery/testing.md` | Knowledge Base Updates |

## Contract Changes

None — no OpenAPI path or schema and no Avro schema changes. Only oms-core test sources, test
scripts and the knowledge base change.

## Data & Persistence

None — no entity, Liquibase changelog or migration changes. The tests create databases in the
Testcontainers Postgres as they do today (`isolatedDatabaseUrl`), and now use fewer of them
(`oms_kafka_off`, `oms_sqlcount`, `oms_spied`, `oms_shared`, `oms_archive`, `oms_mig_<name>`).

## Events & Messaging

None in production. In the tests:

- The worlds' command topics become `commands-spied` and `commands-shared`. `oms_archive` takes the
  archive world's `commands-archive`. Each world has its own consumer group (`oms-spied`,
  `oms-shared`, `oms-archive`).
- The outbound topics are unchanged. Test readers stop reading them from the beginning and read from
  the end (`TestConsumers.atEnd`).
- The test command producer is one per JVM, with `max.block.ms` and `delivery.timeout.ms` = `PATIENT`.

## Domain, State & Orchestration

None — no state machine, pipeline, validation or error-response change. One test changes its
precondition: `contentionLeavesNothingDeadLettered` drives fills through two instances in a fixed
alternation, through the existing `CommandDispatcher`.

## Alternatives & Decisions

- **D1 — One `Await` helper with a single `Thread.sleep`, and named `TestWindows` constants.**
  - *Rejected: Awaitility.* It would be a new test dependency (P-17) for two methods. Its failure
    messages would also need the same wrapping to satisfy AC-7.
  - *Rejected: lengthening only the literal deadlines.* That leaves the backlog reads and the sleeps,
    which are the root causes.
- **D2 — Readers start at the topic's end, with their position fixed before the test acts.**
  - *Rejected: per-world outbound topics.* `orders`, `oms_executions` and `oms_order_executions` are
    production topic names, configured with 3 partitions in the base (`OUTBOUND_TOPICS`). Renaming
    them per world would multiply the topic set and the context keys.
  - *Rejected: `earliest` with `QuietWatch`.* It still pays for the backlog.
- **D3 — One command producer per JVM, never closed by tests.**
  - *Rejected: one per class, closed in `@AfterAll`.* That would still mean about 40 cold starts, and
    the class lifecycle of the abstract base would need extra hooks.
  - *Rejected: raising `max.block.ms` in `application.yml`.* That is a production change, which is
    out of scope.
- **D4 — Worlds as base classes, not one universal context.**
  - *Rejected: putting every spy into the default world* to save one more context. That would put
    `CommandDispatcher` and `MessagePublisher` spies, and their invocation recording, into about 55
    classes, and widen the reach of a stub.
  - *Rejected: merging all isolated worlds into the default.* Global-state assertions
    (`EventLogReconciler` gauges, `LiquibaseMigration` emptiness, `DeadLetterReader`'s exact DLT count)
    would become order-dependent.
  - The chosen grouping reaches 22 with a margin of 3.
- **D5 — The upgrade tests keep one context each.**
  - *Rejected: one shared "upgrade" database seeded tag by tag.* It would couple 7 tests through one
    ordered fixture and change what each proves: a single upgrade from its own tag.
- **D6 — No custom JUnit `ClassOrderer`.** Pausing and resuming a cached context only stops and
  starts its lifecycle beans; it re-creates no beans. Grouping classes by world would be a new build
  setting (P-17) and would hide order dependence. Pause and resume costs already exist in the
  baseline.
- **D7 — The context cache size is not changed.** 22 contexts fit Spring's default of 32.
- **D8 — `OutboxNudge` proves "the nudge, not the poll" structurally.** Records arrived before the
  first poll after start-up could run (`NUDGE_POLL_MS` = 10 min), instead of within 1 s of
  wall-clock time.
  - *Rejected: keeping `< 1 s`.* It is a timing assertion that load breaks.
  - *Rejected: a production property to disable the poll.* That is a production change.
- **D9 — The `contentionLeavesNothingDeadLettered` precondition is established by alternating writes,
  not left to the concurrent phase.**
  - *Rejected: a smaller `allocationSize` for the test.* It needs a production mapping change.
  - *Rejected: writing ids directly.* That bypasses the pipeline whose ordering is under test.
- **D10 — The load is 8 busy-spinning processes** (requester decision, 2026-12-08, replacing the
  first assumption of one per logical processor, which throttled the 16-thread laptop until a
  container could not start; evidence `t18-aborted-16-spinners/`). It needs no
  second checkout or compose stack, and node is already a project tool.
- **D12 — SPEC-0048's 10 s takeover stays asserted on the handover itself** (requester, 2026-12-06).
  From the old holder releasing the lock (its context closed) to the new instance holding leadership
  must take at most `HANDOVER` = 10 s. The end-to-end part, the new leader's first send and the read
  of its record, gets `PATIENT`, because a cold producer and a starved consumer are not part of the
  promise.
  - *Rejected: relaxing the whole takeover to 60 s.* It would drop a production promise from the test.
- **D13 — `OutboxNudge` asserts "arrived before the next poll could run"** (requester, 2026-12-06),
  as D8 describes.
- **D14 — The dead-letter topic names in `TwoInstance` and `ExpectedVersion` are corrected** to
  `<command topic>.oms-core.DLT` (requester, 2026-12-06). If a corrected check finds real dead
  letters, that is a production bug. It is not masked, retried or loosened: the test stays red, it
  is recorded, the ticket is blocked with the reason, and the bug gets its own ticket.
- **Changed during implementation (T-9, T-13):** two assertions that depended on running in a
  context of their own were restated so that they hold in a shared world, without weakening them.
  - `CommandErrorPolicy` read committed offsets of the hard-coded consumer group `oms-policy`. It
    now reads the group the context is configured with (`oms-spied`). The check is the same.
  - `PooledSequence` asserted `last_value - 50 == first id`, which holds only while Hibernate's
    in-memory block is fresh. In the SQL-counting world, `FillWriteSet` may draw from the same
    sequences first. The pooled-lo property is now asserted from any starting point: the 60 ids are
    one contiguous run, and the sequence stands at the low end of the block that holds the last id
    (`max - 50 < last_value <= max`). A high-end optimizer would leave it at or above the last id.
    In the one case both would fit (`last_value == max`), the next row must cost no sequence call.
  - `TwoInstance` measures the handover in milliseconds (`long`), not as a `Duration`. The
    `WaitDisciplineTest` rule against literal `Duration` deadlines stays as strict as designed.
- **Changed during implementation (T-18):** the first AC-1 load runs showed a cause of flakiness the
  baseline had not: under a saturated CPU, the archive replica's Postgres container did not report
  ready within Testcontainers' default 60 s, and `ReplicaIntegrationTest`'s context failed to load.
  The shared Postgres, the Kafka broker and the replica now start with `TestWindows.CONTAINER_START`
  (3 minutes). It is a deadline for infrastructure, not a wait in a test, so no assertion is weaker.
  The load harness also keeps the machine awake while it runs (`SetThreadExecutionState`), because a
  suspend stalled an earlier attempt. AC-1 was then run again from scratch.
- **Changed during implementation (T-18, second finding):** `TwoInstance#schedulersRunOnTheLeaderOnly`
  scheduled its end-of-day cutoff 2 minutes ahead (truncated to the minute). Under load the first
  instance alone took 68 s to start, so the cutoff passed before the GTD orders were due, and end of
  day for that cutoff closed none ("the leader closed them" failed). The cutoff is now
  `TestWindows.CUTOFF_LEAD` (10 minutes) ahead: longer than the test can take, so the cron does not
  fire during it and the cutoff does not pass before the orders are due. No assertion changed.
- **Changed during implementation (T-20):** the Kafka-off and SQL-counting worlds (T-12, T-13) now
  set `oms.reconciliation.enabled=false`, as the default world always has. In the first full verify
  the cached Kafka-off context resumed with the scheduled event-log reconciler overdue. Its run
  replayed orders through the shared `orderEventRepository` spy while
  `QuerySearchVersion#search_readsTheVersionFromTheOrderWithoutQueryingTheEventLog` asserted no
  interactions on it. Evidence: `t20-failed-reconciler-in-kafka-off-world/`. No assertion changed.
  On review the Kafka-off world also sets `oms.end-of-day.enabled=false`, which `ReplayHarness` set
  before it joined the world. `TwoInstance`'s interleaving now allows six alternating fills, not
  four: four can all rise when each instance moves to a new id block once; six cannot (D9).
- **D11 — New scripts, no new dependency and no `build.gradle` change.** The harness is PowerShell and
  the report is node, like the existing `test-split-*` scripts (P-17).

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| **Shared contexts leak DB rows** between classes | Each world's classes assert only on their own ids, or wipe what they assert on at `@BeforeEach` (the table in C names each). Global-state assertions stay in classes that keep their own context (`EventLogReconciler`, `LiquibaseMigration`, the upgrade tests). Rows planted on purpose are still removed in `@AfterEach` (`PointerOutbox` lines 75–83, `OutboxRedrive` 77, `OutboxDeadLetter` 73). |
| **Kafka offsets** | A world's listener uses one consumer group across its classes, so committed offsets carry over and no command is consumed twice. Test readers use random groups and start at the end. A record left in retry when a class ends is applied to that class's order on resume, which no other class reads. |
| **Leadership** | Spring 7 pauses inactive contexts and `Leadership.stop()` releases their locks. Programmatic instances are closed in `finally` or `@AfterAll`, as now. `OutboxNudge` and `TwoInstance` keep worlds of their own. Classes that moved for leadership assert it in `@BeforeEach`, so losing the pause behaviour fails loudly, not silently. |
| **Meters** | Shared contexts accumulate counters. The moved classes already assert deltas (`ExpectedVersion` 111/121, `CommandErrorPolicy` 129/147, `CommandRetryBudget` 79, `OutboxDeadLetter` 117/135). Absolute gauges stay only where both sides of the comparison read the same state (`OutboxInspector`) or in a context of its own (`EventLogReconciler`). |
| **Spies** | `@MockitoSpyBean` resets after each test. Spies exist only in the spied and Kafka-off worlds, not the default. Stubbing a spy while relay threads call it is no riskier than today: the same classes stub the same beans. |
| **Static state** | The shared command producer is thread-safe and configuration-keyed. `SqlCounter` is reset by its tests as now. The `ISOLATED` thread-local is consumed per registration as now. |
| **Order dependence hidden by sharing** | Every moved class is run alone (`--tests`) and in the full run during implementation. The harness runs the named classes alone and together. Class order in a Gradle run is deterministic, so a red result reproduces. |
| **Longer deadlines hide a real slowdown** | Positive deadlines bound failures only. The baseline timings stay comparable through the report script. Production timing claims made by tests are listed for the requester (decision 1). |
| **A test now exposes a real production race**, for example the corrected DLT names finding real dead letters | As the proposal's deferred open question says, the ticket blocks, the race is filed as its own fix ticket, and `src/main` is not changed here. |
| **The archive merge** (subscription and worker life cycle) | It is the riskiest merge. If it cannot be made green without changing what a test proves, the three classes keep their own worlds. That gives 24 contexts, still within the AC's 25. That fallback is recorded in `design.md` if taken. |
| **The wall-time target is missed** | Estimate: about 130 s fewer context starts (27 contexts × 3.5–7 s), about 20 Postgres container starts removed (≈ 40–60 s), and no backlog reads. That gives about 650–700 s against the 720 s limit. If the measured run misses, the next step is to merge `PipelineTracing` and `OtlpExport` into one telemetry world (−1 context). It would be recorded as a decision here before it is done. |
| **The harness on Windows** | The spinners also compete with the Docker Desktop VM, which is the load the batch saw. The harness needs a quiet machine apart from its own load: no parallel spec session (project memory). |

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (harness) | `oms-core/scripts/integration-load-harness.ps1` (default: the five named classes, `-Runs 5`), running `OutboxNudgeIntegrationTest`, `ReplicaIntegrationTest`, `TwoInstanceIntegrationTest`, `PointerOutboxIntegrationTest`, `ProjectionIntegrationTest` | 5 consecutive runs under 8 spinners (8 of 16 logical processors), each with Gradle exit 0 and XML results showing tests > 0, 0 failures, 0 errors, 0 skipped. Spinners alive throughout. `summary.tsv` is the evidence. Within these runs, `TwoInstanceIntegrationTest#exactlyOneRelayLeaderAndTakeover` asserts the handover ≤ `HANDOVER` (10 s, D12), and `OutboxNudgeIntegrationTest#commitIsPublishedWithoutWaitingForThePoll` asserts arrival before the next poll (D13). |
| AC-2 | integration (harness + test) | `TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered`, run by the harness with `-Tests …contentionLeavesNothingDeadLettered -Runs 10` | 10 of 10 pass under load (8 spinners). Inside the test, after the alternating fills on `interleaved`, `assertTrue(eventIdsOutOfVersionOrder(interleaved))` holds before the concurrent phase, established by the test, not by chance. The corrected `commands-two.oms-core.DLT` check (D14) holds. |
| AC-3 | unit | `WaitDisciplineTest#onlyTheWaitHelperSleeps` and `WaitDisciplineTest#namedClassesUseTestWindowsDeadlines` (new, untagged, `org.example.oms.integration`, reads `src/test/java` like `KafkaClientCoverageTest`) | The first test: in the five named classes plus `AbstractKafkaPostgresIntegrationTest`, `AbstractFillFlowIntegrationTest`, `AbstractArchiveIntegrationTest`, the new world bases, `TestWindows`, `TestConsumers`, `TestCommands`, `SecondInstance`, `QueryInstance`, `ReplicaTestSupport` and `Await`, `Thread.sleep(` occurs exactly once, in `Await`. The second test: in the named classes, no `Duration.of…(` outside a `poll(...)` argument and no `get(<number>, TimeUnit…)`. Every deadline is a `TestWindows` constant. |
| AC-4 | integration (report) | `integration-run-report.mjs --context-limit 25 --instance-limit 18` over a full `./gradlew integrationTest` on an idle machine | Cached-context starts ≤ 25 (designed: 22) and `GradleWorkerMain` starts ≤ 18 (designed: 18). `--list-contexts` shows the worlds. |
| AC-5 | integration (report) | `integration-run-report.mjs --wall-limit 720`, same run | Earliest suite start to latest suite end ≤ 720 s |
| AC-6 | integration (report) | `integration-run-report.mjs --baseline specs/changes/SPEC-0113-…/baseline-2026-12-06-integration-tests.tsv`, same run | Each of the 502 baseline cases ran exactly once, with none failed, errored or skipped. No test-retry plugin or setting in `oms-core/build.gradle` and no `@RetryingTest` in the test sources. |
| AC-7 | unit | `AwaitTest#untilNamesTheConditionAndTheDeadline` and `AwaitTest#holdsForNamesTheConditionAndTheWindow` (new, untagged) | `Await.until("the never-true condition", Duration.ofMillis(300), () -> false)` throws an `AssertionError` whose message contains the description and `PT0.3S`. `holdsFor` with a condition that breaks names the condition and the window. |

Supporting tests (no AC of their own): every moved class runs green alone and in the full run, and
the `@BeforeEach` leadership precondition holds in `PointerOutbox` and `ProjectionSchemaEvolution`.
The four ArchUnit tests of SPEC-0109 stay as they are and run in `./gradlew test`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract file is touched |
| P-02 | Specification before code, generated models only | n/a | No API or message change; no model is written by hand |
| P-03 | Never edit generated code | n/a | Nothing under `build/generated*` changes |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No production state-change path changes; the tests that prove the event log (`EventSourcing`, `TwoInstance`) keep their assertions |
| P-06 | Kafka only through the transactional outbox | n/a | Production code is untouched, and `KafkaOutboxArchitectureTest` is unchanged. The only producer changed is the test command producer in `TestCommands`, test-only as today. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No changelog is added or edited. Test databases are still migrated by Liquibase; the upgrade tests still migrate to their tags first. |
| P-08 | Concurrency and idempotency are explicit | n/a | No production concurrency code changes. The contention test is strengthened: its out-of-order precondition is established, and its DLT check reads the real dead-letter topic. |
| P-09 | Commands and queries stay separate | n/a | No production change. `QueryProfile` still proves the query profile is read-only, now on the default database. |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No production change; the alternating fills go through `CommandDispatcher` and the pipeline |
| P-11 | Layering and conventions | comply | New test support (`Await`, `TestConsumers`, world bases) lives in `org.example.oms.integration` next to `TestWindows`, following its style. The SPEC-0109 ArchUnit rules scan production classes and are not changed or loosened. |
| P-12 | Jackson 3 only | comply | No new JSON code; the existing `tools.jackson` uses stay |
| P-13 | Errors and validation follow the framework specs | n/a | No API error or validation change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC maps to an automated check in Test Strategy. `AwaitTest` and `WaitDisciplineTest` are written before `Await` and the class edits. The harness and report script are the automated checks for AC-1, 2, 4, 5 and 6. No test case is deleted, skipped or weakened, and AC-6 proves it. |
| P-15 | Observability | n/a | No production flow changes. The test helpers report through assertion messages that name the condition and deadline (AC-7), not `System.out`. |
| P-16 | Security | comply | No secrets. The harness uses no credentials. Tokens still come from `TestJwtIssuer`, and moved classes that go through the real filter chain (`CommandAuthorization`) keep `noAmbientCaller()`. |
| P-17 | Simplicity and dependencies | comply | No new library, no build change and no new infrastructure. Two scripts in the existing style. The decisions D1–D14 record what was rejected. |
| P-18 | Modules build standalone | comply | Only oms-core test sources change; `cd oms-core && ./gradlew check` stays the gate, and no other module is touched |
| P-19 | Documentation follows behaviour | comply | `oms-knowledge-base/delivery/testing.md` is updated (below) |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/testing.md`, under "Unit and integration test tasks":
  - **Waiting.** Replace the `TestWindows` paragraph:
    - `Await.until` with `PATIENT` for positive waits, and `REPLICATION` for the replica;
    - `Await.holdsFor` for negative windows (R3 now: watched, never slept);
    - readers start at the topic's end (`TestConsumers.atEnd`);
    - one shared command producer per JVM;
    - no `Thread.sleep` outside `Await`, enforced by `WaitDisciplineTest`.
  - **Context worlds.** A new subsection:
    - the world table from this design;
    - the rule that an integration class declares no context-shaping annotation of its own but
      extends a world base;
    - the checklist for joining a world: assert on your own ids or wipe first, and assert meter
      deltas;
    - when a new world is justified, and that the count is checked by `integration-run-report.mjs`.
  - **Load harness and run report.** A new subsection: how to run `integration-load-harness.ps1`
    (AC-1 and AC-2 forms) and `integration-run-report.mjs`, and what each checks.
- No other page changes. No domain, lifecycle or production behaviour changes.
