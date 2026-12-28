# Proposal — SPEC-0178: Refuse placement prices beyond the client's limit

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A client order with a limit is an instruction: buy at 170 or lower, or sell at 170 or higher. The
market orders that work it can currently break that instruction, and the OMS does not object.

- **Placement.** `OrderPlaceCmd` may carry its own `price`. `ValidatePlacementTask` only requires it
  to be above zero (SPEC-0102 AC-6). A trader can place a buy at 175 for a client who said 170.
- **Replace.** `OrderReplaceRequestCmd` on a placed market order is checked against the client
  order's unplaced quantity, but not against its price. An order placed at 170 can be moved to 175,
  so a check on placement alone would be easy to get around, even by accident.
- **Order type.** A placement may also change the type. A MARKET order placed for a limit client
  order carries no price at all and can fill at any price. SPEC-0022 allowed this on purpose (AC-3,
  design D17); this ticket reverses that for client orders with a limit.

A fill beyond the limit is a real trade at a price the client did not agree to. The desk has to
correct it afterwards, possibly at its own cost. A typing error is enough to cause it. The venue only
catches some cases: the simulator refuses prices off the tick or outside its collar, which is
measured from the market price and not from the client's limit.

The pre-trade limits (SPEC-0103) do not help either. They apply when an order is created, and a
placement is left out because its client order's quantity bounds it. That exposure is valued at the
client's limit, so it is understated when a buy is placed above it.

Found while the placement path was traced through the source for an architecture walkthrough. No
incident is known. Related pages: `capabilities/order-capture.md`, FR-002, FR-036.

## What Changes

Definitions used below:

- A client order **has a limit** when its `ordType` is LIMIT or STOP_LIMIT; the limit is its `price`.
- A price is **beyond the limit** when it is worse for the client: higher than the limit for BUY and
  SUBSCRIBE, lower for SELL, SELL_SHORT and REDEEM. A price equal to the limit is not beyond it.

Changes:

- **BREAKING** (for senders of `OrderPlaceCmd`): a placement whose price is beyond its client order's
  limit is refused. Nothing is written, and the reason names both prices and the client order.
- **BREAKING** (for senders of `OrderReplaceRequestCmd`): a replace that would move a placed market
  order's price beyond its client order's limit is refused in the same way.
- **BREAKING** (for senders of `OrderPlaceCmd`; reverses part of SPEC-0022 AC-3): a placement for a
  client order that has a limit is refused when the market order would have none (`ordType` MARKET,
  MARKET_ON_CLOSE or STOP).
- A better price than the client's limit stays allowed, and so does a placement without a price,
  which takes the client's.
- The descriptions of both commands in the command API name the new refusals.

No known sender in this repository is affected: oms-ui, mission-control and the scripts send no
`OrderPlaceCmd` today.

## Scope

### In scope

- The price check on `OrderPlaceCmd` and on `OrderReplaceRequestCmd` for a market order placed from a
  client order, over REST and Kafka.
- The order-type rule: no market order without a limit for a client order that has one.
- The command descriptions in `oms-cmd-api.yml`, and the knowledge-base pages under Impact.

### Out of scope

- An override with which a trader or supervisor could place beyond the limit anyway. The client
  changes the limit with a replace instead, which already reaches the open market orders.
- Market orders without a client order: they have no other limit to respect.
- Market orders that already work beyond their client's limit when this is deployed. They are neither
  cancelled nor reported.
- The client's own price replace. When one market order refuses the new price, the tree ends with
  mixed prices, as SPEC-0023 decided.
- Checking what the venue reports: a fill beyond the limit is still a fact and is booked.
- Price collars against the market, tick sizes, and pre-trade limits on placement or replace.

## Acceptance Criteria

Unless stated otherwise, C is a LIVE client order for 1,000 with `ordType` LIMIT and price 170, and
"nothing is written" means: no new `orders`, `order_events` or `outbox` row, and unchanged `tx_nr`
and `place_qty` on C.

- **AC-1** — Given C is a BUY, when `OrderPlaceCmd` for 400 at price 170.01 is sent over REST, then
  the answer is a 400 problem detail of type `urn:oms:error:placement-refused` whose detail names
  170.01, 170 and C's id, and nothing is written.
- **AC-2** — Given C is a SELL (and, separately, a SELL_SHORT), when a placement at 169.99 is sent,
  then it is refused as in AC-1; and when a placement at 170.01 is sent, then it answers 201 and the
  market order has price 170.01.
- **AC-3** — Given C is a BUY, when placements at 170, at 169.99 and without a price are sent, then
  each answers 201, and the market orders have the prices 170, 169.99 and 170.
- **AC-4** — Given C is a BUY and M was placed from it at 170 and is LIVE, when
  `OrderReplaceRequestCmd` asks for price 170.01 on M, then it is refused with 400 and a reason that
  names 170.01, 170 and C's id, M keeps its price and `cancelState`, and no event is appended; and
  when it asks for 169.50, then it is accepted and M goes to PMOD with `pendingPrice` 169.50.
- **AC-5** — Given C is a BUY, when a placement with `ordType` MARKET
  (and, separately, STOP and MARKET_ON_CLOSE) is sent, then it is refused as in AC-1 with a reason
  that says C has a limit of 170, and nothing is written.
- **AC-6** — Given a client order without a limit (`ordType` MARKET), when a placement with `ordType`
  LIMIT and any positive price is sent, then it answers 201; and given a market order without a
  client order, when its price is replaced by any positive price, then the request is accepted as
  before.
- **AC-7** — Given a placement beyond the limit arrives on the `commands` topic, when it is consumed,
  then `command_log` has a REFUSED row with the same reason, the record is acknowledged, nothing is
  sent to the dead-letter topic, and nothing is written.
- **AC-8** — Given a placement at 170 for C was applied and C's price was then replaced by 169, when
  the same placement (same `commandId`) is sent again, then it answers 409
  `urn:oms:error:duplicate-command` and not a price refusal; and when a new placement at 170 is sent,
  then it is refused, because the limit in force is 169.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (the two checks and their tests), oms-contracts (descriptions only), oms-knowledge-base |
| Contracts (OpenAPI / Avro) | OpenAPI: the descriptions of `OrderPlaceCmd` and `OrderReplaceRequestCmd` name the new refusals. No new field, type or status code. Avro: none |
| Data (tables, migrations) | None |
| Events / Kafka topics | None. A refused command appends no event, as today |
| Consumers (oms-ui, downstream) | None known in this repository. An outside sender that places or replaces beyond the limit is refused from now on |
| Existing tests | `ValidatePlacementTaskTest#absentOrPositivePricePasses` places at 171.5 for a client at 170 and has to change. So does `OrderPlaceIntegrationTest#appliesOverridesFromTheCommand`, which places a MARKET order for a limit client order. The replace tests in `MarketOrderReplaceIntegrationTest` that change a price use orders without a client order |
| Knowledge base | `capabilities/order-capture.md`, `capabilities/order-replace.md`, `domain/interfaces/command-api.md`, FR-036 (replace), and a new functional requirement for the price rule |

## Open Questions

Items marked **(approver: confirm)** are money/risk semantics. They are recorded as conservative
assumptions; the approver should confirm or change each one before approving.

- [resolved] May a trader place a MARKET order for a client order that has a limit, as SPEC-0022
  decided (AC-3, D17)? → No, refuse it; the same goes for STOP and MARKET_ON_CLOSE, which also carry
  no limit (AC-5). Decided by the requester on 2026-12-27. Such an order can fill at any price.
- [resolved] **(approver: confirm)** Should the replace of a placed market order be checked too, which
  the request does not name? → assumption: yes (AC-4), because otherwise the placement check can be
  got around with a second command.
- [resolved] **(approver: confirm)** Hard refusal, or a warning that can be overridden? → assumption:
  hard refusal. An override would need a role, an audit trail and a contract change.
- [resolved] **(approver: confirm)** How is the limit compared when `priceType` is YIELD, DISCOUNT or
  SPREAD, where a higher number can mean a lower price? → assumption: those three are not checked,
  and the knowledge base says so. Such orders would still have the gap this ticket closes.
- [resolved] Can the client's limit change between the check and the write? → No. Placement, the
  market order's replace and the client's replace all take the client order's row lock first, and a
  placement is already refused while the client's own replace is pending.
