---
aliases: [interfaces/command-api]
type: Interface
title: "Command API"
description: "POST /api/command/execute: the single HTTP entry point for commands, with its accepted command types and responses."
tags: [api, commands, rest]
status: draft
updated: "2026-12-06T12:00:00Z"
covers: ["openapi:/execute", "http:/api/command"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/openapi/oms-cmd-api.yml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/CommandController.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/ApiAuthenticationIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/lifecycle/OrderLifecycleCommandProcessor.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java"
---
# Command API

Defined in `oms-contracts/src/main/openapi/oms-cmd-api.yml` as `POST /execute`; implemented by
`CommandController` (generated `ExecuteApi`) under `/api/command`, so the URL is
`POST /api/command/execute`. The body is a command with a `type` discriminator.

Clients include the exchange simulator (over Kafka), the developer cockpit's API Explorer and, since
SPEC-0072, oms-ui's [Order Entry](../../ui/order-entry.md) tab, which sends `OrderCreateCmd` from the
browser (CORS allows it) under its configured `sessionId`.

| Command (`type`) | Effect | Success |
|---|---|---|
| OrderCreateCmd | [Order Capture](../../capabilities/order-capture.md); optional `leg` on the order (API 3.5.0, SPEC-0022): CLI for a client order kept in the OMS, MKT or absent for a market order sent to the venue | 201, `CommandResult` with the new orderId |
| OrderPlaceCmd (API 3.5.0, SPEC-0022) | Places a market order for part of a LIVE client order: `orderId`, `orderQty`, optional `ordType`, `price`, `timeInForce`, `exDestination` ([Order Capture](../../capabilities/order-capture.md#client-orders-and-market-orders)). Refused with a 400 problem detail (`urn:oms:error:placement-refused`, the reason in `detail`) over the unplaced quantity, for a non-positive quantity or a target that is not a LIVE client order; **404** problem detail (`urn:oms:error:not-found`) when the client order does not exist; a redelivered command id is 409 | 201, `CommandResult` with the market order's orderId and the client order's `PLACE` version |
| OrderAcceptCmd | [Order Acceptance](../../capabilities/order-acceptance.md) | 200 |
| ExecutionCreateCmd | [Execution Processing](../../capabilities/execution-processing.md) | 201 |
| ExecutionBustCmd, ExecutionWhackCmd, ExecutionCorrectCmd (API 3.7.0, SPEC-0030) | [Execution Processing](../../capabilities/execution-processing.md): bust and whack carry `orderId` and `executionId` (the `execId`); a correction carries `orderId`, `execRefId`, its own `execId`, `lastQty`, `lastPx` and optional `transactTime`. Refused with a 400 problem detail `urn:oms:error:execution-refused` (unknown order or execution, an execution no longer applied, an unsound correction); a repeated command id is 409 | 200, `CommandResult` with the execution taken off, or the correcting execution |
| OrderCancelRequestCmd, OrderCancelCmd, OrderCancelRejectCmd | [Order Cancellation](../../capabilities/order-cancellation.md). On a client order with open market orders the request fans out to them (SPEC-0023). On an order in PMOD, `OrderCancelRejectCmd` is the venue refusing the replace | 200 |
| OrderReplaceRequestCmd, OrderReplaceCmd (API 3.6.0, SPEC-0023) | [Order Replace](../../capabilities/order-replace.md): the request carries `orderId` and a new `orderQty`, `price` or both; `OrderReplaceCmd` (`orderId`, optional `text`) is the venue confirming. Refused with 400 when it changes nothing, goes below the executed (or, on a client order, placed) quantity, exceeds the client's unplaced quantity, or a cancel or replace is already pending | 200 |
| OrderExpireCmd, OrderCloseCmd (API 3.2.0, SPEC-0029) | [Order Expiry and Close](../../capabilities/order-expiry-and-close.md) | 200 |
| OrderRejectCmd | [Order Rejection](../../capabilities/order-rejection.md) | 200 |

Every command has the base fields of `Command` (API 3.1.0, SPEC-0025): `type`, `version`, and the
optional `commandId` (at most 64 characters, unique per order; a lifecycle command whose id the
order already applied is refused as a duplicate), `correlationId` (the root order), `causationId`
(the event that caused it, `orderId:eventId`) and `sentAt` (date-time). They are the fields of the
Kafka `CommandHeader`, and the event log stores them with the command whichever way it arrived.

**Expected version (API 3.4.0, SPEC-0050).** A command may carry `expectedVersion` (int64, ≥ 0): the
order version the sender acted on, as search showed it in `eventVersion` (0 for a create).
- If it is set and the order is at another version, the command is **refused**, not treated as a
  conflict: 400 with `CommandResult` status `FAILED` and a message such as `Expected version 4 but
  order ORD-1 is at version 5`. On Kafka it is acknowledged (not retried, not dead-lettered). The
  command log records it as REFUSED with that reason. Nothing is applied.
- The check runs under the order's row lock, after duplicate detection: a resent command whose id
  was already applied is still answered as a duplicate (409).
- Without `expectedVersion` there is no check.

**Produced version.** An applied command's `CommandResult` carries `eventVersion`: the event version
it produced (1 for a create). A client that wants to read its own write waits until search returns
the order with `eventVersion` at least that number ([Query API](query-api.md)).

A command refused by its processor returns 400 with `CommandResult` status `FAILED` and a message;
a refused `OrderPlaceCmd` answers an RFC 7807 problem detail instead: 400 `urn:oms:error:placement-refused`,
or 404 `urn:oms:error:not-found` for an order that does not exist (the other
commands still answer an unknown order with 400). Venue-side commands (accept, reject, cancel, cancel
reject, fill) on a client order are refused: they address its market orders (SPEC-0022).
A body with an unknown `type` cannot be read and is rejected with 400 before the controller.
Exceptions are answered by `GlobalExceptionHandler` as RFC 7807 problem details instead of a
`CommandResult`: `IllegalArgumentException` (e.g. an execution for an unknown order) → 400;
`StateTransitionException`, an optimistic-lock conflict (concurrent update of the same order) or a
database constraint violation → 409; anything unexpected → 500. A known command that no processor
handles (e.g. `QuoteCreateCmd`) returns 501 Not Implemented. The same commands are accepted on the
`commands` Kafka topic (see [Kafka Topics](message-api.md)).

## Authentication

Since SPEC-0097 every call needs a valid JWT bearer token (`Authorization: Bearer <token>`) from the
configured issuer, with audience `oms-core`. oms-core is an OAuth2 resource server: it checks the
signature against the issuer's signing keys (fetched once, then cached; no call to the identity
provider per request), the issuer, the audience and the expiry.
- **Without a valid token** the answer is `401` with `WWW-Authenticate: Bearer` and an RFC 7807
  problem of type `urn:oms:error:unauthorized` ([Error Handling](../../framework/exception-handling.md));
  nothing is processed or logged in `command_log`. The same `401` comes when the signing keys
  cannot be fetched.
- **Open without a token:** `/actuator/**` (restricted by SPEC-0098), the OpenAPI document
  (`/v3/api-docs`) and Swagger UI, which has an "Authorize" button for the token.
- **Authenticate only.** Any authenticated caller may send any command and read any query; roles
  come with SPEC-0098 and account entitlements with SPEC-0105.
- **The principal.** The caller the token names (`preferred_username`, else `sub`) is recorded as
  the command's `principal` in `command_log` and on every event it causes. A principal in the body
  or a header is never read.
- **Getting a token (dev).** The compose service `keycloak` (port 8180, realm `oms`) issues them:
  users such as `trader-1` sign in through oms-ui; scripts use the client `oms-dev-tools` with the
  client-credentials grant (`oms-core/scripts/OmsAuth.psm1`, `tools/api-templates/*.http`). See
  [Local Docker Stack](../../infrastructure/local-docker-stack.md#identity-provider).

Details: [OpenAPI Contracts](../../architecture/patterns/contract-first-codegen.md),
[Error Handling](../../framework/exception-handling.md).
