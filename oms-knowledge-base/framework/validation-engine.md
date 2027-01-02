---
aliases: [oms-framework/validation-rules]
type: Specification
title: "Validation"
description: "How oms-core validates commands: request checks, string lengths, expected version, the ordered create rules in OrderRules with the pre-trade limits, the validation tasks of the other commands, and how to add a rule."
tags: [validation, business-rules, pre-trade-limits, order-rules, decimals]
status: stable
updated: "2027-01-02T08:23:28Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/validation/OrderRules.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/validation/OrderRule.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/ValidateOrderTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/tasks/CheckExpectedOrderVersionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandStringLimits.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandIdRequiredValidator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/place/tasks/ValidatePlacementTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ValidateExecutionTask.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/execution/tasks/ValidateExecutionLifecycleTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/validation/OrderRulesTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/service/command/CommandStringLimitsTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PreTradeLimitIntegrationTest.java"
relations:
  specifies:
    - /capabilities/order-capture.md
    - /capabilities/client-order-working.md
    - /capabilities/order-replace.md
    - /capabilities/execution-processing.md
  decidedBy: [ADR-004]
---
# Validation

A command is validated in layers, from the shape of the request to rules that need the locked order. The first
check that fails refuses the command, and nothing is stored but its command-log row. A REST body that breaks the
contract leaves no row either. There is no general rule engine: creates use an ordered list of rules, the other
commands a validation task each.

## Layers

The checks run in this order.

| Layer | Applies to | Refusal over REST |
|---|---|---|
| Bean validation of the generated models, and `CommandIdRequiredValidator` | REST | 400 `validation-failed` with the fields in `errors` |
| Role of the caller | REST | 403 `forbidden` |
| `CommandStringLimits`: strings longer than the contract allows | Every entry point | Caught by the first layer |
| Held tree (`HeldKeys`): an earlier command waits as a dead letter | Every command except a redrive | 409 `key-held` |
| Repeat check | Commands on an existing order | 409 `duplicate-command`, or `conflicting-repeat` when the [content differs](../architecture/concepts/idempotence.md#same-id-other-content) |
| `CheckExpectedOrderVersionTask`: the order moved on since the sender looked | Commands with `expectedOrderVersion` | 400 |
| Business rules of the pipeline | Every command | 400; 404 for a placement on an unknown client order |

Kafka commands and scheduled jobs start at `CommandStringLimits`. Their required fields are not checked by bean
validation, so the business rules must cover what they need. The free `text` of a lifecycle command is exempt
from the length check; it is cut to 255 characters on the order.

What a refusal looks like to the caller is on [Error Handling](exception-handling.md).

## Create rules

`OrderRules` holds the rules for `OrderCreateCmd` as one list. `ValidateOrderTask` evaluates them in order and
stops at the first that fails. A rule applies only when its precondition holds.

| Rule id | The order must |
|---|---|
| `symbol-required`, `side-required`, `account-required`, `session-id-required`, `cl-ord-id-required`, `ord-type-required` | have the field |
| `order-qty-positive` | have a quantity above 0 |
| `limit-needs-price` | have a price, if LIMIT |
| `stop-needs-stop-px`, `stop-limit-needs-price` | have a stop price, if STOP or STOP_LIMIT; and a price, if STOP_LIMIT |
| `price-positive`, `stop-px-positive` | have positive prices, where given |
| `gtc-not-supported` | not be GOOD_TILL_CANCEL |
| `gtd-expire-time-required`, `gtd-expire-time-in-future` | have an expire time ahead of its receipt, if GOOD_TILL_DATE |
| `instrument-known`, `account-known` | name an active instrument and an active account |
| `no-market-order-under-client-order` | not name a client order as parent; `OrderPlaceCmd` is for that |

The pre-trade limits below end the list.

## Pre-trade limits

The last six rules check a create against the limits of its account. They are skipped for a create that repeats
a stored `(sessionId, clOrdId)`, which is refused as a duplicate later.

| Rule id | Refuses when |
|---|---|
| `account-has-limits` | The account has no limits |
| `limit-currency-matches` | The order names a settlement currency other than the limit's |
| `reference-price-available` | The order needs a market price and there is none |
| `max-order-qty` | The quantity is above the limit |
| `max-order-notional` | Quantity times price is above the limit |
| `max-open-exposure` | The account's open exposure plus this order is above the limit |

- **Price used.** The limit price for LIMIT and STOP_LIMIT, the stop price for STOP, and the last price from
  oms-price-service for MARKET and MARKET_ON_CLOSE.
- **Exposure under load.** The exposure rule locks the account's limit row until the commit, so two creates
  cannot both use the same room.
- **Price service down.** The create is refused. After 5 failures in a row, creates that need a price are
  refused at once for 30 s (`oms.pre-trade.price-service.circuit`).

## Rules of the other commands

Each pipeline has its own validation task, which runs with the order's tree locked.

| Task | Commands | Refuses when |
|---|---|---|
| `ValidatePlacementTask` | `OrderPlaceCmd` | The target is not a LIVE client order; a request is pending on it; the quantity is not positive or above what is unplaced; the price is not positive; price or type goes beyond the client's limit; a LIMIT has no price; GOOD_TILL_CANCEL |
| `ValidateLifecycleActionTask` | Accept, reject, cancel, replace, expire, close | The state or cancel state does not allow it; another request is pending; a replace changes nothing, has a value that is not positive or a price for a type without one, goes below the executed or placed quantity, above what the client order has unplaced, or beyond the client's limit; a venue action addresses a client order |
| `ValidateExecutionTask` | `ExecutionCreateCmd` | Order id, execution id, quantity or price is missing or not positive; the instrument is missing or differs; the order is a client order or not LIVE |
| `ValidateExecutionLifecycleTask` | Bust, whack, correct | The execution is unknown or no longer APPLIED; a correction reuses an execution id, has no positive values or overfills |

`CalculateOrderQuantitiesTask` refuses a fill larger than the open quantity. `BuildMarketOrderTask` refuses a
placement whose client order has run out of time.

## Precision of decimals

Quantities and prices have at most 10 integer digits and 8 decimals. The contract states this as `@Digits`, the
database columns are `NUMERIC(18,8)`, and conversions use `RoundingMode.UNNECESSARY`. A value with more digits
is refused and never rounded.

## Adding a rule

For a create rule:

1. Add an `OrderRule` to the list in `OrderRules`, with a new id and a message that names the value. The order
   of the list is the order of the checks. Put a rule that reads the database after those that do not.
2. Add a passing and a refused case to `OrderRulesTest`, which requires both for every id. Two rules with the
   same id stop the start-up.
3. Add the rule to the table above.

An example from `OrderRules.java`:

```java
new OrderRule("instrument-known", in -> present(order(in).getSymbol()),
        in -> referenceData.isActiveInstrument(order(in).getSymbol()),
        in -> "Unknown or inactive instrument: " + order(in).getSymbol()),
```

For another command, extend its validation task and call `markValidationFailed` with the reason. Return a failed
result; an exception would turn the refusal into a fault. The policy is P-13.

## Related

- [Task Orchestrator and Pipelines](task-orchestrator.md), [State Machines](state-machine.md)
- [Reference Data](../domain/model/reference-data.md), [Order Capture](../capabilities/order-capture.md)
