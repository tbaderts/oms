---
aliases: [oms-framework/error-handling]
type: Specification
title: "Error Handling"
description: "What a caller gets when a command or query fails: refusals versus faults, HTTP status codes, the problem types urn:oms:error:*, which errors to retry, and what a failed Kafka command leads to."
tags: [error-handling, rfc7807, problem-details, http-status, retry]
status: stable
updated: "2027-01-02T08:08:37Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/GlobalExceptionHandler.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/ProblemAuthenticationEntryPoint.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/PipelineResults.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/limits/CircuitBreakingReferencePriceSource.java"
  - resource: "repo:oms-price-service/src/main/java/org/omslab/price/api/PriceExceptionHandler.java"
  - resource: "repo:oms-ui/src/main/java/org/omslab/ui/marketdata/MarketDataExceptionHandler.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/api/GlobalExceptionHandlerTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/api/CommandControllerWebMvcTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/ProblemAuthenticationEntryPointTest.java"
relations:
  specifies: [/capabilities/order-capture.md, /capabilities/failure-recovery.md]
---
# Error Handling

The OMS tells two kinds of failure apart. A **refusal** is an answer: a rule says no, and sending the command
again changes nothing. A **fault** means something broke or another command got in between, and a retry can
succeed. Both roll the transaction back, so a failed command changes no order.

## Refusal and fault

How each kind reaches the sender.

| | Refusal | Fault |
|---|---|---|
| Examples | Validation failed, state does not allow it, repeated command | Lost race for a version, database down, programming error |
| Command log | `REFUSED` | `FAILED` |
| REST | 400, 404 or 409 | 409 `concurrent-modification`, 500, or 400 `bad-request` for a fill of an unknown order |
| Kafka | Not retried | Retried when a retry can succeed, then dead-lettered |

How a task signals one or the other is on [Task Orchestrator](task-orchestrator.md#error-handling).

## Answers to a command

What `POST /api/command/execute` answers.

| Status | When | Body |
|---|---|---|
| 201 | Created: order, placement or fill | `CommandResult` |
| 200 | Applied: every other command | `CommandResult` |
| 400 | The request breaks the contract | Problem `validation-failed` or `bad-request` |
| 400 | The body is not readable JSON, or its `type` is unknown | Spring's own problem, without a `urn:oms:error` type |
| 400 | A rule refused the command | `CommandResult` with status `FAILED`; for a placement the problem `placement-refused`, for a bust, whack or correction `execution-refused` |
| 401 | No valid token | Problem `unauthorized` |
| 403 | The role does not allow the command type | Problem `forbidden` |
| 404 | A placement on an unknown client order | Problem `not-found` |
| 409 | Repeated, held or concurrent | Problem, see below |
| 500 | Unexpected failure | Problem `internal` |

A resent create is a plain refusal: 400 with "Duplicate order for sessionId=… and clOrdId=…". It does not
return the existing order.

## Problem format

Errors are RFC 7807 problem details (`application/problem+json`) with `type`, `title`, `status`, `detail`,
`instance` and, except for `unauthorized`, `timestamp`. The `type` is `urn:oms:error:` and a name. Clients
should decide on the type, not on the text.

```json
{
  "type": "urn:oms:error:concurrent-modification",
  "status": 409,
  "retryable": true
}
```

The example shows only the fields a client decides on.

## Problem types

The types oms-core sends, from `GlobalExceptionHandler` and `ProblemAuthenticationEntryPoint`.

| Type | Status | When | Extra fields |
|---|---|---|---|
| `validation-failed` | 400 | A field or parameter breaks the contract | `errors` by field, `errorCode` `OMS-VAL-002` |
| `bad-request` | 400 | An argument is wrong, for example a fill for an unknown order | |
| `placement-refused` | 400 | A rule refused `OrderPlaceCmd` | |
| `execution-refused` | 400 | A rule refused a bust, whack or correction | |
| `unauthorized` | 401 | Token missing or invalid, or the signing keys cannot be fetched | |
| `forbidden` | 403 | The role is missing | |
| `not-found` | 404 | Unknown order, or one the reader may not see; unknown outbox message or dead letter | |
| `duplicate-command` | 409 | The order already applied this command, or already has the fill's `execId` | `orderId`, `commandId` |
| `conflicting-repeat` | 409 | The `commandId` or `execId` was already used with other content. This command was not applied | `orderId`, and `commandId` or `execId` |
| `key-held` | 409 | The order's tree waits behind a dead-lettered command | `orderId`, `heldBehind` |
| `concurrent-modification` | 409 | Another command was faster, or a lock timed out | `retryable: true` |
| `invalid-state-transition` | 409 | A state check outside a pipeline stopped the change; inside a pipeline it is a fault and answers `internal` | |
| `conflict` | 409 | Another database constraint fails outside a command; in a command it answers `internal` | |
| `not-parked` | 409 | Redrive of an outbox message that is not parked | |
| `not-redrivable` | 422 | Redrive of a dead letter that cannot be redriven now | |
| `internal` | 500 | Anything unexpected | |
| `unsupported-event-schema-version` | 500 | A newer build wrote the event | `storedVersion`, `currentVersion` |
| `kafka-unavailable` | 503 | An operator action needs Kafka and it does not answer | |

oms-price-service and oms-ui use the same format in `PriceExceptionHandler` and `MarketDataExceptionHandler`. So does
the [control API of the exchange simulator](../architecture/context/exchange-simulator.md#45-instructions-for-one-order), which
adds the type `order-already-received` (409).

## What a REST client should do

How to react to an answer, or to none.

| Answer | Reaction |
|---|---|
| No answer, or 500 | Send the same body again with the same `commandId`. A success or `duplicate-command` both mean it is applied |
| `concurrent-modification` | Send it again; nothing was stored |
| `conflicting-repeat` | Not applied. Find out which of the two commands is right; do not send it again under a new id unchecked |
| `key-held` | Wait for the operator, then send it again |
| Any other 4xx | Do not repeat it; correct the command |

A create is identified by its `sessionId` and `clOrdId` instead. See
[Idempotence](../architecture/concepts/idempotence.md).

## Failed commands over Kafka

The listener does not catch exceptions. The error policy decides whether a record is acknowledged, retried or
written to the dead-letter topic.

- A refused command of a client, trader or operator is acknowledged, and so is every repeat. Its command-log row
  says why.
- A refused fact of the venue is dead-lettered at once, because the fact happened.
- A command held behind a dead-lettered one is dead-lettered at once, behind it.
- A concurrency failure is retried until it succeeds.
- A fault that no retry can cure, such as an undecodable record or a fill for an unknown order, is
  dead-lettered at once.
- Any other fault is retried with a back-off and then dead-lettered.

Limits, back-off and the redrive of dead letters are on
[Kafka Messaging](../architecture/patterns/kafka-messaging.md).

## Time limits

No command waits for ever: each wait ends in an answer.

| Wait | Limit | Answer over REST |
|---|---|---|
| Row lock | 3 s | 409 `concurrent-modification` |
| Database connection | 5 s | 500, without a command-log row |
| One statement | 30 s | 500 |
| Price service | 1 s to connect, 3 s to read | 400, no reference price |

The database limits are explained on
[Transaction Handling](../architecture/patterns/transaction-handling.md#bounded-waits).
`CircuitBreakingReferencePriceSource` is the only circuit breaker: after 5 failures in a row it stops asking
the price service for 30 s.

## Adding an error

1. Prefer an existing type. A new type is for a case that a client must treat differently.
2. Throw an exception of its own and map it in `GlobalExceptionHandler`. Test it in
   `GlobalExceptionHandlerTest`.
3. Describe the answer in the OpenAPI contract, and add the type to the table above.

The policy is P-13.

## Related

- [Command API](../domain/interfaces/command-api.md), [Command Log](../domain/model/command-log.md)
- [Failure Recovery](../capabilities/failure-recovery.md)
