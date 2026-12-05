# Design — SPEC-0102: Make order validation rule-based and complete

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Today.** `OrderCreateCmd` (HTTP `POST /api/command/execute` and the Kafka `commands` topic) is
handled by `oms-core/src/main/java/org/example/oms/service/command/OrderCreateCommandProcessor.java`,
which runs the pipeline `OrderCreationPipeline`: `CheckExpectedVersionTask` → `ValidateOrderTask` →
`AssignOrderIdTask` → `AssignExpireTimeTask` → `SetOrderStateTask` → `PersistOrderTask` →
`PublishOrderEventTask`. A failed task stops the pipeline and the processor rolls the transaction
back, so a refused create writes no `orders`, `order_events` or `outbox` row. `CommandController`
answers a refused create with 400 and a `CommandResult` of status `FAILED` carrying the task's
message; `CommandListener` logs it as `refused`, records it in `command_log` and acknowledges the
record (no dead letter).

`oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java` is one chain of
`if` blocks: order not null; symbol, side, account, sessionId, clOrdId, ordType required;
`orderQty` positive; LIMIT needs `price`; STOP / STOP_LIMIT need `stopPx`; GTC refused
(`GTC_NOT_SUPPORTED`); GTD needs an `expireTime` after the received time; no `parentOrderId` naming a
client order (`Leg.CLI`). It checks presence only, so `price: 0`, `stopPx: -1` and a STOP_LIMIT
without `price` pass. `ValidateOrderTaskTest` covers sessionId, GTC and GTD only.

Placement (`OrderPlaceCmd`) is checked by
`oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java` (refusals
become the `urn:oms:error:placement-refused` problem, 400, in `CommandController`). It checks that a
LIMIT market order has *a* price, not that it is positive.

oms-core holds no instrument or account data. Liquibase changelogs live in
`oms-core/src/main/resources/db/changelog/` (highest today: `026-order-notices.yaml`), included from
`db.changelog-master.yaml`; recent changelogs carry no context so the archive replica (SPEC-0052) is
migrated with them too. The replica's publication `oms_history` lists its tables explicitly, so a new
table is not replicated unless added to it.

**Closest examples followed.** `ValidatePlacementTask` (a validation task that reads the database
through a repository and refuses with `markValidationFailed`); `026-order-notices.yaml` (changelog
layout: tag changeset, then the change, with rollback); `CommandListenerKafkaIntegrationTest#gtdCreateWithoutExpireTimeIsNotPersisted`
(Kafka refusal test); `OrderPlaceIntegrationTest#refusesNonPositiveQuantity` (placement refusal test).

**Read.** `framework/validation-engine.md`, `framework/exception-handling.md`,
`framework/task-orchestrator.md`, `capabilities/functional-requirements/FR-002-validate-new-orders.md`,
`architecture/technical-debt/technical-debt-register.md` (TD-4), and the proposals of SPEC-0106,
SPEC-0108, SPEC-0109, SPEC-0111 (before this ticket) and SPEC-0103, SPEC-0104, SPEC-0110, SPEC-0101
(after it, which rely on this one).

### Assumptions about the tickets implemented before this one

Implementation order: 0107 → 0106 → 0108 → 0109 → 0111 → **0102** → 0103 → … This design assumes:

- **SPEC-0108** is done: `Task#getOrder()` is gone and `OrderCreationPipeline` is declared as one
  ordered list in `OrderCreateCommandProcessor`, with `ValidateOrderTask` in the same position, and a
  test pins the sequence by task name. This ticket **does not change that list**: `ValidateOrderTask`
  keeps its class name (so the `oms_task` tag and the `task ValidateOrderTask` span are unchanged), and
  the rules live inside it. If 0108 put the declaration elsewhere (e.g. a pipeline-definitions class),
  nothing here changes. The `getOrder()` overrides shown in the current `ValidateOrderTask` /
  `ValidatePlacementTask` will already be gone.
- **SPEC-0108** introduced one shared processor result type. This ticket reads results only through
  existing callers, so it is unaffected.
- **SPEC-0106** is done: `CommandController` takes a create refusal's answer (400 + `CommandResult`
  `FAILED`) and a placement refusal's problem type (`placement-refused`) from the command registry.
  Both stay as they are; this ticket adds no registry entry and changes no entry.
- **SPEC-0109** is done: architecture tests for P-06/P-09/P-10/P-11 run in `test`. The new classes
  are placed so that they pass: rules live under `org.example.oms.service..`, depend on a service,
  never on a controller; repositories depend on nothing above them; constructor injection only; no
  `Order` state is set.
- **SPEC-0111** is done (snapshot upcaster rule). This ticket adds no field to `Order` and does not
  change the order snapshot, so no upcaster is needed.
- **SPEC-0107** changes Kafka error handling; a validation refusal is not an error (it is a normal
  `refused` outcome, acknowledged), so it is unaffected.

## Approach

### 1. Order rules as a declared list

New package `org.example.oms.service.command.validation`:

```java
/** What a rule is evaluated against: the order and the instant "now" is judged at (received time). */
public record OrderRuleInput(Order order, Instant receivedAt) {}

/**
 * One named order rule (SPEC-0102). appliesTo selects the orders it is evaluated for; check returns
 * true when the order passes; message builds the refusal text when it does not.
 */
public record OrderRule(
        String id,
        Predicate<OrderRuleInput> appliesTo,
        Predicate<OrderRuleInput> check,
        Function<OrderRuleInput, String> message) {

    /** The refusal message, or empty when the rule does not apply or the order passes. */
    public Optional<String> evaluate(OrderRuleInput input) {
        if (!appliesTo.test(input) || check.test(input)) return Optional.empty();
        return Optional.of(message.apply(input));
    }
}

/** The order rules of order creation, in evaluation order (SPEC-0102). The one place to read them. */
@Component
@RequiredArgsConstructor
public class OrderRules {
    private final ReferenceDataService referenceData;
    private final OrderRepository orderRepository;   // for no-market-order-under-client-order
    private List<OrderRule> rules;                   // built once, unmodifiable
    public List<OrderRule> rules() { ... }
}
```

`OrderRules` builds the list once (lazily or in a `@PostConstruct`-free constructor body via a
private `declare()` method), unmodifiable. Rule ids are kebab-case and unique; building the list fails
with `IllegalStateException` on a duplicate id.

**The declared list, in evaluation order** (messages of existing rules are byte-for-byte today's):

| # | Rule id | Applies to | Passes when | Refusal message |
|---|---|---|---|---|
| 1 | `symbol-required` | all | symbol not null/blank | `Symbol is required` |
| 2 | `side-required` | all | side not null | `Side is required` |
| 3 | `account-required` | all | account not null/blank | `Account is required` |
| 4 | `session-id-required` | all | sessionId not null/blank | `SessionId is required` |
| 5 | `cl-ord-id-required` | all | clOrdId not null/blank | `ClOrdId is required` |
| 6 | `ord-type-required` | all | ordType not null | `Order type is required` |
| 7 | `order-qty-positive` | all | orderQty not null and > 0 | `Order quantity must be positive` |
| 8 | `limit-needs-price` | ordType LIMIT | price not null | `Limit orders must have a price` |
| 9 | `stop-needs-stop-px` | ordType STOP or STOP_LIMIT | stopPx not null | `Stop orders must have a stop price` |
| 10 | **`stop-limit-needs-price`** (new) | ordType STOP_LIMIT | price not null | `Stop-limit orders must have a price` |
| 11 | **`price-positive`** (new) | price not null | price > 0 | `Price must be positive` |
| 12 | **`stop-px-positive`** (new) | stopPx not null | stopPx > 0 | `Stop price must be positive` |
| 13 | `gtc-not-supported` | all | timeInForce ≠ GOOD_TILL_CANCEL | `ValidateOrderTask.GTC_NOT_SUPPORTED` (unchanged text) |
| 14 | `gtd-expire-time-required` | timeInForce GOOD_TILL_DATE | expireTime not null | `expireTime is required for GOOD_TILL_DATE orders` |
| 15 | `gtd-expire-time-in-future` | GOOD_TILL_DATE with expireTime | expireTime after `receivedAt` | `expireTime must be in the future for GOOD_TILL_DATE orders` |
| 16 | **`instrument-known`** (new) | all | `referenceData.isActiveInstrument(symbol)` | `Unknown or inactive instrument: <symbol>` |
| 17 | **`account-known`** (new) | all | `referenceData.isActiveAccount(account)` | `Unknown or inactive account: <account>` |
| 18 | `no-market-order-under-client-order` | parentOrderId not null | parent not found or parent leg ≠ CLI | `Order <parentOrderId> is a client order: place market orders for it with OrderPlaceCmd` |

Ordering rationale: the existing rules keep their relative order (AC-8: an order that broke an old
rule first still gets that rule's message, because every new rule sits after the field rule it
depends on, and the cheap field rules run before the two database rules). Rules 16–17 assume rules 1
and 3 passed (non-blank symbol/account), which the list order guarantees; their `appliesTo` also
guards against blank values so each rule can be evaluated on its own in tests. Rule 18 stays last, as
today.

`price-positive` applies to any order that carries a price, including a MARKET order that sends one
(proposal: "`price`, when present"). No client in the repository sends a non-positive price.

The "Order is null" check stays as a guard at the top of `ValidateOrderTask` (it is unreachable from
the API and is not an order rule).

### 2. `ValidateOrderTask` evaluates the list

```java
public TaskResult execute(OrderTaskContext context) {
    Order order = context.getOrder();
    if (order == null) { ...unchanged "Order is null" refusal... }
    Instant receivedAt = context.getReceivedTime() != null ? context.getReceivedTime() : clock.instant();
    OrderRuleInput input = new OrderRuleInput(order, receivedAt);
    for (OrderRule rule : orderRules.rules()) {
        Optional<String> refusal = rule.evaluate(input);
        if (refusal.isPresent()) {
            log.info("Order refused by rule {}: clOrdId={}, {}", rule.id(), order.getClOrdId(), refusal.get());
            context.markValidationFailed(refusal.get());
            return TaskResult.failed(getName(), refusal.get());
        }
    }
    log.info(...unchanged "Order validation passed..." line...);
    return TaskResult.success(getName(), "Order validation passed");
}
```

Constructor: `ValidateOrderTask(OrderRules orderRules, Clock clock)` (the `OrderRepository`
dependency moves into `OrderRules`). `GTC_NOT_SUPPORTED` stays on `ValidateOrderTask` (it is
referenced by `ValidatePlacementTask` and tests). First failing rule wins, as today.

### 3. Placement price

`ValidatePlacementTask`, after the quantity checks and before the LIMIT-needs-price check:

```java
if (command.getPrice() != null && command.getPrice().signum() <= 0) {
    return refuse(context, "price must be positive");
}
```

Placement is not part of the order rule list (proposal scope: the rule list is for `OrderCreateCmd`);
the existing problem mapping gives 400 `placement-refused`.

### 4. Reference data

- Entities in `org.example.oms.model` (sibling of `OutboxMessage`; Lombok `@Getter @NoArgsConstructor`,
  JPA `@Entity`, read-only use):
  - `Instrument` → table `instrument`: `symbol` (`@Id`), `name`, `active`.
  - `Account` → table `account`: `accountId` (`@Id`, column `account_id`), `name`, `active`.
- Repositories in `org.example.oms.repository`:
  - `InstrumentRepository extends JpaRepository<Instrument, String>` with
    `boolean existsBySymbolAndActiveTrue(String symbol)`;
  - `AccountRepository extends JpaRepository<Account, String>` with
    `boolean existsByAccountIdAndActiveTrue(String accountId)`.
- Service `org.example.oms.service.ReferenceDataService` (`@Service`, `@Transactional(readOnly = true)`
  methods): `boolean isActiveInstrument(String symbol)`, `boolean isActiveAccount(String account)`.
  Null or blank → `false`. Exact, case-sensitive match (oms-ui upper-cases symbols already; accounts
  are matched as sent).

No cache: two primary-key `exists` queries per create (see Risks). No API to read or maintain the
data (out of scope).

```mermaid
sequenceDiagram
    participant C as CommandController / CommandListener
    participant P as OrderCreateCommandProcessor
    participant V as ValidateOrderTask
    participant R as OrderRules
    participant S as ReferenceDataService
    C->>P: OrderCreateCmd
    P->>V: execute(context)  (pipeline unchanged)
    V->>R: rules()
    loop each rule in declared order
        V->>V: rule.evaluate(input)
        V-->>S: isActiveInstrument / isActiveAccount (rules 16, 17)
    end
    alt a rule refuses
        V-->>P: TaskResult.failed(message) → rollback, 400 FAILED / Kafka "refused"
    else all pass
        V-->>P: success → AssignOrderId … PublishOrderEvent (unchanged)
    end
```

### 5. Mapping of the proposal's What-Changes bullets

| Proposal bullet | Where |
|---|---|
| Declared list of named rules, first failure refuses, messages kept | `OrderRule`, `OrderRules`, `ValidateOrderTask` (§1–2) |
| `price` > 0, `stopPx` > 0, STOP_LIMIT needs price | rules 10–12 |
| symbol / account known and active | rules 16–17, `ReferenceDataService`, repositories, entities (§4) |
| `OrderPlaceCmd` price > 0 | `ValidatePlacementTask` (§3) |
| Reference tables + seed via Liquibase | new changelog (Data & Persistence) |
| One test per rule + guard | `OrderRulesTest` (Test Strategy) |
| KB updates | Knowledge Base Updates |

### 6. Keeping clients, scripts and later tickets working

The seed (Data & Persistence) is the union of every symbol and account found in the repository on
2026-12-05:

- smoke and perf scripts: `lgtm-smoke-test.ps1` and `query-service-smoke-test.ps1` (`ACC-SMOKE`,
  `AAPL`), `instrumentation-overhead.ps1` (`ACC-PERF`, `AAPL`);
- load suite (SPEC-0101) `LoadSuiteRunnerTest` (`load-account`, `AAPL`) and replay harness
  (`replay-account`); mission-control's default (`mc-account`, `AAPL`);
- `order-generator.ipynb` (`account-01` … `account-10`, 30 symbols); the OpenAPI example
  (`account-01`);
- oms-core integration tests (every literal `ACC-*`, `ACCT-1`, `A1`, `ACC`, symbols `AAPL`, `MSFT`);
- oms-ui tests and the price service catalogue (`AAPL`, `MSFT`, `IBM`, `NVDA`, `INTC`, `ORCL`,
  `BTCUSD`);
- **`ACC-E2E`** for SPEC-0110's browser e2e journey (MARKET BUY → FILLED, an instrument the price
  service knows: `AAPL`). The journey must enter `ACC-E2E` (or any seeded account) — see
  "requester decisions" in Risks.

`ZZZZ` is deliberately **not** seeded: tests use it as the unknown symbol (venue reject texts in
`ExchangeWorkflowIntegrationTest` do not create orders for it).

**Two test-side adjustments** are needed because a static seed cannot cover them (test set-up only;
no assertion changes):

1. `ExecutionViewQueryIntegrationTest` creates orders for per-run random accounts (`ACC-QA-<run>`,
   `ACC-QB-<run>`, `ACC-QN-<uuid>`, `ACC-QO-<uuid>`) to isolate its query results in the shared
   database. It registers each such account first through a new test helper
   `ReferenceDataFixtures.activeAccount(JdbcTemplate, String)` (`insert … on conflict do nothing`),
   called from its own set-up code before `createLiveOrder`.
2. `ReplayHarnessIntegrationTest` truncates every public table except Liquibase's. Its table query
   additionally excludes the reference tables (`instrument`, `account`), otherwise it wipes the seed
   for every later test class sharing the container.

At implementation time, the plan re-runs the inventory (grep for `account`/`symbol` literals in
`oms-core/src/test`, `oms-core/scripts`, `mission-control/src`, `oms-ui/frontend/src`, notebooks) so
that values added by SPEC-0106…0111 are seeded too.

**For the tickets after this one** (offered, not built here):

- SPEC-0103 adds its limit rules to the `OrderRules` list after `account-known`, and its limits table
  references `account(account_id)`; its seed limits cover the accounts seeded here (brief requirement).
- SPEC-0104 may add an instrument → venue rule later; it is not needed here.
- SPEC-0097/0098 do not affect validation.

## Contract Changes

None — no OpenAPI or Avro change. Refusals use the existing `CommandResult` (`status: FAILED`,
`message`) for creates and the existing `placement-refused` problem for placements. The behaviour
change (unknown symbol/account and non-positive prices now refused) is marked **BREAKING (behaviour,
not contract)** in the proposal, with its consumers listed; the seed keeps them working.

## Data & Persistence

New changelog **`NNN-reference-data.yaml`**, where NNN is the next free changelog number at
implementation time (027 today), included at the end of `db.changelog-master.yaml`. No context (the
replica is migrated with it too, like 019–026; the query profile validates entities with
`ddl-auto: validate`, so the tables must exist there). Not added to publication `oms_history`: the
query side never reads them, and the replica gets its rows from the same changelog.

Changesets:

1. `NNN-tag-before-reference-data` — `tagDatabase: before-NNN-reference-data`.
2. `NNN-instrument-table` — `createTable instrument`:
   - `symbol varchar(255)` primary key (`pk_instrument`), same width as `orders.symbol`;
   - `name varchar(255)` nullable;
   - `active boolean not null default true`.
   Rollback: `dropTable instrument`.
3. `NNN-account-table` — `createTable account`:
   - `account_id varchar(255)` primary key (`pk_account`);
   - `name varchar(255)` nullable;
   - `active boolean not null default true`.
   Rollback: `dropTable account`.
4. `NNN-instrument-seed` — `loadData` from `db/changelog/data/NNN-instruments.csv` (columns
   `symbol;name;active`), all `active=true`. Rollback: `delete from instrument`.
5. `NNN-account-seed` — `loadData` from `db/changelog/data/NNN-accounts.csv` (columns
   `account_id;name;active`), all `active=true`. Rollback: `delete from account`.

Seed content (2026-12-05 inventory; extended by the implementation-time re-inventory):

- **Instruments (33):** AAPL, MSFT, IBM, NVDA, INTC, ORCL, BTCUSD, ADBE, AMD, AMZN, BAC, COST, CSCO,
  CVX, DIS, GOOGL, HD, JNJ, JPM, KO, MA, MCD, META, NFLX, NKE, PFE, PG, PYPL, QCOM, TSLA, V, WMT, XOM
  (and any further symbol the re-inventory finds).
- **Accounts:** ACC, A1, ACC-1, ACCT-1, ACC-CL, ACC-CQ, ACC-DLT, ACC-DUP, ACC-EOD, ACC-ES, ACC-EVT,
  ACC-EXCH, ACC-EXP, ACC-GTD, ACC-HDR, ACC-HOLD, ACC-HOT, ACC-INSTR, ACC-KAFKA, ACC-LC, ACC-META,
  ACC-OE, ACC-OLD, ACC-OTLP, ACC-PERF, ACC-PREC, ACC-PRJ, ACC-Q, ACC-SEARCH, ACC-SMOKE, ACC-SPREAD,
  ACC-TRC, ACC-TREE, ACC-TWO, ACC-VER, ACC-W, ACC-WS, ACC-E2E, load-account, replay-account,
  mc-account, golden-account, account-01 … account-10.

Later additions or deactivations are new changesets (never edits of these). Existing orders are not
touched; there is no foreign key from `orders` to the new tables (historic orders may name values
that are not seeded, and the replica's relaxed keys must not be disturbed). No optimistic locking:
the tables are read-only to the application. Primary keys give uniqueness of the natural keys (P-08).

Entity mapping must match exactly (`ddl-auto: validate`): `Instrument.symbol` `String`,
`Account.accountId` `String`, `name` `String`, `active` `boolean`.

## Events & Messaging

None — a refused create writes no event and no outbox message (the pipeline stops in
`ValidateOrderTask`, before `PersistOrderTask` / `PublishOrderEventTask`, and the transaction rolls
back). On Kafka the refusal is the existing `refused` outcome: logged, recorded in `command_log`,
acknowledged, not dead-lettered. Redelivery of the same refused command is refused again with the
same result (validation is deterministic for unchanged reference data); no new idempotency concern.

## Domain, State & Orchestration

- No state-machine change and no new transition: a refused create never gets a state, as today.
- Task pipeline unchanged (`OrderCreationPipeline` sequence and names as pinned by SPEC-0108;
  `OrderPlacePipeline` unchanged). Only the inside of `ValidateOrderTask` and one check in
  `ValidatePlacementTask` change.
- Validation rules and their messages: the table in Approach §1, plus `price must be positive` on
  placement.
- Error responses (unchanged shapes, P-13):
  - create, HTTP: 400, `CommandResult{status: FAILED, message: <rule message>}`;
  - create, Kafka: `command_log` outcome `refused` with the rule message, record acknowledged;
  - placement, HTTP: 400 problem `urn:oms:error:placement-refused`, `detail` = the message.

## Alternatives & Decisions

- **D1 — Rules as a declared list of records in one `OrderRules` component (chosen).**
  *Rejected:* (a) **one Spring bean per rule** (`@Component class PricePositiveRule implements
  OrderRule`, collected by `List<OrderRule>` injection) — the order would come from `@Order`
  annotations again, exactly what SPEC-0108 removed for tasks, and no single place shows the rules;
  (b) **building the generic `ValidationEngine` / `ValidationRule<T>` / asset-class factories of
  `validation-engine.md`** — out of scope (proposal) and speculative for 18 order rules (P-17);
  (c) **keeping the `if` chain and adding tests** — does not give rule ids, so the coverage guard
  (AC-7) cannot be written and SPEC-0103 has no place to add rules.
- **D2 — Rules are separate from pipeline tasks**; `ValidateOrderTask` stays the one task. *Rejected:*
  one task per rule — changes the pinned pipeline sequence and the `oms_task` metric cardinality, and
  SPEC-0108's pipeline test would need rewriting for no behavioural gain.
- **D3 — Reference data in two local tables, seeded by Liquibase** (approved proposal assumption).
  *Rejected:* a synchronous call to oms-price-service's `InstrumentCatalog` at order time — makes order
  entry depend on another service, and there is no account source anywhere.
- **D4 — No cache for the lookups.** Two primary-key `exists` queries per create on a tiny table are
  sub-millisecond. *Rejected:* a Caffeine/Spring cache — a new dependency and a staleness question for
  a cost SPEC-0101 can measure first (P-17).
- **D5 — Seed via `loadData` CSV files** rather than inline `insert` changes — ~80 rows stay readable
  and diffable. Both are core Liquibase; no new dependency.
- **D6 — No foreign key from `orders` to the reference tables.** Stored orders may name values that
  were never seeded; the check belongs to order creation, not to the schema.
- **D7 — `ACC-E2E` seeded for SPEC-0110's journey**, so the e2e account is explicit and SPEC-0103 can
  give it limits.

No new dependency and no build change.

## Risks & Mitigations

- **A client sends an unseeded symbol/account and is suddenly refused** (BREAKING behaviour).
  Mitigation: the inventory above plus the implementation-time re-inventory; `ReferenceDataSeedTest`
  pins the values that scripts outside CI use (smoke, perf, load, mission-control, notebook, e2e), so
  removing one fails `test`; the full `integrationTest` suite proves the test values.
- **The replay harness truncate or another test wipes the seed** → later tests fail with "Unknown
  or inactive account". Mitigation: the truncate excludes the reference tables (§6); the plan greps the
  tests for other bulk deletes (none found besides `ReplayHarnessIntegrationTest`).
- **Order of rules changes a message an existing test expects** (an order breaking two rules).
  Mitigation: existing rules keep their relative order; new rules sit after the field rules they
  depend on; `ValidateOrderTaskTest` and the per-rule cases assert the messages (AC-8).
- **Latency of two extra queries on the create path.** Small; SPEC-0101 re-measures. If it matters,
  D4 can be revisited.
- **Messages for unknown instrument/account echo client input** (symbol up to 255 chars). It is the
  client's own value returned to it; logged at INFO with the rule id.
- **Replica**: the tables are created and seeded there by the same changelog and are not published;
  nothing reads them on the query profile beyond entity validation.

**For the requester:** SPEC-0110's e2e journey must use a seeded account (proposed `ACC-E2E`), and
`ExecutionViewQueryIntegrationTest` gains one set-up line per random account (no assertion changes).

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `OrderRulesTest#eachRuleRefusesItsCase` (case `price-positive`, price 0 and -1) | rule refuses with `Price must be positive` |
| AC-1 | integration | `OrderValidationIntegrationTest#limitOrderWithNonPositivePriceIsRefused` (new; params `0`, `-1`) | HTTP 400, body `status: FAILED`, message `Price must be positive`; no `orders` row for the clOrdId, no `order_events` row for the commandId, no `outbox` row for the correlationId |
| AC-2 | unit | `OrderRulesTest#eachRuleRefusesItsCase` (cases `stop-px-positive` for STOP and STOP_LIMIT with 0 and -1; `stop-limit-needs-price`) | refusal messages `Stop price must be positive` / `Stop-limit orders must have a price` |
| AC-2 | unit | `ValidateOrderTaskTest#stopLimitWithoutPriceIsRefused`, `#stopWithNonPositiveStopPxIsRefused` (new) | the task (whole list, real `OrderRules` with mocked `ReferenceDataService`) refuses with those messages |
| AC-3 | integration | `OrderValidationIntegrationTest#unknownInstrumentIsRefused`, `#inactiveInstrumentIsRefused` (inserts an inactive `ZZZI` row in the test, removed after) | HTTP 400 `FAILED`, message `Unknown or inactive instrument: ZZZZ` / `…: ZZZI`; no `orders` row |
| AC-3 | integration | `CommandListenerKafkaIntegrationTest#createForUnknownInstrumentIsNotPersisted` (new, sibling of `gtdCreateWithoutExpireTimeIsNotPersisted`) | Kafka create for `ZZZZ` is consumed, `command_log` outcome not `APPLIED` and message names `ZZZZ`, no `orders` row, nothing on the DLT |
| AC-3 | unit | `OrderRulesTest#eachRuleRefusesItsCase` (case `instrument-known`, absent and inactive via mocked service) | message names the symbol |
| AC-4 | integration | `OrderValidationIntegrationTest#unknownAccountIsRefused`, `#inactiveAccountIsRefused` (inserts inactive `ACC-INACTIVE`) | HTTP 400 `FAILED`, message `Unknown or inactive account: ACC-NOPE` / `…: ACC-INACTIVE`; no `orders` row |
| AC-4 | unit | `OrderRulesTest#eachRuleRefusesItsCase` (case `account-known`) | message names the account |
| AC-5 | integration | `OrderValidationIntegrationTest#validOrderForSeededInstrumentAndAccountIsAccepted` (LIMIT, STOP, STOP_LIMIT with positive prices) | 201, order reaches NEW/LIVE as today, one `order_events` row |
| AC-5 | integration | the whole oms-core `integrationTest` suite (with the two set-up adjustments of §6) | passes with no assertion changed |
| AC-5 | unit | `ReferenceDataSeedTest#seedCoversScriptsAndClients` (new; parses the two seed CSVs) | contains ACC-SMOKE, ACC-PERF, load-account, replay-account, mc-account, ACC-E2E, account-01…10, ACC-1, AAPL, MSFT, IBM, NVDA, INTC and the notebook symbols; does not contain ZZZZ |
| AC-5 | integration | `LiquibaseMigrationIntegrationTest` (existing) | the new changelog applies; entities validate |
| AC-6 | integration | `OrderPlaceIntegrationTest#refusesNonPositivePlacementPrice` (new, sibling of `refusesNonPositiveQuantity`) | 400 problem `placement-refused`, detail `price must be positive`; client order `placeQty` unchanged, no child order |
| AC-6 | unit | `ValidatePlacementTaskTest#refusesNonPositivePrice` (new class) | price 0 and -1 refused; price absent or positive passes this check |
| AC-7 | unit | `OrderRulesTest#eachRulePassesItsCase`, `#eachRuleRefusesItsCase` (parameterized over a case table `Map<String ruleId, RuleCase(passingOrder, refusingOrder, expectedMessage)>`) | for every rule id: the passing order gets `Optional.empty()` from that rule; the refusing order gets exactly the expected message |
| AC-7 | unit | `OrderRulesTest#everyDeclaredRuleHasACase` (guard) | the set of declared rule ids equals the case table's key set; fails naming any rule id without a case (and any case without a rule) |
| AC-7 | unit | `OrderRulesTest#ruleIdsAreUnique` | duplicate ids rejected |
| AC-8 | unit | `OrderRulesTest#eachRuleRefusesItsCase` (cases of the 13 pre-existing rules, messages as literals copied from today's `ValidateOrderTask`) | same messages as before |
| AC-8 | unit | `ValidateOrderTaskTest` (existing methods, unchanged assertions; constructor updated) + new `#firstFailingRuleWins` | sessionId, GTC, GTD behaviour unchanged; an order breaking `symbol-required` and `price-positive` gets `Symbol is required` |
| AC-8 | integration | `ClientOrderIntegrationTest` (existing, no-market-order-under-client-order refusal) | unchanged message over HTTP |

All new unit classes are untagged (run in `test`); `OrderValidationIntegrationTest` extends
`AbstractKafkaPostgresIntegrationTest` (tagged `integration`).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract change. |
| P-02 | Specification before code, generated models only | n/a | No API or message change; rules use the generated `Order`/cmd models as they are. |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched. |
| P-04 | Contracts evolve compatibly | n/a | No contract change; the behaviour change is marked BREAKING in the proposal with its consumers. |
| P-05 | Every state change is recorded in the event log | comply | No new state change; a refused create writes nothing; accepted creates unchanged (AC-5 asserts the event). |
| P-06 | Kafka only through the transactional outbox | comply | No Kafka publishing added. |
| P-07 | Schema changes through new Liquibase changesets | comply | One new changelog `NNN-reference-data.yaml` (next free number) with seed CSVs; no edit to 001–026; entities match (`ddl-auto: validate`); `LiquibaseMigrationIntegrationTest` passes. |
| P-08 | Concurrency and idempotency are explicit | comply | Reference tables are read-only to the app with primary keys on the natural keys; validation is deterministic, so a redelivered refused command is refused again with no effect. |
| P-09 | Commands and queries stay separate | comply | Rules and lookups are command-side only; the query API is untouched. |
| P-10 | State transitions go through the state machine and task pipeline | comply | Validation stays inside `ValidateOrderTask` / `ValidatePlacementTask` in the unchanged pipelines; no state set. |
| P-11 | Layering and conventions | comply | Entities in `org.example.oms.model`, repositories in `.repository`, `ReferenceDataService` and rules under `.service`; rules use the service, not repositories directly (except the existing parent lookup moved with its rule); constructor injection, Lombok. |
| P-12 | Jackson 3 only | n/a | No JSON binding added. |
| P-13 | Errors and validation follow the framework specs | comply | Same refusal shapes (CommandResult FAILED, `placement-refused` problem); `validation-engine.md` status note updated to describe the rule list. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC mapped above; per-rule cases plus a guard test; tests written before the rules. |
| P-15 | Observability | comply | Refusal logged with rule id and clOrdId (SLF4J); existing `oms_task_*{outcome,error}` and pipeline spans cover the flow; no new flow needing new metrics. |
| P-16 | Security | comply | Input validated at the command boundary against reference data; no secrets; entitlements are SPEC-0105. |
| P-17 | Simplicity and dependencies | comply | Records + one component; no engine, no cache, no new dependency (D1, D4). |
| P-18 | Modules build standalone | comply | oms-core only; no contract change, so no consumer is affected. |
| P-19 | Documentation follows behaviour | comply | FR-002, validation-engine, TD-4 and a new domain-model page updated (below). |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-002-validate-new-orders.md` — list every rule id with its
  message (including the five new create rules and the placement price), `implementation: built`,
  sources add `OrderRules.java` and `OrderRulesTest.java`.
- `framework/validation-engine.md` — implementation-status note: order rules are a declared list
  (`OrderRules`, `OrderRule`) evaluated by `ValidateOrderTask`; the generic engine and asset-class
  factories remain unbuilt.
- `architecture/technical-debt/technical-debt-register.md` — remove (close) TD-4 with a pointer to
  SPEC-0102.
- `domain/model/reference-data.md` (new) — the `instrument` and `account` tables, what "active"
  means, that changes go through a new changelog, and that `orders` has no foreign key to them; linked
  from `domain/model/index.md` and `domain/model/glossary.md` (instrument, account).
- `domain/model/order.md` — one line: `symbol` and `account` must name active reference data at
  creation.
