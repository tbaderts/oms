---
type: Reference
title: "Technical Debt Register"
description: "The open technical debt of the OMS: known shortcuts and gaps, each with its severity, the class or file it is in, its impact and the planned fix or ticket."
tags: [technical-debt, architecture, backlog, known-gaps]
status: stable
updated: "2026-12-29T00:37:16Z"
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/PreTradeLimitService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/projection/ProjectionRebuilder.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/OrderEventAppender.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/endofday/OrderExpiryService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/archive/PartitionMaintenance.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/MetamodelController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementSpecifications.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/security/RSocketSecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessorTest.java"
---
# Technical Debt Register

What the OMS knowingly owes. Each entry says what is wrong, where it is, what it causes and what
would fix it. Everything listed is open.

## How the register is kept

- A ticket that adds a shortcut adds a row. A ticket that removes one deletes its row; git and the
  ticket keep the history.
- The next free id is TD-43. An id is never used twice.
- Debt is a shortcut or defect in something that is built. A function that is not built yet is a
  *Known gap* of its [capability](../../capabilities/index.md) or
  [requirement](../../capabilities/functional-requirements/index.md) instead.

Severity: **H** risks wrong behaviour or data, **M** costs effort or performance, **L** is untidy or
grows slowly.

## Open debt

| # | Sev | Debt | Where | Impact | Fix |
|---|---|---|---|---|---|
| TD-15 | H | The Kafka `commands` topic is unauthenticated and not role-checked. Any producer that reaches the broker can send venue or operations commands, name any `producer`, and set `oms-redrive-hold`, which skips the held-key check and releases a hold. REST commands are role-checked (SPEC-0098) | `CommandListener`, `HeldKeys`, the broker's listeners in `docker-compose.yml` | A client with broker access could forge fills or apply commands ahead of a dead-lettered one | Kafka authentication (SASL) and topic ACLs, then a role per producer. No ticket yet |
| TD-25 | H | Pre-trade limits are checked on create only. A replace that raises quantity or price is not checked against the account's limits | `ValidateLifecycleActionTask`, `PreTradeLimitService`, `OrderRules` | An account can pass its maximum quantity, notional or exposure by amending an order | Run the limit rules on the replaced values under the account's limit lock. No ticket yet; SPEC-0103 left it to a follow-up |
| TD-34 | H | A command over REST is checked for the caller's role, not for the account. Only reads follow the account claim ([NFR-013](../../capabilities/non-functional-requirements/NFR-013-account-data-stays-separate.md)) | `CommandAuthorizer`, `CommandController` | A client system with the role `oms-client` can create, cancel or replace an order of any account | Compare the account of the command or its order with the caller's `AccountEntitlement` before the dispatch |
| TD-35 | H | A create may carry an `orderId`, and nothing checks that it is new: `orders.order_id` has no unique key. The clash shows only on the event's version key and counts as a concurrency failure (read in the code, not tested) | `AssignOrderIdTask`, `OrderRules`, `OrderEventAppender`, `CommandBackOffs` | Over Kafka the record is retried without end and blocks its partition; over REST the answer is a retryable 409. The id of an archived order is accepted, and its event key then clashes on the archive replica, which stops replication and archiving | A create rule that refuses a known `orderId`, or a unique key on `orders.order_id` |
| TD-37 | H | Closing a LIVE market order does not lower the client order's `placeQty` (read in the code, not tested) | `RippleToParentTask`, `ParentEffects` | The open quantity of the closed market order can never be placed again | Return the open quantity to the client order on a close, as on an expiry |
| TD-38 | H | A market order that is filled, rejected, expired or closed while a replace to a higher quantity is pending stays in PMOD, and the increase still counts as pending (read in the code, not tested) | `OrderRepository.sumPendingIncreases`, `LifecycleAction` | The client order has that much less to place, for good once the market order is CLOSED | Count increases of working orders only, or end the pending replace with the order |
| TD-39 | H | A cancel may follow a replace that the venue has not answered. If the venue then confirms the replace, the confirmation is refused, because the order is in PCXL (read in the code, not tested) | `ValidateLifecycleActionTask` | The OMS keeps the old quantity and price, and the dead letter holds the order tree, the answer to the cancel included | Accept the venue's replace while a cancel is pending |
| TD-18 | M | oms-core's tradable instruments are a one-time snapshot of the price service's US listing (changelog 029, 2026-12-14), not synchronised with its daily-refreshed `InstrumentCatalog` | [Reference Data](../../domain/model/reference-data.md), `029-instrument-listing.yaml`, `InstrumentCatalog` | Newly listed symbols show as *Not tradable*; orders for delisted symbols pass `instrument-known` and fail at the venue | SPEC-0182. Until then, refresh with a new changeset |
| TD-19 | M | Rebuilding a projection takes an exclusive lock on its table and loads every event and execution into memory | `ProjectionRebuilder.rebuild` | Fills fail with a lock timeout and are retried for the whole rebuild; memory grows with the log | Read by order with keyset pagination, fill a shadow table, swap it in by rename |
| TD-26 | M | Creates of one account queue on its limit row, and each sums all open orders of the account under that lock | `PreTradeLimitService`, `OrderRepository.sumOpenExposure` | At 8 concurrent creates for one account, the lock wait was 78% of the median create (107 of 137 ms, [measured 2026-12-09](../performance-measurements.md#create-path-profile)). A wait above the lock limit (3 s) fails as retryable | Keep a running exposure on `account_limit` and update it conditionally |
| TD-27 | M | Capacity at the target load (200 orders and 1,000 executions per second) is reasoned, not measured. The write cost per event is not profiled either: three serializations of the order, updates of every column, the indexes of `order_events`, and `saveAndFlush`, which defeats JDBC batching | `OrderEventAppender`, `LoadedOrders`, `Order`, `LoadSuiteRunnerTest` | A deployment would be sized on assumptions. The best measured run is 187 commands per second on one instance with one account ([Performance Measurements](../performance-measurements.md)) | SPEC-0144, blocked until a larger machine is available |
| TD-28 | M | The OMS expires a working order by itself and does not cancel it at the venue first. A fill that crosses the expiry is refused, and no command can apply it later | `OrderExpiryService`, `ValidateExecutionTask` | The trade happened but the OMS position is wrong until an operator books it outside the OMS. The fill is kept as a dead letter with an alert (SPEC-0135) | Before a real venue is connected: cancel at the venue and wait, or accept late fills on an expired order |
| TD-36 | M | A command is dead-lettered at once when the schema registry refuses the connection and the schema is not cached yet: the decoder wraps every `SerializationException` in an exception that is never retried (read in the code, not tested) | `CommandDecoder`, `UndecodableCommandException`, `ErrorClassifier` | Valid commands go to the dead-letter topic during a short outage after a restart, and each holds its order tree until an operator redrives it | Let a failure caused by I/O through unwrapped; the classifier already treats it as retryable |
| TD-40 | M | An order search that compares an enum field with an unknown value drops the filter instead of refusing it | `OrderSpecifications` | A typing error such as `state=LVE` returns every order the reader may see | Answer 400 for an unknown value |
| TD-41 | M | While Kafka is away, the streaming service stays ready and its open streams show no sign that events are missing (read in the code, not tested) | `LivePositions`, `KafkaReadingHealthIndicator` | A blotter looks live and shows old rows | Tell subscribers when reading stops, and show it in the blotter |
| TD-42 | M | Retention archives each order by itself, not its tree (read in the code, not tested) | `RetentionJob` | If a client order is archived before its market order, a later change of the market order no longer reaches it | Archive a tree only when all its orders are due |
| TD-16 | L | Watch item: a restricted reader's order search filters `account IN (…)` under the default `id DESC` sort with a limit. `orders` has `idx_orders_account_state` but no `(account, id)` index | `AccountEntitlementSpecifications`, `orders` | A reader entitled to a small share of a large book may page slowly | If restricted searches get slow, add an `(account, id)` index in a new changelog, on the primary and the archive replica |
| TD-20 | L | No given/when/then fixture for a command against an order. Only the lifecycle pipeline has a test over its real tasks without a database; create, fill and placement are tested through Testcontainers | `oms-core/src/test`, `OrderLifecycleCommandProcessorTest` | A new event or rule is slow to test first | A small fixture over the real processors: given a snapshot, when a command, expect the event, the state and the staged messages |
| TD-23 | L | Nothing republishes messages from the event log. A consumer that lost records can be refilled only while Kafka still retains them | `OrderEventAppender`, `OutboxRelay` | A resend needs manual work. It matters once a booking system consumes `oms_order_executions` | Re-stage the `OrderExecution` records of one order or one trade date into the outbox, with the booking adapter |
| TD-24 | L | Some command-log rows are never deleted: those without an order id (a refused, failed or forbidden create, a dead-letter redrive, a redrive of an unknown outbox row), refused or failed commands that name an order the primary does not hold (unknown or already archived), and one logged while its order is being archived | `RetentionJob`, `CommandLogRepository` | The table grows slowly; no endpoint shows the rows without an order | An age limit in the retention job for rows whose order is gone or null, and an admin view of them |
| TD-29 | L | The metamodel endpoint is hand-written and outside the OpenAPI contracts | `MetamodelController`, `oms-core/src/main/java/org/omslab/core/api/metamodel` | oms-ui depends on a shape that no contract test protects | Add it to `oms-query-api.yml` and implement the generated interface |
| TD-30 | L | Releasing a held order tree without a redrive is a manual `DELETE` on `held_command_keys` | `HeldKeys`, the [dead-letter runbook](../../infrastructure/observability.md#oms-dead-letters) | An operator needs write access to the database, and nothing records who dropped the command | An admin operation that releases a hold and writes a command-log row |
| TD-31 | L | Breaking changes of the OpenAPI contracts are not detected. Avro schemas are compared with a frozen copy, the APIs are not | `oms-contracts/src/test`, [NFR-010](../../capabilities/non-functional-requirements/NFR-010-contract-compatibility.md) | A breaking API change is found only in review (P-04) | Compare the specs with a released copy in `./gradlew check` |
| TD-32 | L | The archive replica gets no new monthly partitions. Its migration creates the current month and the next two; the events of every later month go to `order_events_default` | `PartitionMaintenance`, `ReplicaSchema` | The default partition of the table that keeps all history grows without bound, and splitting it later means moving rows | Run the "ahead" half of partition maintenance on the replica too |
| TD-33 | L | The price service, the market data proxy of oms-ui and the HTTP port of the streaming service answer without a token, and so do the actuators of the exchange simulator, the price service and oms-ui ([NFR-012](../../capabilities/non-functional-requirements/NFR-012-every-api-needs-a-token.md)) | `oms-price-service`, oms-ui's `MarketDataController`, `RSocketSecurityConfig` | Anyone who reaches port 8098 or 8080 can spend the provider's daily request budget. The streaming service exposes metadata, health and metrics on 8092, no orders | Validate the bearer token as oms-core does, or do not publish the ports |
