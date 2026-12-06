# Proposal — SPEC-0105: Enforce account entitlements on queries and streams

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Today any caller that can reach oms-core's query API (`/api/query/**`, also served read-only by the
`oms-query` replica service) or the streaming service's RSocket routes (`orders.stream`,
`executions.stream`) sees every order and every execution of every account. Nothing in
`QueryController`, `OrderQueryController`, `ExecutionViewController` or `TradeBlotterController`
looks at who is asking; the only account restriction is the optional `account` search filter the
caller chooses to send. The streaming service's dev SSE endpoint `/api/test/orders/stream` streams
all orders unfiltered as well. Policy P-16 asks us to "respect entitlements", and the 2026-12-04
review recorded the gap as finding S-4: a trader or client user could read other clients' orders,
fills and prices, which is a confidentiality breach in any real deployment and a regulatory issue
(client confidentiality, information barriers).

SPEC-0097 makes every request carry an authenticated principal; it does not decide what that
principal may read. Without this ticket, authentication proves *who* reads, but every authenticated
reader still sees the whole book. Doing nothing blocks any multi-client or multi-desk use of the OMS.

Related pages: `oms-knowledge-base/framework/query-engine.md`,
`oms-knowledge-base/capabilities/real-time-streaming.md`.

## What Changes

- Every read on the query API returns only orders, and executions of orders, whose `account` the
  authenticated reader is entitled to. This covers `GET /search`, `GET /orders/{orderId}`,
  `/orders/{orderId}/tree`, `/orders/{orderId}/events`, `/orders/{orderId}/commands`,
  `GET /executions` and `GET /executions/search`, on oms-core and on the `oms-query` replica service.
- Entitlement filtering happens in the query itself, so page contents and `totalElements` count only
  entitled rows.
- A single-order read of an order the reader is not entitled to answers exactly like an unknown
  order (404), so the existence of other accounts' orders is not disclosed.
- A reader can hold an "all accounts" entitlement (operations, support, service principals); a reader
  with no entitlement sees nothing (deny by default).
- **BREAKING** for `orders.stream` and `executions.stream` subscribers (oms-ui's streaming blotter,
  any script): the RSocket connection must present the bearer token; unauthenticated subscriptions
  are rejected. Snapshot and live events delivered to a subscriber are limited to its entitled
  accounts.
- The execution Kafka message (`Execution.avsc`) gains an optional `account` field (default null,
  additive per P-04) so the streaming service can filter live fills without looking orders up.
- The unfiltered dev SSE endpoint `/api/test/orders/stream` is removed (it is a diagnostic, not a
  product interface, per `capabilities/real-time-streaming.md`).

## Scope

### In scope

- Resolving the reader's entitled accounts from the authenticated principal established by SPEC-0097.
- Enforcing them on all order and execution reads of the query API listed above, in oms-core (both
  the command-side profile and the `query` profile on the replica).
- Authenticating RSocket subscriptions in oms-streaming-service and filtering snapshot and live
  events by entitlement; the streaming service fetches its snapshot from oms-core on behalf of the
  subscriber, so oms-core applies the same rule.
- The additive `account` field on the execution message and its population in oms-core.
- oms-ui's streaming blotter sending its token on the RSocket connection.
- Knowledge-base updates (query engine, real-time streaming, a security/entitlements note).

### Out of scope

- Authentication itself, the token issuer and the principal on each event — **SPEC-0097**.
- Role separation of client vs venue commands and restricting actuator/admin endpoints, including
  `/api/query/admin/**` (outbox, dead letters) — **SPEC-0098**.
- Entitlement checks on **commands** (who may place, amend or cancel for which account); this
  ticket covers reads only. Account checks against reference data at order entry belong to
  **SPEC-0102**, pre-trade limits per account to **SPEC-0103**.
- An entitlements administration UI or API, and an OMS-owned entitlement store.
- Finer-grained entitlements (per instrument, per desk, per field masking).
- Revoking entitlements mid-stream: a change takes effect on the next subscription / token.
- Metamodel endpoints (`/api/v1/metamodel/**`): they describe types, not data.

## Acceptance Criteria

Fixture for every AC: orders O1 (account `A1`) and O2 (account `A2`), each with one execution;
reader R1 entitled to `A1` only; reader RA with the all-accounts entitlement; reader R0
authenticated with no entitlement. "Authenticated" means a valid token as defined by SPEC-0097.

- **AC-1** — Given the fixture, when R1 calls `GET /api/query/search` with no filter, then the page
  contains O1 and not O2, and `totalElements` is 1.
- **AC-2** — Given the fixture, when R1 calls `GET /api/query/search?account=A2`, then the response
  is 200 with an empty page and `totalElements` 0.
- **AC-3** — Given the fixture, when R1 calls `GET /api/query/orders/{O2}`, `/orders/{O2}/tree`,
  `/orders/{O2}/events` and `/orders/{O2}/commands`, then each answers 404 with the same body shape
  as for a non-existent order id, and the same calls for O1 answer 200 with O1's data.
- **AC-4** — Given the fixture, when R1 calls `GET /api/query/executions` and
  `GET /api/query/executions/search`, then only O1's execution is returned and the paged
  `totalElements` is 1.
- **AC-5** — Given the fixture, when RA calls `GET /api/query/search` and
  `GET /api/query/executions/search`, then both O1 and O2 and both executions are returned; and when
  R0 calls the same endpoints, then both pages are empty and `GET /api/query/orders/{O1}` is 404.
- **AC-6** — Given the fixture served by the `oms-query` profile (read replica), when R1 calls
  `GET /api/query/search` and `GET /api/query/orders/{O2}`, then the results match AC-1 and AC-3.
- **AC-7** — Given R1 subscribes to `orders.stream` and to `executions.stream` with snapshot, when
  the snapshot is delivered and then a new order and a fill are produced for each of `A1` and `A2`,
  then R1 receives O1, its execution and the new `A1` order and fill, and receives nothing for `A2`
  (checked after the `A2` events were consumed by the streaming service).
- **AC-8** — Given a client opens an RSocket connection to the streaming service without a token or
  with an invalid or expired token, when it requests `orders.stream` or `executions.stream`, then the
  request terminates with an error and no event is delivered.
- **AC-9** — Given an order of account `A1` receives a fill, when oms-core publishes the execution
  message, then the Avro record's `account` field is `A1`; and a consumer using the previous
  `Execution` schema still decodes the record.
- **AC-10** — Given the streaming service is running, when a client calls
  `GET /api/test/orders/stream`, then the response is 404.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-streaming-service, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `Execution.avsc`: optional `account` field, additive. `oms-query-api.yml`: document 404 for unentitled reads and the entitlement filtering on search (descriptions; no new parameters). |
| Data (tables, migrations) | none expected (`orders.account` already exists; design confirms whether an index on `account` is needed for filtered paging). |
| Events / Kafka topics | execution topic records carry `account`; no new topic. |
| Consumers (oms-ui, downstream) | **BREAKING** for RSocket stream clients: oms-ui's `StreamingBlotter` must send the token in the connection setup. Query API clients see fewer rows depending on their entitlement. Downstream consumers of the execution topic: additive only. |
| Knowledge base | `framework/query-engine.md`, `capabilities/real-time-streaming.md`, `domain/model/execution.md` (account on the message), and a short entitlements section in the security page created or extended by SPEC-0097. |

## Open Questions

Items marked **CONFIRM AT APPROVAL** decide security semantics or a public contract. The gate does
not accept `[open]`, so each carries the assumption this proposal is written against; the approver
should confirm or overrule it.

- [resolved] **CONFIRM AT APPROVAL** — Where do a reader's entitled accounts come from? →
  assumption: from the access token issued under SPEC-0097, as a list-valued claim (name decided in
  design, e.g. `accounts`), with a reserved value or authority granting all accounts. No OMS-owned
  entitlement table in this ticket. Changing to an OMS-owned store later replaces only the resolver.
- [resolved] **CONFIRM AT APPROVAL** — Who gets the all-accounts entitlement? → assumption:
  operations/support users and service principals (oms-streaming-service when it acts for itself,
  oms-exchange-simulator if it reads), granted through the issuer's configuration; the role names
  align with SPEC-0098.
- [resolved] **CONFIRM AT APPROVAL** — Is an RSocket breaking change acceptable (unauthenticated
  stream subscriptions rejected)? → assumption: yes; the only product client is oms-ui, updated in
  this ticket.
- [resolved] Unentitled single-order read: 403 or 404? → assumption: 404, identical to an unknown
  order, to avoid disclosing existence.
- [resolved] Explicit `account` filter for an unentitled account: 403 or empty? → assumption: empty
  200 result (the filter is intersected with the entitlement).
- [resolved] Orders with a null `account` → assumption: visible only to all-accounts readers.
- [resolved] How does the streaming service fetch an entitled snapshot? → assumption: it forwards the
  subscriber's bearer token to oms-core's query API, so one rule is enforced in one place for
  snapshots; live events are filtered in the streaming service using the message's `account`.
- [resolved] Does SPEC-0097 authenticate the streaming service's RSocket endpoint? → assumption: no
  (its goal names the command and query APIs), so RSocket authentication is in scope here. If 0097's
  approved proposal includes it, AC-8 is already met and this ticket only filters.
- [resolved] Parent/child trees across accounts → assumption: children (MKT legs) carry the client
  order's account, so tree reads follow the root's entitlement; any node of another account is
  omitted.
- [deferred] Entitlement changes during an open stream → safe to defer: tokens are short-lived and a
  reconnect picks up the new set; listed as a non-goal.
