# Design — SPEC-0021: Run a read-only query service on a replica

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**One application, every role switched on.** `OmsApplication` carries `@EnableScheduling`, and
every write-side component is a bean in the one context:
- **Kafka.** `CommandListener`, `OutboxRelay`, `OutboxDeadLetterPublisher`, `CommandDecoder` and
  `KafkaTopicsConfig` are all `@ConditionalOnProperty(kafka.enabled=true)`.
  - `KafkaProducerConfig` and `KafkaConsumerConfig` (`@EnableKafka`) always exist, but they connect
    only when used.
  - `DeadLetterReader` has its own `enabled` flag.
- **Scheduled jobs.** Each has its own flag and asks `Leadership.holds(Role.SCHEDULER)` before
  working: `PartitionMaintenance` (`oms.partitions.enabled`), `RetentionJob`
  (`oms.retention.enabled`) and `EventLogReconciler` (`oms.reconciliation.enabled`).
  - `EndOfDayScheduler` is `@ConditionalOnProperty(oms.end-of-day.enabled)`, with its own
    `ThreadPoolTaskScheduler`.
  - `OutboxRelay` asks for `Role.OUTBOX_RELAY`.
- **Leadership.** `Leadership` (SPEC-0048) takes a PostgreSQL session advisory lock on a dedicated
  `DriverManager` connection, only when `holds()` is called. With no caller, it never connects.
- **The replica (SPEC-0052).** `ReplicaConfig`, `ReplicaDatabase` and `ReplicaSchema` are
  `@ConditionalOnProperty(oms.replica.enabled)`.
  - `ReplicaSchema` is an `ApplicationRunner` on the **primary's** oms-core. It migrates the replica
    with the master changelog in context `replica`, and creates subscription `oms_history` to
    publication `oms_history` if missing.
  - The publication (`017-history-publication`, context `primary`) covers `orders`, `order_events`,
    `order_event_keys`, `executions`, `command_log` and `order_execution_projection`. It publishes
    insert and update only.
- **Liquibase** runs on the primary at start-up (`spring.liquibase.contexts: primary`). JPA uses
  `ddl-auto: validate`.
- **Web entry points:**
  - `CommandController` (`/api/command`, `ExecuteApi`);
  - `AdminController` (`/api/query/admin/**`, `AdminApi`, reads the outbox and Kafka);
  - `QueryController` (`/api/query/search`, `SearchApi`);
  - `OrderEventController` (`/api/query/orders/{orderId}/events|commands`, `OrdersApi`);
  - `ExecutionViewController` (`/api/query/executions*`, `ExecutionsApi`);
  - the hidden `OrderController` (`/api/orders/**`, through `OrderReadService`, used only by
    `LoadSuiteRunnerTest`);
  - `MetamodelController` (`/api/v1/metamodel`);
  - the actuator endpoint `ProjectionsEndpoint` (`projections`, which can rebuild, so it writes).
- **Query read paths.** `OrderQueryService.search` returns `OrderSearchResult(orders,
  eventVersions)`, where `eventVersion = txNr` when `txNr > 0`. `QueryOrderDtoMapper` maps it to
  `OrderDto`. `OrderRepository` has `findByOrderId`, `findByRootOrderId` and
  `findByParentOrderId`. A root order's own `rootOrderId` is null
  (`OrderMessageMapper.rootOrderIdOf`).
- **Health.** `show-details: when_authorized`. The `leadership` group shows `instanceRoles` with
  details always (`LeadershipHealthIndicator`).
- **Closest examples followed:**
  - `SecondInstance` (test): starting another full context on the same world, the pattern for the
    query instance in tests;
  - `AbstractArchiveIntegrationTest` and `ReplicaTestSupport`: the primary and replica world;
  - `OrderEventController#getOrderCommands`: a contract operation on `OrdersApi`;
  - `LeadershipHealthIndicator` and the `leadership` group: a health indicator with details always
    shown;
  - `018-replica-relaxed-keys.yaml`: a changeset guarded by a publication precondition.
- **Knowledge-base specs read:**
  - `framework/query-engine.md`;
  - `architecture/concepts/target-architecture.md` §7.1;
  - `architecture/concepts/retention-and-archive.md`;
  - `architecture/concepts/state-store.md`;
  - `domain/interfaces/query-api.md` and `rest-read-api.md`;
  - ADR-003.

## Approach

```mermaid
flowchart LR
  subgraph primary["oms-core :8090 (default profile)"]
    CMD[command API + Kafka + relay + jobs]
    HB[ReplicationHeartbeat<br/>upsert every 1 s]
  end
  subgraph query["oms-query :8093 (profile query)"]
    Q["/api/query/** (no admin)"]
    RH[ReplicationHealthIndicator]
  end
  PG[(postgres)] -- "publication oms_history<br/>insert, update" --> RP[(postgres-replica)]
  CMD --> PG
  HB --> PG
  Q -- "read-only session" --> RP
  RH -- "now() - beat_at" --> RP
```

### 1. The `query` profile (proposal: the profile and what it switches off)

**`oms-core/src/main/resources/application-query.yml` (new):**

```yaml
spring:
  application:
    name: oms-query
  liquibase:
    enabled: false
  datasource:
    hikari:
      read-only: true
      # Every session is read-only, whatever a caller sets per transaction (SQLSTATE 25006 on a write).
      connection-init-sql: SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY
      minimum-idle: 2
      maximum-pool-size: 16
kafka:
  enabled: false
oms:
  end-of-day:
    enabled: false
  partitions:
    enabled: false
  retention:
    enabled: false
  reconciliation:
    enabled: false
  replica:
    enabled: false
  query:
    max-replication-lag: ${OMS_QUERY_MAX_REPLICATION_LAG:PT30S}
management:
  endpoint:
    health:
      group:
        replication:
          include: replication
          show-details: always
  endpoints:
    web:
      exposure:
        include: health,info,prometheus,metrics
  opentelemetry:
    resource-attributes:
      "[service.name]": oms-query
```

**Code changes:**
- **`OmsApplication`.** `@EnableScheduling` moves to a new `org.example.oms.config.SchedulingConfig`,
  annotated `@Configuration @EnableScheduling @Profile("!query")`. In the query profile no
  `@Scheduled` method is ever invoked, whatever the individual flags say.
- **`@Profile("!query")`** goes on `CommandController`, `AdminController` and
  `ProjectionsEndpoint`. Their paths then have no handler and are 404 (`NoResourceFoundException`,
  rendered as Problem+JSON by `ResponseEntityExceptionHandler`).
- **`org.example.oms.config.QueryProfileGuard` (new).** A `@Component @Profile("query")`
  implementing `InitializingBean`. It fails start-up with an `IllegalStateException` naming the
  setting if any of these is true:
  - `kafka.enabled`, `spring.liquibase.enabled`, `oms.replica.enabled` or `oms.end-of-day.enabled`;
  - `spring.datasource.hikari.read-only` is false.

  This matters because an environment variable such as `KAFKA_ENABLED=true` from `oms-core/.env`
  binds directly and outranks `application-query.yml`. The guard makes a misconfigured query
  instance refuse to start instead of quietly writing.
- **What stays.**
  - `KafkaProducerConfig`, `KafkaConsumerConfig`, `MessagePublisher` and `DeadLetterReader` remain
    beans. They are inert: nothing sends, no `@KafkaListener` bean exists, and no admin client is
    created without topics.
  - `Leadership` stays, but nothing calls `holds()`, so it opens no connection and takes no lock.
    `/actuator/health/leadership` therefore shows both roles `false`.
  - `MetamodelController` stays: it reads no database.

### 2. Two contract operations, and the hidden controller removed

**Contract.** In `oms-query-api.yml`, tag `Orders` (see Contract Changes).
- The generated `OrdersApi` gains `getOrder` and `getOrderTree`.
- `OrderEventController` implements them, as it already implements `OrdersApi`'s other two. It is
  renamed **`OrderQueryController`**, since it no longer serves only events.

**Service.** `OrderQueryService` gains two methods:
- `Optional<OrderSearchResult> findOrder(String orderId)`: `repository.findByOrderId`, wrapped
  with the same `eventVersion` rule as search.
- `Optional<OrderSearchResult> findTree(String rootOrderId)`:
  1. `findByOrderId(root)`; empty when the root is unknown.
  2. `findByRootOrderId(root)`, which returns every descendant: children and grandchildren all carry
     the root's id.
  3. The root first, then descendants by `id` ascending, deduplicated by `orderId`.

  The `eventVersion` rule is extracted into a private `eventVersions(List<Order>)`, used by `search`
  as well.

**Mapper.** `QueryOrderDtoMapper` gains `default OrderDto toOrderDto(OrderSearchResult, Order)`, which
sets the `eventVersion`, and `List<OrderDto> toOrderDtos(OrderSearchResult)`.

**Not found.** `org.example.oms.service.OrderNotFoundException` (new, `RuntimeException`, message
`order <id> not found`).
- `GlobalExceptionHandler` maps it to 404 Problem+JSON, type `urn:oms:error:not-found`, title `Not
  Found`, like `AdminNotFoundException`.
- The controller throws it when the optional is empty.

**Removed:**
- `OrderController` and `OrderReadService`. No other user.
- `LoadSuiteRunnerTest` moves from `/api/orders/orderId/{id}` to `/api/query/orders/{id}`. It reads
  the same fields, which `OrderDto` carries.
- `tools/okf-check/test/kb-coverage.test.mjs` names `http:/api/orders` as a known item. It changes
  to `openapi:/orders/{orderId}/tree`.

### 3. Replication lag

**A heartbeat, not `pg_stat_subscription`.** The lag reads a timestamp that the primary writes every
second and that the replica receives through the publication. `latest_end_time` was rejected; see
the decisions.

- **Table `replication_heartbeat`**, new changelog `022-replication-heartbeat.yaml` (see Data).
- **`org.example.oms.archive.ReplicationHeartbeat` (new).**
  - `@Component @ConditionalOnProperty(oms.replica.enabled=true)` on the primary.
  - `@Scheduled(fixedDelayString = "${oms.replica.heartbeat-interval-ms:1000}")` runs
    `insert into replication_heartbeat (id, beat_at) values (1, clock_timestamp()) on conflict (id)
    do update set beat_at = excluded.beat_at`.
  - **No leadership.** Several primary instances updating the same row are harmless, and a long
    leader job can't starve the beat. A failure is logged at WARN at most once a minute and
    counted in `oms.replica.heartbeat.failures`.
- **Scheduler pool.** `spring.task.scheduling.pool.size` goes from 2 to 4, so the relay poll,
  reconciler, partition maintenance, retention and heartbeat don't queue behind each other.
- **`ReplicaSchema.subscribe`.** When the subscription already exists, it now runs
  `ALTER SUBSCRIPTION <name> REFRESH PUBLICATION WITH (copy_data = true)`, on its autocommit
  connection.
  - A table newly added to the publication (the heartbeat now; any later one) is then picked up on
    an existing replica. Without it, an existing subscription never sees new tables.
  - A failure falls into the existing WARN.
- **`org.example.oms.health.ReplicationHealthIndicator` (new).** A
  `@Component("replication") @Profile("query")` `HealthIndicator`, using `JdbcTemplate` on the
  query instance's own datasource, which is the replica.
  - **The query:** `select (extract(epoch from clock_timestamp() - beat_at) * 1000)::bigint from
    replication_heartbeat where id = 1`.
  - **The details:**
    - `lagMillis`;
    - `maxLagMillis` (from `oms.query.max-replication-lag`, a `Duration`, default 30 s);
    - `heartbeat` (the `beat_at` instant);
    - `subscriptionActive`: whether `pg_stat_subscription` has a row with a non-null `pid`
      (readable without superuser).
  - **The status:**
    - `UP` when `lagMillis <= maxLagMillis`;
    - `DOWN` with `reason: lag-exceeded` above it;
    - `DOWN` with `reason: no-heartbeat` when there is no row;
    - `DOWN` with `reason: <exception class>` when the query fails.
  - **Visibility.** It contributes to the overall `/actuator/health`. The `replication` group shows
    its details without authorization, like `leadership`.
  - Negative lag (clock skew) is reported as is, and counts as within bounds.
- **Gauge.** It also registers `oms.query.replication.lag` (milliseconds, last value read) in a
  `@Profile("query")` `MeterBinder` that queries on scrape. Lag is then visible in Grafana as well
  as in health (P-15).

### 4. The compose service

A new `oms-query` service in the root `docker-compose.yml`. It uses **no `env_file`**, so nothing in
`oms-core/.env` (`KAFKA_ENABLED=true`, `SERVER_PORT=8090`) leaks in.

```yaml
  # The read-only query service (SPEC-0021): oms-core in the query profile against the replica.
  oms-query:
    image: 'oms-core:latest'
    container_name: oms-query
    depends_on:
      - oms-core          # migrates the replica's schema and creates its subscription
      - postgres-replica
      - alloy
    environment:
      <<: *otlp-env
      SPRING_PROFILES_ACTIVE: query
      SERVER_PORT: "8093"
      DB_URL: jdbc:postgresql://postgres-replica:5432/oms_replica
      DB_USER: ${REPLICA_DB_USER:-postgres}
      DB_PASSWORD: ${REPLICA_DB_PASSWORD:-changeme}
      CORS_ALLOWED_ORIGINS: http://localhost:8080,http://localhost:3000
    ports:
      - "8093:8093"
    networks:
      - app-net
    restart: on-failure
    healthcheck:
      test: ["CMD", "curl", "-f", "http://localhost:8093/actuator/health"]
      interval: 15s
      timeout: 5s
      retries: 3
      start_period: 60s
```

`restart: on-failure` covers the first start of a fresh stack. If oms-query starts before oms-core
has migrated the replica, Hibernate's `validate` fails, and the container restarts until the schema
is there.

**Smoke check.** New `oms-core/scripts/query-service-smoke-test.ps1`, modelled on
`lgtm-smoke-test.ps1`, exits 0 when all checks pass:
1. `oms-query` health is `UP`.
2. It posts an order create to `:8090/api/command/execute`, then polls
   `:8093/api/query/orders/{orderId}` until 200, for at most 10 s.
3. `POST :8093/api/command/execute` is 404.
4. Mimir (`/prometheus/api/v1/series`) has `{service_name="oms-query"}`.

### What-Changes → where

| Proposal bullet | Where |
|---|---|
| Query profile switches | `application-query.yml`, `SchedulingConfig`, `@Profile("!query")` on 3 beans, `QueryProfileGuard` |
| Read-only datasource | `application-query.yml` hikari `read-only` + `connection-init-sql` |
| Lag in health, DOWN above max | `022-replication-heartbeat.yaml`, `ReplicationHeartbeat`, `ReplicaSchema` refresh, `ReplicationHealthIndicator`, lag gauge |
| `service_name="oms-query"` | `application-query.yml` resource attribute |
| Compose service | `docker-compose.yml` `oms-query`, smoke script |
| Two operations | `oms-query-api.yml`, `OrderQueryController`, `OrderQueryService`, `QueryOrderDtoMapper`, `OrderNotFoundException` |
| Hidden controller removed | delete `OrderController` and `OrderReadService`; `LoadSuiteRunnerTest`; okf-check test |
| Archived orders readable | follows from reading the replica; proven by AC-8 |
| Documentation | Knowledge Base Updates |

## Contract Changes

`oms-contracts/src/main/openapi/oms-query-api.yml`: `info.version` 2.7.0 → **2.8.0**. Two paths are
added, and the description's "Event log" paragraph gains two lines. **Additive**: no schema, path or
parameter is changed or removed. The generated `org.example.common.api.OrdersApi` gains two methods.
No new model: both reuse `OrderDto`.

```yaml
  /orders/{orderId}:
    get:
      operationId: getOrder
      summary: One order
      description: |
        The order with this business orderId, with its eventVersion (null before its first event).
        404 when no order has this id: unknown, or archived on an instance that reads the primary
        (the query service on the replica keeps archived orders).
      tags:
        - Orders
      parameters:
        - name: orderId
          in: path
          required: true
          schema:
            type: string
          description: Business order id (`orderId`, not the database id)
      responses:
        '200':
          description: The order
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/OrderDto'
        '404':
          description: No order with this orderId (RFC 7807 problem)
          content:
            application/problem+json:
              schema:
                type: object
        '500':
          description: Internal server error

  /orders/{orderId}/tree:
    get:
      operationId: getOrderTree
      summary: Order tree by root
      description: |
        The order with this orderId and every order whose rootOrderId is it (children, grandchildren
        and deeper), as a flat list: the root first, then the others in creation order. Rebuild the
        hierarchy from parentOrderId. An order without children gives a list holding only itself.
        404 when no order has this id. Pass the root's orderId; a non-root order returns itself and
        nothing else, since descendants carry the root's id, not the child's.
      tags:
        - Orders
      parameters:
        - name: orderId
          in: path
          required: true
          schema:
            type: string
          description: Business orderId of the root order
      responses:
        '200':
          description: The tree, root first
          content:
            application/json:
              schema:
                type: array
                items:
                  $ref: '#/components/schemas/OrderDto'
        '404':
          description: No order with this orderId (RFC 7807 problem)
          content:
            application/problem+json:
              schema:
                type: object
        '500':
          description: Internal server error
```

**Not contract changes:**
- Removing `/api/orders/**`. It was never in the contract; see the proposal's BREAKING note.
- The actuator `replication` health group. Actuator, not API.
- No Avro change.

## Data & Persistence

New changelog **`oms-core/src/main/resources/db/changelog/022-replication-heartbeat.yaml`**, included
last from `db.changelog-master.yaml`. Nothing existing is edited (P-07).

```yaml
databaseChangeLog:
  # SPEC-0021: the primary writes a heartbeat every second; the replica receives it through the
  # publication, and the query service reports now() - beat_at as replication lag. No seed row:
  # the replica's table must stay empty until replication fills it, or the initial copy of the
  # table would hit the primary key.
  - changeSet:
      id: 022-replication-heartbeat-table
      author: oms
      changes:
        - sql:
            sql: >
              CREATE TABLE replication_heartbeat (
                id smallint PRIMARY KEY CHECK (id = 1),
                beat_at timestamptz NOT NULL)
      rollback:
        - sql:
            sql: DROP TABLE replication_heartbeat
  # Published like the history tables (insert, update). Only where the publication exists: the
  # primary. Marked ran elsewhere, as 018 does in reverse.
  - changeSet:
      id: 022-replication-heartbeat-publication
      author: oms
      context: primary
      preConditions:
        - onFail: MARK_RAN
        - sqlCheck:
            expectedResult: 1
            sql: select count(*) from pg_publication where pubname = 'oms_history'
      changes:
        - sql:
            sql: ALTER PUBLICATION oms_history ADD TABLE replication_heartbeat
      rollback:
        - sql:
            sql: ALTER PUBLICATION oms_history DROP TABLE replication_heartbeat
```

- **The table.** No JPA entity: only `JdbcTemplate` touches it, so `ddl-auto: validate` is
  unaffected. The primary key gives the replica identity that updates need.
- **On the replica**, the first changeset creates the empty table, through `ReplicaSchema`, context
  `replica`. `REFRESH PUBLICATION` then adds it to the subscription. Its first row arrives by
  replication.
- **No data migration, no backfill.**
- **Retention.** Archiving (`RetentionJob`, `ReplicaVerifier`) ignores this table: it holds no order
  data.
- **The query instance's datasource is read-only**, so it never writes to any table, heartbeat
  included.
- **P-08.** The upsert is idempotent by its key. No order row is written by anything in this ticket.

## Events & Messaging

None. Nothing in this ticket appends to `order_events`, stages outbox rows or touches a topic:
- the query instance runs with `kafka.enabled=false` and no scheduling;
- the heartbeat is a database row replicated by PostgreSQL logical replication, not a domain event.

## Domain, State & Orchestration

None for state:
- no state machine transition and no task pipeline change;
- the new operations are reads.

**Errors (P-13):**
- an unknown order on `getOrder` or `getOrderTree` → 404 Problem+JSON, `urn:oms:error:not-found`;
- a removed path (command API on the query profile, `/api/orders/**`) → Spring MVC's
  `NoResourceFoundException`, which `ResponseEntityExceptionHandler` already renders as 404
  Problem+JSON;
- a write attempt in the query profile surfaces as a `DataAccessException` from the database
  (SQLSTATE 25006). No code path makes one; AC-3 provokes it directly.

## Alternatives & Decisions

- **D1 — How to switch the write side off: a Spring profile plus the existing flags.**
  - Chosen:
    - `application-query.yml` sets the flags the components already honour;
    - `@EnableScheduling` moves behind `@Profile("!query")`;
    - three web and actuator beans get `@Profile("!query")`;
    - a guard refuses a contradictory configuration.
  - Rejected:
    - **Only flags.** Scheduled methods would still be invoked and return early. An environment
      variable could re-enable Kafka on a replica-backed instance without anyone noticing.
    - **`@Profile` on every write-side bean (processors, appender, relay, …).** It touches dozens of
      classes, and the read-only datasource already makes any write fail.
    - **A separate Spring Boot application or module.** It would duplicate the query code, against
      target architecture §7.1 ("the same application in a read-only profile") and P-17.
- **D2 — Read-only enforcement in the session.** Chosen: Hikari `read-only` plus
  `connection-init-sql: SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY`.
  - Rejected: `readOnly` alone. pgjdbc applies it only to non-autocommit transactions (default
    `readOnlyMode=transaction`), so an autocommit write would pass.
  - Rejected: a read-only database role on the replica. It is the better production control, but
    compose uses the `postgres` superuser there, and a role is a deployment concern. Recorded in the
    KB as the production recommendation.
- **D3 — Lag from a replicated heartbeat.** Chosen: the primary upserts `replication_heartbeat` every
  second, and the query side reports `clock_timestamp() - beat_at`.
  - Rejected: `pg_stat_subscription.latest_end_time`. On an idle stack it only moves with walsender
    keepalives, every `wal_sender_timeout / 2` (30 s by default), so an in-sync replica would read
    as tens of seconds behind and flap around a 30 s threshold.
  - Rejected: asking the primary for `pg_stat_replication` lag. The query service would then depend
    on the primary, which defeats its purpose.
  - Cost: one replicated row update per second (negligible WAL). Clock skew between the two
    database hosts adds to or subtracts from the reading. That's zero in compose; documented.
- **D4 — Heartbeat without leadership.** Any primary instance with the replica on beats. Rejected:
  leader-only. A long retention or reconciliation run on the leader would delay the beat, and the
  query service would falsely report lag.
- **D5 — The tree as a flat list, root first** (proposal's resolved question). It uses the existing
  `findByRootOrderId`, with no recursive query. Correct because every descendant carries the root's
  id.
- **D6 — `OrderEventController` renamed `OrderQueryController`.** It implements the whole generated
  `OrdersApi`, so one controller per generated interface, as for `ExecutionsApi`. Reversible
  naming.
- **D7 — Subscription refresh on every primary start.** `REFRESH PUBLICATION` is cheap when nothing
  is new, and it makes any future published table reach an existing replica. Rejected: a one-off
  manual `ALTER SUBSCRIPTION`, which every existing stack would have to remember.
- **D8 — Compose `oms-query` without `env_file`, with `restart: on-failure`** (see Approach §4).
- **Changed during implementation: the health group is `replica`, not `replication`.** Spring Boot
  refuses a health group with the same name as one of its contributors ("HealthContributor with
  name "replication" clashes with group").
  - The component keeps the name the AC uses, `replication`. It contributes to `/actuator/health`.
  - Its details are shown in the group `/actuator/health/replica`, under
    `components.replication.details` (`lagMillis`, `maxLagMillis`, `heartbeat`,
    `subscriptionActive`, `reason`).
  - `/actuator/health/replication` still answers the component's status, without details.
- **Changed during implementation: `eventVersion` for one order is set in the mapper.**
  `getOrder` and `getOrderTree` use `findOrder`/`findTree`, which return `Optional<Order>` and
  `Optional<List<Order>>`. `QueryOrderDtoMapper.toOrderDtoWithEventVersion` applies the same rule as
  search (`txNr` when `> 0`, else null), so no `OrderSearchResult` wrapper is needed.
  - Both methods are `@Named`, so MapStruct doesn't pick them for `OrderEventDto.orderSnapshot`.
- **Changed during implementation: `oms.replica.heartbeat-interval-ms`** (default 1000, environment
  variable `REPLICA_HEARTBEAT_INTERVAL_MS`) is declared in `application.yml` next to the other
  replica settings.
- **Changed during verification (independent review): health reads the subscription too.**
  - **The problem.** Heartbeat age alone also grows when only the primary's oms-core application is
    down. Every query instance would then go `DOWN` with the replica fully in sync, which is the
    dependency on the primary that D3 meant to avoid.
  - **The fix.** `ReplicationHealthIndicator` also reads this instance's subscription
    (`oms.query.subscription`, default `${REPLICA_SUBSCRIPTION:oms_history}`) from
    `pg_stat_subscription`: its apply worker (`relid is null and leader_pid is null`).
    - **No such subscription:** `DOWN`, reason `no-subscription`. The database is not the replica,
      for instance a host-native run whose `DB_URL` came from `oms-core/.env`.
    - **Heartbeat within `max-replication-lag`:** `UP`.
    - **Heartbeat older:**
      - `UP` with reason `primary-idle` only when the apply worker runs, has applied all it received
        (`received_lsn = latest_end_lsn`), and heard from the primary within
        `oms.query.stream-silence-limit` (default 2 minutes, covering keepalives every
        `wal_sender_timeout / 2`, 30 s by default);
      - otherwise `DOWN` with `lag-exceeded`.
      - A disabled or failing subscription has no apply worker, so it stays `DOWN`, as AC-9
        requires.
  - **Other details.**
    - `subscriptionActive` now refers to this subscription only, not to any subscription in the
      cluster.
    - A failed health query is logged at WARN, at most once a minute.
- **Changed during verification: the heartbeat waits for the replica.** Changeset 022 publishes
  `replication_heartbeat` when the primary migrates.
  - **The problem.** If the primary beat before `ReplicaSchema` had created the table on an existing
    replica, the apply worker would fail on the unknown relation and stall every published table.
    That lasts seconds normally, but until the next restart when the replica is unreachable at
    start-up.
  - **The fix.** `ReplicationHeartbeat` writes only once `ReplicaSchema` has migrated the replica and
    created or refreshed the subscription (`ReplicaSchema.ready()`).
- **Changed during verification: the guard also requires the read-only session setting.**
  `spring.datasource.hikari.connection-init-sql` must contain `READ ONLY`, since it, not `read-only`,
  is what makes autocommit writes fail.
- **Changed during verification: the 404 responses of `getOrder` and `getOrderTree` declare their
  body** (`application/problem+json`), as designed above. No change to the generated interface.
- **Dependencies and build (P-17).**
  - No new library or plugin; no build file change.
  - One new infrastructure element: the `oms-query` container. It reuses the `oms-core` image, and
    the proposal approved it.

## Risks & Mitigations

- **A write-side bean still runs in the query profile.**
  - AC-1 asserts the absence of the Kafka beans and of any scheduled task.
  - AC-3 proves every write fails at the database anyway.
  - The guard rejects contradictory settings.
- **Something on the read path writes** (an `@Transactional` without `readOnly`, a Hibernate flush).
  - With a read-only session, it would fail with 25006 instead of writing.
  - AC-4 calls every query operation in the query profile, so such a path would surface as a 500 in
    tests.
- **The replica's schema lags the primary's.** The query instance doesn't migrate, so it depends on
  the primary's `ReplicaSchema`.
  - A new entity column reaching the replica late makes `validate` fail at start-up.
  - That is loud, and in compose `restart: on-failure` retries. Documented.
- **Heartbeat publication on existing stacks.** An existing subscription only sees the new table
  after the refresh in `ReplicaSchema`.
  - Until oms-core restarts with this version, health reports `no-heartbeat`, which is `DOWN`.
    Correct, since lag is then unknown.
  - Tests cover a fresh world, and the refresh path is unit-checked through `ReplicaIntegrationTest`.
- **The scheduler pool grows from 2 to 4 threads.** Negligible cost; it removes a starvation risk.
- **The tree on a non-root id.** It returns that order only, by definition (the contract says so).
  Trees aren't produced yet (SPEC-0022 is open).
- **Clock skew** between the primary and replica hosts distorts the lag. Zero in compose and tests;
  documented, with NTP as the stated precondition elsewhere.

## Test Strategy

The query instance in tests is a second context started like `SecondInstance` (new helper
`QueryInstance.start(environment, datasourceUrl, overrides)`). It runs with `--spring.profiles.active=query`,
`server.port=0`, the given datasource, and `spring.kafka.bootstrap-servers=localhost:1`
(unreachable).

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `QueryProfileIntegrationTest#startsWithoutWriteSide` | Query instance on the class's migrated isolated database with Kafka unreachable starts. No bean of `CommandListener`, `OutboxRelay`, `OutboxDeadLetterPublisher`, `KafkaTopicsConfig`, `EndOfDayScheduler`, `ReplicaSchema`, `ReplicationHeartbeat`. Every `ScheduledTaskHolder` bean has no scheduled task. `databasechangelog` row count is the same before and after start. `/actuator/health/leadership` shows every role `false`. Advisory-lock count in `pg_locks` for the database is unchanged after the instance ran 3 s |
| AC-2 | integration | `QueryProfileIntegrationTest#commandAndAdminEndpointsAre404` | `POST /api/command/execute` with a valid `OrderCreateCmd` → 404. Row counts of `orders`, `order_events`, `command_log` unchanged. `GET /api/query/admin/outbox/summary` and `/api/query/admin/dead-letters` → 404 |
| AC-3 | integration | `QueryProfileIntegrationTest#writesAreRejectedAsReadOnly` | Through the query context's `JdbcTemplate`, `INSERT`, `UPDATE`, `DELETE` and `CREATE TABLE` (autocommit) and an `INSERT` inside a `TransactionTemplate` with `readOnly=false` each throw a `DataAccessException` whose root `SQLException.getSQLState()` is `25006`. Counts unchanged |
| AC-3 | unit | `QueryProfileGuardTest#refusesContradictorySettings` | The guard throws for `kafka.enabled=true`, `spring.liquibase.enabled=true`, `oms.replica.enabled=true`, `oms.end-of-day.enabled=true` and `hikari.read-only=false`, and passes for the profile's values |
| AC-4 | integration | `QueryProfileIntegrationTest#queryApiMatchesDefaultProfile` | With orders, a fill, events and command-log rows created through the default context, each `/api/query/**` operation (`searchOrders`, `getExecutions?orderId`, `searchExecutions`, `getOrderEvents`, `getOrderCommands`, `getOrder`, `getOrderTree`) answers 200 with a JSON body equal to the default context's on the same database. `getOrder` for an unknown id → 404 on both |
| AC-5 | integration | `OrderTreeQueryIntegrationTest#getOrderReturnsOrderWithEventVersion`, `#getOrderUnknownIs404Problem` | `GET /api/query/orders/{id}` returns the order's fields with `eventVersion = txNr`. Unknown → 404, `application/problem+json`, `type` `urn:oms:error:not-found` |
| AC-6 | integration | `OrderTreeQueryIntegrationTest#treeReturnsRootAndAllDescendants`, `#treeOfLeafIsItself`, `#treeUnknownIs404` | With `R`, `C1`, `C2`, `G` (seeded through `OrderRepository`, as `OrderRepositoryTreeIntegrationTest` does) and an unrelated `X`: exactly `[R, C1, C2, G]` with root first and the right `parentOrderId`s. A leaf order gives `[itself]`. Unknown → 404 |
| AC-7 | integration | `OrderTreeQueryIntegrationTest#hiddenOrderEndpointsAreGone`, `#apiDocsListNewOperations` | `GET /api/orders` and `/api/orders/orderId/{id}` → 404. `/v3/api-docs` lists operationIds `getOrder` and `getOrderTree` |
| AC-7 | build | `oms-contracts` `./gradlew check` and oms-core `openApiGenerateQuery` | The spec declares both operations, and the generated `OrdersApi` compiles with them implemented |
| AC-8 | integration | `QueryServiceReplicaIntegrationTest#archivedOrderStaysReadableOnQueryService` (extends `AbstractArchiveIntegrationTest`) | Query instance on `replica_<name>`. A closed, filled order is readable on it within `REPLICATION_TIMEOUT`. After `RetentionJob` archives it (retention 0), the primary's `GET /api/query/orders/{id}` is 404, while the query instance's order, `/events` and `/executions?orderId` still return it with the same events and executions |
| AC-9 | integration | `QueryServiceReplicaIntegrationTest#healthReportsLagAndGoesDownWhenReplicationStops` | Lag `UP` with `lagMillis <= maxLagMillis` (max set to 3 s). `ALTER SUBSCRIPTION … DISABLE` on the replica → within 10 s `/actuator/health` 503 `DOWN`, and `/actuator/health/replication` `DOWN`, `lagMillis > 3000`, `reason lag-exceeded`. `ENABLE` → back `UP` within 10 s |
| AC-9 | integration | `QueryProfileIntegrationTest#defaultProfileHasNoReplicationComponent` | On the default context `/actuator/health/replication` is 404 and no `replication` bean exists |
| AC-9 | integration | `ReplicaIntegrationTest#heartbeatTableIsPublishedAndReplicated` (new method) | `replication_heartbeat` is in `pg_publication_tables` for `oms_history` on the primary, and its row reaches the replica |
| AC-9 | unit | `ReplicationHealthIndicatorTest#statusFromLag` | `UP` at or below the max, `DOWN lag-exceeded` above it, `DOWN no-heartbeat` without a row, `DOWN` on a query exception, negative lag `UP` |
| AC-10 | e2e | `oms-core/scripts/query-service-smoke-test.ps1`, output saved as `evidence/query-service-smoke.txt` | Against `docker compose up -d --build`: `oms-query` healthy on 8093, an order sent to 8090 is readable on 8093 within 10 s, `POST :8093/api/command/execute` is 404, and Mimir has `service_name="oms-query"` series |

Regression:
- `LoadSuiteRunnerTest` (moved off `/api/orders`);
- `LiquibaseMigrationIntegrationTest` (changelog 022);
- the archive suite (`ReplicaIntegrationTest`, `RetentionJobIntegrationTest`), because of the
  subscription refresh;
- the okf-check test suite (`node --test tools/okf-check/test`).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The two operations are added to `oms-contracts/src/main/openapi/oms-query-api.yml` only |
| P-02 | Specification before code, generated models only | comply | Contract task first. `OrdersApi` regenerated and implemented. `OrderDto` reused, nothing hand-written. The hidden hand-written endpoint is removed (TD-3) |
| P-03 | Never edit generated code | comply | Only the spec changes. `OrdersApi` is regenerated |
| P-04 | Contracts evolve compatibly | comply | Two paths added, version 2.7.0 → 2.8.0, nothing changed or removed in the contract. The removed `/api/orders/**` was never in it; declared BREAKING in the approved proposal, with its only consumer named |
| P-05 | Every state change is recorded in the event log | n/a | No order state change. The query instance cannot write. The heartbeat is not order state |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published. The query instance runs with Kafka off |
| P-07 | Schema changes through new Liquibase changesets | comply | New `022-replication-heartbeat.yaml` included last. No edits to 001–021. No entity for the table, so `validate` is unaffected. `LiquibaseMigrationIntegrationTest` must pass |
| P-08 | Concurrency and idempotency are explicit | comply | No order write. The heartbeat upsert is idempotent by its primary key |
| P-09 | Commands and queries stay separate | comply | This ticket is the separation: the query profile has no command endpoint and a read-only session. The new operations are reads in `OrderQueryService` |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition and no pipeline change |
| P-11 | Layering and conventions | comply | Thin `OrderQueryController` → `OrderQueryService` → `OrderRepository`. MapStruct mapper extended. Constructor injection. Packages `org.example.oms.{api,service,config,health,archive}`. Follows the `SecondInstance`, `LeadershipHealthIndicator` and 018-precondition patterns |
| P-12 | Jackson 3 only | comply | No new data binding. Tests use `tools.jackson` like the existing integration tests |
| P-13 | Errors and validation follow the framework specs | comply | 404s are RFC 7807 Problem+JSON (`urn:oms:error:not-found`, and `NoResourceFoundException` through `ResponseEntityExceptionHandler`). No swallowed exceptions: heartbeat failures are logged and counted, health maps exceptions to `DOWN` with the reason |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the Test Strategy, written before its implementation in the plan. AC-10 by a scripted smoke check saved as evidence |
| P-15 | Observability | comply | Telemetry as `service_name=oms-query`. Lag as a health detail and the gauge `oms.query.replication.lag`. Heartbeat failures logged (WARN) and counted (`oms.replica.heartbeat.failures`). Guard failures name the setting |
| P-16 | Security | comply | Replica credentials come from environment variables in compose (`REPLICA_DB_USER`/`PASSWORD` with the existing defaults). No secret in code. Path parameters are plain strings bound to parameterised queries. The read-only session limits what a compromised query instance could do. The production read-only role is documented |
| P-17 | Simplicity and dependencies | comply | No new library or build change. Same image and code base. One container added, approved in the proposal. Decisions D1–D8 recorded |
| P-18 | Modules build standalone | comply | oms-contracts and oms-core change. `spec verify` runs `./gradlew check` in both and in every consumer of oms-contracts (streaming, simulator, price service) |
| P-19 | Documentation follows behaviour | comply | KB pages listed below are updated in this ticket |

## Knowledge Base Updates

- `framework/query-engine.md`: the two new operations; that every query operation is served both by
  oms-core and by the query service; read-your-writes through `eventVersion`.
- `domain/interfaces/query-api.md`: `getOrder` and `getOrderTree`. Add
  `openapi:/orders/{orderId}` and `openapi:/orders/{orderId}/tree` to `covers`.
- `domain/interfaces/rest-read-api.md`: remove `/api/orders` (rows and `covers`). What remains is
  the metamodel endpoint.
- `capabilities/order-query.md`: the gap note on `/api/orders` is gone. Add the order and tree reads
  and the query service.
- `architecture/technical-debt/technical-debt-register.md`: TD-3 resolved by SPEC-0021.
- `architecture/concepts/state-store.md`: the query service on the replica now exists (was
  "proposal").
- `architecture/concepts/retention-and-archive.md`: archived orders are readable through the query
  service on 8093. The heartbeat table is published, and is not archived.
- `architecture/concepts/target-architecture.md`: §7.1 notes what is built and what is still open
  (the event-log `version` filter). §10 status row updated.
- `architecture/decisions/ADR-003-shared-table-cqrs.md`: note that a replica-backed query instance
  now exists. The shared-table model still holds on the primary.
- `infrastructure/local-docker-stack.md`: the `oms-query` service, port 8093, health and the smoke
  script.
- `infrastructure/` or `tools/` page with run instructions: how to run the query profile
  host-native:
  - `SPRING_PROFILES_ACTIVE=query`, `DB_URL` pointing at the replica;
  - the guard, and why `oms-core/.env` must not be used for it;
  - `OMS_QUERY_MAX_REPLICATION_LAG`;
  - the clock-skew note;
  - the production read-only role recommendation.

  These go into `architecture/concepts/state-store.md` if no better page exists.
- `CLAUDE.md` Monitoring section: one line for `oms-query` on `http://localhost:8093`.
