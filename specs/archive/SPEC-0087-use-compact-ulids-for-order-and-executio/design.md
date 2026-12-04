# Design — SPEC-0087: Use compact ULIDs for order and execution ids

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Order ids** are produced in two tasks of the command pipeline.

- `oms-core/src/main/java/org/example/oms/service/command/tasks/AssignOrderIdTask.java:27` builds
  `"ORD-" + UUID.randomUUID()` (40 characters).
  - It is a `ConditionalTask` with order 200 in `OrderCreateCommandProcessor`.
  - Its precondition skips it when the incoming `Order` already has an `orderId`. The command API's
    `Order` schema (`oms-cmd-api.yml`) has an optional `orderId`, and `OrderMapper` passes it
    through.
- `oms-core/src/main/java/org/example/oms/service/place/tasks/BuildMarketOrderTask.java:44` builds
  the same form for market child orders created by `OrderPlaceCmd`.

**Execution ids** come from the venue.

- `oms-exchange-simulator/src/main/java/org/example/simulator/engine/ExchangeEngine.java:234`
  builds `order.orderId + "-F" + order.fills`.
  - The id is deterministic per order and fill number. If an order message is redelivered after a
    simulator restart, the repeated fills carry the same `execId`.
  - oms-core then drops them as duplicates, through `PersistExecutionTask`
    (`existsByOrderIdAndExecId`) and the `uq_executions_order_id_execid` constraint.
- `CommandGateway.fill` sends the fill as an `ExecutionCreateCmd` whose header `commandId` is a
  random UUID (`CommandHeaders`). That leaves the `execId` as the only stable key of a repeated
  fill.

**Storage.** Every id column is `VARCHAR(255)` (`001-initial-schema.yaml`, `007-projections.yaml`).
Surrogate keys are `BIGINT` sequences and stay out of scope.

**Library.** `oms-core/build.gradle:53` already declares `io.github.jaspeen:ulid-java:0.2.0`, with
`hibernate-core` excluded, but no code uses it. Its relevant API:

- `ULID.generate(long timeMillis, byte[10] entropy)`
- `new MonotonicULID(Random).next()`, which is `synchronized` and increments the entropy within the
  same millisecond
- `ULID.toString()`, which gives 26 upper-case Crockford base32 characters
- `ULID.fromString(s).getTimestamp()`

**Read:** `oms-knowledge-base/domain/model/order.md` (Identity row) and
`oms-knowledge-base/domain/model/execution.md` (business key, uniqueness).

**Closest examples:** the change stays inside the two existing tasks and the existing simulator fill
path. No new flow is introduced.

## Approach

```mermaid
flowchart LR
  A[AssignOrderIdTask] -->|OrderIds.next| G[(OrderIds: MonotonicULID)]
  B[BuildMarketOrderTask] -->|OrderIds.next| G
  S[ExchangeEngine fill] -->|ExecIds.of| H[ULID.generate from order time and SHA-256 slice]
```

1. **oms-core: new `org.example.common.util.OrderIds`**, a final utility class next to `JsonHelper`.
   - It holds one `private static final MonotonicULID GENERATOR = new MonotonicULID(new SecureRandom())`.
   - `public static String next()` returns `GENERATOR.next().toString()`.
   - `public static final Pattern ULID = Pattern.compile("^[0-9A-HJKMNP-TV-Z]{26}$")` serves the
     tests and the documentation.
   - It is a static utility, not a Spring bean. Both callers are plain tasks, and the generator has
     no configuration.
   - It deliberately does not use the library's public mutable `MonotonicULID.DEFAULT`.
2. **`AssignOrderIdTask`** replaces `"ORD-" + UUID.randomUUID().toString()` with `OrderIds.next()`.
   The precondition is unchanged, so a supplied `orderId` is kept (AC-7).
3. **`BuildMarketOrderTask`** replaces `"ORD-" + UUID.randomUUID()` with `OrderIds.next()`. The
   `parentOrderId`, `rootOrderId` and `clOrdId` logic is unchanged (AC-2).
4. **oms-exchange-simulator: new package-private `org.example.simulator.engine.ExecIds`.**
   - `static String of(String orderId, Instant orderTime, int fillNumber)` returns
     `ULID.generate(time, entropy).toString()`, where:
     - `time` is `orderTime.toEpochMilli()`. When `orderTime` is null it is 0, and the id then
       starts `000000…` but is still a valid ULID.
     - `entropy` is the first 10 bytes of `SHA-256(orderId + "-F" + fillNumber)`, in UTF-8.
   - The result is deterministic, as `orderId-Fn` is today, so a redelivered order still repeats the
     same `execId`s and oms-core's idempotency keeps working.
   - It is 26 characters, contains no part of the order id, and differs for every fill.
5. **`SimOrder` gains a `final Instant transactTime` field**, set from the `OrderMessage` that
   creates it in `ExchangeEngine.handle` (`message.getTransactTime()`).
6. **`ExchangeEngine` line 234** becomes
   `String execId = ExecIds.of(order.orderId, order.transactTime, order.fills);`.
   - The log line keeps `orderId` and `execId`.

What Changes → where:

| Proposal bullet | Where |
|---|---|
| New order ids are ULIDs | `AssignOrderIdTask`, `BuildMarketOrderTask` via `OrderIds` |
| Simulator fills get ULID execIds | `ExchangeEngine`, `ExecIds`, `SimOrder.transactTime` |
| Existing `ORD-` orders keep working | No code path parses ids. Proven by the AC-6 test |
| KB documents the format | `order.md`, `execution.md` |
| No contract change | — |

## Contract Changes

None. `orderId` and `execId` are free-form `string` fields in `oms-cmd-api.yml`,
`oms-query-api.yml`, `schema.yml` and the Avro schemas.

- No `pattern` or `format` is added, because one would reject the legacy `ORD-<uuid>` ids still
  stored (P-04).
- No generated class changes.

## Data & Persistence

None. Every id column is `VARCHAR(255)` and a 26-character ULID fits.

- Legacy rows are not migrated, so no Liquibase changeset is needed.
- `uq_executions_order_id_execid` and the order lookups by `order_id` are unchanged.

## Events & Messaging

None structurally. `order_events`, outbox messages and Kafka keys carry whatever `orderId` the
order has, which is a ULID for new orders.

- Partitioning by key still groups one order's messages, so per-order ordering is unchanged.
- Consumer idempotency on `(orderId, execId)` is preserved, because simulator `execId`s stay
  deterministic (Approach item 4).

## Domain, State & Orchestration

None. No state transitions, tasks, validation rules or error responses change. Only the value that
two existing tasks assign changes.

## Alternatives & Decisions

- **D1 — Bare ULID, no prefix** (from the approved proposal).
  - Rejected: `ORD-<ULID>`, 30 characters. The goal names the prefix as the inconsistency.
  - Reversible in `OrderIds.next()`.
- **D2 — Monotonic generator (`MonotonicULID`)** rather than `ULID.random()`.
  - Monotonic ids from one instance sort strictly in creation order, even within one millisecond
    (AC-3).
  - The cost is one `synchronized` call per order, which is negligible next to a DB transaction.
  - Rejected: `ULID.random()`, which is unordered within a millisecond.
- **D3 — Deterministic, hash-derived simulator `execId`** rather than a fresh ULID per fill.
  - A fresh random id would turn a redelivered order message into new fills after a simulator
    restart. That would double-apply partial fills, which the `(orderId, execId)` idempotency
    exists to prevent (P-08).
  - Rejected: random ULID, for that reason. Also rejected: keeping `orderId-Fn`, because the goal
    asks for compact, consistent ids.
- **D4 — Reuse the existing `io.github.jaspeen:ulid-java:0.2.0`** (P-17).
  - oms-core: no build change. The dependency is already declared.
  - oms-exchange-simulator: **new dependency** on the same artifact and version, with the same
    `hibernate-core` exclusion. One library and one encoding is better than a hand-written
    Crockford encoder.
  - Rejected: `com.github.f4b6a3:ulid-creator`, a second library for the same job. Also rejected:
    hand-writing ~40 lines of base32 plus its tests.
  - The simulator only uses `ULID.generate` and `toString`.
- **D5 — Static utility `OrderIds`** rather than an injected Spring bean.
  - There is no configuration and no test seam needed. A bean would change both tasks' constructors
    and their tests for no benefit.

## Risks & Mitigations

- **Clock moving backwards.** `MonotonicULID` only increments within the same millisecond. A
  backwards clock step yields an id that sorts earlier, but it stays unique because of 80 bits of
  fresh randomness. Ordering is a convenience, not a correctness property: nothing sorts by
  `orderId`.
- **Entropy overflow within one millisecond.** This needs about 2^80 ids in one millisecond and is
  practically impossible. The library throws `IllegalStateException`, and the command would fail
  visibly.
- **Multiple oms-core instances.** Ids are unique across instances (random entropy) but only
  roughly time-ordered between them. AC-3 is stated per instance.
- **Hash-derived `execId` collision.** 80 bits of SHA-256 per fill. The chance of a collision
  between two fills of the same order is negligible, and the unique constraint would reject one
  visibly.
- **Tests or scripts that assume `ORD-`.** A repository-wide search found only fixtures (e.g.
  `"ORD-1"`, `orderId + "-F1"`). They pass explicit ids and stay valid, because ids are opaque
  strings.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `OrderIdFormatIntegrationTest#createAssignsUlidOrderId` (new, extends `AbstractOrderTreeIntegrationTest`) | The create response id matches `OrderIds.ULID`, and the `orders`, `order_events` and outbox rows for it carry the same id |
| AC-2 | integration | `OrderIdFormatIntegrationTest#placedMarketOrderGetsUlidId` | The child from `OrderPlaceCmd` has a ULID `orderId`, and its `parentOrderId` and `rootOrderId` equal the client id |
| AC-2 | unit | `BuildMarketOrderTaskTest#marketOrderIdIsUlid` | The built order id matches the pattern |
| AC-3 | unit | `OrderIdsTest#idsSortInCreationOrder` | 1,000 consecutive `next()` values are strictly increasing as strings, and each timestamp is within 5 s of `System.currentTimeMillis()` |
| AC-3 | integration | `OrderIdFormatIntegrationTest#laterOrderSortsAfterEarlier` | Two creates: the second id is greater than the first, and each id's timestamp is within 5 s of its order's `transactTime` |
| AC-4 | unit | `OrderIdsTest#concurrentIdsAreDistinct` | 8 threads × 10,000 ids give 80,000 distinct ids, all matching the pattern |
| AC-5 | unit | `ExchangeEngineTest#threeSlices_sendsThreeFillsWithDistinctExecIds` (extended) | Each `execId` matches the pattern, does not contain the order id, and all are distinct |
| AC-5 | unit | `ExecIdsTest#deterministicPerOrderAndFill` (new) | The same inputs give the same id, a different fill number or order gives a different id, a null time is valid, and the pattern holds (guards D3) |
| AC-6 | integration | `OrderIdFormatIntegrationTest#legacyOrderIdKeepsWorking` | A create carrying `ORD-<uuid>`, then accept, fill, cancel request and a query by id all succeed, and the id is unchanged |
| AC-7 | integration | `OrderIdFormatIntegrationTest#suppliedOrderIdIsKept` | A create carrying an explicit `orderId` returns and persists exactly that id |
| AC-7 | unit | `AssignOrderIdTaskTest#skipsWhenOrderIdPresent` and `#assignsUlidWhenMissing` (new) | Precondition false when an id is present, and the assigned id matches the pattern |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract file is touched |
| P-02 | Specification before code, generated models only | n/a | No API or message shape changes. Id fields are already strings |
| P-03 | Never edit generated code | comply | Only hand-written tasks, the utility and simulator engine code change |
| P-04 | Contracts evolve compatibly | comply | No schema change. Legacy `ORD-` ids remain valid values (AC-6). No pattern is added |
| P-05 | Every state change is recorded in the event log | comply | Unchanged path. AC-1 asserts `order_events` carries the new id |
| P-06 | Kafka only through the transactional outbox | comply | No publishing change in oms-core. The simulator is a venue producer, outside the command path, and is unchanged apart from the id value |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. `VARCHAR(255)` fits |
| P-08 | Concurrency and idempotency are explicit | comply | The generator is thread-safe (AC-4). Simulator `execId`s stay deterministic, so `(orderId, execId)` dedup still holds (D3, `ExecIdsTest`) |
| P-09 | Commands and queries stay separate | comply | The query API only reads. AC-6 queries a legacy id |
| P-10 | State transitions go through the state machine and task pipeline | comply | Ids are still assigned inside the existing pipeline tasks. No transition changes |
| P-11 | Layering and conventions | comply | Utility in `org.example.common.util` beside `JsonHelper`. Simulator helper in its `engine` package |
| P-12 | Jackson 3 only | n/a | No serialization code |
| P-13 | Errors and validation follow the framework specs | n/a | No validation or error change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC is mapped above. Tests are written before the swap in each module |
| P-15 | Observability | comply | Existing `log.info` lines keep logging `orderId` and `execId`. Span attribute `oms.order_id` is unchanged |
| P-16 | Security | comply | `SecureRandom` entropy for order ids. No secrets |
| P-17 | Simplicity and dependencies | comply | Reuses the existing ulid-java. The one new dependency (simulator, same artifact) is justified in D4 |
| P-18 | Modules build standalone | comply | `./gradlew check` in oms-core and oms-exchange-simulator separately. oms-contracts is untouched |
| P-19 | Documentation follows behaviour | comply | `order.md` and `execution.md` updated (below) |

## Knowledge Base Updates

- `oms-knowledge-base/domain/model/order.md`: the Identity row states that the OMS assigns a
  26-character ULID (SPEC-0087), that orders created earlier keep their `ORD-<uuid>` ids, and that
  ids are opaque strings.
- `oms-knowledge-base/domain/model/execution.md`: the `execId` row notes that the exchange
  simulator issues deterministic ULIDs derived from order id, order time and fill number
  (SPEC-0087), and that real venues' ids are kept as sent.
