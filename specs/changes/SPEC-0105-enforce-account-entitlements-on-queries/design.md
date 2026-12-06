# Design — SPEC-0105: Enforce account entitlements on queries and streams

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Read path today (oms-core, both the command instance and the `query` profile on the replica).**
Four controllers in `oms-core/src/main/java/org/example/oms/api/` serve `/api/query/**`:

- `QueryController#searchOrders`: turns all non-control parameters into
  `OrderSpecifications.dynamic(params)` and calls `OrderQueryService.search`, which pages
  `OrderRepository.findAll(spec, pageable)`.
- `OrderQueryController`:
  - `getOrder` and `getOrderTree` go through `OrderQueryService.findOrder` / `findTree` and throw
    `OrderNotFoundException`. `GlobalExceptionHandler` maps that to a 404 problem detail of type
    `urn:oms:error:not-found`.
  - `getOrderEvents` (`OrderEventReadService`) and `getOrderCommands` (`CommandLogReadService`)
    return `200 []` for an unknown order id. The contract says so: "whether the order exists is
    answered by searchOrders".
- `ExecutionViewController`:
  - `getExecutions` reads the order-execution projection (`OrderExecutionProjectionQueryService`).
    Its rows carry `account`.
  - `searchExecutions` reads `executions` through `ExecutionSpecifications.dynamic`. The
    `executions` table has **no** `account` column; an execution reaches its account through
    `orderId` → `orders.account`. MKT legs carry their client order's account.
- Nothing looks at the caller. The only account restriction is the optional `account` filter the
  caller sends.

**Streaming today (oms-streaming-service).**

- `TradeBlotterController` serves the RSocket routes `orders.stream`, `executions.stream` and
  `health` over WebSocket on port 7000, path `/trade-blotter/stream`. There is no Spring Security.
- `KafkaEventStreamProvider` merges two sources:
  - a snapshot read through `OmsQueryClient`, from `/api/query/search` and
    `/api/query/executions/search`;
  - live events from `oms_orders` (`OrderMessage`, which has `account`) and `oms_executions`
    (`Execution.avsc`, which has **no** `account`).
- `TestStreamController` (profile `dev`) serves the unfiltered SSE `/api/test/orders/stream`, plus
  `/api/test/health` and `/api/test/ping`.

**oms-ui.** `RSocketStreamingService.ts` opens the connection with composite metadata. Each
`requestStream` carries a routing entry (`encodeRoute`), and nothing else.

**Execution message.** oms-core's `ExecutionMessageMapper` builds `org.example.common.model.msg.Execution`
on two paths:

- from a payload row or the appender: `toExecutionMessage(execution, order, version)`, where the
  order is known;
- from a pointer row (SPEC-0047): `OutboxPayloads#recordOf` → `toExecutionMessageUnderRoot(execution,
  rootOrderId, version)`, where the order is **not** loaded today.

**Closest examples followed.**

- The `account` filter predicate in `OrderExecutionProjectionQueryService`.
- The not-found mapping of `getOrder`.
- `ExecutionCompatibilityTest` with its `compat/Execution-baseline.json`, for the Avro change.
- `QueryProfileIntegrationTest` / `QueryInstance`, for the replica profile.
- `StreamErrorPolicyIntegrationTest`, for a Kafka-backed streaming test.

**Read:**

- `framework/query-engine.md`, `capabilities/real-time-streaming.md`, `domain/model/execution.md`,
  `domain/interfaces/query-api.md`;
- the approved proposals of SPEC-0097 and SPEC-0098, and the batch brief.

### Assumptions about earlier tickets (implementation order … 0097 → 0098 → 0099 → **0105**)

- **A1 (SPEC-0097).**
  - oms-core, both instances, is an OAuth2 resource server. `/api/query/**` requires a valid JWT,
    and every request reaching a query controller has a `JwtAuthenticationToken` in the
    `SecurityContextHolder`.
  - The issuer and audience are configured by environment variables, called `OIDC_ISSUER_URI` and
    `OIDC_AUDIENCE` here. Whatever names 0097 chose are reused.
  - The compose stack runs Keycloak with a committed realm export, containing:
    - the UI user `trader-1`;
    - a public PKCE client for oms-ui;
    - a client-credentials client for oms-streaming-service.
  - The issuer-URL split between browser and containers is solved there.
  - oms-ui has an auth service that returns a fresh access token. It is called `getAccessToken()`
    here and refreshes before expiry.
- **A2 (SPEC-0097 tests).**
  - oms-core tests authenticate through a shared test-token helper or `jwt()` post-processor that
    0097 introduces. This ticket changes its **default** principal to carry the all-accounts
    entitlement, so the ~30 existing query integration tests keep passing unchanged.
  - The query-instance tests (`QueryInstance`) can mint tokens the instance accepts.
- **A3 (SPEC-0098).**
  - Roles come from `realm_access.roles` (`oms-client`, `oms-trader`, `oms-venue`, `oms-ops`).
  - The realm has an ops user and a venue client. The smoke scripts and the load suite have tokens:
    a client token for orders, `oms-venue` for the simulator path, and `oms-ops` for
    `/actuator/prometheus`.
  - This ticket does not use roles for entitlements (see D1); it only adds a claim to the same
    users and clients.
- **A4 (SPEC-0102).** Account reference data is seeded with every account that the repo's tests,
  UI, scripts and load suite use. That list is the source for the dev users' entitlement lists.
- **A5.** The security code lives in the package 0097 uses for its resource-server configuration.
  It is assumed to be `org.example.oms.security`. If 0097 chose another package, the classes below
  go there.

## Approach

### 1. The entitlement and where it comes from (oms-core)

New package `org.example.oms.security`. The `security.accounts-claim` setting is new, as is the
`all-accounts value` (`*`). The issuer and audience settings are SPEC-0097's.

```java
/** The accounts a reader may see: all of them, or a fixed set (empty = nothing, deny by default). */
public record AccountEntitlement(boolean all, Set<String> accounts) {
    public static final AccountEntitlement ALL = new AccountEntitlement(true, Set.of());
    public static final AccountEntitlement NONE = new AccountEntitlement(false, Set.of());
    public boolean permits(String account) { return all || (account != null && accounts.contains(account)); }
}
```

- **`AccountEntitlementResolver`** (`@Component`, constructor-injected `@Value
  ("${oms.security.entitlements.accounts-claim:oms_accounts}")`):
  - `AccountEntitlement current()` reads `SecurityContextHolder`. Without a
    `JwtAuthenticationToken` it returns `NONE`.
  - The claim may be a JSON array or a single string; both are accepted, so Keycloak's single- and
    multi-valued attributes both work.
  - Values are trimmed and blanks dropped. If any value equals `*`, the result is `ALL`.
  - With no claim, the result is `NONE`.
  - Once per request it logs at DEBUG: the principal, `all` and the number of accounts.
- **`AccountEntitlementSpecifications`** (same package; static, pure):
  - `Specification<Order> orders(AccountEntitlement e)`:
    - `ALL` → `cb.conjunction()`;
    - empty → `cb.disjunction()`;
    - else → `root.get("account").in(e.accounts())`.

    A null `account` never matches `IN`, so it is visible only to `ALL`.
  - `Specification<Execution> executions(AccountEntitlement e)`:
    - `ALL` → conjunction; empty → disjunction;
    - else → `root.get("orderId").in(subquery)`, where the subquery is
      `select o.orderId from Order o where o.account in (:accounts)`.
  - `Specification<OrderExecutionProjectionRow> projection(AccountEntitlement e)`: as for orders,
    on the projection's own `account` column.

### 2. Enforcement on every query read (oms-core)

Controllers stay thin. Each one calls `resolver.current()` once and passes the entitlement into the
service. Services take the entitlement as a parameter, which keeps them pure and unit-testable. The
filtering is in SQL, so pages and `totalElements` count only entitled rows.

| Operation | Change |
|---|---|
| `GET /search` | `OrderQueryService.search(params, page, size, sort, entitlement)`: `spec = OrderSpecifications.dynamic(params).and(AccountEntitlementSpecifications.orders(e))`. An explicit `account=A2` filter is intersected, so the result is an empty 200 (AC-2) |
| `GET /orders/{id}` | `findOrder(orderId, e)` = `repository.findByOrderId(orderId).filter(o -> e.permits(o.getAccount()))`. Not permitted → empty → `OrderNotFoundException` → the same 404 body as an unknown id |
| `GET /orders/{id}/tree` | `findTree(rootOrderId, e)`: root not permitted → empty → 404. Descendants whose account is not permitted are left out |
| `GET /orders/{id}/events`, `/commands` | New guard in `OrderQueryController`, `requireVisible(orderId, e)`: <br>• `ALL` reader → no check; the behaviour is exactly as today, including `200 []` for an unknown id and command-log rows of orders that never existed. <br>• Any other reader → `orderQueryService.findOrder(orderId, e)` must be present, else `OrderNotFoundException` (404). <br>A restricted reader therefore gets the same 404 for an unknown order and for another account's order. |
| `GET /executions` | `OrderExecutionProjectionQueryService.find(…, entitlement)` adds `projection(e)` to its predicates. An explicit `account` parameter is intersected |
| `GET /executions/search` | `ExecutionQueryService.search(filters, page, size, sort, e)`: `ExecutionSpecifications.dynamic(filters).and(executions(e))` |

- The same code runs in the `query` profile on the replica (AC-6), because the controllers and
  services are shared. The replica keeps archived orders, so entitlement applies to them too.
- Not changed:
  - `/admin/**`: outbox and dead letters; SPEC-0098 restricts them to `oms-ops`.
  - `/api/v1/metamodel/**`.
  - The command path: commands are out of scope.

### 3. The execution message gets `account` (oms-contracts + oms-core)

- `Execution.avsc` gets an optional `account` field, appended last (see Contract Changes).
- `ExecutionMessageMapper`:
  - `toExecutionMessage(execution, order, version)` sets `account = order != null ? order.getAccount() : null`.
  - `toExecutionMessageUnderRoot` gains a parameter: `(execution, rootOrderId, account, version)`.
- `OutboxPayloads#recordOf`, EXECUTION pointer:
  - The account comes from the order snapshot at the row's `(orderId, aggregateVersion)`.
    `snapshotOf(row)` is the lookup the ORDER pointer already uses. A fill appends exactly that
    event, so it always exists.
  - A fill stages an ORDER pointer and an EXECUTION pointer with the same `(orderId, version)`, so
    `resolve(rows)` memoises snapshots per `(orderId, version)` within one batch. The fill path then
    costs no extra read.
- An order's account never changes. Replace commands have no `account`, so the snapshot's account
  is the order's account.

### 4. Authenticated, entitled streams (oms-streaming-service)

```mermaid
sequenceDiagram
    participant UI as oms-ui (trader-1)
    participant SS as oms-streaming-service
    participant Core as oms-core query API
    participant K as Kafka (oms_orders, oms_executions)
    UI->>SS: REQUEST_STREAM orders.stream<br/>metadata: route + bearer token
    SS->>SS: Spring Security RSocket: validate JWT (issuer, aud, JWKS, exp)
    alt missing / invalid / expired
        SS-->>UI: ERROR (no events)
    end
    SS->>SS: entitlement = AccountEntitlement.from(jwt)
    SS->>Core: GET /api/query/search … Authorization: Bearer <same token>
    Core-->>SS: entitled page (filtered in SQL)
    SS-->>UI: SNAPSHOT rows, SNAPSHOT_END(matching = entitled count)
    K-->>SS: live OrderMessage / Execution (with account)
    SS-->>UI: live events where entitlement.permits(account)
```

- **RSocket security.**
  - New `RSocketSecurityConfig` (`@EnableRSocketSecurity`) defines a
    `PayloadSocketAcceptorInterceptor`:
    - `rsocket.jwt(Customizer.withDefaults())`;
    - `authorizePayload(a -> a.setup().permitAll().route("health").permitAll().anyRequest().authenticated().anyExchange().permitAll())`.
  - The token travels **on each request** as `message/x.rsocket.authentication.v0` bearer metadata,
    in the composite metadata next to the route. A subscription therefore always uses a fresh token
    from the UI, and an expired token fails at the next subscription.
  - Setup carries no token and is allowed. The `health` route stays open.
  - A request without a token, or with an invalid or expired one, ends with an RSocket error before
    the handler runs, and no event is delivered (AC-8).
  - `RSocketConfig#messageHandler` registers the reactive `AuthenticationPrincipalArgumentResolver`,
    so handlers can take `@AuthenticationPrincipal Jwt jwt`.
  - The streaming service's `ReactiveJwtDecoder` comes from
    `spring.security.oauth2.resourceserver.jwt.issuer-uri: ${OIDC_ISSUER_URI}`, plus the same
    audience check as oms-core (`${OIDC_AUDIENCE}`). That check is a `JwtClaimValidator` on `aud`,
    or Boot's `audiences` property.
  - **Same issuer and audience as oms-core**, because the token is forwarded there.
- **HTTP side unchanged.**
  - Adding Spring Security to a WebFlux app secures HTTP by default. A `SecurityWebFilterChain` with
    `anyExchange().permitAll()` and CSRF off keeps port 8092 exactly as today:
    - actuator;
    - `MetadataController`;
    - the dev `/api/test/health` and `/api/test/ping`.
  - RSocket runs on its own server (port 7000), so this chain does not touch it.
- **Entitlement in the streaming service.**
  - A small copy of `AccountEntitlement` with `static from(Jwt jwt, String claim)` lives in
    `org.example.streaming.security`. It has the same rules as oms-core's resolver: claim
    `${streaming.security.entitlements.accounts-claim:oms_accounts}`, `*` = all, missing = none.
  - Both modules' unit tests use the same table of cases (D3).
- **Controller.**
  - `streamOrders(@Payload(required=false) StreamFilter filter, @AuthenticationPrincipal Jwt jwt)`
    and `streamExecutions(...)` the same way.
  - Each builds `Subscriber(AccountEntitlement entitlement, String bearerToken)` and calls
    `eventStreamProvider.getOrderEventStream(filter, subscriber)`.
  - The subscription log line gains `principal` (`jwt.getSubject()` /
    `preferred_username`) and the entitlement size.
- **`EventStreamProvider` / `KafkaEventStreamProvider`.**
  - Both methods take a `Subscriber`. The unfiltered convenience overloads
    `getOrderEventStream(boolean)` and `getExecutionEventStream(boolean)` are removed.
  - The live predicate becomes `filterPredicate.and(e -> subscriber.entitlement().permits(account(e)))`:
    - orders: `event.getOrder().getAccount()`;
    - executions: `event.getExecution().getAccount()`.
  - The `SNAPSHOT_END` marker is not affected, because the predicate applies only to the live branch.
- **Executions DTO.**
  - `ExecutionMessageMapper` (streaming) maps `fill.getAccount()` into a new `ExecutionDto.account`
    field, annotated `@JsonIgnore` (`com.fasterxml.jackson.annotation`). It is used for filtering
    and not sent to the UI, so the wire shape stays as SPEC-0071 defined it.
  - Records produced before this change have `account = null` and reach only `ALL` subscribers. The
    consumer starts at `latest`, so this lasts only for the deploy window.
- **`OmsQueryClient`.**
  - `fetchOrderSnapshot(filter, limit, bearerToken)` and `fetchExecutionSnapshot(filter, limit,
    bearerToken)` set `Authorization: Bearer <subscriber token>` on every page request.
  - The client-credentials exchange filter (or equivalent) that SPEC-0097 added for these calls is
    removed, along with its client registration properties and compose env. oms-core now always
    applies the **subscriber's** entitlement to the snapshot.
  - The unused unentitled methods `fetchAllOrders`, `fetchOrdersWithFilter` and `fetchOrders`
    (no callers) are removed.
  - `isHealthy` (`/actuator/health`, open) is unchanged.
  - A 401 or 403 from oms-core on a snapshot fails the subscription with that error, as any snapshot
    failure does today.
- **Dev SSE removed (AC-10).** `TestStreamController#streamOrdersSSE` is deleted. `/api/test/health`
    and `/api/test/ping` stay. `TestStreamControllerTest#sseOrderStreamHasNoSnapshotEndMarker` is
    replaced by the AC-10 test.

### 5. oms-ui sends the token on the stream (BREAKING for stream clients)

- In `RSocketStreamingService.ts`, before each `requestStream` (the route-metadata helper at
  ~line 312), the service awaits `getAccessToken()` (A1). It builds composite metadata with two
  entries:
  - `[MESSAGE_RSOCKET_ROUTING, encodeRoute(route)]`;
  - `[MESSAGE_RSOCKET_AUTHENTICATION, encodeBearerAuthMetadata(token)]`.

  Both helpers come from `rsocket-core` 0.0.29, already a dependency.
- The service gets the token provider in its constructor, defaulting to the 0097 auth service, so
  tests can inject a stub.
- A stream error is shown through the existing error and Retry path. A retry fetches a fresh token.
  If the REST side meanwhile gets a 401, 0097's re-sign-in takes over.
- No other UI change. Readers simply see fewer rows.

### 6. Keeping scripts, load suite and e2e working (batch-brief requirement)

The entitlement is a claim in the dev identity provider's realm export (from SPEC-0097). It is
added in this ticket:

- A user-attribute protocol mapper `oms_accounts` (multivalued, added to the access token) sits in
  a client scope `oms-entitlements`. That scope is a default scope of every client in the realm.
- **`trader-1`** (UI user, e2e journey of SPEC-0110, any script that signs in as it):
  - its `oms_accounts` lists every account in SPEC-0102's seed. That covers the UI and e2e
    accounts, `ACC-SMOKE`, `ACC-PERF`, `load-account` and the others.
  - The e2e MARKET BUY → FILLED journey therefore sees its order and fill in the streaming blotters.
- **The ops user** (0098) and **every client-credentials / test client** get `oms_accounts = ["*"]`
  through a hardcoded-claim mapper on the client or an attribute on the service-account user. These
  are:
  - the venue client;
  - the smoke-script client(s);
  - the load-suite client from 0097/0098.

  So:
  - `query-service-smoke-test.ps1` (reads `/api/query/orders/{id}` on 8093) is unaffected;
  - `lgtm-smoke-test.ps1` is unaffected;
  - the load suite's `GET /api/query/orders/{id}` polling (`LoadSuiteRunnerTest`, SPEC-0101 500/5000
    orders) is unaffected;
  - mission-control's query calls are unaffected.
- The oms-streaming-service client-credentials client of 0097 is no longer used by the service. It
  is removed from the realm export together with its config.
- In oms-core tests, A2's default test principal gets `oms_accounts: ["*"]`. Only this ticket's
  tests mint restricted tokens (R1: `["A1"]`, R0: no claim).

## Contract Changes

**Avro — `oms-contracts/src/main/avro/Execution.avsc`**, appended after `execRefId`. Additive with
a null default (P-04): old readers ignore it, and new readers of old records get null. The generated
`org.example.common.model.msg.Execution` gains `getAccount()/setAccount()`.

```json
    {
      "name": "account",
      "type": ["null", "string"],
      "doc": "Account of the order this execution filled (FIX Account, 1), as of the fill; lets consumers filter fills by account without reading orders (SPEC-0105). Null on records written before SPEC-0105.",
      "default": null
    }
```

The compatibility baseline `src/test/resources/compat/Execution-baseline.json` stays as it is (it
is the previous schema). The tests read the new schema against it, both ways.

**OpenAPI — `oms-contracts/src/main/openapi/oms-query-api.yml`.** These are description and
response documentation only. No parameter, schema or `operationId` changes, so the generated
`SearchApi`, `OrdersApi` and `ExecutionsApi` signatures and the query models are unchanged.

- `info.description`: new paragraph "Entitlements (SPEC-0105)". Every order and execution read
  returns only rows whose order `account` is in the reader's `oms_accounts` token claim (`*` = all
  accounts). Rows of orders without an account are visible only to all-accounts readers. A reader
  without the claim sees nothing. An `account` filter is intersected with the entitlement.
- `/search`, `/executions`, `/executions/search`: a sentence each that results, and `totalElements`
  for the paged ones, contain only entitled rows.
- `/orders/{orderId}`, `/orders/{orderId}/tree`: the 404 description becomes "No order with this
  orderId that the reader is entitled to see". The tree description adds "nodes of accounts the
  reader is not entitled to are omitted".
- `/orders/{orderId}/events` and `/orders/{orderId}/commands`: add the response

  ```yaml
          '404':
            description: >-
              For a reader not entitled to all accounts: no order with this orderId that the reader
              is entitled to see (RFC 7807 problem detail, type urn:oms:error:not-found). Readers
              entitled to all accounts get an empty array for an unknown order, as before.
            content:
              application/problem+json:
                schema:
                  type: object
  ```

  and replace "whether the order exists is answered by searchOrders" with the same rule.

**RSocket (not an OpenAPI/Avro contract; documented in `capabilities/real-time-streaming.md`).**

- **BREAKING:** `orders.stream` and `executions.stream` require bearer authentication metadata
  (`message/x.rsocket.authentication.v0`) on the request.
- `health` stays open.
- **Consumers broken:** oms-ui `StreamingBlotter` (fixed here) and any ad-hoc script. No other
  product client exists.
- HTTP `GET /api/test/orders/stream` (dev profile only) is removed.

## Data & Persistence

None — no table, column or index changes and no changelog.

- `orders.account`, `order_execution_projection.account` and `order_events.order_snapshot` already
  hold what the filters need.
- `executions` reaches its account through the indexed `orders.order_id` (`idx_orders_order_id`).
- **Index decision** (the proposal asked the design to confirm it): no new index on
  `orders.account`.
  - The default and blotter sorts are `id DESC` with a LIMIT. The planner walks the primary key and
    filters by `account IN (…)`, which is cheap while entitled accounts hold a reasonable share of
    the rows.
  - A new index would also have to exist on the archive replica (SPEC-0052, logical replication,
    no DDL).
  - Recorded under Risks with the trigger for adding one.

## Events & Messaging

- **Kafka.**
  - `oms_executions` records carry the new optional `account` field. They are still staged through
    the outbox and published only by `OutboxRelay` (P-06).
  - There are no new topics or events. `order_events` is unchanged: reads change no state (P-05 n/a).
- **Producer paths for `account`.**
  - Payload rows and the bust/correct path in `OrderEventAppender`: from the order passed to
    `toExecutionMessage`.
  - EXECUTION pointer rows: from the order snapshot at `(orderId, aggregateVersion)`, memoised per
    batch in `OutboxPayloads.resolve`.
  - Legacy payload rows without an order payload publish `account = null`.
- **Streaming consumer.**
  - Unchanged idempotency: SPEC-0057/0092 version de-duplication. The entitlement predicate is a
    pure filter applied per subscriber on the live branch only.
  - Ordering assumptions are unchanged.
  - A record with `account = null` (pre-change or legacy) is delivered only to all-accounts
    subscribers.
- **Trace context.** It already propagates on the records, and the HTTP snapshot call keeps
  WebClient's observation, so the forwarded `Authorization` header is the only change on that hop.

## Domain, State & Orchestration

None for state: no state transitions, task-pipeline steps or command validation change. Reads only.

**Error responses (P-13).**

| Case | Answer |
|---|---|
| Unentitled single-order read (`/orders/{id}`, `/tree`) | 404 problem detail, `urn:oms:error:not-found`, from the existing `OrderNotFoundException` handler. Byte-for-byte the same shape as for an unknown id (only `detail` names the id) |
| Restricted reader on `/events` or `/commands` | Same 404 problem as above |
| Search or list endpoints | Never an error for entitlement: an empty page |
| No token, or invalid token | Remains SPEC-0097's 401 |

**RSocket.** Authentication failures are Spring Security's RSocket `ApplicationErrorException` /
`RejectedException`. These are protocol errors, not Problem+JSON, as for every RSocket error today.

## Alternatives & Decisions

- **D1 — Source of entitlements: a token claim `oms_accounts`, with the reserved value `*` for all
  accounts.**
  - The claim name is configurable in both modules. The proposal's approved assumption was "from
    the token, list-valued claim, reserved value or authority for all".
  - *Rejected: derive "all accounts" from the SPEC-0098 role `oms-ops`.*
    - It ties two independent dimensions together: what you may do, and whose data you may see.
    - It would give every ops-role holder the whole book implicitly.
    - Service principals that need all accounts but no ops rights (the load-suite client, smoke
      clients) would need `oms-ops`, which also opens actuator and admin.
  - With `*` the issuer configuration grants "all" explicitly per user or client, and the rule is
    one claim in one place.
  - *Rejected: an OMS-owned entitlement table.* It is explicitly out of scope. A later switch
    replaces only `AccountEntitlementResolver`.
- **D2 — Snapshot entitlement by forwarding the subscriber's token to oms-core.**
  - The streaming service no longer uses its own client-credentials token. The rule for snapshots is
    then enforced once, in oms-core's SQL, and the `SNAPSHOT_END` count is the entitled count.
  - *Rejected: keep the service token (all accounts) and filter the snapshot in the streaming
    service.*
    - Paging and the `matching` count would be wrong: a page of 500 could hold 3 entitled rows.
    - The service principal would read the whole book on every subscription.
  - *Rejected: the streaming service passes `account__in=` filters.* That trusts the streaming
    service to do it right and duplicates the rule.
  - Consequence: the streaming service validates the same issuer and audience as oms-core.
- **D3 — `AccountEntitlement` is duplicated (≈30 lines) in oms-streaming-service, not shared.**
  - Contracts-only `oms-contracts` must not hold security code. SPEC-0107's new library module is a
    Kafka error-policy library, and putting unrelated code there would blur it. A new shared module
    for one record is not worth a build change (P-17, P-18).
  - Drift is contained by identical case tables in `AccountEntitlementResolverTest` (oms-core) and
    `AccountEntitlementTest` (streaming).
- **D4 — Restricted readers get 404 on `/events` and `/commands` for unknown and unentitled orders
  alike; all-accounts readers keep today's `200 []`.**
  - AC-3 requires identical 404 answers. Making the existence check depend on restriction leaves
    ops, scripts and tests (all `*`) exactly as today. That includes command-log rows of commands
    refused for unknown order ids.
  - *Rejected: 404 for unknown orders for everyone.* It is a needless behaviour change for
    all-accounts readers, and it hides refused-command logs from ops.
- **D5 — `executions/search` filters with an `orderId IN (subquery on orders.account)`.**
  - *Rejected: add `account` to `executions` with a changelog and backfill.* That is a schema
    change, a backfill over a partition-sized table and replica DDL, for a filter the indexed join
    already answers.
- **D6 — Token on each RSocket request, not only at setup.**
  - A subscription always presents a current token. Expiry is enforced at every new subscription,
    and the connection survives token refresh.
  - *Rejected: setup-only.* The setup's authentication would hold for the life of the connection,
    long after the token expired.
- **D7 — Dev SSE endpoint deleted, not secured.** It is a diagnostic (`real-time-streaming.md`), and
  the proposal says to remove it.
- **New dependencies (P-17):**
  - oms-streaming-service:
    - the Spring Boot OAuth2 resource-server starter, the same one SPEC-0097 adds to oms-core;
    - `org.springframework.security:spring-security-rsocket`;
    - test: `org.springframework.security:spring-security-test`.

    All versions are managed by the Boot BOM. They are needed because the stream must validate JWTs
    (AC-8). No alternative exists short of hand-written JWT validation, which is rejected as unsafe.
  - The OAuth2 client dependency that SPEC-0097 added to the streaming service for client
    credentials is removed if nothing else uses it.
  - No new dependency in oms-core or oms-ui.
- **Config and build edits (plan tasks of this ticket):**
  - `oms-streaming-service/build.gradle`: the dependencies above.
  - `oms-streaming-service/src/main/resources/application.yml`:
    - `spring.security.oauth2.resourceserver.jwt.issuer-uri` / audience;
    - `streaming.security.entitlements.accounts-claim`;
    - remove 0097's client-credentials registration.
  - `oms-core/src/main/resources/application.yml`: `oms.security.entitlements.accounts-claim:
    oms_accounts`.
  - Root `docker-compose.yml`:
    - `oms-streaming-service` gets `OIDC_ISSUER_URI` / `OIDC_AUDIENCE` and loses the
      client-credentials env;
    - the realm export gets the mapper, the `oms-entitlements` scope and the user and client
      claims (§6).
  - No `specs/config.json`, `settings.gradle`, root aggregate task or CI workflow change: the
    modules and verify commands already cover oms-contracts, oms-core, oms-streaming-service and
    oms-ui.

- **Changed during implementation:**
  - *The resolver reads a `Jwt` principal, not a `JwtAuthenticationToken`.* The ambient test caller
    (`EveryRoleCaller`, behind `@WithEveryOmsRole`) must carry `*` but stay a non-JWT authentication,
    because `CommandLogIntegrationTest` asserts that such a caller records no principal. Any
    authenticated `Authentication` whose principal is a `Jwt` is read; anything else is `NONE`.
    Behaviour for real requests is unchanged: the resource server's token has a `Jwt` principal.
  - *Handlers read the token from `ReactiveSecurityContextHolder`, not `@AuthenticationPrincipal`.*
    The reactive `AuthenticationPrincipalArgumentResolver` for RSocket needs
    `spring-security-messaging`, a further dependency; the security context already holds the
    `Jwt`. `RSocketConfig` is unchanged.
  - *Realm: per-client hardcoded mappers and group attributes, no `oms-entitlements` client scope.*
    A new default scope would have to be listed on every client, replacing their default-scope
    lists in the hand-edited realm, and Keycloak 26's user profile drops unmanaged user attributes
    on import. So `oms-dev-tools`, `oms-venue-dev` and `oms-ops-dev` carry a hardcoded
    `oms_accounts = ["*"]`, and `oms-ui` has a user-attribute mapper with `aggregate.attrs` that
    reads group attributes: `oms-dev-accounts` (every seeded account, `trader-1`) and
    `oms-all-accounts` (`*`, `ops-1`). The `oms-streaming-service` client was removed.
  - *Env names are `OMS_AUTH_*`, as in oms-core,* not `OIDC_ISSUER_URI` / `OIDC_AUDIENCE`: the
    streaming service reuses compose's `auth-resource-server-env` anchor.
  - *0097's hand-written `ClientCredentialsTokenProvider` and `BearerTokenExchangeFilter` were
    deleted*, with their test: the snapshot calls set the subscriber's token on each request.
  - *`TestStreamControllerTest` is a `@SpringBootTest` on a random port* (Boot 4 has no WebFlux test
    slice module here), asserting `/api/test/orders/stream` is 404 and `/api/test/health` 200.
  - *Fixture accounts are unique per run* (`A1-<run>`, `A2-<run>`, registered as active reference
    data), so orders other integration tests leave in the shared database cannot match.
  - *Query API version 3.2.0 → 3.3.0*, for the new 404 responses on `/events` and `/commands`.
  - *`OrderEventQueryIntegrationTest`, `OrderTreeQueryIntegrationTest` and
    `QuerySearchVersionIntegrationTest` got `@WithEveryOmsRole`*: as standalone `@SpringBootTest`s
    they ran with no caller, which now reads nothing. Their assertions are unchanged.
  - *`auth-smoke-test.ps1` and `FILTERED_STREAMING.md`'s `rsc` examples send `--authBearer`*, and
    the script also checks that a subscription without a token is refused.

## Risks & Mitigations

- **Existing tests and scripts break under deny-by-default.**
  - Mitigation: the default test principal (A2) and all script, load and service clients carry
    `*`. The default-principal change is the first oms-core plan task, and the full oms-core
    `check` is run after it.
- **Filtered paging cost on large books** (no `account` index).
  - Mitigation: a restricted reader's search is `id DESC LIMIT n` with a filter.
    `QueryEntitlementIntegrationTest` asserts results, not plans. If SPEC-0101 or production shows
    slow restricted searches, add an `(account, id)` index in a new changelog on primary and
    replica. Recorded in the technical-debt register as a watch item.
  - The `IN` list size is bounded by the claim. The same Hibernate `IN` padding applies.
- **Extra outbox-relay reads for the execution account.**
  - Mitigation: per-batch memo of `(orderId, version)` snapshots, shared with the ORDER pointer of
    the same fill. So no extra read on the normal fill path; at most one indexed read per orphan
    EXECUTION pointer.
  - `PointerOutboxIntegrationTest` checks that pointer and payload paths publish the same
    `account`.
- **Issuer or audience mismatch between the UI token, the streaming service and oms-core.**
  - Mitigation: the streaming service uses the same env vars as oms-core (A1). The e2e journey
    (SPEC-0110) exercises the full path.
- **Live executions with a null account during deploy.**
  - Mitigation: deploy oms-contracts → oms-core → streaming service. Null-account fills are hidden
    from restricted readers (fail closed), and the consumer starts at `latest`.
- **Entitlement changes mid-stream are not applied.** This is accepted and listed as a non-goal; it
  is documented in `real-time-streaming.md`.
- **Leaking existence through timing or counts.** Search counts only entitled rows, and 404 bodies
  are identical. Timing differences are not addressed (out of scope).

## Test Strategy

Fixture used by the oms-core entitlement test:

- orders O1 (`A1`) and O2 (`A2`), each LIVE with one fill, created through the normal command path;
- tokens via the A2 helper:
  - R1 with `oms_accounts: ["A1"]`;
  - RA with `["*"]`;
  - R0 with no claim.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `QueryEntitlementIntegrationTest#restrictedReaderSearchSeesOnlyEntitledOrders` (new, oms-core, extends `AbstractFillFlowIntegrationTest`) | R1 `GET /api/query/search` with no filter: content = [O1], `page.totalElements` = 1 |
| AC-1 | unit | `AccountEntitlementResolverTest#claimCases` (new, oms-core) | Case table: list or string claim; `*` anywhere gives ALL; missing claim, empty list or non-JWT auth gives NONE; blanks trimmed; configurable claim name |
| AC-2 | integration | `QueryEntitlementIntegrationTest#accountFilterIsIntersectedWithEntitlement` | R1 `?account=A2` → 200, empty content, `totalElements` 0 |
| AC-3 | integration | `QueryEntitlementIntegrationTest#unentitledOrderReadsAnswerLikeUnknownOrder` | R1 on `/orders/{O2}`, `/tree`, `/events`, `/commands` → 404. The body has the same keys, `type` and `title` as R1 on a random unknown id. R1 on the same four for O1 → 200 with O1's data (events and commands non-empty) |
| AC-3 | integration | `QueryEntitlementIntegrationTest#allAccountsReaderKeepsEmptyArrayForUnknownOrder` | RA on `/orders/{unknown}/events` and `/commands` → 200 [] (D4: unchanged for all-accounts readers) |
| AC-4 | integration | `QueryEntitlementIntegrationTest#restrictedReaderSeesOnlyEntitledExecutions` | R1 `GET /executions` → only O1's fill; `GET /executions/search` → only O1's fill, `totalElements` 1 |
| AC-5 | integration | `QueryEntitlementIntegrationTest#allAccountsAndNoEntitlementReaders` | RA: search has O1 and O2, executions/search has both fills. R0: both pages empty with `totalElements` 0, and `/orders/{O1}` → 404 |
| AC-6 | integration | `QueryProfileIntegrationTest#entitlementsApplyOnQueryInstance` (existing class, new method) | Against the `query`-profile instance (`QueryInstance`) over HTTP with an R1 token: `/search` returns [O1] with `totalElements` 1, and `/orders/{O2}` → 404 |
| AC-7 | integration | `EntitledStreamIntegrationTest#subscriberReceivesOnlyEntitledSnapshotAndLiveEvents` (new, oms-streaming-service; Kafka Testcontainer as in `StreamErrorPolicyIntegrationTest`; `@MockitoBean OmsQueryClient`; test `ReactiveJwtDecoder` on a local RSA key; real `RSocketRequester` on the random port) | R1 and RA subscribe to both routes with snapshot. The mocked client returns O1 and its fill only for R1's token, and the test verifies that the token was forwarded. Avro order and fill records for A1 and A2 are then produced. After RA has received the A2 order and fill (proof they were consumed), R1 has received O1, its fill and the new A1 order and fill, and nothing for A2 |
| AC-7 | unit | `OmsQueryClientTest#snapshotRequestsCarryTheSubscribersToken` (existing class, new method) | Every page request of both snapshots carries `Authorization: Bearer <given token>` |
| AC-7 | unit | `KafkaEventStreamProviderTest#liveEventsFilteredByEntitlement` (existing class, new method) | A1 and A2 live orders and fills: a restricted subscriber gets A1 only, an ALL subscriber gets both, a null-account fill goes to ALL only, and SNAPSHOT_END is never dropped |
| AC-7 | unit | `AccountEntitlementTest#claimCases` (new, oms-streaming-service) | The same case table as `AccountEntitlementResolverTest` |
| AC-7 | unit (UI) | `RSocketStreamingService.test.ts` › "sends bearer auth metadata with each stream request" (existing file, new case) | The composite metadata of `requestStream` for both routes contains the routing entry and a bearer authentication entry with the token from the injected provider |
| AC-8 | integration | `RSocketAuthenticationIntegrationTest#streamsRejectMissingInvalidOrExpiredToken` (new, oms-streaming-service, `streaming.kafka.enabled=false`) | For `orders.stream` and `executions.stream`, a request with no token, a token signed by another key, and an expired token each ends with an error and emits no element (StepVerifier `expectError`). `health` without a token → "OK" |
| AC-9 | unit | `ExecutionMessageMapperTest#accountComesFromTheOrder` (existing oms-core class, new method) | `toExecutionMessage(exec, order(A1), v).getAccount()` = `A1`; `toExecutionMessageUnderRoot(…, "A1", v)` likewise |
| AC-9 | integration | `PointerOutboxIntegrationTest#executionRecordsCarryTheOrdersAccount` (existing class, new method) | A fill on an order of account `A1`, published through the pointer path, yields an `oms_executions` record with `account` = `A1`, equal to the payload-path record |
| AC-9 | unit | `ExecutionCompatibilityTest#accountIsOptional` (existing oms-contracts class, new method) plus the existing `#newSchemaReadsBaselineAndBack` | The field is a `["null","string"]` union with default null. A record written with the new schema decodes with the previous (baseline) schema, and the reverse |
| AC-10 | web (WebFlux slice) | `TestStreamControllerTest#ordersSseEndpointIsGone` (existing class, rewritten) | `@WebFluxTest(TestStreamController.class)` with profile `dev` and the permit-all security chain imported: `GET /api/test/orders/stream` → 404, `GET /api/test/health` → 200, so the controller is loaded |

The existing suites cover regressions: oms-core `check` (with the all-accounts default principal),
streaming `test`, oms-ui `npm test`. SPEC-0110's e2e journey is the end-to-end check of §6. It is
run by hand on the compose stack during verify; it is not cited for an AC.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | `Execution.avsc` and `oms-query-api.yml` edited only under `oms-contracts/src/main/` |
| P-02 | Specification before code, generated models only | comply | The Avro field and OpenAPI docs are the first plan tasks; `msg.Execution` is regenerated, not hand-written. The RSocket contract is documented in the KB, as today |
| P-03 | Never edit generated code | comply | No edits under `build/generated*`; contracts are regenerated with a clean build |
| P-04 | Contracts evolve compatibly | comply | Avro: optional `account` with default null, checked both ways against the baseline. OpenAPI: documentation and a 404 response only, no model change. RSocket auth is marked **BREAKING** in the proposal, with oms-ui as the consumer it breaks (fixed here) |
| P-05 | Every state change is recorded in the event log | n/a | Reads and message enrichment only; no order state changes |
| P-06 | Kafka only through the transactional outbox | comply | `account` is set in the outbox record mappers; publishing stays in `OutboxRelay`. The streaming service only consumes |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change (D5, index decision) |
| P-08 | Concurrency and idempotency are explicit | n/a | No writes. Streaming de-duplication (SPEC-0057/0092) is unchanged; the entitlement is a stateless filter |
| P-09 | Commands and queries stay separate | comply | Only query services and controllers change; the query API remains read-only. The command path is untouched |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transitions |
| P-11 | Layering and conventions | comply | Controllers resolve the entitlement and pass it to services, and services build Specifications, as the existing query flow does. Constructor injection, `org.example.<module>.security` packages |
| P-12 | Jackson 3 only | comply | No new data-binding code in oms-core. In the streaming service only `@JsonIgnore` from `com.fasterxml.jackson.annotation` is added, which the policy allows. Existing Jackson 2 usage there is untouched |
| P-13 | Errors and validation follow the framework specs | comply | Unentitled single reads reuse the `OrderNotFoundException` → RFC 7807 `urn:oms:error:not-found` handler; the 401 is SPEC-0097's. No swallowed exceptions; RSocket errors propagate |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a named test above (unit, integration, slice). Tests are written before each implementation task |
| P-15 | Observability | comply | Subscription log lines gain the principal and entitlement size. The resolver logs at DEBUG. No new flow, so no new metric: 404s and stream errors already show in `http.server.requests` and the logs. Trace propagation is unchanged |
| P-16 | Security | comply | This ticket implements "respect entitlements": deny by default, entitlement filtering in SQL, existence not disclosed, streams authenticated. No secrets: the issuer and audience come from env vars, and the realm export holds no real secrets |
| P-17 | Simplicity and dependencies | comply | No new table, index or module. New dependencies are only in the streaming service (resource server, `spring-security-rsocket`, `spring-security-test`) and are justified in D-list. Unused unentitled client methods are removed |
| P-18 | Modules build standalone | comply | The contracts change is verified against every consumer through `impacts`. The streaming service builds standalone with its own dependencies. No cross-module code sharing (D3) |
| P-19 | Documentation follows behaviour | comply | KB pages listed below are updated in this ticket |

## Knowledge Base Updates

- `framework/query-engine.md`: a new "Entitlements" section.
  - Where the reader's accounts come from (`oms_accounts`, `*`, deny by default).
  - Filtering in SQL: the `executions` subquery, and the intersection with the `account` filter.
  - 404 semantics: restricted readers versus all-accounts readers (D4).
- `capabilities/real-time-streaming.md`:
  - RSocket bearer metadata per request (BREAKING);
  - snapshot fetched with the subscriber's token;
  - live filtering by `account`;
  - null-account fills only to all-accounts subscribers;
  - no mid-stream entitlement change;
  - the dev SSE `/api/test/orders/stream` removed.
- `domain/model/execution.md` and `domain/interfaces/message-api.md`: `account` on the
  `oms_executions` record.
- `domain/interfaces/query-api.md`: entitlement filtering on every read, and 404 on
  `/events` / `/commands` for restricted readers.
- The security/authentication page created or extended by SPEC-0097: an entitlements section
  covering:
  - the claim, `*`, and who holds what in the dev realm (`trader-1`: seeded accounts; ops and
    service/test clients: `*`);
  - the streaming service now validating tokens and no longer using a client-credentials token.

  If 0097 created no such page, this goes in `infrastructure/local-docker-stack.md`'s
  identity-provider section.
- `architecture/technical-debt/technical-debt-register.md`: a watch item, "no `orders.account`
  index; add `(account, id)` if restricted searches get slow", and the S-4 finding marked closed.
