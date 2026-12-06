# Design — SPEC-0098: Separate client and venue commands by role

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

### Today

- `oms-core/src/main/java/org/example/oms/api/CommandController.java`
  - `POST /api/command/execute` (`ExecuteApi`, profile `!query`) binds and validates the `Command`
    body (`@Valid`).
  - It calls `CommandDispatcher.dispatch(command, CommandOrigin.rest(receivedTime))` and maps the
    `CommandDispatch` outcome to 200/201/400/404/409/501.
  - No caller identity is checked.
- `CommandDispatcher` (`service/command`) is the one routing point for REST, the Kafka listener
  (`config/CommandListener`) and the scheduled jobs (e.g. `service/endofday/OrderExpiryService`,
  principal `oms-core:expiry`). It writes the `command_log` row.
- `api/AdminController.java` (profile `!query`, tag Admin of `oms-query-api.yml`) serves
  `/api/query/admin/outbox/**` and `/api/query/admin/dead-letters/**`.
- `api/GlobalExceptionHandler.java` turns exceptions into RFC 7807 problems of type
  `urn:oms:error:*`. `CommandRefusedException` is the existing "status + type + detail" exception.
- Actuator (`application.yml`): `management.endpoints.web.exposure.include:
  health,info,prometheus,metrics,projections`, on the application port.
  - Health group `leadership` is shown with `show-details: always`.
  - The query profile adds the `replica` health component.
  - `projection/ProjectionsEndpoint.java` (`@Endpoint(id="projections")`, `@WriteOperation`,
    profile `!query`) is `POST /actuator/projections/{name}/rebuild`.
- Who calls the API today:
  - The exchange simulator answers over Kafka (`commands` topic → `CommandListener`), never REST.
  - REST senders of non-client commands:
    - `tools/api-templates/lifecycle.http` (accept, reject, fill, cancel, cancel-reject, expire,
      close);
    - the developer cockpit's API Explorer;
    - the load suite (`oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java`). It
      sends `OrderCreateCmd`, then **`OrderCloseCmd`** in its retention pass, and scrapes
      `/actuator/prometheus` for `PrometheusSnapshot`.
  - `lgtm-smoke-test.ps1`, `query-service-smoke-test.ps1` and `instrumentation-overhead.ps1` send
    only `OrderCreateCmd`.
    - The proposal says the LGTM smoke test sends `OrderAcceptCmd`, but it does not. It only searches
      Loki for the simulator-caused "Processed OrderAcceptCmd" line, so it needs `oms-client` only.
  - oms-ui sends only `OrderCreateCmd` (`services/OMSApiService.ts`, `orderTicket.ts`), plus the
    admin views' GETs.

### State assumed after the tickets before this one (implementation order 0107 → 0106 → 0108 → 0109 → 0111 → 0102 → 0103 → 0104 → 0097 → **0098**)

- **A1 — SPEC-0106.** oms-core has one command registry: one entry per command type. It is called
  `CommandRegistry` in this design, with entries `CommandRegistry.Entry`; use whatever names 0106
  chose.
  - Each entry holds the model class, the Avro class and mapping, the order-id reader, the
    processor/handler and the REST refusal problem type.
  - The registry can look up an entry by model class: `find(Class<? extends Command>)` →
    `Optional<Entry>`.
  - `QuoteCreateCmd` and `QuoteRequestCreateCmd` have no entry.
  - A completeness test exists (0106 AC-4).
  - SPEC-0108 has adapted the entries' handlers; this ticket does not touch handlers.
- **A2 — SPEC-0097.** oms-core is an OAuth2 resource server.
  - One `SecurityFilterChain` bean, assumed to be in `org.example.oms.config.SecurityConfig`. It
    applies to both the command instance and the query service, is stateless, has CSRF off, and
    returns `401` + `WWW-Authenticate: Bearer` from its entry point.
  - Today the chain requires authentication on `/api/command/**`, `/api/query/**` and
    `/api/v1/metamodel/**`, and permits `/actuator/**`, Swagger and the OpenAPI document.
  - The principal comes from a configurable claim (`preferred_username`, else `sub`) through a
    `JwtAuthenticationConverter`.
  - `CommandOrigin.rest(...)` carries that principal.
  - The development Keycloak in `docker-compose.yml` imports a committed realm export with user
    `trader-1` and a client-credentials client for oms-streaming-service.
  - Tests mint locally signed JWTs with a test helper, called `TestTokens` in this design, against a
    test `JwtDecoder`.
  - Scripts, `.http` templates and the load suite obtain a bearer token as 0097 defines.
- **A3 — SPEC-0102/0103/0104.** Accounts, symbols, limits and sessions: integration tests create
  orders through the shared `TestCommands` helpers with the seeded test account and venue those
  tickets provide. This ticket adds no account, limit or session data.
- **A4 — SPEC-0099 is not done yet.** It comes after this ticket. Its redrive operations will join
  the Admin rule (see Approach §4).

### Closest existing examples

- `CommandRefusedException` + `GlobalExceptionHandler#handleCommandRefused`: a typed refusal turned
  into a problem detail by the controller advice. The new 403 follows it.
- The SPEC-0106 registry entry, which already holds the per-type REST refusal problem type. The role
  is one more per-type fact on it.
- `CommandListenerTest` (Logback `ListAppender`) for asserting a log line.

### Knowledge-base pages read

`domain/interfaces/command-api.md`, `domain/interfaces/query-api.md`,
`framework/exception-handling.md`, `capabilities/actors/{trader,client-system,venue,operations-user}.md`,
`infrastructure/observability.md`, `infrastructure/local-docker-stack.md`, `ui/admin-ui.md`.

## Approach

Authorization happens in two places, each at the boundary and before anything is dispatched:

1. **Command authorization** in the controller, per command `type`, against the role set on the
   command's registry entry. It sits in the controller because the type is known only after the body
   is parsed.
2. **Path authorization** in the SPEC-0097 filter chain, for the Admin operations and the non-health
   actuator endpoints.

```mermaid
sequenceDiagram
    participant C as Caller
    participant F as SecurityFilterChain (0097 + this ticket)
    participant Ctl as CommandController
    participant Az as CommandAuthorizer
    participant D as CommandDispatcher
    C->>F: POST /api/command/execute (Bearer)
    F-->>C: 401 if no/invalid token (0097)
    F->>Ctl: authenticated, authorities = ROLE_<realm role>
    Note over Ctl: body bound + @Valid (400 if invalid)
    Ctl->>Az: authorize(command, authentication)
    Az-->>Ctl: throws CommandForbiddenException (WARN line)
    Ctl-->>C: 403 urn:oms:error:forbidden (GlobalExceptionHandler), nothing dispatched
    Az->>Ctl: ok
    Ctl->>D: dispatch(command, CommandOrigin.rest(principal, t))
```

### 1. Roles: `OmsRole` and reading them from the token

- **New** `org.example.oms.security.OmsRole`, an enum with the realm role names:
  `CLIENT("oms-client")`, `TRADER("oms-trader")`, `VENUE("oms-venue")`, `OPS("oms-ops")`.
  - `authority()` returns `"ROLE_" + roleName`, e.g. `ROLE_oms-ops`, so
    `hasRole("oms-ops")` works in the filter chain.
- **New** `org.example.oms.security.TokenRolesConverter implements Converter<Jwt, Collection<GrantedAuthority>>`.
  - It reads the claim at the dotted path in `oms.security.roles-claim`. The default is
    `realm_access.roles`: an object path, ending in a string list.
  - It maps every string `r` to `SimpleGrantedAuthority("ROLE_" + r)`.
  - A missing claim, a missing intermediate object or a non-list value gives no authorities. It
    never throws: such a token is authenticated with no role.
  - All roles are mapped, not only `oms-*`. Only the `oms-*` ones are ever required.
- **Changed** 0097's `JwtAuthenticationConverter` bean (in `SecurityConfig`) gets
  `setJwtGrantedAuthoritiesConverter(tokenRolesConverter)`. 0097's principal-claim setting is
  unchanged.
- **Config** `application.yml`:

  ```yaml
  oms:
    security:
      # Claim holding the caller's roles (SPEC-0098); dotted path into the JWT. Keycloak realm roles.
      roles-claim: ${OMS_SECURITY_ROLES_CLAIM:realm_access.roles}
  ```

  It is bound by a small `@ConfigurationProperties("oms.security")` record, `SecurityProperties`
  (`rolesClaim`). If 0097 already introduced such a record, add the field to it.

### 2. The role per command type, on the registry entry

- **Changed** `CommandRegistry.Entry` gets one more component: `Set<OmsRole> roles`, the roles that
  may send this type over REST. Every one of the 15 entries declares it explicitly, from this table
  (the approved proposal table):

  | Type | roles |
  |---|---|
  | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` | `{CLIENT}` |
  | `OrderPlaceCmd` | `{TRADER}` |
  | `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` | `{VENUE}` |
  | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`, `OrderCloseCmd` | `{OPS}` |

  - The entry builder that 0106 uses takes `roles` as a required argument, so a new entry cannot
    compile without a role decision.
  - An empty set is allowed and means "not sendable over REST".
- **Deny by default.** A type is denied when it has no registry entry (`QuoteCreateCmd`,
  `QuoteRequestCreateCmd`) or its entry's set is empty.

### 3. `CommandAuthorizer` and the 403

- **New** `org.example.oms.security.CommandAuthorizer` (`@Component`, constructor-injected
  `CommandRegistry`).
  - Signature: `void authorize(Command command, Authentication caller)`.
  - It computes `held` = the caller's authorities that are `ROLE_<OmsRole>` for some `OmsRole`, and
    `allowed` = `registry.find(command.getClass()).map(Entry::roles).orElse(Set.of())`.
  - If `held ∩ allowed` is empty:
    - it writes **one** WARN line through its own SLF4J logger:

      ```
      Command refused for missing role: principal={} type={} orderId={} roles={} required={}
      ```

      with the principal from `caller.getName()`, the type from `CommandLogWriter.typeOf(command)`,
      the order id from the registry entry's order-id reader (null when absent or unregistered),
      `held` as role names (all of the caller's role names, so a misconfigured token is
      diagnosable), and `allowed`;
    - while logging, it sets MDC `orderId` when present, the same key the command path uses (P-15);
    - it throws `CommandForbiddenException`.
  - Otherwise it returns. A caller with several roles is allowed the union of their sets.
- **New** `org.example.oms.api.CommandForbiddenException extends org.springframework.security.access.AccessDeniedException`.
  - It carries `commandType` and the detail text `"Command type <T> requires one of the roles
    [<allowed>]"`, or `"Command type <T> is not accepted over the command API"` when `allowed` is
    empty.
- **Changed** `CommandController.executeCommand`:
  - It reads the caller from `SecurityContextHolder.getContext().getAuthentication()`, because the
    generated `ExecuteApi` fixes the method's parameters.
  - Its first statement after `receivedTime` is `commandAuthorizer.authorize(command, auth)`.
  - Nothing else changes. The dispatcher is never called for a refused command, so there is no
    `command_log` row, no transaction, no event and no outbox message.
- **Changed** `GlobalExceptionHandler` gets one handler, for the Spring Security
  `AccessDeniedException`, which covers `CommandForbiddenException` and the filter-level denials
  below:

  ```java
  @ExceptionHandler(AccessDeniedException.class)
  public ProblemDetail handleForbidden(AccessDeniedException ex) {
      ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
      problem.setType(URI.create("urn:oms:error:forbidden"));
      problem.setTitle("Forbidden");
      problem.setProperty("timestamp", Instant.now());
      return problem;
  }
  ```

  - It logs nothing: the WARN line is written once, at the point of refusal (AC-8).
  - It must sit above the generic `Exception` handler. Spring picks the closest match, so the order
    in the file does not matter.
- **Order of answers on `/execute`**:
  1. 401 (no or invalid token, filter);
  2. 400 (body breaks the contract, `@Valid`);
  3. 403 (role);
  4. dispatch.

  An invalid body is therefore answered 400 even when the role is missing. Validation reveals
  nothing about orders, so this is acceptable and keeps the generated interface untouched.
- **Query service**: `CommandController` does not exist in profile `query`, so
  `POST :8093/api/command/execute` stays `404` for an authenticated caller
  (`query-service-smoke-test.ps1` check 3 is unchanged).

### 4. Admin operations and actuator: rules in the filter chain

**Changed** 0097's `SecurityConfig#securityFilterChain`. Its `authorizeHttpRequests` becomes, in
this order:

```java
http.authorizeHttpRequests(auth -> auth
        // Open, as today: health and its groups/components, info (SPEC-0098 AC-6)
        .requestMatchers(EndpointRequest.to(HealthEndpoint.class, InfoEndpoint.class)).permitAll()
        // Every other actuator endpoint: operators only (prometheus, metrics, projections, …)
        .requestMatchers(EndpointRequest.toAnyEndpoint()).hasRole(OmsRole.OPS.roleName())
        // Admin operations (tag Admin): operators only
        .requestMatchers(SecurityConfig.ADMIN_PATHS).hasRole(OmsRole.OPS.roleName())
        // ... 0097's rules (swagger/openapi permitAll; /api/** authenticated) unchanged below
);
http.exceptionHandling(e -> e.accessDeniedHandler(forbiddenAccessHandler));
```

- `ADMIN_PATHS = { "/api/query/admin/**" }`, a public constant in `SecurityConfig`, documented as
  "every operation tagged Admin".
  - **Requirement on SPEC-0099**: whichever placement it chooses for its redrive operations, it adds
    their path pattern to `ADMIN_PATHS`, or to the registry with `{OPS}` if it makes them commands.
    Its tests then assert 403 for a non-ops token (this ticket's AC-5 clause on redrive).
- `EndpointRequest.to(HealthEndpoint.class)` matches `/actuator/health` and every
  `/actuator/health/**` path, so `/actuator/health/leadership` and `/actuator/health/replica` stay
  open.
  - `show-details: when_authorized` on the main health endpoint is not changed. Without a token, the
    answer is exactly today's.
- `EndpointRequest.toAnyEndpoint()` also matches the `/actuator` discovery page. It now needs
  `oms-ops`; nothing uses it.
- **New** `org.example.oms.security.ForbiddenAccessHandler implements AccessDeniedHandler`.
  - It writes one WARN line:

    ```
    Request refused for missing role: principal={} method={} path={} roles={}
    ```

  - It then delegates to the `HandlerExceptionResolver` bean named `handlerExceptionResolver`, so
    `GlobalExceptionHandler#handleForbidden` writes the same `urn:oms:error:forbidden` problem as
    for commands. That is one place for the 403 body, Problem+JSON for both admin and actuator.
  - No token still gives 401 from 0097's entry point (`ExceptionTranslationFilter` treats an
    anonymous caller as unauthenticated).
- This chain is shared by both instances, so the query service gets the same actuator rule
  (prometheus and metrics need `oms-ops`). On the query service, the Admin paths answer 403 without
  `oms-ops`, and 404 with it, because `AdminController` is `!query`.

### 5. Development realm, scripts, load suite, UI and e2e (cross-ticket requirements)

**Realm export** (the file SPEC-0097 commits for the compose Keycloak). Add:

- realm roles `oms-client`, `oms-trader`, `oms-venue` and `oms-ops`;
- user `trader-1`: `oms-client` and `oms-trader`;
- user `ops-1`: `oms-ops`, with a dev password from the same env-var-with-dev-default mechanism 0097
  uses;
- confidential client-credentials client `oms-venue-dev`: service-account role `oms-venue`, secret
  from env var `OMS_VENUE_DEV_SECRET` with a dev default. It is for the API Explorer and
  `lifecycle.http`;
- 0097's oms-streaming-service client: no OMS role. It only reads queries, which stay open to any
  authenticated caller until SPEC-0105.
- 0097's script identity (whatever it is): `oms-client`. If the scripts use `trader-1`, nothing to
  add.

Callers:

| Caller | Needs | How it gets it |
|---|---|---|
| Exchange simulator | nothing | Kafka path, not role-checked (AC-7). No venue token needed |
| `lgtm-smoke-test.ps1`, `query-service-smoke-test.ps1`, `instrumentation-overhead.ps1` | `oms-client` (only `OrderCreateCmd`) | 0097's token, issued for an identity holding `oms-client`. Script change only if 0097's identity lacks it |
| `QueryProfileIntegrationTest#commandAndAdminEndpointsAre404` | 404 on admin paths of the query instance | admin calls use an `oms-ops` test token (with a client token they would now be 403) |
| Load suite (`LoadSuiteRunnerTest`, SPEC-0101: 500/5000 orders) | `oms-client` for create; `oms-ops` for `OrderCloseCmd` and the `/actuator/prometheus` scrape | the existing 0097 token for create; a new env var **`OMS_LOAD_OPS_TOKEN`** for close and scrape, falling back to the 0097 token when unset (a token holding both roles also works). Obtained the same way as 0097's token, as `ops-1` |
| `tools/api-templates/lifecycle.http` | venue and ops commands | a second variable `@venueToken` (client credentials of `oms-venue-dev`) on venue commands, and `@opsToken` (`ops-1`) on expire and close |
| oms-ui (`trader-1`) | `oms-client` | in the realm. The admin view needs `ops-1`; trader-1 gets 403 problems there, shown as errors (out of scope: role-aware UI) |
| SPEC-0110 browser e2e (MARKET BUY → FILLED) | `oms-client` for the order; the fill comes from the simulator over Kafka | unchanged: trader-1 holds `oms-client` |
| mission-control, Alloy | `/actuator/health` only / OTLP push | unchanged |

## Contract Changes

Additive documentation only. No schema, model or generated interface change (P-04): the generated
`ExecuteApi`, `AdminApi` and models are unchanged; only their Javadoc/annotations text may differ.

`oms-cmd-api.yml`: a 403 response on `/execute`, and the role in each command schema's
description.

```yaml
      responses:
        # ... 200, 201, 400, 404, 409 unchanged
        '403':
          description: >-
            The caller's roles do not allow this command type (SPEC-0098), as an RFC 7807 problem
            detail of type urn:oms:error:forbidden. Nothing was applied or logged. Roles per type:
            oms-client (OrderCreateCmd, OrderCancelRequestCmd, OrderReplaceRequestCmd), oms-trader
            (OrderPlaceCmd), oms-venue (OrderAcceptCmd, OrderRejectCmd, ExecutionCreateCmd,
            OrderCancelCmd, OrderCancelRejectCmd, OrderReplaceCmd), oms-ops (ExecutionBustCmd,
            ExecutionWhackCmd, ExecutionCorrectCmd, OrderExpireCmd, OrderCloseCmd). Any other type
            is refused for every role.
          content:
            application/problem+json:
              schema:
                type: object
```

Each of the 15 command schemas gets one sentence in its `description` (added where none exists),
for example:

```yaml
    OrderAcceptCmd:
      description: Sent by the venue. Over REST requires role oms-venue (SPEC-0098).
      allOf: ...
```

`oms-query-api.yml`: a reusable response, referenced by every operation tagged Admin (the five
today):

```yaml
components:
  responses:
    Forbidden:
      description: >-
        The caller lacks role oms-ops (SPEC-0098): an RFC 7807 problem detail of type
        urn:oms:error:forbidden.
      content:
        application/problem+json:
          schema:
            type: object
# on each Admin operation:
      responses:
        '403':
          $ref: '#/components/responses/Forbidden'
```

The `info.description` paragraph about `/admin/*` gets "Requires role `oms-ops`."

- **BREAKING** in behaviour, as the proposal marks: callers without the role. The broken consumers
  are listed in the proposal's Impact and handled in Approach §5.
- No Avro change.

## Data & Persistence

None. No table, column or changelog. A refused command writes no row anywhere: not to
`command_log`, `orders`, `order_events`, `executions` or `outbox`.

## Events & Messaging

None. The Kafka command path (`CommandListener` → `CommandDispatcher`) and the scheduler are not
touched and do no role check. No topic, message or outbox change.

## Domain, State & Orchestration

None for the state machine and pipelines: no transition, task or validation rule changes. The role
check is a boundary check before dispatch, like authentication.

Error responses (P-13):

| Situation | Status | Body |
|---|---|---|
| No or invalid token (any protected path, actuator non-health included) | 401 + `WWW-Authenticate: Bearer` | 0097's entry point |
| Command type not allowed for the caller's roles (unmapped or unregistered type included) | 403 | Problem+JSON `urn:oms:error:forbidden`, title "Forbidden", detail names the type and required roles |
| Admin path or non-health actuator endpoint without `oms-ops` | 403 | same problem type, detail "Access Denied" (Spring's message) |

- Behaviour change for an unregistered type (`QuoteCreateCmd`) over REST: it was `501` (0106
  AC-6). It is now `403` for every caller, because no role may send it.
  - `CommandDispatch.Unsupported` stays reachable from Kafka and the jobs.
  - The REST `501` branch in `CommandController` stays as a defensive answer.
  - The existing web-MVC test for 501 is changed to expect 403 (deny by default is the proposal's
    rule).

## Alternatives & Decisions

- **D1 — Where the role per command type lives: on the SPEC-0106 registry entry, as `Set<OmsRole>`.**
  - Rejected: a separate property map (`oms.security.command-roles.OrderAcceptCmd=oms-venue`), which
    the proposal's open question called "configuration". It would be a second per-type list beside
    the registry, which SPEC-0106 exists to prevent, and the batch brief makes the registry the
    single place for per-command metadata. A misspelled type key in properties would also be
    silently ignored.
  - With the registry, a typo cannot compile, completeness is tested, and changing a role is still
    a one-line change.
  - AC-4's "mapping removed from configuration" is read as "the role set removed from the type's
    registry entry". It is proven with a registry whose entry has an empty set.
- **D2 — Where commands are authorized: in the controller, through `CommandAuthorizer`, before
  dispatch.**
  - Rejected: a filter or `HandlerInterceptor`. It would have to parse the body twice, before the
    message converters.
  - Rejected: `@PreAuthorize` on the controller method. It cannot see the polymorphic type without
    SpEL into the argument, and spreads the table into annotations.
  - Rejected: inside `CommandDispatcher`. It would also see Kafka and scheduler commands (AC-7
    forbids a check there), and would run inside the command transaction and command-log flow (AC-1
    forbids a row).
- **D3 — Admin and actuator: path rules in the 0097 filter chain, with `EndpointRequest` matchers.**
  - Rejected: a separate management port. It would change every port mapping, healthcheck and
    script, and still need authorization.
  - Rejected: removing `prometheus` and `metrics` from the exposure. The load suite needs the scrape,
    and AC-6 wants them reachable with `oms-ops`.
- **D4 — One 403 body for all three surfaces**: `AccessDeniedException` → `GlobalExceptionHandler`.
  The filter-level handler delegates through `HandlerExceptionResolver`.
  - Rejected: writing JSON by hand in the `AccessDeniedHandler`. That would be a second problem
    writer and a second JSON mapper.
- **D5 — Roles as `ROLE_<realm role>` authorities, from a configurable dotted claim path (default
  `realm_access.roles`).**
  - Rejected: Keycloak client roles (`resource_access.<client>.roles`). They are per client, so the
    same human would need roles on each client.
- **D6 — No metric for refusals in this ticket.** The proposal decided that a metric for alerting
  belongs to SPEC-0100. The WARN line carries principal, type and order id, and Loki can count it.
- **Dependencies/build (P-17).** None new. `spring-boot-starter-oauth2-resource-server` and
  `spring-security-test` arrive with SPEC-0097. `EndpointRequest` is in `spring-boot-security` /
  actuator autoconfigure, already on the classpath with the actuator and security starters. No
  build file change, and no change to `specs/config.json`.

- **Changed during implementation (all local; no AC, contract or policy ruling changes):**
  - *Path matchers instead of `EndpointRequest`* (§4). The open actuator paths are
    `/actuator/health`, `/actuator/health/**` and `/actuator/info`; `/actuator` and `/actuator/**`
    need `oms-ops`. `EndpointRequest` needs the actuator's endpoint beans, which the minimal
    `SecurityConfigWebTest` context does not have, and the management base path is the default.
    Same behaviour, proven by `OperatorAccessIntegrationTest` on both instances.
  - *No `SecurityProperties` record* (§1). `TokenRolesConverter` reads
    `oms.security.roles-claim` with `@Value`, like 0097's `OmsJwtAuthenticationConverter` reads its
    principal claim. One property does not need a record.
  - *Ambient caller in the integration tests* (T-8). The base class puts a
    `TestingAuthenticationToken` holding the four roles in `TestSecurityContextHolder` before each
    test, so the principal stays as before (it is not a token authentication). The fill-flow
    MockMvc adds a filter that gives requests on worker threads the same caller, because concurrency
    tests (`TwoInstanceIntegrationTest`, the tree concurrency tests) post fills from pool threads.
  - *More callers than §5 listed*, found by searching for `/actuator/prometheus` and venue commands:
    `oms-core/scripts/auth-smoke-test.ps1` (0097's script scrapes `/actuator/prometheus`; it now uses
    a new `Get-OmsOpsAuthHeader` in `OmsAuth.psm1`) and `oms-core/rest.http` (venue commands now use
    a `venueToken`). The developer cockpit's `scrape` tiles (`cockpit.yaml`) read oms-core's
    `/actuator/prometheus` without a token and cannot send one; they are a follow-up, not changed
    here.

## Risks & Mitigations

- **A test, script or tool silently loses access**, e.g. the load suite's close pass or the admin
  view. Mitigations:
  - Approach §5 lists every REST caller found by searching the repo for `api/command/execute`,
    `actuator/prometheus` and `/admin/`;
  - the plan updates each;
  - `QueryProfileIntegrationTest` and `CommandControllerWebMvcTest` are updated for tokens and
    roles.
- **0097's actual names differ** (SecurityConfig, the token helper, the realm export path,
  `CommandOrigin.rest` signature). The design depends only on concepts: one filter chain, a
  `JwtAuthenticationConverter`, a test token minter, a realm file. The plan uses the real names.
- **A role claim missing from Keycloak's access token.** By default Keycloak puts `realm_access`
  in the access token. The converter tolerates its absence, so the token gets no role and every
  command is 403, which is visible in the WARN line's `roles=[]`.
- **Ordering in the filter chain.** If 0097's `/api/**` `authenticated()` rule came before the
  admin rule, admin would be open to every authenticated caller. The admin and actuator matchers are
  placed first, and AC-5/AC-6 tests prove it.
- **Leaking order existence through 403 vs 404.** The role check runs before any order lookup, so
  a 403 says nothing about whether the order exists.
- **SPEC-0099 forgetting its paths.** It is a stated requirement here (Approach §4). SPEC-0099's
  verify must cover the 403. A path under `/api/query/admin/**` is covered automatically.

## Test Strategy

Unit and web-MVC tests run in `test`. Integration tests extend `AbstractKafkaPostgresIntegrationTest`
(tagged `integration`) and use SPEC-0097's test token minter (`TestTokens`, assumption A2) with a
`realm_access.roles` claim.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `CommandAuthorizationIntegrationTest#clientTokenIsForbiddenEveryVenueAndOpsCommand` (new) | Order created with an `oms-client` token. Each of the 11 venue/ops types (parameterised), sent with that token for the order: `403`, `type = urn:oms:error:forbidden`. Order state and `txNr` unchanged; row counts of `order_events`, `command_log`, `executions` and `outbox` for that order unchanged |
| AC-2 | integration | `CommandAuthorizationIntegrationTest#clientTokenCreatesCancelsAndReplaces` (new) | With an `oms-client` token: `OrderCreateCmd` 201, `OrderCancelRequestCmd` 200, `OrderReplaceRequestCmd` 200, with the same `CommandResult` shape (`status OK`, `id`, `eventVersion`) as before |
| AC-3 | integration | `CommandAuthorizationIntegrationTest#venueTokenAcceptsAndFillsButCannotCreate` (new) | Order created with a client token. A venue-only token sends `OrderAcceptCmd` (200) and a full `ExecutionCreateCmd` (201); order state `FILLED`. Venue token `OrderCreateCmd` gives 403, and the `orders` count is unchanged |
| AC-4 | unit | `CommandAuthorizerTest#eachRoleIsAllowedExactlyItsTable` (new, parameterised 15 types × 4 roles) | Authorized iff the approved table lists the type for the role; otherwise `CommandForbiddenException`. Uses the real `CommandRegistry` entries |
| AC-4 | unit | `CommandAuthorizerTest#tokenWithoutOmsRoleIsForbiddenEverything`, `#unionOfRoles`, `#typeWithEmptyRoleSetIsForbiddenForEveryRole`, `#unregisteredTypeIsForbidden` (new) | No-role caller → 403 for all 15. A client+venue caller gets the union. A registry copy with `OrderAcceptCmd`'s set emptied → denied for all 4 roles. `QuoteCreateCmd` → denied |
| AC-4 | web-mvc | `CommandControllerWebMvcTest#forbiddenCommandIs403ProblemAndNeverDispatched` (new); existing cases get `jwt()` with the needed role authority | 403 Problem+JSON `urn:oms:error:forbidden`; `verify(commandDispatcher, never()).dispatch(...)`. The former 501 case now expects 403 |
| AC-4 | unit | `TokenRolesConverterTest#readsRealmRoles`, `#configurableClaimPath`, `#missingOrMalformedClaimGivesNoRoles` (new) | Token roles become `ROLE_<role>` authorities; the claim path is configurable; a missing or malformed claim gives an empty set without an exception (covers "valid signature but no OMS role") |
| AC-5 | integration | `OperatorAccessIntegrationTest#adminOperationsNeedOps` (new) | `GET /api/query/admin/outbox/summary` and `/api/query/admin/dead-letters` with client and venue tokens: 403 `urn:oms:error:forbidden`; with ops: 200 |
| AC-6 | integration | `OperatorAccessIntegrationTest#healthAndInfoStayOpen`, `#metricsPrometheusAndRebuildNeedOps` (new) | Command instance: `/actuator/health`, `/actuator/health/leadership`, `/actuator/info` 200 without a token. `/actuator/prometheus`, `/actuator/metrics`, `POST /actuator/projections/{name}/rebuild`: 401 without a token, 403 with client, 200 with ops |
| AC-6 | integration | `OperatorAccessIntegrationTest#queryServiceActuatorRules` (new, starts `QueryInstance`) | Query instance: `/actuator/health`, `/actuator/health/replica`, `/actuator/info` open; `/actuator/prometheus` and `/actuator/metrics` 401 / 403 (client) / 200 (ops) |
| AC-7 | integration | `CommandAuthorizationIntegrationTest#kafkaAndSchedulerCommandsAreNotRoleChecked` (new); existing `EventMetadataIntegrationTest#kafkaCommandCarriesHeaderMetadata` and `#restAndSchedulerCommandsCarryTheirOrigin` unchanged | `OrderAcceptCmd` and `ExecutionCreateCmd` on the commands topic with `producer = sim-1`: applied, events `source KAFKA`, `principal sim-1`. `OrderExpiryService.expireDue` expires a GTD order: `source SCHEDULER`, `principal oms-core:expiry` |
| AC-8 | unit | `CommandAuthorizerTest#refusalWritesExactlyOneWarnLine` (new, Logback `ListAppender`) | One WARN event containing principal, type and order id (`ExecutionCreateCmd`: from `execution.orderId`). No order id for `OrderCreateCmd` |
| AC-8 | integration | `CommandAuthorizationIntegrationTest#refusalWritesNoCommandLogRow` (new) | Refused `OrderAcceptCmd` with a client token: `command_log` count for the order unchanged |

Updated, not new:

- `QueryProfileIntegrationTest#commandAndAdminEndpointsAre404`: admin calls use an ops token.
- `LoadSuiteRunnerTest` (`OMS_LOAD_SUITE` only): takes `OMS_LOAD_OPS_TOKEN` for close and scrape.
- 0106's registry completeness test: also asserts that each entry declares its roles explicitly,
  and that the 15 sets equal the approved table.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The 403 responses and role notes go into `oms-contracts/src/main/openapi/oms-cmd-api.yml` and `oms-query-api.yml` only |
| P-02 | Specification before code, generated models only | comply | The contract documentation is the first plan task; no hand-written model. `CommandForbiddenException` and `OmsRole` are not API models |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched; `ExecuteApi`/`AdminApi` signatures stay as generated |
| P-04 | Contracts evolve compatibly | comply | Additive responses and descriptions only; no Avro change. The behaviour break is marked BREAKING in the proposal with its consumers |
| P-05 | Every state change is recorded in the event log | n/a | No state change is added. A refused command changes nothing; allowed commands take the unchanged path |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka publishing is added or changed |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No order updates or consumers are added. The role check is stateless and before dispatch, so idempotency and `txNr` are untouched |
| P-09 | Commands and queries stay separate | comply | The command check is on the command API only; Admin reads stay read-only; no query path mutates |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transitions; authorization is a boundary check before the pipeline |
| P-11 | Layering and conventions | comply | Thin controller calls `CommandAuthorizer` (a component in `org.example.oms.security`). Constructor injection; the role lives on the existing registry entry, not a new list; the 403 follows the `CommandRefusedException`/`GlobalExceptionHandler` pattern |
| P-12 | Jackson 3 only | comply | No new JSON code; the 403 body is a `ProblemDetail` written by Spring MVC's Jackson 3 converter |
| P-13 | Errors and validation follow the framework specs | comply | Problem+JSON `urn:oms:error:forbidden` from `GlobalExceptionHandler` for commands, admin and actuator; 401 stays 0097's; `exception-handling.md` gains the type |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test in the table above, written before the implementation in the plan's order |
| P-15 | Observability | comply | One structured WARN line per refusal with principal, type and orderId (MDC `orderId`); the path refusal logs principal, method, path and roles. No new processing flow, so no new metric; the alerting metric is deferred to SPEC-0100 as the proposal decided |
| P-16 | Security | comply | This ticket is the authorization half of P-16. Deny by default; Kafka-path residual risk is recorded in the debt register. Dev realm secrets come from env vars with dev defaults, none in code |
| P-17 | Simplicity and dependencies | comply | No new dependency or build change (D-section). One enum, one converter, one authorizer, one handler, one exception |
| P-18 | Modules build standalone | comply | oms-contracts change is documentation only. `spec verify` runs oms-core and the contracts consumers (streaming, simulator, price service), whose generated models are unchanged |
| P-19 | Documentation follows behaviour | comply | The KB pages below are updated in this ticket |

## Knowledge Base Updates

- `domain/interfaces/command-api.md`: roles table per command type, deny by default, the `403`
  `urn:oms:error:forbidden`, the 401 → 400 → 403 order, and the note that Kafka and scheduler
  commands are not role-checked.
- `domain/interfaces/query-api.md`: Admin operations need `oms-ops` (403 otherwise); other reads
  open to any authenticated caller until SPEC-0105.
- `ui/admin-ui.md` and `capabilities/admin-ui.md`: the admin view needs a user with `oms-ops`
  (dev: `ops-1`); trader-1 sees a 403 problem there.
- `capabilities/actors/trader.md`, `client-system.md`, `venue.md`, `operations-user.md`: the role
  each holds (`oms-client` + `oms-trader`, `oms-client`, `oms-venue` over REST, though the
  simulator uses Kafka, and `oms-ops`).
- `framework/exception-handling.md`: the `urn:oms:error:forbidden` problem type.
- `infrastructure/observability.md`: `/actuator/prometheus` and `/actuator/metrics` need `oms-ops`;
  health and info open; the load suite's `OMS_LOAD_OPS_TOKEN`.
- `infrastructure/local-docker-stack.md`: realm roles, users `trader-1` and `ops-1`, client
  `oms-venue-dev`, and the actuator access rules.
- `architecture/technical-debt/technical-debt-register.md`: new row. The Kafka commands topic is
  unauthenticated, so any producer can send venue or ops commands. Closing it needs Kafka SASL/ACLs
  (S-3 residual).
- `oms-core/README.md`: roles, the actuator rule, and how to get a venue or ops token in dev.
