---
aliases: [interfaces/command-api]
type: Interface
title: "Command API"
description: "POST /api/command/execute: every command type with its effect, required role and answer, plus command ids and repeats, expected version, string lengths, authentication, and the operator redrive calls."
tags: [api, commands, rest, roles, authentication, redrive]
status: stable
updated: "2027-01-02T08:08:37Z"
covers: ["openapi:/execute", "openapi:/admin/outbox/messages/{id}/redrive", "openapi:/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive", "http:/api/command"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/openapi/oms-cmd-api.yml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/CommandIdRequiredValidator.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandIdRequiredIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ApiAuthenticationIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/api/CommandControllerWebMvcTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/CommandAuthorizer.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandRegistrations.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/RedriveController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandRedriveIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxRedriveIntegrationTest.java"
relations:
  specifies:
    - /capabilities/order-capture.md
    - /capabilities/client-order-working.md
    - /capabilities/order-acceptance.md
    - /capabilities/order-rejection.md
    - /capabilities/order-cancellation.md
    - /capabilities/order-replace.md
    - /capabilities/order-expiry-and-close.md
    - /capabilities/execution-processing.md
    - /capabilities/failure-recovery.md
    - /capabilities/access-control.md
  decidedBy: [ADR-007, ADR-009]
---
# Command API

`POST /api/command/execute` is the one HTTP entry point for commands. The body is a command with a `type`
field. The contract is `oms-contracts/src/main/openapi/oms-cmd-api.yml`; `CommandController` implements it.
The same commands are accepted on the Kafka topic `commands` ([Message API](message-api.md)).

oms-ui sends commands here from [Order Entry](../../ui/order-entry.md), and the developer cockpit from its API
Explorer. The exchange simulator uses Kafka.

## Command types

What each command does and what a success answers. The body of a success is a `CommandResult`.

| Command (`type`) | Effect | Success |
|---|---|---|
| `OrderCreateCmd` | Creates an order: `leg` CLI for a client order, MKT or none for a market order ([Order Capture](../../capabilities/order-capture.md)) | 201 with the new `orderId` |
| `OrderPlaceCmd` | Places a market order for part of a LIVE client order | 201 with the market order's id and the version of the client order's `PLACE` event |
| `OrderAcceptCmd` | The venue has acknowledged the order | 200 |
| `OrderRejectCmd` | The venue has rejected it | 200 |
| `ExecutionCreateCmd` | A fill ([Execution Processing](../../capabilities/execution-processing.md)) | 201 with the execution id |
| `ExecutionBustCmd`, `ExecutionWhackCmd` | Take off an execution: `orderId`, `executionId` | 200 |
| `ExecutionCorrectCmd` | Replaces an execution: `orderId`, `execRefId`, a new `execId`, `lastQty`, `lastPx` | 200 with the correcting execution |
| `OrderCancelRequestCmd` | Asks for a cancel. On a client order it reaches every open market order ([Order Cancellation](../../capabilities/order-cancellation.md)) | 200 |
| `OrderCancelCmd`, `OrderCancelRejectCmd` | The venue has cancelled the order, or refused the cancel or replace | 200 |
| `OrderReplaceRequestCmd` | Asks for a new `orderQty`, `price` or both ([Order Replace](../../capabilities/order-replace.md)) | 200 |
| `OrderReplaceCmd` | The venue has confirmed the replace | 200 |
| `OrderExpireCmd`, `OrderCloseCmd` | Expires or closes the order ([Order Expiry and Close](../../capabilities/order-expiry-and-close.md)) | 200 |

Accepts and rejects are described on [Order Acceptance](../../capabilities/order-acceptance.md) and
[Order Rejection](../../capabilities/order-rejection.md). The checks behind each command are on [Validation](../../framework/validation-engine.md).

## Fields of every command

Every command has these base fields. They match the Kafka `CommandHeader`, and the event log stores them.

| Field | Meaning |
|---|---|
| `type`, `apiVersion` | The command type, and the version of the command API |
| `commandId` | Unique id of this command; required except on a create |
| `correlationId` | Joins everything that belongs to one business flow. Without one, the root order id is recorded |
| `causationId` | The event that caused the command, by its `eventId` |
| `sentAt` | When the sender sent it |
| `expectedOrderVersion` | The order version the sender acted on, see [below](#expected-and-produced-version) |

## Command id and repeats

Use a new `commandId` for each command and the same one for each retry.

- **A repeat changes nothing.** It answers 409 `duplicate-command`. A client that got no answer sends the same
  body again: a success and this 409 both mean the command is applied.
- **Another command under a used id is not a repeat.** It answers 409 `conflicting-repeat` and was not applied;
  the `detail` names [what differs](../../architecture/concepts/idempotence.md#same-id-other-content).
- **A repeated fill** is recognised by its order and execution id as well, whatever its `commandId`.
- **A create needs no `commandId`.** `sessionId` and `clOrdId` identify it. A resent create answers 400 with a
  `CommandResult` that names the duplicate.
- **A create may bring its own `orderId`**, as long as no order has had it, archived orders included. A used one
  answers 400 with a `CommandResult` that names it. Without one the OMS assigns it.
- **A missing or blank `commandId`** on any other command answers 400 `validation-failed`. Nothing is
  dispatched or logged.

More on [Idempotence](../../architecture/concepts/idempotence.md).

## Expected and produced version

Versions let a client act on what it saw and read what it wrote.

- **`orderVersion`** in the `CommandResult` is the version of the order after the command; 1 for a create.
  A client that must see its own change waits until the [Query API](query-api.md) returns the order with at
  least this version.
- **`expectedOrderVersion`** makes the OMS refuse the command when the order is at another version: 400 with
  "Expected version 4 but order … is at version 5". The check runs with the order locked, after the check for
  repeats. Without the field there is no check.

## String lengths

Every string has a `maxLength` in the contract, equal to its database column: 64 for `type`, 255 for all
others.

- **REST** answers a longer value with 400 `validation-failed` and names the field.
- **Kafka** checks the lengths as well and refuses the command. A fact of the venue is then dead-lettered; any
  other command is acknowledged.
- **Exception on Kafka.** The free `text` of a reject, cancel, cancel reject, expire, close or replace may be
  longer. It is cut to 255 on the order, so a long explanation cannot hold an order.
- Lengths count UTF-16 units, so an emoji counts as two.

`CommandStringColumnsIntegrationTest` compares the limits with the columns.

## Errors

A command that a rule refuses answers 400 with a `CommandResult` of status `FAILED` and a message. Placements,
busts, whacks and corrections answer a problem detail instead, and so does every other error. All status codes
and problem types, and how to react to them, are on
[Error Handling](../../framework/exception-handling.md#answers-to-a-command).

Four 409 answers differ:

| Problem type | Was this command applied? | What to do |
|---|---|---|
| `duplicate-command` | Yes, earlier | Nothing |
| `conflicting-repeat` | No. Another command with this id was | Find out which one is right |
| `concurrent-modification` | No | Send it again |
| `key-held` | Not by this request; an earlier send may have been | Wait until an operator has redriven the command named in `heldBehind`, then send it again |

An unknown `type` cannot be read and answers 400.

## Authentication

Every call needs a JWT bearer token from the configured issuer with the audience `oms-core`. oms-core checks
signature, issuer, audience and expiry itself, with cached signing keys.

- **Without a valid token** the answer is 401 `unauthorized` with `WWW-Authenticate: Bearer`. The same answer
  comes when the signing keys cannot be fetched.
- **Open without a token:** `/actuator/health`, `/actuator/info`, the OpenAPI document and Swagger UI. Every
  other actuator endpoint needs `oms-ops`.
- **The principal** is the token's `preferred_username`, else `sub`. It is recorded in the command log and on
  every event. A principal in the body is never read.
- **Development tokens** come from the Keycloak container
  ([Local Docker Stack](../../infrastructure/local-docker-stack.md#identity-provider)).

## Roles per command type

Each command type needs one role. The roles come from the token claim `realm_access.roles`
(`oms.security.roles-claim`). `CommandRegistrations` declares the role of each type, and `CommandAuthorizer`
checks it.

| Role | Command types |
|---|---|
| `oms-client` | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` |
| `oms-trader` | `OrderPlaceCmd` |
| `oms-venue` | `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` |
| `oms-ops` | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`, `OrderCloseCmd` |

- **Several roles** add up. A type without a role in the registry is refused for everyone.
- **A refusal** answers 403 `forbidden` and names the role that is needed. Nothing is dispatched, but the
  [command log](../model/command-log.md) records the attempt as `FORBIDDEN`.
- **Order of checks:** token (401), then body (400), then role (403), then the order itself. A 403 says nothing
  about whether the order exists.
- **Not checked:** commands from Kafka and from scheduled jobs. The topic itself has no authentication; the
  [technical-debt register](../../architecture/technical-debt/technical-debt-register.md) lists it.

A client can ask for its own command types with `GET /api/query/me`
([Query API](query-api.md#caller-entitlements)).

## Redrive (operator actions)

Two operator calls put a stuck message back on its way. They need `oms-ops`, work on one target each, and are
not command types. `RedriveController` serves them under `/api/command`.

| Call | Effect | Success |
|---|---|---|
| `POST /admin/outbox/messages/{id}/redrive` | Releases a parked outbox message. The relay publishes it, then those held behind it | 202 `OutboxRedriveResult` |
| `POST /admin/dead-letters/{topic}/records/{partition}/{offset}/redrive` | Writes a dead-lettered command back to the command topic with its original key, value and headers | 200 `CommandRedriveResult` |

The listener then handles the command like any other, and refuses it as a repeat if it was applied before. The
record stays on the dead-letter topic. The dead letters of one order tree are redriven in the order they were
held ([Kafka Messaging](../../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter)).

## Answers of a redrive

What a redrive that did not succeed answers. A 4xx has written nothing.

| Status | Problem type | When |
|---|---|---|
| 400 | `validation-failed` | An id, partition or offset out of range |
| 404 | `not-found` | No such message; it may have been published |
| 409 | `not-parked` | The outbox message is pending or held, not parked |
| 422 | `not-redrivable` | Not a dead-lettered command with a value and a known original topic, or an earlier dead letter of the same tree comes first |
| 503 | `kafka-unavailable` | Kafka did not confirm the write in time. It may have happened; a retry is safe |

Every call that reaches the service is counted in `oms_admin_redrive` and leaves a row in the
[command log](../model/command-log.md#redrive-rows). The query service has neither call.

## Related

- [Core Architecture](../../framework/core-architecture.md), [CQRS](../../framework/cqrs.md)
- [Query API](query-api.md), [Command Log](../model/command-log.md)
- [Contract-first Code Generation](../../architecture/patterns/contract-first-codegen.md)
