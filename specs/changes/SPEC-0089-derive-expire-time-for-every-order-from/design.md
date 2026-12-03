# Design — SPEC-0089: Derive expire time for every order from TIF

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Today.**

- `Order` (`oms-core/src/main/java/org/example/common/model/Order.java`) has two time-in-force
  timestamps.
  - `expireTime` (column `expire_time`) is copied from the create command by `OrderMapper.toOrder`.
    A market order copies its client's in `BuildMarketOrderTask`.
  - `tifTimestamp` (column `tif_timestamp`) is never written. `OrderMapper` ignores it on create,
    and nothing else sets it.
  - `tifTimestamp` is read in three places: `OrderMessageMapper`, which sends it to Avro
    `OrderMessage.tifTimestamp`; `QueryOrderDtoMapper`, which sends it to the query API
    `OrderDto.tifTimestamp`; and oms-ui `DetailPanel.tsx`, which shows it as "TIF Timestamp".
  - `SnapshotDiff` (test) lists it as ignored.
- **Expiry (SPEC-0029)** is split by time in force (TIF):
  - `OrderExpiryService.expireDueGtd(now)` uses `OrderRepository.findIdsToExpire(OPEN, GOOD_TILL_DATE, now)`.
  - `expireDayOrders(cutoff)` uses `findDayOrderIds(OPEN)`, which matches DAY or null TIF by type.
  - `EndOfDayService.run(cutoff)` expires the DAY orders, then closes FINISHED orders whose last
    event is before the cutoff, plus the orders it just expired.
  - `EndOfDayScheduler` runs end of day at `oms.end-of-day.time` in `oms.end-of-day.zone`, and the
    GTD poll every `gtd-poll-interval-ms`. Both run on one single-threaded scheduler, so they never
    overlap.
- **Create pipeline** (`OrderCreateCommandProcessor`): `CheckExpectedVersion` → `ValidateOrderTask`
  (100) → `AssignOrderIdTask` (200) → `SetOrderStateTask` (300) → `PersistOrderTask` →
  `PublishOrderEventTask`.
  - The processor sets the boundary time on `OrderTaskContext.receivedTime`, and
    `OrderSlaRecorder.stampReceived` copies it to `orderReceivedTime`.
- **Place pipeline** (`OrderPlaceCommandProcessor`): … `ValidatePlacementTask` →
  `BuildMarketOrderTask` (200) → `SetOrderStateTask` → `PersistOrderTask` → ….
- **Replay** (`OrderReplayService`) reads stored snapshots and does not re-run tasks. A computed
  `expireTime` is therefore safe for replay.
- **Replica** (`ReplicaSchema`) is migrated with the same changelog in context `replica` after the
  primary. The `query` profile has Liquibase off and is read-only.

**Closest examples followed.**

- Pipeline tasks such as `AssignOrderIdTask` and `SetOrderStateTask`.
- `OrderExpiryService` and `EndOfDayService` for expiry.
- Changelog `023-order-trees.yaml` for a primary-only fill-in of missing values without an event.
- `EndOfDayScheduler.parseTime` for reading the end-of-day settings.

**Knowledge base read:**

- `capabilities/order-expiry-and-close.md`
- `domain/model/order.md`
- `domain/model/domain-model.md`
- `domain/concepts/order-lifecycle.md` §4.10, §4.11
- `framework/validation-engine.md`

## Approach

### 1. `ExpireTimePolicy`: one place for the rule

New `@Component` in `org.example.oms.service.endofday`:

```java
public class ExpireTimePolicy {
    ExpireTimePolicy(@Value("${oms.end-of-day.time:17:00}") String time,
                     @Value("${oms.end-of-day.zone:America/New_York}") ZoneId zone,
                     @Value("${oms.expiry.gtc-max-days:365}") int gtcMaxDays)
    /** The end-of-day cutoff on the calendar date (in zone) of the given instant. */
    Instant cutoffOn(LocalDate date)
    /** The first cutoff at or after t. */
    Instant nextCutoff(Instant t)
    /** expireTime for an order of this TIF received at t; clientExpireTime is used for GTD only. */
    Instant expireTimeFor(TimeInForce tif, Instant clientExpireTime, Instant receivedAt)
}
```

| TIF | `expireTimeFor` |
|---|---|
| `null`, `DAY`, `IMMEDIATE_OR_CANCEL`, `FILL_OR_KILL`, `AT_THE_OPENING`, `AT_THE_CLOSE`, `GOOD_TILL_CROSSING` | `nextCutoff(receivedAt)` |
| `GOOD_TILL_DATE` | `clientExpireTime` if not null, otherwise the GTC rule. The fallback is only reached by the backfill of legacy GTD orders without an expiry; new ones are rejected by validation. |
| `GOOD_TILL_CANCEL` | `cutoffOn(localDate(receivedAt, zone).plusDays(gtcMaxDays))` |

- `parseTime` (`H:mm`) moves from `EndOfDayScheduler` into a package-private static helper,
  `EndOfDayTimes.parse`, used by both classes. The scheduler keeps the same error message.
- `gtcMaxDays` must be at least 1, or startup fails with a message naming the property.

### 2. Creating an order

- **New task `AssignExpireTimeTask`** (order 250, `org.example.oms.service.command.tasks`), added
  to the create pipeline between `AssignOrderIdTask` and `SetOrderStateTask`.
  - It sets `expireTime = policy.expireTimeFor(tif, order.expireTime, context.receivedTime ?? clock.instant())`.
  - A client-sent value on a non-GTD order is therefore replaced (AC-4).
  - It is a plain `Task`: it always runs, including for a create that already carries an `orderId`.
- **`ValidateOrderTask`** gains a `Clock` and one rule, placed after the stop-price rule:
  - TIF `GOOD_TILL_DATE` with `expireTime == null` fails with
    `"expireTime is required for GOOD_TILL_DATE orders"`.
  - `expireTime` at or before `clock.instant()` fails with
    `"expireTime must be in the future for GOOD_TILL_DATE orders"`.
  - Both go through `context.markValidationFailed`, so the existing paths apply: REST
    `Refused` → 400 `CommandResult` FAILED with that message, and Kafka refused and acknowledged.
    Nothing is persisted, because the pipeline stops on failure.

### 3. Placing a market order (`BuildMarketOrderTask`)

The task gets `ExpireTimePolicy` and `Clock` injected.

- **Command without a TIF:** the market order takes the client's TIF and the client's
  `expireTime`, unchanged (AC-6).
- **Command with a TIF:** the market order gets
  `policy.expireTimeFor(tif, client.getExpireTime(), receivedAt)`.
  - A GTD market order therefore inherits the client's expiry. Every client order now has one,
    and placement needs a LIVE client, which the backfill covers.
  - `receivedAt` is `context.getReceivedTime()`, or `clock.instant()` when that is null.
- The place pipeline does not get `AssignExpireTimeTask`, so the inherited value is never
  recomputed.

### 4. Expiring by `expireTime` only

- **`OrderRepository`:**
  - `findIdsToExpire(states, timeInForce, now)` → `findIdsDueToExpire(Collection<State> states, Instant now)`:
    `o.state in :states and o.expireTime <= :now order by o.id`.
  - `findDayOrderIds` is removed.
  - New `findIdsExpiredBy(Instant cutoff)`:
    `o.state = EXP and o.expireTime <= :cutoff order by o.id`.
- **`OrderExpiryService`:**
  - `expireDueGtd(now)` → `expireDue(now)`, reason `"Expire time reached"`.
  - `expireDayOrders(cutoff)` → `expireAtEndOfDay(cutoff)`, with the same query at the cutoff and
    reason `"Expired at end of day"`. It still returns `Expiry`.
  - The command id stays `EXP-<orderId>-<yyyyMMdd>`, so the poll and end of day expiring the same
    order on the same day are deduplicated.
- **`EndOfDayService.run(cutoff)`:**
  - Expires through `expireAtEndOfDay(cutoff)`.
  - Closes `findIdsUnchangedSince(FINISHED, cutoff)`, plus `findIdsExpiredBy(cutoff)`, plus the
    orders this run expired.
  - The middle set is new. When the minute poll expires a DAY order just after the cutoff, before
    end of day runs, its EXP event is newer than the cutoff, and without this set it would not
    close until the next day. Today's behaviour, where DAY orders close the same evening, is kept.
- **`EndOfDayScheduler`:**
  - `expireDueGtd()` → `expireDue()`.
  - The property `oms.end-of-day.gtd-poll-interval-ms` keeps its name for compatibility and is
    documented as "expiry poll".
  - The log line reads "expiry poll every …".

```mermaid
sequenceDiagram
  participant P as Create / Place pipeline
  participant X as ExpireTimePolicy
  participant DB as orders
  participant S as EndOfDayScheduler
  P->>X: expireTimeFor(tif, clientExpire, receivedAt)
  X-->>P: expireTime
  P->>DB: persist (expire_time set)
  loop every poll interval
    S->>DB: findIdsDueToExpire(LIVE,UNACK, now)
    S->>P: OrderExpireCmd EXP-<id>-<day> (lifecycle pipeline)
  end
  S->>DB: end of day: expire due at cutoff, close finished + expired-by-cutoff
```

### 5. Backfill of existing orders

New `ExpireTimeBackfill` (`ApplicationRunner`, `org.example.oms.service.endofday`):

- Enabled by `@ConditionalOnProperty(oms.expiry.backfill-enabled, default true)`. The `query`
  profile sets it false.
- At startup, through `JdbcTemplate`, it selects
  `id, time_in_force, expire_time, order_received_time, sending_time, transact_time from orders where expire_time is null`
  in pages of 1,000, ordered by id.
- For each row it computes `policy.expireTimeFor(tif, null, coalesce(order_received_time, sending_time, transact_time, now))`.
- It writes with `update orders set expire_time = ? where id = ? and expire_time is null`.
  - The update is idempotent, so it is safe on several instances and on every restart.
  - It does not change `tx_nr`, and it appends no event (see the D3 decision).
- It logs the count (`Backfilled expireTime on {} order(s)`) and returns quickly when there is
  nothing to do.
- Every order with a null value is backfilled, not just open ones. That is harmless, and leaves no
  null anywhere.

### 6. Removing `tifTimestamp`

| Where | Change |
|---|---|
| `Order.java` | Field removed |
| New changelog `025-drop-tif-timestamp.yaml` | `dropColumn orders.tif_timestamp`, with no context, so it runs on the primary and then the replica (see Risks) |
| `OrderMapper` | Its `@Mapping(target = "tifTimestamp", ignore = true)` is removed |
| `QueryOrderDtoMapper` | Its mapping is removed |
| `OrderMessageMapper` | `.setTifTimestamp(…)` is removed, so the field is null |
| `SnapshotDiff.IGNORED` | `"tifTimestamp"` is removed. Old snapshots that contain it are only compared if both sides have it, and replays of old snapshots carry the same key |
| oms-ui `DetailPanel.tsx` | Removed from the timestamps group and the label map. `expireTime` is already in the economics group |

### Mapping the proposal's What Changes to this design

| What Changes | Where |
|---|---|
| Every order gets `expireTime` | §1, §2, §3 |
| GTD rejected without a future `expireTime` | §2, `ValidateOrderTask` |
| Expiry driven by `expireTime` alone | §4 |
| Existing open orders backfilled | §5 |
| `tifTimestamp` removed (entity, table, query API, UI) and deprecated in Avro | §6 and Contract Changes |
| Command API `expireTime` description | Contract Changes |

## Contract Changes

**`oms-contracts/src/main/openapi/oms-query-api.yml`** (`OrderDto`): **BREAKING.** The
`tifTimestamp` property is removed, and `info.version` goes from 2.11.0 to **3.0.0**. Its consumers:

- oms-ui, updated in this ticket;
- external callers, who always received null.

The `expireTime` description is extended:

```yaml
        expireTime:
          type: string
          format: date-time
          x-java-type: java.time.Instant
          description: >-
            When the order may be expired (SPEC-0089). Set on every order from its time in force:
            the next end of day for DAY and session-bound TIFs, the client's for GOOD_TILL_DATE,
            received time + oms.expiry.gtc-max-days for GOOD_TILL_CANCEL.
        # tifTimestamp: removed (SPEC-0089, always null)
```

The generated query `OrderDto` loses `getTifTimestamp()`. Its only Java user is
`QueryOrderDtoMapper`.

**`oms-contracts/src/main/openapi/oms-cmd-api.yml`** (`Order.expireTime`): the description changes
and the type does not, so this is compatible.

```yaml
        expireTime:
          type: string
          format: date-time
          x-java-type: java.time.Instant
          description: >-
            Order expiration time (FIX 126). Required, and in the future, for GOOD_TILL_DATE; ignored
            for every other time in force, where the OMS computes it (SPEC-0089).
```

**`oms-contracts/src/main/avro/OrderMessage.avsc`**: this change is compatible. It adds `doc`
attributes only, and no field is removed, as P-04 requires.

```json
    { "name": "expireTime", "type": ["null", {"type": "long", "logicalType": "timestamp-millis"}],
      "doc": "When the order may be expired; set on every order from its time in force (SPEC-0089)." },
    { "name": "tifTimestamp", "type": ["null", {"type": "long", "logicalType": "timestamp-millis"}],
      "doc": "Deprecated (SPEC-0089): never set, always null. Use expireTime." },
```

`OrderMessageCompatibilityTest` checks the schema against `compat/OrderMessage-baseline.json`. A
`doc` change is compatible. The baseline is not edited.

## Data & Persistence

- **Entity:** `Order.tifTimestamp` is removed. `expireTime` is unchanged: same column, same type.
- **New changelog** `oms-core/src/main/resources/db/changelog/025-drop-tif-timestamp.yaml`, included
  from `db.changelog-master.yaml` after `024-pending-replace.yaml`:
  - changeSet `025-tag-before-drop-tif-timestamp`: `tagDatabase before-025-drop-tif-timestamp`;
  - changeSet `025-orders-drop-tif-timestamp`, with no context: `dropColumn orders.tif_timestamp`.
    The rollback is `addColumn tif_timestamp TIMESTAMP WITH TIME ZONE`. Nothing is lost, because
    the column was never written.
  - changeSet `025-orders-expire-time-index`, with no context: `createIndex idx_orders_state_expire_time (state, expire_time)`.
    It serves the expiry poll, which now scans every open order and not only GTD ones. The rollback
    is `dropIndex`.
  - Applied changelogs 001–024 are not touched.
- **Backfill:** done in Java (§5), not in SQL (see the D3 decision).
- **Optimistic locking:** unchanged on the command path. The backfill writes `expire_time` only
  where it is null and does not bump `tx_nr` (see Risks).

## Events & Messaging

- **No new event types and no new topics.**
- `OrderMessage.expireTime` is now set on every published order. `tifTimestamp` is null, as it
  always was.
- GTC orders and the session-bound TIFs now produce `EXP` events, then `CLOSE` events, through the
  existing lifecycle pipeline. Those are the same event types and outbox path as SPEC-0029 uses.
- **Idempotency:**
  - Expiry commands keep the deterministic id `EXP-<orderId>-<day>`, so a repeated poll or end of
    day the same day is a refused duplicate (AC-7).
  - Close commands keep `EOD-<orderId>-<day>`.
- The backfill publishes nothing. It is not a state change, and consumers see the value on the
  order's next message.

## Domain, State & Orchestration

- **State machine:** no transitions are added or changed. LIVE/UNACK → EXP and
  FILLED/CXL/REJ/EXP → CLOSED already exist (SPEC-0029).
- **Create pipeline:** adds `AssignExpireTimeTask` (250). **Place pipeline:** `BuildMarketOrderTask`
  sets `expireTime` itself (§3).
- **Validation (`ValidateOrderTask`):**

| Input | Result |
|---|---|
| GTD, `expireTime` null | Validation failed: `expireTime is required for GOOD_TILL_DATE orders` |
| GTD, `expireTime` ≤ now | Validation failed: `expireTime must be in the future for GOOD_TILL_DATE orders` |
| Non-GTD with `expireTime` | Accepted. The value is replaced by `AssignExpireTimeTask` |

  - REST: 400, `CommandResult` FAILED with the message.
  - Kafka: refused and acknowledged, as every create validation failure is today. Nothing is
    persisted.

## Alternatives & Decisions

- **D1 — Keep `expireTime`, drop `tifTimestamp`.**
  - **Alternative:** keep `tifTimestamp` as the computed value and leave `expireTime` as the
    client's FIX 126.
  - **Rejected:** that keeps two fields with overlapping meaning, and `expireTime` is already the
    standard field, filterable in the query API and used by GTD expiry. The proposal approved this
    choice.
- **D2 — Compute in a pipeline task, not in the mapper or the entity.**
  - **Alternative:** a `@PrePersist` hook or the MapStruct mapper.
  - **Rejected:** the rule needs configuration, the clock and the received time, which the mapper
    and the entity don't have. A task follows P-10 and is traced like the others.
- **D3 — Backfill in Java at startup, not in a Liquibase SQL changeset.**
  - **Alternative:** an SQL `UPDATE` with Liquibase changelog parameters for the end-of-day time,
    zone and GTC days.
  - **Rejected for three reasons:**
    - It would duplicate the rule in SQL with time-zone arithmetic.
    - Liquibase checksums are computed after parameter substitution, so changing
      `OMS_END_OF_DAY_TIME` later would fail checksum validation at startup.
    - `ReplicaSchema` migrates without those parameters.
  - **The Java backfill** reuses `ExpireTimePolicy` exactly. It is idempotent, and like the
    023 fill-in it fills in values that were missing, without an event.
- **D4 — One expiry query for every TIF.**
  - **Alternative:** keep the per-TIF queries and add GTC and session ones.
  - **Rejected:** the goal is a single timestamp that says when an order may be expired.
- **D5 — End of day also closes EXP orders whose `expireTime` ≤ cutoff.** This keeps DAY orders
  closing the same evening even when the poll expires them a moment after the cutoff, before end of
  day runs. It also gives "safe to be closed" a precise meaning: an order that is finished and whose
  `expireTime` is not after the cutoff.
- **D6 — A market order's expiry is not capped at its client order's.**
  - **Alternative:** `min(computed, client.expireTime)`.
  - **Rejected for now:** it is not required by any AC, and the expiry of a client order does not
    cascade to its children today. This is listed as a follow-up.
- **D7 — The property name `oms.end-of-day.gtd-poll-interval-ms` is kept**, so existing deployments
  and compose files keep working. Only the documentation is renamed.
- **No new dependencies and no build changes.**

- **Changed during implementation (independent review):** the query API is bumped to 3.0.0. P-04 requires
  a breaking OpenAPI change to be versioned, and the first design only marked it BREAKING.

## Risks & Mitigations

- **Expiry poll cost.** It now scans every LIVE and UNACK order, not just GTD ones. *Mitigation:*
  the index `(state, expire_time)`. The query is a range on an indexed pair and returns ids only.
- **GTC orders now expire.** This is a semantic change, approved in the proposal. *Mitigation:* the
  365-day default is configurable through `OMS_EXPIRY_GTC_MAX_DAYS`, and it is documented in the
  knowledge base.
- **GTD rejection breaks clients that send GTD without an expiry.** Approved in the proposal. The
  rejection message names the field.
- **The backfill races a concurrent command.** If an order is loaded by a command, backfilled, and
  then saved by that command, the save writes `expire_time` back to null, because Hibernate updates
  every column. *Mitigation:* the window is only open during startup. The next startup backfills
  again. Expiry ignores a null `expireTime`, so the order stays LIVE, which is today's behaviour.
  The cost is a rare, self-healing delay.
- **Dropping the column under logical replication.** The primary drops first, because
  `ReplicaSchema` migrates the replica after the primary. A subscriber may keep an extra column,
  but it must not lack one the publisher sends. Dropping on the publisher first is therefore the
  safe order.
- **Tests that depend on the wall clock.** `EndOfDayIntegrationTest` creates DAY orders "now" and
  calls `run(Instant.now())`. After 17:00 New York time, a DAY order's `expireTime` is tomorrow and
  would not be expired. *Mitigation:* tests pass explicit instants, for example
  `run(order.getExpireTime())`, or create orders with a fixed `receivedTime` through the processor.
- **Existing GTD tests create orders with a past `expireTime`.** These are now rejected.
  *Mitigation:* such tests create with a future `expireTime` and call `expireDue(later)`.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `ExpireTimePolicyTest#dayOrderBeforeCutoffExpiresAtTodaysCutoff`, `#dayOrderAfterCutoffExpiresAtTomorrowsCutoff`, `#noTimeInForceIsDay`, `#cutoffFollowsZoneAcrossDst` | The rule with fixed instants in America/New_York |
| AC-1 | integration | `OrderExpireTimeIntegrationTest#dayOrderCarriesTodaysCutoffInDbQueryAndMessage` | Created through `OrderCreateCommandProcessor.process(cmd, fixedReceivedTime)`. The `orders` row, the query API `OrderDto.expireTime` and the consumed `OrderMessage.expireTime` all equal the expected cutoff. A 17:30 receive gives the next day |
| AC-2 | unit | `ExpireTimePolicyTest#sessionBoundTimesInForceExpireAtNextCutoff` (parameterised over IOC, FOK, OPG, ATC, GTX) | Same-day cutoff for each |
| AC-3 | unit | `ExpireTimePolicyTest#gtcExpiresAfterMaxDaysAtCutoff`, `#gtcMaxDaysMustBePositive` | D + 365 at the cutoff; a bad configuration fails |
| AC-3 | integration | `OrderExpireTimeIntegrationTest#gtcOrderCarriesMaxLifetime` | The persisted value |
| AC-4 | unit | `AssignExpireTimeTaskTest#gtdKeepsClientExpireTime`, `#nonGtdReplacesClientExpireTime` | Task output |
| AC-4 | integration | `OrderExpireTimeIntegrationTest#gtdKeepsClientExpireTimeAndDayIgnoresIt` | Persisted values |
| AC-5 | unit | `ValidateOrderTaskTest#gtdWithoutExpireTimeFails`, `#gtdWithPastExpireTimeFails` | Failure messages name `expireTime` |
| AC-5 | integration | `OrderExpireTimeIntegrationTest#gtdWithoutOrPastExpireTimeIsRejectedOverRest` | REST 400, FAILED, the message names `expireTime`, no `orders` row, no `order_events` row |
| AC-5 | integration | `CommandListenerKafkaIntegrationTest#gtdCreateWithoutExpireTimeIsNotPersisted` | A Kafka create is acknowledged and no order is persisted |
| AC-6 | unit | `BuildMarketOrderTaskTest#marketOrderWithOwnTimeInForceGetsItsOwnExpireTime`, `#marketOrderWithoutTimeInForceInheritsClientExpireTime` | A DAY market order under a GTC client gets the DAY cutoff; one without a TIF gets the client's value |
| AC-6 | integration | `OrderPlaceIntegrationTest#marketOrderExpireTimeFollowsItsTimeInForce` | Persisted market-order values |
| AC-7 | integration | `EndOfDayIntegrationTest#expiryPollExpiresEveryTimeInForceOnceDue` | GTC, AT_THE_CLOSE, DAY and GTD LIVE/UNACK orders with `expireTime` < t go to EXP, with an EXP event and a message. Those with a later `expireTime`, and finished ones, are unchanged. A second `expireDue(t)` adds no EXP event (event count unchanged) |
| AC-7 | integration | `EndOfDayIntegrationTest#endOfDayClosesOrdersThePollExpiredAfterCutoff` | D5: an order expired by the poll after the cutoff is closed by that day's end of day |
| AC-7 | unit | `EndOfDaySchedulerTest#expiryPollCallsExpireDue` | Scheduler wiring after the rename |
| AC-8 | integration | `ExpireTimeBackfillIntegrationTest#backfillsNullExpireTimeByRule`, `#backfillIsIdempotent` | Rows inserted by JDBC with a null `expire_time` (DAY, GTC, null TIF, GTD) get the policy's value from their received time. A second run changes nothing. No LIVE/UNACK row stays null |
| AC-9 | integration | `LiquibaseMigrationIntegrationTest#ordersHasNoTifTimestampColumn` | `information_schema.columns` has no `tif_timestamp`, and the context starts (`ddl-auto: validate`) |
| AC-9 | integration | `OrderExpireTimeIntegrationTest#queryApiOrderHasNoTifTimestamp` | The `/api/query/orders` JSON has no `tifTimestamp` key |
| AC-9 | unit | `OrderMessageCompatibilityTest` (existing, oms-contracts) | `OrderMessage` is still compatible with the baseline |
| AC-10 | unit (jest) | `DetailPanel.test.tsx#showsExpireTimeAndNoTifTimestamp` | The panel renders "Expire Time" and no "TIF Timestamp" |

The existing tests that change with the behaviour:

- `EndOfDayIntegrationTest#gtdExpiryExpiresOnlyDueGtdOrders` and `#endOfDayExpiresDayOrders` move
  to explicit instants and `expireDue`.
- `OrderExpiryCloseIntegrationTest`, `EndOfDayServiceTest`, `ValidateOrderTaskTest`,
  `OrderMapperTest`, `TwoInstanceIntegrationTest` and `EventMetadataIntegrationTest` change where
  they use `tifTimestamp`, GTD in the past, or `expireDueGtd`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Only `oms-contracts/src/main/{openapi,avro}` files change |
| P-02 | Specification before code, generated models only | comply | The OpenAPI and Avro edits come first and the models are regenerated. No hand-written DTOs |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched |
| P-04 | Contracts evolve compatibly | comply | Avro: `doc` only, no field removed (`tifTimestamp` is deprecated). The OpenAPI query removal is marked **BREAKING** in the proposal, versioned (query API 3.0.0), with its consumers listed (oms-ui, updated here). The command API changes description only |
| P-05 | Every state change is recorded in the event log | comply | Expiries and closes go through the lifecycle pipeline and append EXP and CLOSE events. `expireTime` is set before the NEW_ORDER event is appended, so it is in its snapshot. The backfill fills in a missing non-state value without an event, as the 023 backfill did |
| P-06 | Kafka only through the transactional outbox | comply | No new publishing path. Messages go through the existing outbox |
| P-07 | Schema changes through new Liquibase changesets | comply | New `025-drop-tif-timestamp.yaml`. Files 001–024 are untouched |
| P-08 | Concurrency and idempotency are explicit | comply | Deterministic `EXP-` and `EOD-` command ids. `txNr` locking is unchanged. The backfill is guarded by `where expire_time is null` and is idempotent. Its race with a concurrent save is analysed in Risks |
| P-09 | Commands and queries stay separate | comply | The query API only loses a field. The backfill is disabled in the `query` profile |
| P-10 | State transitions go through the state machine and task pipeline | comply | `AssignExpireTimeTask` is a pipeline task. Expiry uses `OrderExpireCmd` through the lifecycle pipeline and the state machine |
| P-11 | Layering and conventions | comply | Policy and services are in the service layer, queries in `OrderRepository`, MapStruct mappers are updated, Lombok is used |
| P-12 | Jackson 3 only | n/a | No JSON binding code is added |
| P-13 | Errors and validation follow the framework specs | comply | GTD rules sit in `ValidateOrderTask` with `markValidationFailed` and use the existing 400 and refused paths. The messages name the field |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The Test Strategy maps every AC to tests written before the implementation |
| P-15 | Observability | comply | Existing `oms.end-of-day.orders` and `failures{step}` counters and logs carry the order id. The backfill logs its count. The `task AssignExpireTimeTask` span comes from the pipeline |
| P-16 | Security | comply | No secrets. Client `expireTime` is validated for GTD and ignored otherwise |
| P-17 | Simplicity and dependencies | comply | One policy class, one task, one runner. Queries are replaced, not added alongside. No new dependencies |
| P-18 | Modules build standalone | comply | The contracts change is verified with every impacted module (oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service), and oms-ui with its own check |
| P-19 | Documentation follows behaviour | comply | The knowledge-base pages below are updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/capabilities/order-expiry-and-close.md`:
  - expiry is now by `expireTime` for every TIF, with the per-TIF rule table and
    `oms.expiry.gtc-max-days`;
  - end of day closes orders expired by the cutoff;
  - the known gaps "GTD without expireTime" and "session-bound TIFs not expired" are removed, and
    D6 (no cap at the client order's expiry) is added.
- `oms-knowledge-base/domain/model/order.md`:
  - `tifTimestamp` is removed from the Time group;
  - `expireTime` is described as computed for every order.
- `oms-knowledge-base/domain/model/domain-model.md`: the `tifTimestamp` rows and code lines are
  removed, and `expireTime` is described as "when the order may be expired; every order
  (SPEC-0089)".
- `oms-knowledge-base/domain/concepts/order-lifecycle.md`: the as-built notes on expiry (around
  §4.10) now say "expireTime reached, any TIF".
- `oms-knowledge-base/domain/interfaces/message-api.md` and the query API page, if `tifTimestamp`
  is listed: the field is deprecated or removed.
