# Design — SPEC-0178: Refuse placement prices beyond the client's limit

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **Placement.** `OrderPlaceCommandProcessor` runs: lock the client order (`PlaceOrderTask`, root first), duplicate check, expected version,
  `ValidatePlacementTask`, build, save. The validation refuses with a text, which REST answers as `urn:oms:error:placement-refused`.
- **Replace.** `OrderLifecycleCommandProcessor` runs: load and lock (the client order is in the context under `TreeLock.ROOT`), duplicate check,
  expected version, `ValidateLifecycleActionTask`. Its `replaceProblem` already compares a market order's new quantity with what its
  client order has left, in the same way that is needed here for the price.
- **The client's own price replace** does not pass through this validation for the market orders: `FanOutToChildrenTask` writes the pending
  price on them. The client keeps its old limit until every venue answer is in, so a check there would refuse every change.
- **Order types that carry a limit** are named once, in `ReplaceValues.PRICED`: LIMIT and STOP_LIMIT.
- `BuildMarketOrderTask` copies `side` and `priceType` from the client order; a placement cannot change them.

Read: `capabilities/order-capture.md`, `capabilities/order-replace.md`, `domain/interfaces/command-api.md`, FR-002, FR-036, SPEC-0022 (AC-3, D17),
SPEC-0023 (D8, D9, D13).

## Approach

**1. `service/tree/ClientLimit`** (new, no Spring bean, static functions). The rule stands once, for both commands:

```java
/** The limit that a client order puts on its market orders (SPEC-0178). */
public final class ClientLimit {
    /** Why this price may not go to the market for the client order, or null. */
    public static String priceProblem(Order client, BigDecimal price);
    /** Why a market order of this type may not work the client order, or null. */
    public static String typeProblem(Order client, OrdType ordType);
}
```

- A client order has a limit when `ReplaceValues.isPriced(ordType)` and its price is set.
- `priceProblem` compares with `compareTo`: BUY and SUBSCRIBE refuse a higher price, SELL, SELL_SHORT and REDEEM a lower one. The `switch` over
  `Side` has no default, so a new side does not compile until it is decided. For the price types YIELD, DISCOUNT and SPREAD it returns null.
- `typeProblem` applies to every price type: an order without a limit breaks a limit however it is quoted.

**2. `ValidatePlacementTask`**, after "price must be positive" and with the values the market order would get: first `typeProblem`, then
`priceProblem`.

**3. `ValidateLifecycleActionTask.replaceProblem`**, last: when the request has a price that differs from the order's, and the order was placed from
a client order, `priceProblem(client, price)`. The client order is the locked root of the tree, or is read by `parentOrderId` (D7).

**The reasons**

| Case | Text |
|---|---|
| Price | `price 170.01 is beyond the limit 170 of client order C-1 (BUY: at most 170)` |
| Price, sell side | `price 169.99 is beyond the limit 170 of client order C-1 (SELL: at least 170)` |
| Type | `a MARKET order has no limit, and client order C-1 has a limit of 170` |

**The order of the checks for a placement**

```mermaid
graph LR
  A[lock client order] --> B[duplicate? 409] --> C[expected version] --> D[client LIVE, nothing pending]
  D --> E[quantity] --> F[price positive] --> G[type has a limit] --> H[price within limit] --> I[build and save]
```

## Contract Changes

`oms-cmd-api.yml`: descriptions only, with a new minor version. No field, type or status code.

```yaml
OrderPlaceCmd:
  description: >-
    … Refused when … For a client order with a limit (LIMIT, STOP_LIMIT) also refused when the price is worse for the
    client than that limit (higher for BUY and SUBSCRIBE, lower for SELL, SELL_SHORT and REDEEM), or when the
    ordType carries no limit (MARKET, MARKET_ON_CLOSE, STOP) (SPEC-0178).
OrderReplaceRequestCmd:
  description: >-
    … Refused … or when the price of a market order placed from a client order would be worse for the client than
    the client order's limit (SPEC-0178).
```

**Compatibility.** The messages stay the same, the behaviour is stricter. No sender in this repository is affected.

## Data & Persistence

None. A refused command rolls back; `command_log` gets its REFUSED row, as for every refusal.

## Events & Messaging

No event and no topic changes. On Kafka the refusal is final (`RefusalPolicy.FINAL`, as today for both commands): the record is acknowledged and
not dead-lettered.

## Domain, State & Orchestration

No state changes and no new task: both rules go into existing validation tasks.

| Case | Result |
|---|---|
| Client BUY at 170; placement at 170.01 | refused |
| Client BUY at 170; placement at 170 or 169.99, or without a price | 201 |
| Client STOP_LIMIT; placement LIMIT within the limit | 201 |
| Client LIMIT; placement MARKET, also with a price | refused, by type |
| Client MARKET or STOP; any type and positive price | as today |
| Replace of quantity only on a market order that is already beyond the limit | accepted: it does not move the price |
| Replace with the price the order already has, and a new quantity | accepted, for the same reason |
| Replace from 175 to 172, client BUY at 170 | refused: 172 is still beyond |
| The client's own price replace | not checked; the market orders follow |
| The venue confirms a pending price (`OrderReplaceCmd`) | not checked: it is a fact, and the request was checked |

Error answers: placement 400 problem detail `urn:oms:error:placement-refused`; replace 400 `CommandResult` with status FAILED, as for its other
refusals.

## Alternatives & Decisions

- **D1 — One class for the rule, called by both tasks.** Two copies of "which side, which direction" would sooner or later differ. Rejected as well:
  the validation engine for incoming orders, which looks at one order without its client order.
- **D2 — Check the limit in force.** The client order is read under the row lock, so a price replace that was just applied counts (AC-8). While a
  client's replace is pending, placement and replace are refused already.
- **D3 — A replace is only checked when it moves the price.** Otherwise an order that is already beyond the limit could no longer be made smaller.
- **D4 — The type rule applies to YIELD, DISCOUNT and SPREAD too.** The proposal leaves only the comparison of prices out for them.
- **D5 — A STOP client order has no limit.** Its `price` is not a limit; its placements are checked as today.
- **D6 — No setting to switch the rule off.** The proposal decided a hard refusal.
- **D7 — The client order need not be the root.** Changed during verification, because the code review found that a client order can be created with
  another order's `rootOrderId`. The locked root is then not the client order, and the check of a replace was skipped. The same holds for the older rule that a market order takes no
  request while its client's own is pending, on which D2 relies: both now find the client order in the same way.
- **D8 — The Avro `doc` of `OrderPlaceCmd` stays.** The proposal rules out an Avro change: even a changed text registers a new schema version. The
  message API page points Kafka senders to Order Capture, which has the rule.
- No new dependency and no build change.

## Risks & Mitigations

- **An outside sender places MARKET orders for limit clients.** It is refused from the first command. The reason says why, and `oms_commands_consumed{outcome="refused"}`
  counts it on Kafka. The changelog names the change as breaking.
- **PREMIUM and PERCENTAGE** are compared like prices, because a higher number costs the buyer more.
- **Market orders without a limit from before** can still exist under a limit client order. The code that skips them when a price is fanned out stays.

## Test Strategy

"Nothing is written" is asserted by counting `orders`, `order_events` and `outbox` and by comparing C's `tx_nr` and `place_qty`.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (REST) | `PlacementLimitIntegrationTest#aBuyAboveTheLimitIsRefused` (new class) | 400, type, detail with 170.01, 170 and the id; nothing written |
| AC-2 | integration (REST) | `PlacementLimitIntegrationTest#aSellBelowTheLimitIsRefusedAndAboveItIsPlaced` (SELL, SELL_SHORT) | both results |
| AC-1, AC-2 | unit | `ClientLimitTest#eachSideAndPriceType` | five sides, three prices, every price type; `170` equals `170.00` |
| AC-3 | integration (REST) | `PlacementLimitIntegrationTest#theLimitABetterPriceAndNoPriceArePlaced` | 201 and the three prices |
| AC-4 | integration | `MarketOrderReplaceIntegrationTest#aPriceBeyondTheClientsLimitIsRefused` | 400, reason, order unchanged, no event; 169.50 goes PMOD |
| AC-4 | integration | `MarketOrderReplaceIntegrationTest#theLimitHoldsForAClientOrderThatIsNotItsOwnRoot` | D7: refused beyond the limit, accepted within |
| AC-4 | unit | `ValidateLifecycleActionTaskTest#aReplaceThatKeepsThePriceIsNotCheckedAgainstTheLimit` | D3 |
| AC-5 | integration (REST) | `PlacementLimitIntegrationTest#aTypeWithoutALimitIsRefusedForALimitOrder` (MARKET, STOP, MARKET_ON_CLOSE) | as AC-1 |
| AC-6 | integration | `PlacementLimitIntegrationTest#aClientOrderWithoutALimitTakesAnyPrice`; `MarketOrderReplaceIntegrationTest#anOrderWithoutAClientTakesAnyPrice` | 201; PMOD |
| AC-7 | integration (Kafka) | `CommandLogKafkaIntegrationTest#aPlacementBeyondTheLimitIsRefusedForGood` | REFUSED row with the reason, offset committed, no dead letter |
| AC-8 | integration | `PlacementLimitIntegrationTest#aRepeatIsADuplicateAndANewOneMeetsTheNewLimit` | 409, then a refusal that names 169 |

**Existing tests that change**

- `ValidatePlacementTaskTest#absentOrPositivePricePasses`: 171.5 becomes 169.5.
- `OrderPlaceIntegrationTest#appliesOverridesFromTheCommand`: the client order becomes a MARKET order, so that the override stays testable.
- `ClientReplaceIntegrationTest#priceFanOutSkipsUnpricedMarketOrders`: it places a MARKET order for a limit client, which the proposal did not list. The
  market order is placed as LIMIT and its type is then changed in the table, as an order from before this ticket.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The command API is changed first, in oms-contracts; descriptions only |
| P-02 | Specification before code, generated models only | comply | No model is written by hand |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | comply | No message changes; the stricter behaviour is described and marked as breaking |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | comply | Only the command side changes |
| P-10 | State transitions go through the state machine and task pipeline | comply | No transition changes; the refusal happens before any |
| P-11 | Layering and conventions | comply | The rule is in the domain service layer; tasks call it, controllers do not know it |
| P-12 | Jackson 3 only | n/a | No JSON code changes |
| P-13 | Errors and validation follow the framework specs | comply | The existing refusals: `placement-refused` and `CommandResult` FAILED |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | comply | No new task; both rules sit in the validation tasks of the pipelines, and the refusal is in `command_log` |
| P-16 | Security | comply | Roles are unchanged: placement oms-trader, replace oms-client |
| P-17 | Simplicity and dependencies | comply | One small class; `ReplaceValues.isPriced` is reused |
| P-18 | Modules build standalone | comply | Each module is checked on its own |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `capabilities/functional-requirements/FR-059-respect-client-limit.md` (new) and its index; FR-036: the refusal; FR-002 and FR-057: what bounds a
  placement; UC-017: the refused replace.
- `capabilities/order-capture.md`: the two refusals, the limit's definition, the price types that are not compared.
- `capabilities/order-replace.md`: the check on a placed market order's price. `domain/interfaces/command-api.md`: both commands.
- `log.md`: one entry, marked as breaking.
