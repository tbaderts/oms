---
aliases: [functional-requirements/FR-002-validate-new-orders]
type: Requirement
title: "Validate new orders"
description: "A new order breaking a declared order rule (required fields, positive quantity, price and stop price, time in force, known and active instrument and account) is refused; every rule has its own test."
tags: [functional, order-capture]
status: draft
updated: "2026-12-28T10:26:00Z"
id: "FR-002"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-31T07:10:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/validation/OrderRules.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/tasks/ValidateOrderTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java"
  - resource: "repo:oms-contracts/src/main/openapi/oms-cmd-api.yml"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/command/validation/OrderRulesTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/service/command/tasks/ValidateOrderTaskTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderValidationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/api/CommandModelValidationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderLifecycleIntegrationTest.java"
---
# Validate new orders

A new order (`OrderCreateCmd`) is refused, writing nothing, when it breaks one of the declared
order rules. The rules are a list in `OrderRules` (SPEC-0102): each has an id, the orders it applies
to, a check and a refusal message. `ValidateOrderTask`, which runs first in the creation pipeline
after the expected-version check, evaluates them in the order below and refuses on the first that
fails.

| # | Rule id | Applies to | Refusal message |
|---|---|---|---|
| 1 | `symbol-required` | all | `Symbol is required` |
| 2 | `side-required` | all | `Side is required` |
| 3 | `account-required` | all | `Account is required` |
| 4 | `session-id-required` | all | `SessionId is required` |
| 5 | `cl-ord-id-required` | all | `ClOrdId is required` |
| 6 | `ord-type-required` | all | `Order type is required` |
| 7 | `order-qty-positive` | all | `Order quantity must be positive` |
| 8 | `limit-needs-price` | LIMIT | `Limit orders must have a price` |
| 9 | `stop-needs-stop-px` | STOP, STOP_LIMIT | `Stop orders must have a stop price` |
| 10 | `stop-limit-needs-price` | STOP_LIMIT | `Stop-limit orders must have a price` |
| 11 | `price-positive` | a `price` is given | `Price must be positive` |
| 12 | `stop-px-positive` | a `stopPx` is given | `Stop price must be positive` |
| 13 | `gtc-not-supported` | all | `GOOD_TILL_CANCEL is not supported: use GOOD_TILL_DATE with an expireTime` |
| 14 | `gtd-expire-time-required` | GOOD_TILL_DATE | `expireTime is required for GOOD_TILL_DATE orders` |
| 15 | `gtd-expire-time-in-future` | GOOD_TILL_DATE with an expireTime | `expireTime must be in the future for GOOD_TILL_DATE orders` (judged at the received time) |
| 16 | `instrument-known` | all | `Unknown or inactive instrument: <symbol>` |
| 17 | `account-known` | all | `Unknown or inactive account: <account>` |
| 18 | `no-market-order-under-client-order` | a `parentOrderId` is given | `Order <parentOrderId> is a client order: place market orders for it with OrderPlaceCmd` |
| 19–24 | `account-has-limits`, `limit-currency-matches`, `reference-price-available`, `max-order-qty`, `max-order-notional`, `max-open-exposure` | creates (not a resent one) | the account's pre-trade limits: see [FR-057](FR-057-enforce-pre-trade-limits.md) (SPEC-0103) |

Rules 16 and 17 check the [reference data](../../domain/model/reference-data.md): the symbol and
the account must name active rows of the `instrument` and `account` tables. The instrument table
holds the 027 seed plus the price service's US listing, imported once by changelog 029 (SPEC-0123).
Rules 10–12 and 16–17 are new in SPEC-0102; the others keep the messages they had before.

A placement (`OrderPlaceCmd`) is checked by `ValidatePlacementTask`, not by this list. Since
SPEC-0102 a price the placement carries must be positive (`price must be positive`, problem
`placement-refused`, 400), and since SPEC-0178 it must keep to the client order's limit
([FR-059](FR-059-respect-client-limit.md)).

The required fields are part of the command contract too (`oms-cmd-api.yml` 2.0.0,
`Order.required`; `sessionId` and `clOrdId` must also be non-empty). The two command paths answer
differently:

- **HTTP** (`POST /api/command/execute`): request validation rejects a body that breaks the
  contract before any processing, with 400 and the `validation-failed` problem from
  [error handling](../../framework/exception-handling.md), listing each failing field by path, e.g.
  `errors: {"order.sessionId": ["must not be null"]}`. A rule refusal answers 400 with a
  `CommandResult` of status `FAILED` and the rule's message.
- **Kafka** (commands topic): the Avro schema keeps the fields nullable, so the rules refuse the
  order. The refusal is recorded in the [command log](../../domain/model/command-log.md) as
  `REFUSED` with the message, and acknowledged (not dead-lettered).

**Implemented**, with one test per rule: `OrderRulesTest` has a passing and a refusing case for every rule
id, and its guard test fails when a rule is declared without one. `ValidateOrderTaskTest` covers
the evaluation order, `OrderValidationIntegrationTest` the HTTP refusals and an accepted order, and
`CommandListenerKafkaIntegrationTest` the Kafka refusal.

Capability: [order-capture](../order-capture.md).
