---
aliases: [interfaces/command-api]
type: Interface
title: "Command API"
description: "POST /api/command/execute: the single HTTP entry point for commands, with its accepted command types and responses."
tags: [api, commands, rest]
status: draft
updated: "2026-12-28T11:47:37Z"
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
| OrderPlaceCmd (API 3.5.0, SPEC-0022) | Places a market order for part of a LIVE client order: `orderId`, `orderQty`, optional `ordType`, `price`, `timeInForce`, `exDestination` ([Order Capture](../../capabilities/order-capture.md#client-orders-and-market-orders)). Refused with a 400 problem detail (`urn:oms:error:placement-refused`, the reason in `detail`) over the unplaced quantity, for a non-positive quantity, a target that is not a LIVE client order, or a price or `ordType` beyond the client order's limit (API 3.11.0, SPEC-0178); **404** problem detail (`urn:oms:error:not-found`) when the client order does not exist; a redelivered command id is 409 | 201, `CommandResult` with the market order's orderId and the client order's `PLACE` version |
| OrderAcceptCmd | [Order Acceptance](../../capabilities/order-acceptance.md) | 200 |
| ExecutionCreateCmd | [Execution Processing](../../capabilities/execution-processing.md) | 201 |
| ExecutionBustCmd, ExecutionWhackCmd, ExecutionCorrectCmd (API 3.7.0, SPEC-0030) | [Execution Processing](../../capabilities/execution-processing.md): bust and whack carry `orderId` and `executionId` (the `execId`); a correction carries `orderId`, `execRefId`, its own `execId`, `lastQty`, `lastPx` and optional `transactTime`. Refused with a 400 problem detail `urn:oms:error:execution-refused` (unknown order or execution, an execution no longer applied, an unsound correction); a repeated command id is 409 | 200, `CommandResult` with the execution taken off, or the correcting execution |
| OrderCancelRequestCmd, OrderCancelCmd, OrderCancelRejectCmd | [Order Cancellation](../../capabilities/order-cancellation.md). On a client order with open market orders the request fans out to them (SPEC-0023). On an order in PMOD, `OrderCancelRejectCmd` is the venue refusing the replace | 200 |
| OrderReplaceRequestCmd, OrderReplaceCmd (API 3.6.0, SPEC-0023) | [Order Replace](../../capabilities/order-replace.md): the request carries `orderId` and a new `orderQty`, `price` or both; `OrderReplaceCmd` (`orderId`, optional `text`) is the venue confirming. Refused with 400 when it changes nothing, goes below the executed (or, on a client order, placed) quantity, exceeds the client's unplaced quantity, moves a placed market order's price beyond its client's limit (API 3.11.0, SPEC-0178), or a cancel or replace is already pending | 200 |
| OrderExpireCmd, OrderCloseCmd (API 3.2.0, SPEC-0029) | [Order Expiry and Close](../../capabilities/order-expiry-and-close.md) | 200 |
| OrderRejectCmd | [Order Rejection](../../capabilities/order-rejection.md) | 200 |

Every command has the base fields of `Command` (API 3.1.0, SPEC-0025): `type`, `version`,
`commandId` (unique per order), and the optional `correlationId`,
`causationId` (the event that caused it, `orderId:eventId`) and `sentAt` (date-time). They are the
fields of the Kafka `CommandHeader`, and the event log stores them with the command whichever way it
arrived.

**Command id (BREAKING since SPEC-0145).** Every command except `OrderCreateCmd` must carry a
`commandId`. Without one, or with a blank one, the answer is the 400 of a failed validation
(`urn:oms:error:validation-failed`, `errors.commandId`), and nothing is dispatched or logged. The API
version did not change with it: every caller is in this repository.
- **A create needs none.** `(sessionId, clOrdId)` identifies it: a resent create is refused as a
  duplicate order.
- **Use a new id per command and the same id per retry.** A command the order already applied is
  answered `409` with type `urn:oms:error:duplicate-command`, and changes nothing. So a client that
  got no answer sends the same body again: a success or this 409 both mean the command is applied.
- **A repeated fill gets the same 409.** A fill whose `(orderId, execId)` is stored is a duplicate
  whatever its `commandId`; the problem's `detail` says so. It was a 400 before SPEC-0145.
- **The other 409s are different.** `urn:oms:error:concurrent-modification` means nothing was
  applied and the command can be sent again (below). `urn:oms:error:key-held` means the order's tree is
  held behind a dead-lettered command (SPEC-0149): this request applied nothing, and none will until an
  operator has redriven it. It does not say whether an earlier send of the same command was applied. The problem has `orderId` and `heldBehind`, the position
  `<topic>/<partition>/<offset>` of the command it waits for. Send the command again after the
  release; there is no queue for it ([Kafka Messaging](../../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter)).

**String lengths (SPEC-0150).** Every string of every command has a `maxLength` in the contract, the
length of the column it is stored in, so a longer value is refused before it reaches the database.

| String | Longest |
|---|---|
| `type` | 64 |
| every other string, `commandId` included (64 before SPEC-0150) | 255 |

- **REST** answers `400 urn:oms:error:validation-failed` with the field and its limit in `errors`, for
  example `"order.clOrdId": ["size must be between 0 and 255"]`. Nothing is dispatched or logged.
- **Kafka** checks the same limits, and only the limits
  ([Validation Rules](../../framework/validation-engine.md)). The command is refused with
  `Validation failed: order.text: size must be between 0 and 255` and logged as REFUSED. A client's
  request is acknowledged. A fact of the venue is dead-lettered at once and holds its order
  ([Kafka Messaging](../../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter)).
- **Exception, on Kafka only:** the free `text` of a reject, cancel, cancel reject, expire, close or replace
  may be longer. The command is applied and the text is cut to 255 where it is stored
  ([FR-011](../../capabilities/functional-requirements/FR-011-reject-orders.md)), so a long explanation
  cannot hold an order. A create's `order.text` is checked like every other string.
- The length counts as Java does, in UTF-16 units: a character outside the basic plane, such as an emoji,
  counts as two, though the column counts it as one.
- `CommandStringColumnsIntegrationTest` fails when a limit is above its column, and when a new string
  is added without naming its column.

**Correlation id.** A command sent without a `correlationId` is recorded under the order's root
order id, on its event and its outbox rows (SPEC-0145). A value the caller sends is kept as it is.

**Expected version (API 3.4.0, SPEC-0050).** A command may carry `expectedVersion` (int64, ≥ 0): the
order version the sender acted on, as search showed it in `eventVersion` (0 for a create).
- If it is set and the order is at another version, the command is **refused**, not treated as a
  conflict: 400 with `CommandResult` status `FAILED` and a message such as `Expected version 4 but
  order ORD-1 is at version 5`. On Kafka it is not retried; it is acknowledged, or for a fact the venue reports dead-lettered at once (SPEC-0135). The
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
`StateTransitionException`, a concurrency failure, a held order or a database constraint violation → 409;
anything unexpected → 500.

- **A concurrency failure** is a lost race for the order's next version, or a lock timeout
  (SPEC-0136): another command or session held the order's row, or the account's limit row for a
  create, for longer than the lock limit (3 s). The problem has type
  `urn:oms:error:concurrent-modification` and `retryable: true`; nothing was stored, and the
  caller sends the same command again.
- **500 within seconds, not after a long wait:** a command that gets no database connection is
  answered after the connection timeout (5 s), and one whose statement runs longer than the
  statement limit (30 s) when that is cancelled
  ([Transaction Handling](../../architecture/patterns/transaction-handling.md#bounded-waits)).

A command type without a registry entry is refused with 403 before dispatch (deny by default,
SPEC-0098; it was 501 before). The same commands are accepted on the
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
- **Open without a token:** `/actuator/health` (with its groups and components) and `/actuator/info`,
  the OpenAPI document (`/v3/api-docs`) and Swagger UI, which has an "Authorize" button for the token.
  Every other actuator endpoint needs `oms-ops` (see [Roles](#roles-per-command-type)).
- **Roles, not entitlements.** Which command types a caller may send depends on its roles (below).
  Every authenticated caller may read any query; account entitlements come with SPEC-0105.
- **The principal.** The caller the token names (`preferred_username`, else `sub`) is recorded as
  the command's `principal` in `command_log` and on every event it causes. A principal in the body
  or a header is never read.
- **Getting a token (dev).** The compose service `keycloak` (port 8180, realm `oms`) issues them:
  users such as `trader-1` sign in through oms-ui; scripts use the client `oms-dev-tools` with the
  client-credentials grant (`oms-core/scripts/OmsAuth.psm1`, `tools/api-templates/*.http`). See
  [Local Docker Stack](../../infrastructure/local-docker-stack.md#identity-provider).

## Roles per command type

Since SPEC-0098 (API 3.9.0) `/execute` authorizes each command by its `type` against the caller's
roles, read from the token's `realm_access.roles` claim (configurable: `oms.security.roles-claim`,
env `OMS_SECURITY_ROLES_CLAIM`, a dotted path). The role of each type is declared on its entry in
`CommandRegistrations` (the SPEC-0106 registry); `CommandAuthorizer` checks it in the controller.

| Role | Command types allowed over REST |
|---|---|
| `oms-client` | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` |
| `oms-trader` | `OrderPlaceCmd` |
| `oms-venue` | `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` |
| `oms-ops` | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`, `OrderCloseCmd` |

- A caller holding several roles may send the union of their types.
- **Deny by default.** A type whose registry entry declares no role, or that has no entry, is refused
  for every caller. So is a token with a valid signature but no OMS role.
- **Refusal.** `403` with an RFC 7807 problem of type `urn:oms:error:forbidden` (title `Forbidden`,
  the detail names the type and the roles it needs). Nothing is dispatched: no event, no
  outbox message. A `FORBIDDEN` row in the [command log](../model/command-log.md) keeps who sent what
  (SPEC-0146), and one WARN line records the attempt: `Command refused for missing role:
  principal=… type=… orderId=… roles=… required=…`, with `orderId` in the MDC.
- **Order of answers:** `401` (no or invalid token) → `400` (the body breaks the contract) → `403`
  (role) → dispatch. The role check runs before any order is looked up, so a `403` says nothing
  about whether the order exists.
- **Kafka and scheduler commands are not role-checked.** The exchange simulator answers over the
  `commands` topic and the expiry and end-of-day jobs dispatch directly; both work as before. The
  topic itself is unauthenticated, a residual risk in the
  [technical-debt register](../../architecture/technical-debt/technical-debt-register.md).
- **Dev identities** ([Local Docker Stack](../../infrastructure/local-docker-stack.md#identity-provider)):
  user `trader-1` (`oms-client`, `oms-trader`), user `ops-1` (`oms-ops`), and the client-credentials
  clients `oms-dev-tools` (`oms-client`), `oms-venue-dev` (`oms-venue`) and `oms-ops-dev` (`oms-ops`).

## Redrive (operator actions)

Since API 3.10.0 (SPEC-0099), tag `Redrive`: generated `RedriveApi`, implemented by
`RedriveController` under `/api/command`. Two mutating operator actions, one target per call. They
are not command types: they do not go through `/execute` or the registry.

- `POST /api/command/admin/outbox/messages/{id}/redrive`: un-parks a stuck outbox message so the
  relay publishes it, then the messages held behind it
  ([Event Publication](../../capabilities/event-publication.md)). `202` with
  `OutboxRedriveResult` (`outboxId`, `topic`, `key`, `aggregateVersion`, `heldBehind`).
- `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive`: writes one
  record of `commands.oms-core.DLT` back to the topic in its `kafka_dlt-original-topic` header (the
  command topic), with its original key, value and non-DLT headers plus `oms-redrive-of` =
  `<topic>/<partition>/<offset>`. `200` with `CommandRedriveResult`: the dead letter's coordinates
  and the `topic`, `partition` and `offset` it was written to. The command listener then processes
  it like any command; a repeated redrive is refused there as a duplicate (FR-010). The record stays
  on the dead-letter topic. The dead letters of an order tree are redriven in the order they were
  held, each once the one before has been handled; the tree is released after the last (SPEC-0149,
  [Kafka Messaging](../../architecture/patterns/kafka-messaging.md#held-behind-a-dead-letter)).

| Answer | When | Problem type |
|---|---|---|
| `401` / `403` | no valid token / the caller lacks `oms-ops` | `urn:oms:error:unauthorized` / `urn:oms:error:forbidden` |
| `400` | `id < 1`, `partition < 0`, `offset < 0` | `urn:oms:error:validation-failed` |
| `404` | no such outbox message (it may have been published), or no record at that topic, partition and offset | `urn:oms:error:not-found` |
| `409` | the outbox message is not parked (pending or held) | `urn:oms:error:not-parked` |
| `422` | a topic other than `commands.oms-core.DLT`, or a record without a `kafka_dlt-original-topic` header naming the command topic, or without a value; or an earlier dead letter of the same order tree comes first, which `detail` names | `urn:oms:error:not-redrivable` |
| `503` | Kafka disabled or unreachable, or the write not confirmed in 8 s (it may have happened; a retry is safe) | `urn:oms:error:kafka-unavailable` |

- **Role.** Both need `oms-ops` (`SecurityConfig.ADMIN_PATHS` covers `/api/command/admin/**`).
- **Nothing on a refusal.** Every 4xx and 503 (but a lost acknowledgement) has written nothing.
- **Audited.** Every call that reaches the operation writes one `[redrive]` log line (principal,
  kind `OUTBOX` / `COMMAND`, target, outcome), counts `oms_admin_redrive{kind,outcome}` and leaves a
  `REDRIVE` row in the [command log](../model/command-log.md#redrive-rows) (SPEC-0146).
- **Not on the query service.** The `query` profile has no `RedriveController`: both answer `404`.
- **The direct write** of a redriven command is the one sanctioned Kafka write outside the outbox
  relay (an approved P-06 exception): [Kafka Messaging](../../architecture/patterns/kafka-messaging.md).

Details: [OpenAPI Contracts](../../architecture/patterns/contract-first-codegen.md),
[Error Handling](../../framework/exception-handling.md).
