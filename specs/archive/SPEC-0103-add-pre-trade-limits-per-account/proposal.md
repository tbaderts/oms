# Proposal — SPEC-0103: Add pre-trade limits per account

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Today any order that passes `ValidateOrderTask` is accepted, whatever its size or value: the only
quantity check is `orderQty > 0` (and the contract's `@Digits(10, 8)`), so one order for
9,999,999,999 shares, or any number of open orders on one account, goes through. Nothing in oms-core
knows what an account is allowed to trade; there is no limit, notional or exposure concept in the
code or in `oms-knowledge-base` (FR-002 covers field validation only; `order-lifecycle.md` §5.3
names pre-trade rejection but nothing implements it). A fat-finger or a runaway client then reaches
the venue unchecked, which is the review finding C-2 (review 2026-12-04, ticket 9).

Who is affected: traders and the desk (no protection against input errors), risk and compliance
(no enforceable per-account limit, a basic control any OMS is expected to have — see
`domain/concepts/order-model-trading-capacity.md`, "Controls"), and the venue (receives orders the
firm would never want sent). Doing nothing leaves the OMS without its first line of risk control.

This ticket adds three per-account limits checked when an order is created — maximum order size,
maximum order notional, and maximum open exposure — and refuses an order that would breach any of
them. It builds on SPEC-0102 (data-driven validation rules, account reference data) and on the
price service (SPEC-0079, `architecture/context/price-service.md`) for pricing orders that carry no
price of their own.

## What Changes

- **New: per-account pre-trade limits.** Each account can have a limit record with three values:
  maximum order quantity, maximum order notional, and maximum open exposure (notional), all in one
  currency (see Open Questions). Limits are data held by oms-core, next to the account reference
  data that SPEC-0102 introduces, not code or per-order input.
- **New: limit check on order creation.** `OrderCreateCmd` (HTTP and Kafka paths) is refused when
  the new order would breach any limit of its account. The check runs as validation rules in the
  SPEC-0102 rule set, after field validation and before the order is persisted, so a refused order
  writes no `orders` row, no `order_events` row and no outbox message, like every other create
  refusal.
- **Refusal answer.** The refusal is answered the way other create refusals are after SPEC-0102
  (HTTP 400 with `CommandResult` status `FAILED` today; Kafka: logged and acknowledged, not
  dead-lettered). The message names the account, the breached limit, the limit value and the
  attempted value. The command log records the refusal.
- **Order notional** = `orderQty` × the order's check price: `price` for LIMIT and STOP_LIMIT,
  `stopPx` for STOP, and the price service's quote `last` for MARKET orders.
- **Open exposure** of an account = the sum of the notional of the account's open orders' remaining
  quantity (`leavesQty` × check price) in states NEW, UNACK and LIVE, buys and sells added (gross).
  Market orders placed from a client order (`leg` MKT with a client-order parent) are not counted
  again: their client order already is.
- **New outbound dependency:** oms-core calls the price service's Market Data API
  (`GET /api/market-data/quotes/{symbol}`) for MARKET orders only. No call is made for priced orders.
- **Observability:** a counter of limit refusals by limit type (e.g.
  `oms_pretrade_limit_refusals_total{limit}`), visible in Mimir.
- **Not breaking for the contracts**: no OpenAPI or Avro change. **Behaviour change** for every
  order-entry client (oms-ui, load tests, integration tests, the exchange-simulator demo flow):
  orders for an account without a limit record, or beyond its limits, are now refused. Seed data
  for the demo accounts is part of this ticket so the existing flows keep working.

## Scope

### In scope

- The three limits (order quantity, order notional, open exposure) per account, stored as data with a
  Liquibase changelog and seed limits for the demo/test accounts.
- The limit check on order creation, on both the HTTP and the Kafka command paths, as rules in the
  SPEC-0102 rule framework.
- Pricing MARKET orders through the price service, failing closed when no price is available.
- Exposure kept correct under concurrent creates for the same account (no double-spend of a limit).
- Exposure released when an order leaves the open states (fill, cancel, reject, expire) and reduced by
  partial fills.
- The refusal counter metric; knowledge-base updates (FR-002 or a new FR for pre-trade limits,
  `order-lifecycle.md` §5.3, `framework/validation-engine.md`, price-service context page as a new
  consumer).

### Out of scope

- **Checking limits on replace** (`OrderReplaceCmd` raising quantity or price) and on placement
  (`OrderPlaceCmd`; a placement is already bounded by its client order's quantity). The goal says
  "at creation". A replace that raises quantity can therefore exceed a limit; this is a known gap to
  be closed by a follow-up ticket (see Open Questions).
- An API or UI to view or maintain limits; limits are changed through the database / changelog in
  this ticket. An admin API belongs with the admin work of SPEC-0099 / SPEC-0098 (roles) or a
  follow-up.
- Who may change limits, and authenticating the caller — SPEC-0097, SPEC-0098.
- Account and instrument existence checks against reference data — SPEC-0102 (this ticket depends on
  it and on its rule framework).
- Netting buys against sells, positions, P&L, credit or margin limits, per-instrument or per-trader
  limits, kill switch, and FX conversion between currencies.
- Price-collar / fat-finger checks of the limit price against the market — a separate rule, not a
  per-account limit.
- Re-checking open orders when limits are lowered (existing orders stay; only new orders are judged
  against the new limit).
- Alert rules on limit refusals — SPEC-0100.
- Load impact measurement — SPEC-0101 reruns the baseline after this ticket.

## Acceptance Criteria

- **AC-1** — Given account A with a maximum order quantity of 1,000, when a LIMIT order for A with
  `orderQty` 1,001 is created over HTTP, then the answer is a refusal (400, `CommandResult` status
  `FAILED`) whose message names account A and the order-quantity limit, and no `orders`,
  `order_events` or outbox row is written; and an order for exactly 1,000 is accepted.
- **AC-2** — Given account A with a maximum order notional of 100,000, when a LIMIT order of 1,000 at
  price 100.01 (notional 100,010) is created, then it is refused naming the notional limit and
  nothing is written; and when a STOP order of 1,000 with `stopPx` 100.00 is created, it is accepted
  (notional taken from `stopPx`).
- **AC-3** — Given account A with a maximum open exposure of 150,000 and an open LIMIT order of 1,000 at
  100 (exposure 100,000), when a second order of 600 at 100 is created, then it is refused naming
  the open-exposure limit; and after the first order is cancelled (or fully filled), the same second
  order is accepted.
- **AC-4** — Given account A with a maximum open exposure of 150,000 and an open order of 1,000 at 100
  that has been partially filled for 600 (`leavesQty` 400, exposure 40,000), when an order of 1,000
  at 100 is created, then it is accepted (total 140,000).
- **AC-5** — Given a MARKET order for account A and a price service that quotes the symbol at `last`
  50, when the order is created, then its notional is `orderQty` × 50 for both the notional and the
  exposure checks; and given a LIMIT order, when it is created, then the price service receives no
  request.
- **AC-6** — Given a MARKET order and a price service that answers 404 for the symbol, is unreachable,
  or does not answer, when the order is created, then the order is refused within 5 s with a
  message saying no reference price is available, and nothing is written.
- **AC-7** — Given an account with no limit record, when an order for it is created, then the order is
  refused with a message saying the account has no pre-trade limits, and nothing is written.
- **AC-8** — Given account A with a maximum open exposure of 150,000 and no open orders, when 10
  orders of 1,000 at 100 (100,000 each) for A are created concurrently over HTTP, then exactly one is
  accepted, nine are refused naming the open-exposure limit, and the account's open exposure read
  back from the stored orders is 100,000.
- **AC-9** — Given an order that breaches a limit of its account, when it arrives on the Kafka
  commands topic instead of HTTP, then it is refused the same way (no rows written, command log
  shows the refusal with the limit reason), the record is acknowledged, and nothing is sent to the
  dead-letter topic.
- **AC-10** — Given limit refusals for the quantity, notional and exposure limits, when
  `/actuator/prometheus` is read, then a refusal counter labelled by limit type has increased by one
  for each.
- **AC-11** — Given a market order placed from a client order of account A (`OrderPlaceCmd`), when
  A's open exposure is computed for a later create, then the placed quantity is not counted in
  addition to the client order's own exposure.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (limit rules, price-service client, exposure, metric, changelog); oms-knowledge-base (pages below). No change to oms-contracts or oms-price-service is expected: oms-core consumes the existing Market Data API models. `docker-compose.yml` gains the price-service URL for oms-core. |
| Contracts (OpenAPI / Avro) | None. Refusals use the existing `CommandResult` / problem shapes of SPEC-0102. If the design wants a machine-readable refusal code, that is an additive OpenAPI change and brings oms-contracts back in. |
| Data (tables, migrations) | New Liquibase changelog: an account-limits table (account, max order qty, max order notional, max open exposure, currency) with seed rows for the demo and test accounts. Possibly a stored check price / notional per open order so exposure need not re-price market orders (design decides; if it changes the order snapshot it interacts with SPEC-0111). |
| Events / Kafka topics | None new. Refused creates produce no event (unchanged rule). |
| Consumers (oms-ui, downstream) | oms-ui shows the refusal message as for any refused create; order entry for accounts without limits will now fail until seeded. Load-test and integration-test accounts need limit rows. The exchange simulator is unaffected. |
| Knowledge base | `capabilities/functional-requirements/` (new FR for pre-trade limits, or FR-002 extended), `capabilities/order-capture.md`, `domain/concepts/order-lifecycle.md` §5.3, `framework/validation-engine.md`, `architecture/context/price-service.md` (oms-core as consumer), glossary entries for notional and open exposure. |

## Open Questions

Items marked **(approver: confirm)** are money/risk semantics. They are recorded as conservative
assumptions so the gate can run, but the approver should confirm or change each one before approving.

- [resolved] **(approver: confirm)** What happens to an account with no limit record? → assumption:
  fail closed, the order is refused (AC-7). The alternative (no limit = unlimited, or a global
  default limit) is a one-rule change.
- [resolved] **(approver: confirm)** Which price values a MARKET order? → assumption: the price
  service quote `last`, whatever its `source` (live Alpha Vantage or END_OF_DAY close), with no
  buffer. A stale end-of-day close understates a fast market; a percentage buffer could be added.
- [resolved] **(approver: confirm)** Price service unavailable or no quote for a MARKET order? →
  assumption: fail closed, refuse (AC-6). Priced orders never depend on the price service.
- [resolved] **(approver: confirm)** Is exposure gross or netted? → assumption: gross; buys and
  sells both add their notional. Netting is out of scope.
- [resolved] **(approver: confirm)** Which orders count toward open exposure? → assumption: orders in
  NEW, UNACK and LIVE, valued at `leavesQty` × check price at creation; a client order counts and
  the market orders placed from it do not (AC-11); a standalone market order counts.
- [resolved] **(approver: confirm)** Currency of limits? → assumption: one currency per account
  limit record (USD for the seeds, matching the US instruments the price service lists); an order
  whose `settlCurrency` is set and differs from the limit currency is refused, since there is no FX
  conversion. An absent `settlCurrency` is taken as the limit currency.
- [resolved] **(approver: confirm)** Should replace (raising quantity or price) also be checked? →
  assumption: no, the goal names creation only; recorded as a known bypass for a follow-up ticket.
  The approver may prefer to widen this ticket instead.
- [resolved] Where do limits live and how are they changed? → assumption: a table in oms-core's
  database next to SPEC-0102's account reference data, maintained by changelog/SQL; no admin API in
  this ticket.
- [resolved] Refusal shape (status code, problem type)? → assumption: whatever SPEC-0102 settles for
  validation refusals; this ticket only adds the reason text and does not change the contract.
- [resolved] Timeout for the price-service call? → assumption: bounded so that a refusal arrives
  within 5 s (AC-6); the design picks the actual connect/read timeouts against the price service's
  own 1 s / 2 s provider timeouts.
- [resolved] Dependency order → assumption: SPEC-0102 (rule framework, account reference data),
  SPEC-0106 and SPEC-0108 (command registry, declared task order) are done before this ticket, as in
  the planned order. If SPEC-0102 does not introduce account reference data, this ticket keys
  limits by the account string alone.
