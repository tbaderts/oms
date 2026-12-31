# oms-core architecture review, 30 December 2026

Reviewed at commit `6808d158`. Scope: `oms-core`, and `oms-kafka-errors` where oms-core uses it.

**How far to trust each finding.** This is a review of the code. Docker was not running, so no integration
test, load test or query plan was run. Each finding carries one of these labels:

- **Tested**: reproduced with a small program during this review.
- **Read**: follows from the code, not reproduced.
- **Estimated**: arithmetic on measured or configured numbers.

`TD-nn` is an entry in the
[technical debt register](../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md).
Findings without one are not in the register.

## 1. Summary

The design is sound. Every order change is one transaction that writes the state, an event with a full
snapshot, and the outbox rows. Order trees are serialised by a row lock, and failed messages are parked or
dead-lettered, not dropped. I found no path that silently loses an accepted command.

It is not ready for two things: running several instances, and the target load of 200 orders and 1,000
executions per second.

| # | Finding | Severity | Evidence | Ticket |
|---|---|---|---|---|
| 1 | With two instances, a refused replace can be missed, and the client order takes the new price | High | Read | T-1 |
| 2 | `orders.parent_order_id` has no index; every placement searches by it under the tree lock | High | Read | T-2 |
| 3 | Retention archives at most 28,800 orders a day, about 2.5 minutes of the target order rate | High | Estimated | T-3 |
| 4 | The outbox relay's best measured rate is below what the target load needs | High | Estimated | T-4 |
| 5 | Removing a field or type from a command contract makes old events unreadable | Medium | Tested | T-5 |
| 6 | A fill updates two rows twice; several other commands do the same | Medium | Read | T-6 |
| 7 | End of day closes orders one at a time | Medium | Read | T-7 |
| 8 | Dead letters expire after the broker's default of seven days, while the order stays held | Medium | Read | T-8 |
| 9 | Limits, accounts and instruments have no change history, and a limit decision does not record its inputs | Medium | Read | T-9 |
| 10 | Nothing in the database stops an update of `order_events` | Medium | Read | T-10 |
| 11 | No tool rebuilds `orders` and `executions` from the log | Medium | Read | T-11 |
| 12 | Replication factor defaults to 1, and nothing sets or checks `min.insync.replicas` | Medium | Read | T-12 |
| 13 | Null safety depends on convention: no static check, and most `orders` columns are nullable | Low | Read | T-13 |
| 14 | Small configuration traps: `retries: 10`, `open-in-view`, default poll settings | Low | Read | T-14 |
| 15 | The order's version has six names, `eventId` is not an event id, and `orderVersion` on an execution means two things | Medium | Read | SPEC-0190 |
| 16 | The projection table is written on every fill, but nothing in our repositories reads it | Medium | Read | T-15 (SPEC-0191) |

The register also holds seven High entries that belong in the same plan; see [section 10](#10-known-debt-that-belongs-in-the-same-plan).

**Suggested order:** T-1 and T-2 first, since both are small. Then the known correctness bugs TD-35, TD-37,
TD-38 and TD-39. Then T-15 before SPEC-0190, so
that the rename has less to change. Then the capacity work: T-6, T-4, T-3, T-7.

## 2. Your direct questions

### What is `txNr` for, and is a `version` field enough?

`txNr` **is** the version field. It holds the version of the order's latest event, and `orders` has no second
version column. A second field would duplicate it. Keep the number and rename the field to `version` (SPEC-0190).

It does four jobs:

1. It numbers the order's events 1, 2, 3 and so on, so a gap is detectable.
2. It catches concurrent changes: `(order_id, version)` is unique, so the second writer fails
   ([OrderEventAppender.java:154-196](../../oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java#L154-L196)).
3. It lets consumers order and deduplicate messages.
4. It lets a client send `expectedVersion` and read its own writes.

**Finding 15: the naming (Read).** The same number is called:

| Where | Name |
|---|---|
| `orders` | `tx_nr` |
| `order_events` | `version` |
| `outbox` | `aggregate_version` |
| `OrderMessage` (Kafka) | `eventId` |
| `Execution`, `OrderExecution` (Kafka) | `orderVersion` |
| Command API | `eventVersion`, `expectedVersion` |

SPEC-0088 documented this and deferred the rename because it breaks consumers. `eventId` is the most misleading,
because it is unique only within one order. The maintainer has since decided to clean up the names (SPEC-0190):

- An order and its events call it `version`. Everything that refers to an order's version calls it `orderVersion`.
- `eventId` becomes the real id of the `order_events` row, on every Kafka message that the event causes. The three
  messages of one fill then share one `eventId`; the client order has its own event and its own `eventId`.
- The two numbers answer different questions. `eventId` says which event caused a message, and is unique across orders.
  `version` says which state of the order it is, counts without gaps, and detects concurrent changes.

### Should an execution have its own version?

No. A fill, bust or correction always changes the order as well, so the order's version already numbers every change to
an execution. A correction does not overwrite the fill: it takes it out of force and adds a new execution. An own version
would be needed only if an execution could change without its order, for example by allocation or settlement.

The existing field is inconsistent, though. After a fill at version 3 and a bust at version 4, `orderVersion` is 3 in the
table and the query API, but 4 in the Kafka message. The streaming service has special handling for it. SPEC-0190 splits
it into three fields:

| Field | Meaning |
|---|---|
| `orderVersion` | The latest change to this execution, everywhere |
| `appliedAtOrderVersion` | When the fill was applied |
| `reversedAtOrderVersion` | From when it no longer counts; `bustedAtVersion` today |

### Does each entity carry the id of the event that created or altered it?

Orders and their executions do, through `(order_id, version)`. Reference data does not.

| Entity | Link to its event | Gap |
|---|---|---|
| `Order` | `txNr` is the last change; creation is always version 1 | None |
| `Execution` | `orderVersion` (applied), `bustedAtVersion` (reversed) | `orderVersion` differs from the Kafka message after a bust (finding 15) |
| `OrderExecutionProjectionRow` | `orderVersion` | None |
| `OutboxMessage` | `orderId` and `aggregateVersion` | None |
| `CommandLogEntry` | `commandId` and one `eventVersion` | Names only the addressed order's event, not those on its parent or children |
| `OrderEvent` | `commandId`, `correlationId`, `causationId`, `principal`, `source`, `causedByOrderId`, `causedByVersion` | None |
| `Account`, `AccountLimit`, `Instrument` | None | T-9 |

Do not order by the database id of the event as it is today. Ids are drawn in blocks of 50 per instance, so they are
not in commit order; finding 1 is a bug caused by that. SPEC-0190 lets the database number events one at a time. Within
one order tree the ids then rise in commit order, because its changes wait for the same lock. Across unrelated orders
they can still have gaps and appear slightly out of order.

**Resolved by SPEC-0190:** the names are as described in this section, and `eventId` is on all three messages. The rule
is recorded in [ADR-009](../../oms-knowledge-base/architecture/decisions/ADR-009-order-version-naming.md). Sections 2 to
10 describe the code as it was reviewed, with the old names.

## 3. Event sourcing, replay and audit

The OMS stores state and events side by side. It is not event-sourced in the strict sense: `orders` is the
source for commands, and `order_events` is a complete record beside it. For an OMS this is a reasonable choice.

**What works well**

- Each event has the full snapshot, the command and a field-level diff. An order at any version is one indexed
  lookup ([OrderReplayService.java:46](../../oms-core/src/main/java/org/omslab/core/service/OrderReplayService.java#L46)).
- Snapshots have a schema version and are upgraded when read.
- A reconciler compares `orders` with the log, and an alert fires on a mismatch.
- Refused and failed commands are kept with their payload in `command_log`.

**Finding 5: a changed command contract can make old events unreadable (Tested).** The snapshot is stored as
raw text and upgraded on read. The command next to it is mapped straight to the generated class
([OrderEvent.java:68-70](../../oms-core/src/main/java/org/omslab/core/model/OrderEvent.java#L68-L70)). I ran the
JSON mapper that Hibernate uses by default against stored-command JSON:

| Stored command | Result |
|---|---|
| Matches today's contract | Reads |
| Has a field the contract no longer has | `UnrecognizedPropertyException` |
| Has a type the contract no longer has | `InvalidTypeIdException` |

Loading the entity then fails, so the history API, replay and the projection rebuild fail for that order. So does
resolving a pending replace, which is on the command path. The outbox relay is safe, because SPEC-0142 made it
read the snapshot without the entity. No command has lost a field so far, according to the knowledge base, so
this is a trap and not a live fault. API contract changes are not checked for compatibility either (TD-31).

**Finding 10: the log is append-only by convention (Read).** No changelog revokes rights or adds a trigger
against updates, and the default database user is `postgres`. Anyone with the application's credentials can
rewrite history. The reconciler would notice only if the last snapshot no longer matched the order.

**Finding 11: replay is per order (Read).** The log has the data to restore `orders` and `executions`, but
nothing does it. If those tables were damaged, recovery would depend on a backup or on the replica. Nothing
republishes messages from the log either (TD-23).

**Finding 9: limit decisions cannot be reconstructed (Read).** `account_limit`, `account` and `instrument` are
updated in place, without history or author. When a create is accepted, the limit, the open exposure and their
time are not stored. "Why was this order allowed?" cannot be answered later.

## 4. Concurrency and scaling

**What works well**

- One rule for locks: the root of the tree first, then the member. That avoids deadlocks between parent and
  child.
- Lock waits stop after 3 s, statements after 30 s and idle transactions after 60 s.
- Scheduled jobs and the relay run on one leader, held by a PostgreSQL advisory lock.
- The market price is fetched before the transaction starts, behind a circuit breaker.

**Finding 1: a refused replace can be missed with two instances (Read).** When the venue has answered, the
client order's pending replace is resolved by asking whether a child refused *since the request*. "Since" is
tested on the event's database id
([OrderRepository.java:102-106](../../oms-core/src/main/java/org/omslab/core/repository/OrderRepository.java#L102-L106),
used in [PendingRequestResolver.java:84-100](../../oms-core/src/main/java/org/omslab/core/service/tree/PendingRequestResolver.java#L84-L100)).

An example of how it fails:

1. Instance A holds event ids 1 to 50. Instance B holds 51 to 100.
2. The client's replace arrives over REST at B and is stored as event 51.
3. The venue's refusal arrives over Kafka at A and is stored as event 10.
4. The query looks for a refusal with an id above 51, and finds none.
5. The client order is marked as replaced and takes the new price. The market order still has the old one.

With one instance the ids are in order, so this does not happen today. The knowledge base warns against ordering
by id in [order.md](../../oms-knowledge-base/domain/model/order.md#database-ids-are-not-in-commit-order), and
NFR-011 promises safe operation with several instances. No test in `TwoInstanceIntegrationTest` covers a replace.

**Finding 7: end of day is one long loop (Read).** Expiry and close send one command per order, one after
another, from lists loaded whole into memory
([EndOfDayService.java:100-133](../../oms-core/src/main/java/org/omslab/core/service/endofday/EndOfDayService.java#L100-L133)).
Even at 187 commands/s, the best rate measured with concurrent clients, one million orders take about 1.5 hours.

**Other limits**

- Commands from Kafka use one consumer per partition, six by default. 1,000 executions per second leaves 6 ms per
  fill on each partition. Raising the partition count later needs a drain, so choose it before go-live.
- Creates of one account queue on its limit row (TD-26). In the measured case, 107 of 137 ms was that wait.
- Fills of one client order are serial by design. A very active parent order is limited to one fill at a time.

## 5. Database writes on the critical path

This is the write set of one fill on a market order that belongs to a client order. It is derived from the code.

| Table | Inserts | Updates | Note |
|---|---|---|---|
| `executions` | 1 | 1 | The update only adds the event version |
| `orders` (market order) | | 1 | Writes every column |
| `orders` (client order) | | 2 | Saved, then saved again with the new `txNr` |
| `order_events` | 2 | | Snapshot, command and diff in each; 7 indexes to maintain, the primary key included |
| `order_event_keys` | 2 | | By trigger |
| `outbox` | 4 | | Each deleted again by the relay |
| `order_execution_projection` | 1 | | After a lookup; 5 indexes to maintain. Not needed (finding 16) |
| `command_log` | 1 | | |
| **Total** | **11** | **4** | plus 4 deletes, and 5 separate sequence calls |

At 1,000 fills per second that is about 11,000 inserts, 4,000 updates and 4,000 deletes per second. PostgreSQL can
do this on suitable hardware, but not with much to spare, and it has never been measured (TD-27, SPEC-0144).
**The transaction design scales. The current write set should be reduced first.** Findings 6 and 16 together bring a fill
to 10 inserts and 2 updates, and save a lookup.

**Finding 2: missing index on `parent_order_id` (Read).** No changelog creates one. These queries filter on it:

- Each placement: `countByParentOrderId` and `sumPendingIncreases`, neither of which has another usable index.
- Cancel and replace checks: `existsOpenChild`, `findOpenChildren`, `existsPendingChild`, `findPendingChildIds`.

They run while the root order is locked. Their cost grows with the whole table, so a small test database hides it.

**Finding 6: rows written twice (Read).** The order is saved and flushed before the appender sets its version, so
the next flush writes it again
([RippleToParentTask.java:135-139](../../oms-core/src/main/java/org/omslab/core/service/tree/RippleToParentTask.java#L135-L139)).
The same pattern is in `SaveOrderTask`, `FanOutToChildrenTask`, `PendingRequestResolver` and `PersistOrderTask`.
The version is known beforehand (`txNr + 1`), so one write is enough. For a fill this removes 2 of 4 updates.

**Finding 3: retention cannot keep up (Estimated).** A run archives up to 200 orders and starts 10 minutes after
the last one ended (`oms.retention.batch-size`, `interval-ms`). That is at most 28,800 orders a day. At 200 orders
per second that many arrive in 144 seconds, and each placement adds a market order. `orders` and `order_events`
would then grow without bound, which makes finding 2 worse and stops old partitions from being dropped.

**Smaller points**

- Lookups on `order_events` by order do not name a month, so each one probes every partition. The duplicate-command
  check could use `order_event_keys`, which is not partitioned.
- `idx_orders_state` is covered by the index on `(state, expire_time)` and can probably go.
- Keep `outbox_seq` unpooled. The relay reads in id order, and pooling would cause the inversions it guards against.

## 6. Exceptions and data loss

I read every place that catches a broad exception. All of them rethrow, record the failure or count it. The
important guarantees hold:

- A failure in a task rolls back the whole command. A fault is kept apart from a business refusal.
- The hold on an order tree is written before the dead letter is sent. If the database is down, the command is
  delivered again.
- A venue fact that the rules refuse is kept for an operator, not acknowledged and forgotten.
- The outbox parks a message that cannot be sent. It never skips it.

**Finding 8: dead letters expire (Read).** The dead-letter topics are created without a retention setting
([DeadLetterTopicProvisioner.java:135](../../oms-kafka-errors/src/main/java/org/omslab/kafka/errors/DeadLetterTopicProvisioner.java#L135)),
so the broker default applies. The runbook says seven days. After that the command cannot be redriven, but the
order tree stays held, and releasing it is a manual `DELETE` (TD-30). For most commands the payload is still in
`command_log`. A record that could not be decoded is gone.

**A projection fault stops a fill (Read).** The projection runs inside the fill's transaction. An error in it
rolls the fill back and, after the retries, dead-letters it. Building the message in the transaction is right, but the
table write is a risk without a benefit (finding 16).

## 7. Null safety

Current behaviour is safe in the cases I followed:

- Avro requires the header, the nested order or execution, and the `orderId` of commands that address an order.
- Creates are checked for symbol, side, account, session, client order id, type and a positive quantity. The same
  rules apply to REST and Kafka.
- Fills are checked for ids, quantity, price and instrument.
- The enums that exist in both Avro and Java have the same values, so `valueOf` cannot fail on them today.
- A `NullPointerException` is not retried. The command goes to the dead-letter topic at once and holds its tree.

**Finding 13: nothing enforces this (Read).** The build has no JSpecify, NullAway or similar check. In `orders`,
`order_id`, `state`, `side`, `ord_type` and `order_qty` were created as nullable, and I found no later constraint.
Some code relies on the create rules, for example
[CalculateOrderQuantitiesTask.java:56](../../oms-core/src/main/java/org/omslab/core/service/execution/tasks/CalculateOrderQuantitiesTask.java#L56),
which uses `orderQty` unchecked. A manual correction or a new create path could break it.

## 8. Kafka

| Setting | Value | Assessment |
|---|---|---|
| Producer `acks`, idempotence, in flight | `all`, on, 5 | Good |
| Producer `retries` | 10 in the file, unlimited in effect | Misleading: the error policy overrides it |
| Producer `delivery.timeout.ms` | 2 minutes, from the error policy | Good |
| Consumer values | Raw bytes, decoded in the listener | Good: a dead letter keeps the original bytes |
| Consumer offset reset | `earliest` | Good |
| Retry | 0.5 s to 30 s for 2 minutes, then dead letter | Good |
| Retry of concurrency failures | No limit, at most 5 s apart, ERROR from attempt 120 | Right, except for TD-35 |
| `max.poll.records`, `max.poll.interval.ms` | Client defaults | State them; a slow database can cause rebalances |
| Replication factor | 1 by default | T-12 |
| `min.insync.replicas` | Not set or checked | T-12 |

**Finding 12: `acks=all` is only as strong as the topic (Read).** With one replica, one lost disk loses published
events and accepted commands. That is fine on a laptop. Nothing warns if production starts with the same defaults.

**Dead-letter handling** is thorough: one topic per source, original bytes and headers, ordered redrive per tree,
an audit entry for each redrive, and alerts. The open points are finding 8, TD-15, TD-30 and TD-36.

**Finding 4: the relay is below the target (Estimated).** The best measured rate is 3,507 messages/s, from a
backlog on a shared four-processor machine. A fill on a market order with a client order publishes 4 messages, so
1,000 fills per second need 4,000 messages/s before any order message is counted. Three design choices limit it:

- One leader publishes everything.
- The claiming transaction stays open while Kafka answers, up to 30 s
  ([OutboxRelay.java:299-354](../../oms-core/src/main/java/org/omslab/core/service/OutboxRelay.java#L299-L354)).
- Messages with the same key are sent one by one, and the next batch waits for the slowest key.

The producer is idempotent with 5 requests in flight, so Kafka keeps the order within a partition. Sending a key's
messages without waiting in between is therefore possible, if a failure still stops the ones behind it.

## 9. Projections

**Resolved by SPEC-0191:** the table, its endpoint, the rebuild and the projection classes are removed. The message is
staged by `StageOrderExecutionTask`. The rest of this section describes the state at the time of the review.

There was one projection, `order_execution`: one row per fill with the order as it was at that fill.

1. The fill pipeline runs `ProjectTask` after the event is appended, in the same transaction.
2. The projection looks up the row by `(orderId, execId)` and inserts or updates it.
3. It stages the matching Kafka message as Avro bytes, with the schema id it was written with.
4. `POST /actuator/projections/{name}/rebuild` recreates the rows from the log. It publishes nothing.

| Aspect | Assessment |
|---|---|
| Consistency | Strong: the row is there when the fill commits |
| Cost | One read, one insert and one outbox row per fill, under the tree lock |
| Isolation | None: a projection fault fails the fill |
| Rebuild | Correct but not usable at scale: it locks the table and loads all events and executions into memory (TD-19) |
| Progress tracking | None, and none needed while it is synchronous |

**Finding 16: the table is not needed (Read).** An earlier version of this report advised keeping it. That was wrong.

- **The Kafka message does not use it.** `OrderExecution` is built in memory from the order and the execution. The row is
  then filled from that message, not the other way round (`OrderExecutionProjection.java`, removed since).
- **Only `GET /api/query/executions` reads it.** I found no caller of that endpoint in this repository, the developer
  cockpit or the knowledge server, apart from tests. The UI and the streaming service use `/executions/search`, which
  reads `executions`.
- **It holds nothing new.** `executions` has the fill, and `order_events` has the full order at that version. SPEC-0020 added
  the table for future readers, such as a booking reconciliation, which does not exist yet.

**Recommendation:** drop the table, its endpoint and the rebuild, and keep the message and its outbox row in the fill's
transaction. TD-19 then disappears instead of being fixed. If a reader needs fills with their order later, join
`executions` with `order_events` first. Add a table only when a measured query needs one, and fill it from Kafka.

## 10. Known debt that belongs in the same plan

| Entry | Problem | Why it matters here |
|---|---|---|
| TD-15 | The `commands` topic is not authenticated | Anyone who reaches the broker can send fills, and the audit trail names whatever producer they claim |
| TD-25 | Limits are not checked on a replace | An amend can exceed every limit |
| TD-34 | REST commands are not checked per account | A client can act on another account's orders |
| TD-35 | A client-chosen `orderId` can repeat | Over Kafka it is retried for ever and blocks its partition |
| TD-37 | Closing a market order does not return its quantity | Quantity can never be placed again |
| TD-38 | A finished order can stay in pending replace | Same effect |
| TD-39 | A replace confirmed after a cancel request is refused | The OMS and the venue disagree |
| TD-19 | Projection rebuild locks and loads everything | Gone with T-15 (SPEC-0191) |
| TD-26, TD-27 | Account lock, unmeasured capacity | Scaling |
| TD-28, TD-36 | Fill after expiry, registry outage | A real trade or a valid command needs manual work |

TD-35 and T-13 share a fix: a unique, non-null `order_id`.

## 11. Suggested tickets

`T-n` are placeholders until a ticket exists. Created so far: T-1 is SPEC-0188 (done on 2026-12-30), T-2 is SPEC-0189
(done on 2026-12-30) and T-15 is SPEC-0191 (done, finding 16). The naming cleanup from section 2 is SPEC-0190
(done on 2026-12-31, finding 15).

| Ticket | Type | Priority | Size | Depends on |
|---|---|---|---|---|
| T-1 Decide a refused replace by version, not by event id | fix | High | S | |
| T-2 Index `orders.parent_order_id` | fix | High | S | |
| T-3 Let retention keep up with the order rate | fix | High | M | |
| T-4 Raise relay throughput above the target | feature | High | L | T-6 |
| T-5 Read stored commands safely across contract changes | fix | Medium | M | |
| T-6 Write each row once per command | refactor | Medium | M | |
| T-7 Run end of day in parallel, in pages | feature | Medium | M | |
| T-8 Keep dead letters until they are handled | fix | Medium | S | |
| T-9 Record reference data changes and limit decisions | feature | Medium | M | |
| T-10 Protect `order_events` in the database | feature | Medium | M | |
| T-11 Rebuild orders and executions from the log | feature | Medium | L | T-5 |
| T-12 Refuse unsafe Kafka topics outside development | feature | Medium | S | |
| T-13 Enforce null safety in the build and the schema | chore | Low | M | TD-35 |
| T-14 Make the configuration say what it does | chore | Low | S | |
| T-15 Remove the order-execution projection table | refactor | Medium | M | Best before SPEC-0190 |

**T-1 Decide a refused replace by version, not by event id**
- Change: look at the client order's own `CHILD_REPLACE_REJ` events with a version above its `REPLACE_REQUEST`,
  whose causing child is still open. Remove `existsByRootOrderIdAndEventAndIdGreaterThan`, which only a test uses.
- Done when: a two-instance test stores the refusal with a lower id than the request, and the replace is refused.
  A static check forbids comparing `OrderEvent.id`.

**T-2 Index `orders.parent_order_id`**
- Change: a new changelog with a concurrent, partial index on `parent_order_id` where it is not null.
- Done when: query plans on a filled table use the index for every query in finding 2.

**T-3 Let retention keep up with the order rate**
- Change: continue with the next batch until nothing is due or a time limit is reached, and verify and delete in
  sets. Include TD-42 (archive whole trees), because it changes the same loop.
- Done when: a test archives several batches in one run, and a metric shows the age of the oldest order due.

**T-4 Raise relay throughput above the target**
- Change: first measure where the time goes. Options, cheapest first: send a key's messages without waiting for each
  one; mark rows as claimed and release the transaction before sending; split the relay by key over several leaders.
- Done when: the relay benchmark passes 6,000 messages/s, and the ordering and takeover tests still pass.

**T-5 Read stored commands safely across contract changes**
- Change: store and load the command as raw JSON, as for the snapshot, and add upgrade steps for it. Include TD-31,
  the compatibility check for the APIs.
- Done when: an event whose command has a removed field, and one with a removed type, can both be replayed and
  shown in the history.

**T-6 Write each row once per command**
- Change: set the version before the first flush, for orders and executions. Then consider updating only changed
  columns, and dropping indexes that no query uses.
- Done when: a test counts the statements of a fill, a create and a placement, and fails if a row is updated twice.

**T-7 Run end of day in parallel, in pages**
- Change: read due orders in pages and process different trees on a small worker pool.
- Done when: a stopped run continues where it left off, and a run of 100,000 orders has a measured, agreed duration.

**T-8 Keep dead letters until they are handled**
- Change: set the retention of dead-letter topics explicitly, and alert when a held order's dead letter nears its end.
  Include TD-30, an audited operation to release a hold.
- Done when: the provisioner sets and checks the retention, and the alert has a rule test.

**T-9 Record reference data changes and limit decisions**
- Change: a history table for limits, accounts and instruments with old value, new value, author and time. Store the
  limit, exposure and check price with the create's event.
- Done when: for any accepted order, the API shows the limit values that allowed it.

**T-10 Protect `order_events` in the database**
- Change: a trigger that refuses updates, an application user that does not own the tables, and a separate role for
  the deletes of retention. Decide in the proposal whether tamper evidence (a hash chain) is required.
- Done when: an update of an event as the application user fails in a test.

**T-11 Rebuild orders and executions from the log**
- Change: a tool that writes both tables from the log into new tables and compares them with the live ones. Check in
  the design whether the events hold every execution field.
- Done when: after a scripted scenario, the rebuilt tables equal the live ones.

**T-12 Refuse unsafe Kafka topics outside development**
- Change: check replication factor and `min.insync.replicas` at startup. Warn in development; refuse to start in
  production.
- Done when: a test starts the production profile against a topic with one replica, and startup fails.

**T-13 Enforce null safety in the build and the schema**
- Change: add JSpecify and NullAway for `core.service` first. Add `NOT NULL` to the columns that the create rules
  already require, after checking existing data.
- Done when: the build fails on a new unchecked nullable value in the covered packages.

**T-14 Make the configuration say what it does**
- Change: remove `retries: 10`. Set `open-in-view` explicitly; it is set nowhere, and `CommandDispatcher` describes
  relying on it. Set `max.poll.records` and `max.poll.interval.ms` with a reason.
- Done when: a test asserts the effective client settings.

**T-15 Remove the order-execution projection table**
- Change: drop `order_execution_projection`, `GET /api/query/executions`, the rebuild endpoint and the projection classes.
  Stage the `OrderExecution` message directly in the fill, bust and correction pipelines. Remove the table from
  retention, the replica and its checks. **BREAKING** for the query API; no caller is known.
- Done when: the messages on `oms_order_executions` are the same as before for a fill, a bust, a whack and a correction,
  and a fill writes no projection row. Close TD-19.

## 12. Not covered

- Behaviour under load and real query plans. SPEC-0144 is still the right ticket, on a larger machine.
- The write set in section 5 was not confirmed with SQL logging. T-6 starts with that test.
- The query service, the streaming service, the simulator and the UI.
