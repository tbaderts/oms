# Design — SPEC-0103: Add pre-trade limits per account

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Today.** `OrderCreateCommandProcessor` (`oms-core/.../service/command/OrderCreateCommandProcessor.java`)
runs `OrderCreationPipeline` in one `@Transactional` method:
`CheckExpectedVersionTask → ValidateOrderTask → AssignOrderIdTask → AssignExpireTimeTask →
SetOrderStateTask → PersistOrderTask → PublishOrderEventTask`. When the pipeline fails, the
transaction is marked rollback-only, so a refused create leaves no `orders`, `order_events` or
`outbox` row. The refusal reason comes from `PipelineResults.refusalReason`. REST answers `400`
with `CommandResult` `FAILED`. The Kafka listener logs the refusal, writes the command log and
acknowledges the record without dead-lettering it.

- `ValidateOrderTask` holds the field checks. Nothing in oms-core knows about limits, notional or
  exposure.
- A create that repeats `(sessionId, clOrdId)` is detected at persist by
  `uq_orders_session_cl_ord_id` and reported as a duplicate (`DuplicateCommandException` → 409).
  `OrderRepository.existsBySessionIdAndClOrdId` already exists.
- `SetOrderStateTask` sets `leavesQty = orderQty − cumQty` on create:
  - a client order (`leg` CLI) becomes LIVE;
  - a market order becomes UNACK.
- Fills (`ApplyExecutionLifecycleTask`), replace and cancel (`ApplyLifecycleActionTask`) and the
  ripple to a parent (`RippleToParentTask`) keep `leavesQty` and `state` current. Exposure can
  therefore be derived from the stored orders and needs no counter of its own.
- `OrderRepository.findLockedByOrderId` (`@Lock(PESSIMISTIC_WRITE)`) is the existing row-lock
  pattern.
- Prices and quantities are `NUMERIC(18,8)` (changelog 008).

**Closest existing examples, followed here:**
- the price-service client: `oms-exchange-simulator/.../marketdata/PriceServiceQuoteClient.java`
  and its timeouts in `MarketDataConfiguration`. It reads the generated
  `org.example.common.model.marketdata.Quote`; 404 means no price; errors and timeouts mean
  unavailable;
- the row lock: `OrderRepository.findLockedByOrderId`;
- the changelog: `026-order-notices.yaml`. A nullable column is added to `orders`, with a tag
  changeset first and no context, so the replica is migrated too;
- metrics: `Counter.builder` in `RetentionJob`.

**Read:**
- `framework/validation-engine.md`, `exception-handling.md` and `task-orchestrator.md`;
- `domain/concepts/order-lifecycle.md` §5.3 and `domain/model/order-quantities.md`;
- `architecture/context/price-service.md` and `oms-marketdata-api.yml`;
- the approved proposals of SPEC-0102, 0106, 0108, 0111, 0097, 0098, 0101 and 0104, and the batch
  brief.

### Assumptions about earlier tickets (order: 0107 → 0106 → 0108 → 0109 → 0111 → 0102 → **0103**)

- **A1 (SPEC-0102).** The 0102 rule framework works like this:
  - `ValidateOrderTask` evaluates a declared, ordered list of named order rules: id, applies-to,
    check and refusal message;
  - it refuses on the first failing rule, through `context.markValidationFailed(msg)` and
    `TaskResult.failed`;
  - the list is built in one Spring-managed place, so a rule can use injected beans;
  - a rule's check can see the `OrderTaskContext`, not just the `Order`.

  If 0102 gives checks only the `Order`, this ticket widens the check input to the context in that
  same declaration. It is an internal oms-core type. 0102's guard test, which requires a passing
  and a refusing case for every rule id, applies to the rules added here.
- **A2 (SPEC-0102).** 0102 creates an `account` reference table, keyed by a unique column that holds
  the order's `account` string. Its seed covers every account used by the repository's tests, UI,
  scripts and load suite.
  - The 0102 account-exists rule runs before the limit rules, so an unknown account is refused by
    0102 first.
  - If the key column is not the account string, `account_limit` keeps no FK and the seed joins on
    whatever column holds the string.
  - If 0102 registers accounts in tests through a fixture or helper (e.g. for generated account
    names such as `ACC-QO-…`), this ticket extends that same helper to insert a default limit row.
- **A3 (SPEC-0108).** Pipeline order is declared in one list per pipeline. This ticket does not
  change `OrderCreationPipeline`'s task list: the limit rules live inside `ValidateOrderTask`.
  Processor results use 0108's shared result type, and nothing here depends on its shape.
- **A4 (SPEC-0106).** The command registry is not touched: no new command type, and no new problem
  type.
- **A5 (SPEC-0111).** `OrderEventSchemaVersion.CURRENT` is 2 and snapshots decode through the
  upcaster chain. The new `Order` field is additive, and by 0111's rule an additive field needs no
  upcast step.
- **A6 (SPEC-0097/0098, implemented after this ticket).**
  - The price-service call carries no token: oms-price-service is not a resource server.
  - The AC-10 test reads `/actuator/prometheus`. Once 0098 lands, that endpoint needs `oms-ops`, so
    the test then sends the ops test token from 0098's test support. Until then it reads the
    endpoint unauthenticated. 0098 updates the test when it closes actuator.

## Approach

The six limit checks are **rules appended to the end of the SPEC-0102 rule list**, so they run after
every field and reference-data rule. They run inside the create transaction, before
`AssignOrderIdTask`. A refusal therefore uses the existing path: rollback, `400 FAILED`, and on Kafka
a log entry, the command log and an acknowledgement. A small service does the arithmetic and the
locking.

```mermaid
sequenceDiagram
    participant P as OrderCreateCommandProcessor (@Transactional)
    participant V as ValidateOrderTask (0102 rule list)
    participant L as PreTradeLimitService
    participant R as AccountLimitRepository / OrderRepository
    participant PS as ReferencePriceSource (price service)
    P->>V: execute(context)
    V->>V: field + reference-data rules (0102)
    V->>L: account-has-limits → limitsFor(account) (plain read)
    V->>L: limit-currency-matches
    V->>L: reference-price-available → checkPrice(order)
    L-->>PS: GET /api/market-data/quotes/{symbol} (MARKET only, ≤ 4 s)
    V->>L: max-order-qty, max-order-notional
    V->>L: max-open-exposure
    L->>R: SELECT … FROM account_limit WHERE account=? FOR UPDATE
    L->>R: SUM(leavesQty × check price) of open orders
    V-->>P: success → AssignOrderId … Persist … Publish → commit (lock released)
```

### Components (all oms-core)

| Class | Layer / package | Role |
|---|---|---|
| `AccountLimit` | entity, `org.example.oms.model` | `@Entity @Table(name = "account_limit")`: `account` (id), `maxOrderQty`, `maxOrderNotional`, `maxOpenExposure`, `currency`. Lombok `@Getter @NoArgsConstructor @AllArgsConstructor @Builder`, read-only in code |
| `AccountLimitRepository` | `org.example.oms.repository` | `Optional<AccountLimit> findById(String account)`, plus `@Lock(PESSIMISTIC_WRITE) Optional<AccountLimit> findLockedByAccount(String account)` (sibling of `findLockedByOrderId`) |
| `OrderRepository#sumOpenExposure(String account)` | `org.example.oms.repository` | New JPQL query; see Domain |
| `ReferencePriceSource` | interface, `org.example.oms.service.limits` | `ReferencePrice lastPrice(String symbol)`. `ReferencePrice` is a record: `Optional<BigDecimal> price` plus a `reason` (`QUOTED`, `NO_QUOTE`, `UNAVAILABLE`) |
| `PriceServiceReferencePriceSource` | `org.example.oms.service.limits` | `RestClient` against `GET /api/market-data/quotes/{symbol}`, reading the generated `Quote` (oms-contracts jar). Mapping: 404 → `NO_QUOTE`; `last` null or ≤ 0 → `NO_QUOTE`; connect or read timeout, other 4xx/5xx, `RestClientException` or unreadable body → `UNAVAILABLE` (WARN log with symbol and elapsed ms). Mirrors `PriceServiceQuoteClient` |
| `PriceServiceConfig` | `org.example.oms.config` | Builds the client with `SimpleClientHttpRequestFactory` timeouts: connect 1 s, read 3 s. Values come from `oms.pre-trade.price-service.{url,connect-timeout,read-timeout}` |
| `PreTradeLimitService` | `org.example.oms.service.limits` | `limitsFor`, `checkPrice`, `notional`, `openExposure(account)` (takes the lock), messages. Constructor injection |
| `PreTradeLimitMetrics` | `org.example.oms.service.limits` | Counter `oms.pretrade.limit.refusals`, tag `limit` |
| Six `OrderRule`s | in the 0102 rule declaration | See Domain. Each rule calls `PreTradeLimitService` |
| `Order#referencePx` | `org.example.common.model.Order` (hand-written JPA entity, not generated) | New nullable `BigDecimal referencePx` (`@Column(name = "reference_px")`): the price-service `last` used to value a MARKET order |
| `OrderMapper` | mapper | `@Mapping(target = "referencePx", ignore = true)` |

### Where each What-Changes bullet happens

- **Per-account limits as data:** the `account_limit` table, the `AccountLimit` entity and the seed
  changelog.
- **Limit check on create, HTTP and Kafka:** the six rules in `ValidateOrderTask`'s list. Both
  paths reach `OrderCreateCommandProcessor.process`.
- **Refusal answer:** unchanged path. Only the message text is new.
- **Order notional:** `PreTradeLimitService.checkPrice` and `notional`.
- **Open exposure:** `OrderRepository.sumOpenExposure`, under the `account_limit` row lock.
- **Outbound price-service dependency:** `PriceServiceReferencePriceSource`, called for MARKET
  orders only.
- **Observability:** `PreTradeLimitMetrics`.
- **Seed data:** the changelog's insert-select from the 0102 `account` table.
- **Compose:** the `oms-core` service gets `OMS_PRICE_SERVICE_URL: http://price-service:8098` and
  `depends_on: price-service`.

### Configuration (`application.yml`)

```yaml
oms:
  pre-trade:
    price-service:
      url: ${OMS_PRICE_SERVICE_URL:http://localhost:8098}
      connect-timeout: ${OMS_PRICE_SERVICE_CONNECT_TIMEOUT:1s}
      read-timeout: ${OMS_PRICE_SERVICE_READ_TIMEOUT:3s}
```

The `query` profile instance (`oms-query`) never creates orders. The bean is created there too, but
it is harmless: it makes no call until it is used.

### Keeping the repository's flows working (batch brief)

- **Integration tests (oms-core):**
  - The accounts come from 0102's seed (or its helper, A2). The insert-select gives each of them
    the high default limits.
  - There is no price service under Testcontainers, so `AbstractKafkaPostgresIntegrationTest`
    `@Import`s `StubReferencePrices` (test scope). It is a `@TestConfiguration` with a `@Primary`
    `ReferencePriceSource`:
    - by default it quotes 100 for every symbol;
    - per test it can quote a given price, answer `NO_QUOTE` or `UNAVAILABLE`, and record the symbols
      it was asked for;
    - `reset()` runs in `@AfterEach`;
    - it is `@ConditionalOnProperty(name = "oms.test.stub-reference-prices", havingValue = "true",
      matchIfMissing = true)`, so one test class can turn it off and use a real HTTP server (AC-6).
- **Load suite (SPEC-0101: 500/5000 MARKET orders, `load-account`, AAPL, qty 100):**
  - `load-account` gets the default limits: order qty 10,000,000, notional 1,000,000,000 USD, open
    exposure 10,000,000,000,000 USD;
  - 5000 open orders × 100 × ~250 ≈ 1.25e8, far below the exposure limit;
  - AAPL is in the price service's end-of-day seed, so the compose price service always quotes it.
- **Smoke scripts:**
  - `lgtm-smoke-test.ps1` (`ACC-SMOKE`, MARKET AAPL);
  - `query-service-smoke-test.ps1` (MARKET);
  - `instrumentation-overhead.ps1` (`ACC-PERF`, MARKET AAPL).

  All of them run against the compose stack, where the price service quotes AAPL and their
  accounts get the default limits. No script edit is needed.
- **SPEC-0110 e2e journey (MARKET BUY → FILLED):**
  - its account (`ACC-1` in the UI fixtures) gets the default limits;
  - its symbol must be one the price service quotes (AAPL, IBM, INTC, MSFT or NVDA from the seed);
  - the journey runs against the root compose stack, which includes `price-service`.
- **Exchange simulator:** unaffected. It sends venue commands, not creates.

## Contract Changes

None.
- No OpenAPI or Avro change. Refusals use the existing `CommandResult` `FAILED` and problem shapes.
- oms-core newly consumes the existing generated `org.example.common.model.marketdata.Quote`. It is
  already on oms-core's classpath through `implementation 'org.example.oms:oms-contracts'`.
- No machine-readable refusal code is added. That would be an additive OpenAPI change and is not
  needed by any AC.

## Data & Persistence

A new changelog `<NNN>-account-limits.yaml`, where `<NNN>` is the next free changelog number at
implementation time. It is included from `db.changelog-master.yaml` after SPEC-0102's
reference-data changelog. Following 026, it has no context, so the replica is migrated too.
Changesets:

1. `<NNN>-tag-before-account-limits`: `tagDatabase: before-<NNN>-account-limits`.
2. `<NNN>-create-account-limit`:
   ```yaml
   - createTable:
       tableName: account_limit
       columns:
         - column: { name: account, type: VARCHAR(255), constraints: { primaryKey: true, primaryKeyName: pk_account_limit } }
         - column: { name: max_order_qty, type: NUMERIC(18,8), constraints: { nullable: false } }
         - column: { name: max_order_notional, type: NUMERIC(28,8), constraints: { nullable: false } }
         - column: { name: max_open_exposure, type: NUMERIC(28,8), constraints: { nullable: false } }
         - column: { name: currency, type: VARCHAR(3), constraints: { nullable: false } }
   - sql: >
       ALTER TABLE account_limit ADD CONSTRAINT ck_account_limit_positive
       CHECK (max_order_qty > 0 AND max_order_notional > 0 AND max_open_exposure > 0)
   - addForeignKeyConstraint:   # only if A2 holds (0102's account key is the account string)
       baseTableName: account_limit
       baseColumnNames: account
       referencedTableName: account   # 0102's table / column names
       referencedColumnNames: account
       constraintName: fk_account_limit_account
   ```
   - Rollback: `dropTable account_limit`.
   - Notional columns are wider than order prices (28,8), because qty × price can exceed 10 integer
     digits.
3. `<NNN>-orders-reference-px`: `addColumn orders.reference_px NUMERIC(18,8)`, nullable.
   - No backfill: earlier orders have none.
   - Rollback: `dropColumn`.
4. `<NNN>-orders-account-state-index`: `createIndex idx_orders_account_state` on
   `orders(account, state)`, for the exposure sum. Rollback: `dropIndex`.
5. `<NNN>-seed-account-limits`. It gives every account in the 0102 reference table the default limits
   (order qty 10,000,000; notional 1,000,000,000; exposure 10,000,000,000,000; USD):
   ```sql
   INSERT INTO account_limit (account, max_order_qty, max_order_notional, max_open_exposure, currency)
   SELECT a.account, 10000000, 1000000000, 10000000000000, 'USD' FROM account a
   ON CONFLICT (account) DO NOTHING
   ```
   - Rollback: `DELETE FROM account_limit`.
   - Accounts added later need their own limit row in their own changelog. Without one they are
     refused (fail closed, AC-7). This is documented in the knowledge base.

**Entity:**
- `Order` gains `referencePx`.
- `AccountLimit` maps the table, and `ddl-auto: validate` checks both.
- No optimistic-lock field on `AccountLimit`: the code never updates it, and the pessimistic row lock
  is only a mutex per account.

**Order snapshot:** it changes, additively. `order_events.order_snapshot` gains `referencePx`. It is
non-null only for MARKET orders created after this ticket. Per SPEC-0111 (A5), an additive field
needs no upcast step and `CURRENT` stays 2. Legacy snapshots decode with `referencePx = null`.
Golden or replay fixtures that compare whole snapshots get the new null field where needed. Avro
`OrderMessage` and the query DTOs do not change: their mappers map named fields, and the query mapper
ignores unmapped source properties.

## Events & Messaging

None new.
- A refused create writes no `order_events` row and no outbox row (rollback), as today.
- An accepted create appends `NEW_ORDER` as today, whose snapshot now carries `referencePx`.
- Kafka refusals follow the existing create-refusal path: logged, command log `REFUSED` with the
  rule message, acknowledged, not dead-lettered. A refusal is not retryable, so a redelivered record
  has no second effect.

## Domain, State & Orchestration

No state-machine change. No new pipeline task: `OrderCreationPipeline` is unchanged (A3).

**Rules**, appended in this order to the 0102 order rule list, after all of 0102's rules:

- **Applies to every rule.** Every rule applies to `OrderCreateCmd` only, and not to a create whose
  `(sessionId, clOrdId)` already exists. That case is checked once with
  `existsBySessionIdAndClOrdId` and cached in the context. Skipping it keeps a resent create
  answered as a duplicate (409) by persist, as today, instead of being judged against its own
  exposure. Placement (`OrderPlaceCmd`) and replace are out of scope.
- **Shared values.** Values computed by earlier rules (limit record, check price, notional) are kept
  in the context metadata (`preTrade.limits`, `preTrade.checkPrice`) for the later rules.

| # | Rule id | Refuses when | Message (`A` = account, `n` = numbers as plain strings, `CCY` = limit currency) | `limit` tag |
|---|---|---|---|---|
| 1 | `account-has-limits` | no `account_limit` row | `Account A has no pre-trade limits` | `no_limits` |
| 2 | `limit-currency-matches` | `settlCurrency` set and ≠ the limit currency (case-insensitive) | `Account A: settlement currency X differs from its pre-trade limit currency CCY` | `currency` |
| 3 | `reference-price-available` | MARKET and the source answers `NO_QUOTE` or `UNAVAILABLE` | `No reference price is available for SYMBOL: the price service has no quote` / `… the price service is unavailable` | `no_reference_price` |
| 4 | `max-order-qty` | `orderQty > maxOrderQty` | `Account A: order quantity n exceeds the maximum order quantity limit of n` | `order_qty` |
| 5 | `max-order-notional` | `notional > maxOrderNotional` | `Account A: order notional n CCY exceeds the maximum order notional limit of n CCY` | `order_notional` |
| 6 | `max-open-exposure` | `exposure + notional > maxOpenExposure` | `Account A: open exposure n CCY plus this order's n CCY exceeds the maximum open exposure limit of n CCY` | `open_exposure` |

Notes on the rules:
- Equal to the limit is accepted (AC-1 exactly 1,000; AC-4 140,000 ≤ 150,000).
- **Check price:** `price` for LIMIT and STOP_LIMIT, `stopPx` for STOP, and the quote's `last` for
  MARKET. Rule 3 also sets `order.referencePx = last` for MARKET orders, through
  `context.setOrder(order.toBuilder().referencePx(last).build())`.
- Field rules from 0102 have already made price and stopPx positive where required. A
  non-MARKET order never calls the source (AC-5).
- **Notional** = `orderQty × checkPrice`, exact `BigDecimal` multiplication with no rounding. The
  operands have at most 8 decimals each, so the result is exact.
- **Exposure** (rule 6) runs in this order:
  1. `accountLimitRepository.findLockedByAccount(A)` (`SELECT … FOR UPDATE`). It re-reads the limit,
     so a concurrent change is honoured.
  2. Only then `orderRepository.sumOpenExposure(A)`:
     ```sql
     select coalesce(sum(o.leavesQty * case
              when o.ordType in (LIMIT, STOP_LIMIT) then o.price
              when o.ordType = STOP then o.stopPx
              else o.referencePx end), 0)
     from Order o
     where o.account = :account and o.state in (NEW, UNACK, LIVE)
       and not exists (select p.id from Order p
                       where p.orderId = o.parentOrderId and p.leg = CLI)
     ```

  How the query behaves:
  - It is gross: buys and sells both add.
  - It uses `leavesQty`, so partial fills reduce exposure (AC-4). Fill, cancel, reject, expire and
    close move the order out of NEW/UNACK/LIVE (AC-3).
  - Market orders placed from a client order are excluded, because their parent is a CLI order;
    the client order's own `leavesQty` already counts them (AC-11).
  - Priced orders are valued at their current `price` / `stopPx`, so an applied replace is reflected.
  - A MARKET order with no `referencePx` (created before this ticket) adds nothing to the sum. That
    gap is accepted; see Risks.
- **Concurrency (AC-8, P-08).** The lock is taken in rule 6, the last rule, after the price call. It
  is held until the create transaction commits or rolls back. A second create for the same account
  blocks on `FOR UPDATE`. Under Postgres READ COMMITTED, its next statement (the sum) then sees the
  first order committed. This means no double-spend.
  - Fills and cancels never take this lock. They only lower exposure, so a stale higher reading is
    conservative.
  - Only one `account_limit` row is ever locked per transaction, and the lock is taken before any
    `orders` write, so this adds no lock-order cycle.
- **Price service failure:** fail closed (rule 3). The 1 s connect and 3 s read timeouts bound the
  wait to about 4 s, so the refusal arrives within 5 s (AC-6). There is no retry and no cache in
  oms-core (see Decisions).
- **Errors (P-13):** refusals are validation failures (`markValidationFailed`) through the existing
  path:
  - REST: `400`, `CommandResult` `FAILED`, with the message;
  - Kafka: log, command log, acknowledge.

  No exception is swallowed. The source turns HTTP failures into a `ReferencePrice` result and logs
  them at WARN. A database error is not caught, and the existing handler answers it as today.
- **Metric:** every refusal by rules 1–6 increments `oms.pretrade.limit.refusals{limit=…}`
  (Prometheus `oms_pretrade_limit_refusals_total`). Rule 6 increments it only when it refuses, not
  when it rolls back for another reason.
- **Logging:** each refusal logs one INFO line with `account`, `clOrdId`, the rule id, the limit and
  the attempted value. The correlation id comes from MDC, as for other refusals.

## Alternatives & Decisions

- **Decision 1 — Serialize creates per account with a pessimistic lock on the `account_limit` row
  (main decision).**
  - *Rejected:* a stored running-exposure column on `account_limit`, updated by every create, fill,
    cancel, replace, expire and ripple. It would make the exposure read O(1), but every state change
    in four processors would have to keep a counter in step. A missed path silently corrupts the
    limit, and it is a second copy of state the orders already hold.
  - *Rejected:* optimistic retry with a version on `account_limit`. Under contention, such as the
    10 concurrent creates of AC-8, most attempts would fail and retry.
  - *Rejected:* `SERIALIZABLE` isolation for create transactions. It would cost serialization
    failures across unrelated accounts.
  - *Chosen:* derive exposure from the stored orders under a per-account lock. One query, and
    always consistent with the orders. The cost is that creates for one account run one at a time
    from the exposure check to commit, a few ms, with no network call inside the lock.
- **Decision 2 — The limit checks are rules in the 0102 list, not a new pipeline task.**
  - The proposal requires this, and 0102 is the single place for create validation.
  - *Rejected:* a separate `CheckPreTradeLimitsTask`. It would add a pipeline entry and a second
    refusal mechanism.
- **Decision 3 — Store the MARKET order's valuation price on the order (`Order.referencePx`).**
  - *Rejected:* re-pricing open MARKET orders on every exposure check (N price-service calls per
    create, with exposure moving with the market).
  - *Rejected:* a side table `order_reference_price`. It is state outside the event log and the
    snapshot, which replay would not reproduce (P-05).
  - The column is additive and nullable, and by SPEC-0111 needs no upcaster.
- **Decision 4 — No quote cache and no retry in oms-core.**
  - The price service already caches live quotes for 15 min and answers end-of-day closes from
    memory, and the smallest change meets the ACs (P-17).
  - If SPEC-0101 shows the per-order call limits throughput, a short TTL cache is a local follow-up.
- **Decision 5 — The seed gives every 0102 account generous limits by insert-select**, instead of
  listing accounts again. One source of truth for the account list, and the load suite, scripts, UI
  and e2e keep working.
- **No new dependency.** It uses the `RestClient` from `spring-boot-starter-web` and the generated
  `Quote` from the existing oms-contracts dependency. There are no build file changes, so no
  `specs/config.json`, `settings.gradle` or workflow change. `docker-compose.yml` gains one
  environment variable and one `depends_on` for `oms-core`.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Per-account serialization slows bursts for one account (load suite: 5000 orders on `load-account`) | The lock covers only the sum query plus the rest of the pipeline. `idx_orders_account_state` keeps the sum an index range scan. SPEC-0101 measures it after this ticket. |
| Exposure sum grows with the number of open orders per account | Indexed, and open orders end at end of day (DAY). If needed, a follow-up could keep a counter (Decision 1 trade-off, recorded). |
| A DB connection is held during the price-service call (≤ 4 s, MARKET only) | Bounded timeouts. The call happens before the lock, so it never blocks other creates of the account. |
| Price service down means no MARKET orders (fail closed, approved) | The refusal message says why. Priced orders are unaffected. The compose stack starts the price service with oms-core, and its seed quotes AAPL, IBM, INTC, MSFT and NVDA. |
| Open MARKET orders that predate this ticket have no `referencePx` and count 0 | Only orders open at deploy time. DAY orders expire at end of day. Recorded in the KB. |
| UI fills `settlCurrency` from the instrument's currency, so non-USD instruments are refused for USD-limit accounts | The approved assumption (no FX). Recorded in the KB and FR. Accounts trading CHF need a CHF limit record. |
| A resent create could have been answered as a limit refusal instead of a duplicate | The rules skip creates whose `(sessionId, clOrdId)` exists. The unique constraint still catches a race. Covered by a test. |
| Many existing integration tests create MARKET orders without a price service | `StubReferencePrices` is imported by the base class and quotes 100 by default. |
| Replay or golden fixtures compare whole snapshots | The additive null field. The affected fixtures are updated in the same task. |

## Test Strategy

New test classes:
- unit: `PreTradeLimitRulesTest`, `PreTradeLimitServiceTest` and `PriceServiceReferencePriceSourceTest`
  (`org.example.oms.service.limits`);
- integration (`org.example.oms.integration`, extending `AbstractKafkaPostgresIntegrationTest`):
  `PreTradeLimitIntegrationTest`, `PreTradeLimitConcurrencyIntegrationTest`,
  `PreTradeLimitKafkaIntegrationTest` and `PreTradeLimitPriceServiceIntegrationTest`.

The integration tests insert their own account and limit rows (unique account names, through the
0102 account fixture plus `AccountLimitRepository` or `JdbcTemplate`). "Nothing written" means a
count of `orders` by `clOrdId`, `order_events` by orderId or clOrdId, and outbox rows before and
after, all unchanged.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `PreTradeLimitIntegrationTest#orderQuantityAboveLimitIsRefusedAndExactLimitAccepted` | POST LIMIT qty 1,001 gives 400, `FAILED`, a message containing the account and "maximum order quantity limit", and no orders, order_events or outbox rows. Qty 1,000 gives 201. |
| AC-1 | unit | `PreTradeLimitRulesTest#maxOrderQty_refusesAboveAndAcceptsEqual` | The rule boundary and message. |
| AC-2 | integration | `PreTradeLimitIntegrationTest#orderNotionalAboveLimitIsRefusedAndStopValuedAtStopPx` | 1,000 @ 100.01 is refused naming the notional limit, with nothing written. STOP 1,000 with `stopPx` 100.00 is accepted. |
| AC-2 | unit | `PreTradeLimitServiceTest#checkPriceUsesPriceForLimitAndStopLimitAndStopPxForStop` | The check price for each `ordType`. |
| AC-3 | integration | `PreTradeLimitIntegrationTest#openExposureRefusesUntilFirstOrderCancelled` and `#openExposureReleasedWhenFirstOrderFilled` | 600 @ 100 is refused naming open exposure while the 1,000 @ 100 order is open. After cancel (and, separately, a full fill through `ExecutionCreateCmd`) the same order is accepted. |
| AC-4 | integration | `PreTradeLimitIntegrationTest#partialFillReducesExposure` | After a fill of 600, 1,000 @ 100 is accepted (exposure 40,000 + 100,000 ≤ 150,000). |
| AC-5 | integration | `PreTradeLimitIntegrationTest#marketOrderValuedAtQuoteLastAndLimitOrderDoesNotAskPriceService` | The stub quotes 50. MARKET qty 3,000 against a 100,000 notional limit is refused (150,000), qty 2,000 is accepted, and its stored `referencePx` is 50. A following MARKET order is refused on exposure at 100,000 + 2,000×50 > the limit. A LIMIT create leaves the stub's request log empty. |
| AC-5 | unit | `PreTradeLimitServiceTest#limitOrderNeverCallsReferencePriceSource` | Mockito `verifyNoInteractions` on the source. |
| AC-6 | unit | `PriceServiceReferencePriceSourceTest#notFoundIsNoQuote`, `#unreachableIsUnavailable`, `#slowAnswerTimesOutWithinFiveSeconds` | A JDK `HttpServer` answers 404, the port is closed, or the server sleeps 10 s. The results are `NO_QUOTE`, `UNAVAILABLE`, and `UNAVAILABLE` in under 5 s. |
| AC-6 | integration | `PreTradeLimitPriceServiceIntegrationTest#marketOrderRefusedWhenPriceServiceSilent` (`oms.test.stub-reference-prices=false`, URL pointing at a JDK `HttpServer` that never answers, or answers 404 in a second case) | The POST answers 400 within 5 s, with "No reference price is available" in the message and nothing written. |
| AC-7 | integration | `PreTradeLimitIntegrationTest#accountWithoutLimitRecordIsRefused` | An account in 0102's reference data with no `account_limit` row is refused with "has no pre-trade limits", and nothing is written. |
| AC-8 | integration | `PreTradeLimitConcurrencyIntegrationTest#concurrentCreatesSpendExposureOnce` | 10 threads behind a `CountDownLatch` POST 1,000 @ 100 for one account with a 150,000 exposure limit. Exactly one 201 and nine 400s naming open exposure. `orderRepository.sumOpenExposure(account)` is 100,000. |
| AC-9 | integration | `PreTradeLimitKafkaIntegrationTest#limitBreachOnCommandsTopicIsRefusedAckedNotDeadLettered` | An `OrderCreateCmd` over the limit on the commands topic: the command log shows `REFUSED` with the limit message, there is no orders row, the consumer offset is committed, and nothing appears on the commands dead-letter topic within the error-policy window. |
| AC-10 | integration | `PreTradeLimitIntegrationTest#refusalCounterIncrementsPerLimitType` | Reads `/actuator/prometheus` before and after one refusal of each of qty, notional and exposure. `oms_pretrade_limit_refusals_total{limit="order_qty"}`, `{limit="order_notional"}` and `{limit="open_exposure"}` each rise by 1. After SPEC-0098 the read sends the ops test token (A6). |
| AC-11 | integration | `PreTradeLimitIntegrationTest#placedMarketOrderNotCountedTwice` | A client LIMIT order 1,000 @ 100 (LIVE, exposure 100,000), then `OrderPlaceCmd` places 500. `sumOpenExposure` is still 100,000, and a create of 500 @ 100 is accepted under a 150,000 limit. |
| (guard) | unit | 0102's rule coverage guard plus `PreTradeLimitRulesTest` | Each of the six rule ids has a passing and a refusing case. |
| (dup) | integration | `PreTradeLimitIntegrationTest#resentCreateIsStillReportedAsDuplicate` | A resent accepted create at the exposure limit is answered 409 duplicate, not a limit refusal. |
| (migration) | integration | existing `LiquibaseMigrationIntegrationTest` | The new changelog applies, `ddl-auto: validate` passes, and seeded accounts have limit rows. |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | No contract files added or changed. oms-core consumes the existing generated `Quote`. |
| P-02 | Specification before code, generated models only | comply | No API or message change. The price-service response is read as the generated `Quote`. `AccountLimit` is a JPA entity, not an API model. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change. The snapshot gains an additive nullable field, which is compatible under SPEC-0111. |
| P-05 | Every state change is recorded in the event log | comply | A refused create changes nothing. An accepted create appends `NEW_ORDER` as today, and its snapshot includes `referencePx`, so replay reproduces it. Limits are reference data, not order state. |
| P-06 | Kafka only through the transactional outbox | comply | No new publishing. Refusals roll back, so no outbox row is written. |
| P-07 | Schema changes through new Liquibase changesets | comply | A new `<NNN>-account-limits.yaml` (next free number) included from master. No applied changeset is edited. The entities match under `ddl-auto: validate`. |
| P-08 | Concurrency and idempotency are explicit | comply | A per-account `SELECT … FOR UPDATE` on `account_limit` serializes the exposure check through commit (AC-8 test). A resent create skips the limit rules and is still reported as a duplicate by the unique key. Kafka refusals are acknowledged once. |
| P-09 | Commands and queries stay separate | comply | Checks run only on the command path. The query API is unchanged. |
| P-10 | State transitions go through the state machine and task pipeline | comply | No transitions added. The checks are rules inside `ValidateOrderTask` in `OrderCreationPipeline`, before state is set. |
| P-11 | Layering and conventions | comply | Rules → `PreTradeLimitService` → repositories. Constructor injection and Lombok. Packages `org.example.oms.{model,repository,service.limits,config}`. The client mirrors `PriceServiceQuoteClient`, and the lock mirrors `findLockedByOrderId`. |
| P-12 | Jackson 3 only | comply | `RestClient` uses Boot's Jackson 3 converter. No `com.fasterxml.jackson.databind` import. |
| P-13 | Errors and validation follow the framework specs | comply | Refusals are 0102 rules through `markValidationFailed`, giving the existing 400 `CommandResult`/Problem shape. Price-service failures become a result and are logged, not swallowed. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC maps to the unit and integration tests above, written before the implementation tasks. |
| P-15 | Observability | comply | Counter `oms.pretrade.limit.refusals{limit}`. INFO refusal log with account, clOrdId, rule and values. WARN on price-service failure with symbol and elapsed ms. The `RestClient` call is traced by the existing HTTP client observation. |
| P-16 | Security | comply | No secrets: the price-service URL comes from an environment variable. Input is already validated by the 0102 rules. The symbol goes into a URI template variable, so it is encoded. Limit maintenance stays in changelogs (admin API out of scope). |
| P-17 | Simplicity and dependencies | comply | No new library or infrastructure. No cache, no retry, no counter table (Decisions 1, 4). One compose environment variable. |
| P-18 | Modules build standalone | comply | Only oms-core changes in code. It already depends on oms-contracts, and no contracts change means no consumer impact. |
| P-19 | Documentation follows behaviour | comply | The KB pages listed below are updated in this ticket. |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-0xx-enforce-pre-trade-limits.md`, using the next free FR
  number at implementation time: the three limits, notional and exposure definitions, fail-closed
  cases, currency rule, the gap on replace and placement, and the metric. Register it in
  `functional-requirements/index.md` and link it from FR-002.
- `capabilities/order-capture.md`: pre-trade limits checked at creation.
- `domain/concepts/order-lifecycle.md` §5.3: the pre-trade rejection is now built, with the limit
  example and message.
- `framework/validation-engine.md`: the status note lists the six limit rules in the 0102 rule list.
- `architecture/context/price-service.md`: oms-core is a consumer (MARKET order valuation, timeouts
  1 s / 3 s, fail closed).
- `domain/model/order.md`: the new `referencePx` field.
- `domain/model/` reference-data page (from SPEC-0102): the `account_limit` table, the seed defaults,
  and that a new account needs a limit row.
- `domain/model/glossary.md`: order notional, open exposure, reference price.
