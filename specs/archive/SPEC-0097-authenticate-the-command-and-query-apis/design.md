# Design — SPEC-0097: Authenticate the command and query APIs

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Today.** oms-core has no Spring Security on its classpath (`oms-core/build.gradle`). Every HTTP
endpoint is open:

- `CommandController` (`/api/command/execute`, `@Profile("!query")`);
- `QueryController`, `OrderQueryController`, `ExecutionViewController` (`/api/query/**`, both
  instances);
- `AdminController` (`/api/query/admin/**`, `@Profile("!query")`);
- `MetamodelController` (`/api/v1/metamodel/**`, not in any contract);
- actuator (`health,info,prometheus,metrics,projections`), springdoc (`/v3/api-docs/**`,
  `/swagger-ui/**`, root path `/` because of `springdoc.swagger-ui.use-root-path: true`).

CORS comes from `WebConfig` (`cors.allowed-origins`, all headers allowed).

**The principal path.** `CommandController.executeCommand` calls
`commandDispatcher.dispatch(command, CommandOrigin.rest(receivedTime))`. `CommandOrigin.rest`
hard-codes `principal = null`. `CommandDispatcher.dispatch` binds the origin in `CommandContext`.
From there it is read by:

- `CommandLogWriter.entry` → `command_log.principal`;
- `OrderEventAppender` (line ~155) → `order_events.principal` and `source`.

Kafka (`CommandListener` → `CommandOrigin.kafka(producer, …)`) and the scheduler
(`OrderExpiryService`, `EndOfDayService` → `CommandOrigin.scheduler(job, …)`) already fill it
(SPEC-0049). So the only missing piece is a REST principal at the controller. The persistence,
events and query views need no change.

**Callers without a token today:**

- oms-ui: `ApiClient` adds `Authorization: Bearer` from `AuthTokenService`, which is filled from the
  paste-a-token `AuthorizeModal`. `/api/config` (`oms-ui/src/.../ConfigController`) gives the SPA its
  runtime config.
- oms-streaming-service: `OmsQueryClient`, a `WebClient` on `streaming.oms.base-url`, calls
  `/api/query/search` and `/api/query/executions/search`.
- Scripts and templates:
  - `oms-core/scripts/lgtm-smoke-test.ps1`, `query-service-smoke-test.ps1` and
    `instrumentation-overhead.ps1`;
  - `oms-core/scripts/order-generator.ipynb`;
  - `tools/api-templates/{orders,lifecycle}.http`.
- The load suite: `oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest` (java.net.http).

**Tests.** Most oms-core integration tests build MockMvc with
`MockMvcBuilders.webAppContextSetup(ctx).build()`. That runs without the security filter chain (no
`springSecurity()` configurer), so they are unaffected by a filter-based resource server.
`CommandControllerWebMvcTest` and `AdminControllerWebMvcTest` use `standaloneSetup`. Same story.

**Closest examples.**

- `WebConfig` / `QueryProfileGuard` for configuration and fail-at-startup guards.
- `GlobalExceptionHandler` / `CommandRefusedException` for RFC 7807 problems.
- `MockOtlpReceiver` (a JDK `HttpServer` in tests) for a local stand-in for an external HTTP
  service. The test JWT issuer follows it.

**Knowledge base read:**

- `domain/model/order-event.md` and `domain/model/command-log.md` (principal "null on REST until
  authentication");
- `domain/interfaces/command-api.md` and `query-api.md`;
- `infrastructure/local-docker-stack.md`;
- `framework/exception-handling.md`;
- `capabilities/non-functional-requirements/NFR-003-auditability.md`.

**Assumed state of earlier tickets** (implementation order
0107 → 0106 → 0108 → 0109 → 0111 → 0102 → 0103 → 0104 → **0097** → 0098 …):

- **A1 (SPEC-0106).** `CommandController` asks the command registry for a refusal's problem type, but
  still calls `CommandDispatcher.dispatch(Command, CommandOrigin)`. This design changes only how the
  `CommandOrigin` is built, so it does not depend on the registry's shape.
- **A2 (SPEC-0108).** Processors return one shared result type. Irrelevant here; `CommandDispatch`
  and the controller's mapping of it are unchanged by this ticket.
- **A3 (SPEC-0109).** ArchUnit layering rules exist for P-11. The new classes live in
  `org.example.oms.config` (security wiring) and `org.example.oms.api` (`RestPrincipal`), which
  are the layers such classes already sit in, so they fit any api → service → repository rule.
- **A4 (SPEC-0102, SPEC-0103, SPEC-0104).**
  - Order creation needs a seeded symbol and account (0102), a limits row (0103), and an open
    session or the 24h test venue (0104).
  - New tests here create orders through the existing test helpers (`TestCommands`), which those
    tickets keep valid.
  - Scripts keep the symbols and accounts they use today, which 0102 and 0103 seed.
- **A5 (SPEC-0110).** oms-ui runs on Vite/Vitest (`npm test` is a single run). A Playwright journey
  (MARKET BUY → FILLED) exists under `oms-ui/frontend/e2e/`, run by `npm run e2e`. This ticket
  extends that journey with sign-in, as the SPEC-0110 proposal asks.
- **A6 (SPEC-0111).** Not touched: no snapshot change.

## Approach

### 1. oms-core becomes an OAuth2 resource server (both instances)

**New dependency:** `org.springframework.boot:spring-boot-starter-oauth2-resource-server` (pulls in
spring-security-web/config and spring-security-oauth2-jose, i.e. Nimbus). For tests,
`org.springframework.security:spring-security-test`.

**Configuration** (`application.yml`, Boot's standard keys, overridable by environment):

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          # The token's "iss" must equal this. Not used for discovery: keys come from jwk-set-uri.
          issuer-uri: ${OMS_AUTH_ISSUER_URI:http://localhost:8180/realms/oms}
          # Where the signing keys are fetched (lazily, then cached). In compose this is the
          # in-network host; the issuer stays the browser-facing one.
          jwk-set-uri: ${OMS_AUTH_JWK_SET_URI:http://localhost:8180/realms/oms/protocol/openid-connect/certs}
          audiences: ${OMS_AUTH_AUDIENCE:oms-core}
          # The claim that names the caller; falls back to "sub" when absent (OmsJwtAuthenticationConverter).
          principal-claim-name: ${OMS_AUTH_PRINCIPAL_CLAIM:preferred_username}
```

There is no on/off switch (proposal decision). Defaults point at the compose identity provider, so
a host-native `bootRun` works against `docker compose up -d keycloak`. An instance without an
identity provider answers `401` to every API call. It fails closed.

**New classes in `org.example.oms.config`:**

- **`SecurityConfig`** (`@Configuration @EnableWebSecurity`). One `SecurityFilterChain`, the same
  for both profiles:
  - `csrf` disabled, `sessionManagement` STATELESS, `cors(withDefaults())` (reuses `WebConfig`'s
    MVC CORS mapping, so a browser preflight `OPTIONS` passes without a token).
  - `authorizeHttpRequests`:
    - `permitAll` for `/actuator/**`, `/v3/api-docs/**`, `/swagger-ui/**`, `/swagger-ui.html`,
      `/` and `/error`;
    - `authenticated()` for `/api/**`;
    - `anyRequest().authenticated()` (deny anonymous by default).
  - `oauth2ResourceServer(o -> o.jwt(j -> j.decoder(jwtDecoder).jwtAuthenticationConverter(converter)).authenticationEntryPoint(entryPoint))`.
    The `BearerTokenAuthenticationFilter`'s failure handler is an
    `AuthenticationEntryPointFailureHandler` with `setRethrowAuthenticationServiceException(false)`.
    So an `AuthenticationServiceException` (the JWKS cannot be fetched) becomes `401`, not `500`
    (AC-9b).
  - Bean **`JwtDecoder jwtDecoder(OAuth2ResourceServerProperties)`**:
    - `NimbusJwtDecoder.withJwkSetUri(jwkSetUri).cache(new ConcurrentMapCache("oms-jwks")).build()`;
    - with `setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuerUri), new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience))))`.
    - The default validators check `exp`/`nbf` with Spring's 60 s clock skew.
    - The Spring `Cache` keeps the fetched JWK set without expiry. It is fetched again only when a
      token names a `kid` that the cached set lacks (key rotation). That is AC-9a's "no call to the
      identity provider per request".
    - It is declared explicitly, rather than left to Boot's auto-configuration, so that the
      issuer, audience and cache behaviour are visible and tested in one place.
- **`OmsJwtAuthenticationConverter`** (`Converter<Jwt, AbstractAuthenticationToken>`):
  - name = the configured principal claim if non-blank, else `sub`, else the token is refused
    (`InvalidBearerTokenException` → `401`);
  - authorities empty. SPEC-0098 adds role mapping here.
- **`ProblemAuthenticationEntryPoint`** (`AuthenticationEntryPoint`):
  - Delegates to Spring's `BearerTokenAuthenticationEntryPoint`. It sets `401` and
    `WWW-Authenticate: Bearer` (with `error="invalid_token"` when a token was sent).
  - Then writes an RFC 7807 body (`application/problem+json`): type `urn:oms:error:unauthorized`,
    title `Unauthorized`, detail "A valid bearer token is required" (or "The bearer token is not
    valid" / "The token's signing keys could not be fetched"). The token is never echoed.
  - Counts `oms.api.authentication.failures{reason=missing|invalid|unavailable}`.
  - Logs WARN for `unavailable` (the identity provider is down: an operator must know) and DEBUG
    for `missing`/`invalid`. Request path and reason are logged; the token never is.
- **`SecurityPropertiesGuard`** (`InitializingBean`, like `QueryProfileGuard`): refuses start-up when
  `issuer-uri`, `jwk-set-uri` or `audiences` is blank, naming the property. This prevents a
  misconfiguration from producing an unusable instance.
- **`OpenApiSecurityConfig`**: `@SecurityScheme(name = "bearerAuth", type = HTTP, scheme = "bearer", bearerFormat = "JWT")`
  plus a global `@SecurityRequirement` through an `OpenApiCustomizer`. Swagger UI then shows the
  "Authorize" button and sends the token. springdoc builds its document from the controllers, not
  from the YAML in oms-contracts, so this is needed besides the contract change.

### 2. The REST principal

- **New `org.example.oms.api.RestPrincipal`**, a final class with a static
  `String current()`. It returns `SecurityContextHolder.getContext().getAuthentication().getName()`
  when the authentication is a `JwtAuthenticationToken`, else `null`.
- `CommandOrigin.rest(Instant)` becomes `CommandOrigin.rest(String principal, Instant receivedAt)`.
  Its Javadoc reads: "REST: the authenticated caller (SPEC-0097)".
- `CommandController.executeCommand` calls
  `dispatch(command, CommandOrigin.rest(RestPrincipal.current(), receivedTime))`. Nothing else in
  the dispatch, the command log, the appender or the query views changes.
- **Why the principal can never be spoofed (AC-4).** Only the verified `Authentication` is read. The
  `Command` body has no principal property; an unknown body property is ignored by Jackson, as
  Boot configures it. No request header is read for the principal. `CommandOrigin` is built only
  in the controller, not from request data.
- **Without an authentication `RestPrincipal.current()` returns `null`.** That is reachable only
  when the filter chain is bypassed: tests whose MockMvc has no `springSecurity()`. In a running
  instance, `/api/**` cannot reach the controller unauthenticated, which AC-1/AC-5 prove through
  the real chain. See decision D4.

### 3. Contracts (oms-contracts)

Both files get the `bearerAuth` scheme and a global `security` requirement. The `principal`
descriptions change. Details are under Contract Changes.

### 4. Development identity provider (root `docker-compose.yml`)

**New service `keycloak`:**

```yaml
  # Development identity provider (SPEC-0097, ADR-nnn): issues the tokens oms-core accepts. Realm
  # "oms" is imported from oms-core/keycloak/oms-realm.json at start; secrets are dev defaults
  # overridable from a root .env, like GF_SECURITY_ADMIN_PASSWORD.
  keycloak:
    image: quay.io/keycloak/keycloak:26.4
    container_name: oms-keycloak
    command: ["start-dev", "--import-realm", "--http-port=8180", "--health-enabled=true"]
    environment:
      KC_BOOTSTRAP_ADMIN_USERNAME: admin
      KC_BOOTSTRAP_ADMIN_PASSWORD: ${KEYCLOAK_ADMIN_PASSWORD:-admin}
      # One issuer for browser and containers: tokens say iss=http://localhost:8180/realms/oms
      # whichever host fetched them; containers still reach it as keycloak:8180.
      KC_HOSTNAME: http://localhost:8180
      KC_HOSTNAME_BACKCHANNEL_DYNAMIC: "true"
      OMS_DEV_USER_PASSWORD: ${OMS_DEV_USER_PASSWORD:-trader-1}
      OMS_STREAMING_CLIENT_SECRET: ${OMS_STREAMING_CLIENT_SECRET:-dev-streaming-secret}
      OMS_DEV_TOOLS_CLIENT_SECRET: ${OMS_DEV_TOOLS_CLIENT_SECRET:-dev-tools-secret}
    volumes:
      - ./oms-core/keycloak:/opt/keycloak/data/import:ro
    ports:
      - "8180:8180"
    networks:
      - app-net
    healthcheck:
      test: ["CMD-SHELL", "exec 3<>/dev/tcp/127.0.0.1/9000 && echo -e 'GET /health/ready HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && grep -q '200 OK' <&3"]
      interval: 10s
      timeout: 5s
      retries: 20
      start_period: 30s
```

**Wiring into the other services:**

- `oms-core` and `oms-query` get `OMS_AUTH_ISSUER_URI: http://localhost:8180/realms/oms` and
  `OMS_AUTH_JWK_SET_URI: http://keycloak:8180/realms/oms/protocol/openid-connect/certs`, and
  `depends_on: keycloak`.
- `streaming-service` gets `OMS_AUTH_TOKEN_URI: http://keycloak:8180/realms/oms/protocol/openid-connect/token`,
  `OMS_AUTH_CLIENT_ID: oms-streaming-service` and
  `OMS_AUTH_CLIENT_SECRET: ${OMS_STREAMING_CLIENT_SECRET:-dev-streaming-secret}`.
- `oms-ui` gets `OMS_AUTH_AUTHORITY: http://localhost:8180/realms/oms` and
  `OMS_AUTH_CLIENT_ID: oms-ui`.

**New file `oms-core/keycloak/oms-realm.json`**, realm `oms`. It sits next to the other infra
configs under `oms-core/`, as Grafana, Loki and Alloy's do. It contains:

- **Client scope `oms-core-audience`**: an `oidc-audience-mapper` with
  `included.custom.audience = oms-core`, access token only. It is a default scope of every client
  below.
- **Client `oms-ui`**:
  - public, standard flow only, `pkce.code.challenge.method = S256`;
  - redirect URIs `http://localhost:8080/*` and `http://localhost:3000/*`, matching web origins;
  - post-logout redirect `+`;
  - direct access grants off.
- **Client `oms-streaming-service`**:
  - confidential, service accounts only;
  - secret `${OMS_STREAMING_CLIENT_SECRET:dev-streaming-secret}`;
  - an `oidc-hardcoded-claim-mapper` `preferred_username = oms-streaming-service`, so its principal
    is its client id (proposal assumption). Keycloak's own value would be
    `service-account-oms-streaming-service`.
- **Client `oms-dev-tools`**:
  - confidential, service accounts only;
  - secret `${OMS_DEV_TOOLS_CLIENT_SECRET:dev-tools-secret}`;
  - the same hardcoded mapper (`preferred_username = oms-dev-tools`);
  - used by the scripts, the notebook, the `.http` templates and the load suite.
- **User `trader-1`**: enabled, email verified, password `${OMS_DEV_USER_PASSWORD:trader-1}`, not
  temporary.
- Access token lifespan 300 s (the Keycloak default), SSO session 10 h.

Keycloak substitutes `${ENV:default}` placeholders in imported realm files. No secret value is
committed beyond the dev defaults, as `GF_SECURITY_ADMIN_PASSWORD` already does.

### 5. oms-streaming-service: client-credentials token

- **New `org.example.streaming.client.ClientCredentialsTokenProvider`**, about 80 lines, no new
  dependency:
  - It POSTs `grant_type=client_credentials` with HTTP Basic client authentication to
    `streaming.oms.auth.token-uri`, using a plain `WebClient`.
  - It caches `access_token` until `expires_in − 30 s`, behind a `Mono.cache` with a TTL taken from
    the token. So concurrent subscriptions share one fetch.
- **New `BearerTokenExchangeFilter`** (`ExchangeFilterFunction`): sets `Authorization: Bearer <token>`.
  On a `401` from oms-core it invalidates the cache and retries once with a fresh token.
- `OmsQueryClient`'s constructor adds the filter to its `WebClient.Builder`.
- **Properties:**

  ```yaml
  streaming:
    oms:
      auth:
        token-uri: ${OMS_AUTH_TOKEN_URI:http://localhost:8180/realms/oms/protocol/openid-connect/token}
        client-id: ${OMS_AUTH_CLIENT_ID:oms-streaming-service}
        client-secret: ${OMS_AUTH_CLIENT_SECRET:dev-streaming-secret}
  ```

  The secret default is the same dev value as the compose default.
- **Failure behaviour.** If the token cannot be fetched, the snapshot `Mono` errors, as an oms-core
  outage does today. The existing error handling of `KafkaEventStreamProvider` applies; it is not
  changed. The failure is logged at ERROR with the token URI, never the secret.

### 6. oms-ui: OIDC sign-in (authorization code + PKCE)

**New dependency: `oidc-client-ts`** (decision D3).

- **oms-ui server.** `ConfigController` adds
  `auth: { authority, clientId, scope: "openid profile" }`, read from `oms.ui.auth.authority`
  (`${OMS_AUTH_AUTHORITY:http://localhost:8180/realms/oms}`) and `oms.ui.auth.client-id`
  (`${OMS_AUTH_CLIENT_ID:oms-ui}`). `ConfigService.AppConfig` gets the matching optional `auth`
  field.
- **New `frontend/src/services/AuthService.ts`**, a singleton around `UserManager`:
  - Settings: `redirect_uri = window.location.origin + '/'`, `response_type = 'code'` (PKCE S256 is
    the library default), `automaticSilentRenew = true` (renews with the refresh token about 60 s
    before expiry), `userStore` = `sessionStorage`.
  - `ensureSignedIn()` works as follows:
    1. If the URL carries `code` and `state`, call `signinRedirectCallback()` and then
       `history.replaceState` to the original path.
    2. Else, if a non-expired user is stored, use it.
    3. Else call `signinRedirect({ state: currentPath })`.
  - `getAccessToken()`, `getUserName()` (`profile.preferred_username`), `signOut()`
    (`signoutRedirect`), and `onUserChanged(listener)`.
- `AuthTokenService` is replaced by `AuthService`. `ApiClient`'s request interceptor reads
  `AuthService.getInstance().getAccessToken()`.
- **401 handling.** `ApiClient`'s response interceptor calls `AuthService.signInAgain()` on a `401`.
  That clears the stored user and starts `signinRedirect` with the current path, once: a guard flag
  stops a burst of parallel 401s from starting several redirects. It then rejects the error. The UI
  starts a sign-in instead of showing data errors.
- **`App.tsx`:**
  - Before rendering the tabs it awaits `ConfigService.getConfig()` and then
    `AuthService.ensureSignedIn()`, and shows a "Signing in…" placeholder until then.
  - The header's Authorize button and `AuthorizeModal` are replaced by the signed-in user's name and
    a "Sign out" button.
  - `AuthorizeModal.tsx`, `.scss` and `.test.tsx`, and `AuthTokenService.ts` and `.test.ts`, are
    deleted.
- **Not authenticated by this ticket** (SPEC-0105): the RSocket stream. The oms-ui server's own
  `/api/config` and market-data proxy routes stay open as well (out of scope).

### 7. Scripts, templates, load suite

**New `oms-core/scripts/OmsAuth.psm1`**, imported by the scripts:

- `Get-OmsToken [-TokenUri] [-ClientId oms-dev-tools] [-ClientSecret $env:OMS_DEV_TOOLS_CLIENT_SECRET ?? 'dev-tools-secret']`
  does a client-credentials POST and returns the access token;
- `Get-OmsAuthHeader` returns `@{ Authorization = "Bearer …" }`.

**Changes per caller:**

- `lgtm-smoke-test.ps1`, `query-service-smoke-test.ps1` and `instrumentation-overhead.ps1` add the
  header to every `/api/command/**` and `/api/query/**` call. `query-service-smoke-test.ps1`'s
  "oms-query has no command API: POST is 404" check sends the token. Without it, the answer would
  be `401` from the chain before routing.
- **`order-generator.ipynb`:** a new first code cell fetches a token with `requests`
  (`OMS_TOKEN_URI`, `OMS_CLIENT_ID`, `OMS_CLIENT_SECRET`, with dev defaults) and puts it in a shared
  `HEADERS` dict that the existing `requests.post/get` calls use.
- **`tools/api-templates/*.http`:**
  - Each file starts with a `# @name token` request, a client-credentials POST to
    `{{tokenUrl}}` with `@clientId = oms-dev-tools` and `@clientSecret = dev-tools-secret`.
  - Every request then carries `Authorization: Bearer {{token.response.body.access_token}}`
    (VS Code REST Client request variables).
  - The header comment explains it. The developer cockpit's API Explorer parses these files (see
    Risks).
- **Load suite** (`LoadSuiteRunnerTest`):
  - New test-scope helper `org.example.oms.load.DevTokenClient` (java.net.http, client
    credentials, cached until expiry − 30 s). It reads `OMS_LOAD_TOKEN_URI`
    (default `http://localhost:8180/realms/oms/protocol/openid-connect/token`),
    `OMS_LOAD_CLIENT_ID` (default `oms-dev-tools`) and `OMS_LOAD_CLIENT_SECRET`
    (default `dev-tools-secret`).
  - `create(...)` and the order reads send the header.
  - `PrometheusSnapshot`'s scrape of `/actuator/prometheus` stays without a token here (actuator is
    open). SPEC-0098 adds the ops token there.
- **SPEC-0110 e2e journey** (`oms-ui/frontend/e2e/`):
  - A Playwright `globalSetup` (or a `beforeEach` in the journey) opens the base URL and gets
    redirected to Keycloak. It fills `#username` = `trader-1` and `#password` =
    `process.env.OMS_E2E_PASSWORD ?? 'trader-1'`, submits, and waits for the blotter.
  - The journey itself is unchanged (MARKET BUY → FILLED). It also opens the order's history and
    asserts a `.history-principal` reading `trader-1`.

### Sequence (REST command)

```mermaid
sequenceDiagram
    participant UI as oms-ui (browser)
    participant KC as Keycloak
    participant F as BearerTokenAuthenticationFilter
    participant C as CommandController
    participant D as CommandDispatcher
    UI->>KC: authorization code + PKCE (once), refresh before expiry
    UI->>F: POST /api/command/execute, Authorization: Bearer JWT
    F->>F: NimbusJwtDecoder: signature (cached JWKS), iss, aud, exp
    alt invalid / missing
        F-->>UI: 401 WWW-Authenticate: Bearer, problem+json
    else valid
        F->>C: SecurityContext = JwtAuthenticationToken(name = preferred_username | sub)
        C->>D: dispatch(cmd, CommandOrigin.rest(RestPrincipal.current(), now))
        D->>D: CommandContext → command_log.principal, order_events.principal
    end
```

### What-Changes → where

| Proposal bullet | Where |
|---|---|
| Resource server on command, query, admin views, metamodel, both instances | `SecurityConfig`, `application.yml`, compose env for `oms-core` / `oms-query` |
| Actuator, OpenAPI document and Swagger UI stay open; Swagger "Authorize" | `SecurityConfig` permitAll list; `OpenApiSecurityConfig` |
| REST principal from the token, never from body or headers | `RestPrincipal`, `CommandOrigin.rest(principal, …)`, `CommandController` |
| `bearerAuth` in both OpenAPI files; `principal` description | `oms-cmd-api.yml`, `oms-query-api.yml` |
| Dev identity provider with realm export | `docker-compose.yml` `keycloak`, `oms-core/keycloak/oms-realm.json` |
| Streaming service sends a client-credentials token | `ClientCredentialsTokenProvider`, `BearerTokenExchangeFilter`, `OmsQueryClient` |
| oms-ui OIDC sign-in, refresh, re-sign-in on 401; modal removed | `AuthService`, `ApiClient`, `App.tsx`, `ConfigController` |
| Scripts and `.http` templates take a token | `OmsAuth.psm1`, three `.ps1`, `order-generator.ipynb`, two `.http`, `LoadSuiteRunnerTest` + `DevTokenClient` |

## Contract Changes

**`oms-contracts/src/main/openapi/oms-cmd-api.yml`.** Bump `info.version` 3.7.0 → 3.8.0, then add:

```yaml
security:
  - bearerAuth: []

components:
  securitySchemes:
    bearerAuth:
      type: http
      scheme: bearer
      bearerFormat: JWT
      description: >-
        An OAuth2 access token (JWT) from the configured issuer, with audience oms-core (SPEC-0097).
        Without a valid token every operation answers 401 with WWW-Authenticate: Bearer and an
        RFC 7807 problem of type urn:oms:error:unauthorized; nothing is processed. The caller named
        by the token (preferred_username, else sub) is recorded as the command's principal.
  schemas:
    # … unchanged
```

**`oms-contracts/src/main/openapi/oms-query-api.yml`.** Bump the minor version and add the same
top-level `security` and `components.securitySchemes.bearerAuth`. The description is the same
except the last sentence. Then change the two `principal` descriptions:

```yaml
        principal:            # CommandLogEntry
          type: string
          description: >-
            Who sent it: the authenticated caller on REST (the token's preferred_username, else sub;
            SPEC-0097), the Kafka producer, or the scheduler job. Null on REST commands logged before
            SPEC-0097.
```

```yaml
        principal:            # OrderEventEntry
          type: string
          description: >-
            Who sent the causing command: the authenticated caller on REST (SPEC-0097), the Kafka
            producer, or the scheduler job (oms-core:expiry, oms-core:end-of-day). Null on REST
            events recorded before SPEC-0097. SPEC-0049.
```

**Compatibility:**

- **Additive for models and generated interfaces.** `securitySchemes` and descriptions do not
  change any generated class in `org.example.common.model.{cmd,query}`. The oms-core interface
  generator may add `security = @SecurityRequirement(name = "bearerAuth")` to the generated
  `@Operation` annotations; that is generated code, not edited.
- **BREAKING for callers without a token.** This is marked in the proposal, with its consumers:
  oms-ui, oms-streaming-service, scripts, notebook, `.http` templates and the load suite. Every one
  of them is migrated in this ticket. mission-control, missed here and found in review, is migrated
  too (see "Changed during implementation"); the developer-cockpit API Explorer stays out of scope.
- **No Avro change** (requester decision: the principal is not added to `OrderMessage` or
  `ExecutionMessage`).

## Data & Persistence

None. `order_events.principal` and `command_log.principal` exist since SPEC-0049 (nullable
`varchar`). REST rows now fill them. There is no changelog and no backfill: historic REST rows keep
`null`. Optimistic locking and unique constraints are untouched.

## Events & Messaging

None. Published messages, topics and the outbox are unchanged. Only the content of
`order_events.principal` for REST-caused events changes: it is filled instead of null, in the same
append through `OrderEventAppender`. Kafka and scheduler principals are unchanged (AC-8).

## Domain, State & Orchestration

- **State machine and pipelines: no change.** Authentication happens in the servlet filter chain
  before the controller, so a refused request never reaches `CommandDispatcher`. No
  `command_log`, `orders` or `order_events` row is written (AC-1, AC-2). That is the same "nothing
  processed" semantics as an undecodable body.
- **Error responses:**

  | Case | Status | Headers | Body |
  |---|---|---|---|
  | No `Authorization` header on `/api/**` | 401 | `WWW-Authenticate: Bearer` | problem+json `urn:oms:error:unauthorized`, detail "A valid bearer token is required" |
  | Malformed, expired, wrong `iss`, wrong `aud`, bad signature, unknown `kid` after refresh | 401 | `WWW-Authenticate: Bearer error="invalid_token", error_description="…"` | problem+json, same type, detail "The bearer token is not valid" |
  | JWKS cannot be fetched (identity provider down, never fetched) | 401 | `WWW-Authenticate: Bearer error="invalid_token"` | problem+json, same type, detail "The token's signing keys could not be fetched"; WARN log |
  | Token valid, claims carry neither the principal claim nor `sub` | 401 | as invalid | as invalid |

- No `403` exists in this ticket: there is no authorization yet (SPEC-0098).

## Alternatives & Decisions

- **D1 — Identity provider for development: Keycloak 26 as a compose container with a committed
  realm export.** Recorded as a new ADR, at the next free ADR number at implementation time
  (`architecture/decisions/ADR-nnn-development-identity-provider.md`).
  - *Rejected: Spring Authorization Server as a small extra module.* It means new code to own and
    build, and users, a login page and refresh tokens to implement. Keycloak gives all of these by
    configuration.
  - *Rejected: a mock OAuth2 server (e.g. `navikt/mock-oauth2-server`).* It has no real users or
    login form, so AC-7's "sign in as trader-1" would be simulated, and SPEC-0098 roles would need
    custom JSON per token.
  - *Rejected: Dex.* It has no client-credentials grant, which the streaming service needs.
  - oms-core depends only on an issuer, a JWKS URI and an audience, so a production provider is a
    configuration change.
- **D2 — The resource server validates locally against a cached JWKS, with an explicit
  `NimbusJwtDecoder` bean.**
  - *Rejected: opaque tokens with introspection.* That is a call to the identity provider per
    request, which AC-9 forbids.
  - *Rejected: Boot's issuer-uri discovery.* It ties key fetching to the browser-facing issuer host,
    which containers cannot reach as `localhost`. That is why `jwk-set-uri` is separate from
    `issuer-uri`.
  - The explicit bean makes issuer, audience and the non-expiring cache visible and testable.
- **D3 — oms-ui uses `oidc-client-ts`** (new npm dependency, MIT, no transitive runtime
  dependencies beyond `jwt-decode`).
  - *Rejected: hand-rolled PKCE, code exchange and refresh.* That is security-sensitive code the
    team would own, for no gain.
  - *Rejected: `keycloak-js`.* It is provider-specific, which contradicts D1's swap-by-configuration.
  - *Rejected: a BFF (the oms-ui server holds the session and proxies oms-core).* oms-ui's browser
    calls oms-core and the streaming service directly today. Proxying every API call would be a much
    larger change than the ticket.
- **D4 — `RestPrincipal.current()` returns `null` without an authentication instead of throwing.**
  - Enforcement lives in the filter chain, which the AC-1/2/5 tests exercise through the real
    application context.
  - *Rejected: throwing in the controller.* It would duplicate that enforcement and force about 18
    existing integration tests that use MockMvc without the chain to add `springSecurity()` and a
    token, for no extra protection in a running instance.
- **D5 — oms-streaming-service fetches its token with a small hand-written client-credentials
  provider; no new dependency.**
  - *Rejected: `spring-boot-starter-oauth2-client`.* It brings Spring Security's WebFlux
    auto-configuration, which would start securing the streaming service's own HTTP and RSocket
    endpoints. That is SPEC-0105's scope, and it would break the open streams this ticket must keep.
    Excluding that auto-configuration costs more configuration than the 80-line provider.
- **D6 — The 401 body is RFC 7807** (`urn:oms:error:unauthorized`), alongside the standard
  `WWW-Authenticate` header. This keeps P-13's one error shape for clients.
- **D7 — Service principals are the client id**, through a hardcoded `preferred_username` claim on
  each confidential client in the realm. oms-core stays provider-neutral: one claim, falling back to
  `sub`.
- **Build changes (P-17):**
  - oms-core `implementation 'org.springframework.boot:spring-boot-starter-oauth2-resource-server'`
    and `testImplementation 'org.springframework.security:spring-security-test'` (versions from
    Boot's BOM);
  - oms-ui `oidc-client-ts` (dependencies);
  - root compose service `keycloak`.
  - No `settings.gradle`, `specs/config.json` or workflow change: no module is added, and the
    verify commands are unchanged.
- **Changed during implementation** (none changes an AC, a contract beyond the planned one, or a
  policy ruling):
  - *JWKS cache:* the decoder uses Nimbus `JWKSourceBuilder` with `cacheForever()` and
    `rateLimited(30 s)` instead of a Spring `ConcurrentMapCache`, because the Spring cache source
    has no rate limit on refetches for an unknown `kid` (AC-9, R-3).
  - *Unreachable keys:* the bearer filter's failure handler is an
    `AuthenticationEntryPointFailureHandler` with `setRethrowAuthenticationServiceException(false)`,
    because Spring Security 7 otherwise rethrows the JWKS fetch failure as a 500.
  - *Realm:* the audience mappers sit directly on the three clients, and the two confidential
    clients list `defaultClientScopes` without `profile`, instead of a shared
    `oms-core-audience` client scope, because the `profile` scope's username mapper otherwise
    overrides the hardcoded `preferred_username` (D7) with `service-account-<client>`.
  - *Licence (D3):* `oidc-client-ts` is Apache-2.0, not MIT. Both are on the permitted list.
  - *oms-ui redirect URI:* `AuthService` derives it from `window.location`
    (`new URL('./', location)`), so it works under any context path without a config value.
  - *Notebook:* `order-generator.ipynb` gets an `auth_headers()` function that renews the token
    before expiry, instead of a fixed `HEADERS` dict, because a notebook session outlives the
    5-minute token.
  - *Also migrated:* `oms-core/rest.http`, which the plan did not list, gets the same token block as
    the api-templates.
  - *Tests:* `SecurityConfigWebTest` stubs its endpoints with a `RouterFunction` in a
    non-`@Configuration` context, because stub controllers were picked up by oms-core's component
    scan in other tests.
  - *ADR number:* 007.
  - *mission-control (found in review):* its `OmsClient` calls `/api/command/execute` and the query
    API, so it gets a client-credentials token (`ClientCredentialsTokens`, client `oms-dev-tools`,
    one retry on 401), and `mission-control` joins the ticket's modules. No new dependency
    (`undici` is already used).
  - *Review hardening:* `/v3/api-docs.yaml` is an open path; a principal longer than the 255-wide
    principal columns is refused with 401; the oms-ui chooses between the app and `?loadHarness`
    after sign-in, when the original URL has been restored.

## Risks & Mitigations

- **Every existing caller breaks at once** (it is BREAKING). All in-repo callers are migrated in
  this ticket and listed in the plan. The smoke scripts and the e2e journey are run at verify
  against the compose stack.
  - **Out of this repository:** the developer cockpit's API Explorer (it sends the
    `.http` templates' commands) will get `401` until it sends a token. It needs a change in the
    `developer-cockpit` repository, which is outside this ticket; the requester schedules it.
- **Issuer mismatch between browser and containers.** `KC_HOSTNAME=http://localhost:8180` fixes
  `iss` for every token. oms-core fetches keys in-network through `jwk-set-uri`. The compose
  smoke step (AC-5, AC-6) proves it.
- **Keycloak start-up time (about 20–30 s).** Until it is ready, oms-core answers 401 with an
  `unavailable` WARN, and the streaming snapshot fails and is retried by the client. No service
  fails to start, because JWKS fetching is lazy. `depends_on` (list form) only orders the container
  start; it does not wait for Keycloak's healthcheck, and need not, for the reason above.
  The smoke scripts wait for `http://localhost:8180/realms/oms/.well-known/openid-configuration`.
- **Key rotation.** The cache refetches on an unknown `kid`. Nimbus rate-limits refetches (one per
  30 s), so a token with a garbage `kid` cannot make oms-core hammer the identity provider.
- **Token expiry mid-session in the UI.** Silent renew with the refresh token runs about 60 s
  before expiry. On a 401 the UI signs in again with the current path as state, so the user lands
  back where they were.
- **Body with an unknown `principal` property (AC-4).** Boot's Jackson setting ignores unknown
  properties, so the command is applied and the principal is the token's. If a later change made
  unknown properties fail, AC-4's test would show `400`, and no spoofed principal would be stored
  either way.
- **Load-suite overhead.** Token validation is local: an RSA signature check, about 50–100 µs. It
  is negligible against the measured per-order path. SPEC-0101 measures after this ticket, so its
  baseline includes it.

## Test Strategy

oms-core test support (new, test scope):

- `org.example.oms.testsupport.TestJwtIssuer` is a JDK `HttpServer` on a random port, modelled on
  `MockOtlpReceiver`.
  - It serves `/jwks` from a generated RSA key and counts JWKS requests.
  - It mints tokens with `NimbusJwtEncoder`: `token(user)`, `expired(user)`, `wrongIssuer(user)`,
    `wrongAudience(user)`, `tampered(user)`, and `token(claims)`.
  - It exposes `properties()`: issuer `https://test-issuer.oms`, `jwk-set-uri`, audience
    `oms-core`.
- `AbstractKafkaPostgresIntegrationTest.registerProperties` registers a shared instance's
  `properties()`. `QueryInstance` and `SecondInstance` add them to their argument maps.
- Tests that must go through the chain build MockMvc with
  `webAppContextSetup(ctx).apply(springSecurity())` and send real `Authorization` headers. They do
  not use the `jwt()` post-processor, so the real decoder runs.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `ApiAuthenticationIntegrationTest#withoutATokenEveryApiAnswers401AndNothingIsWritten` (new, oms-core) | `POST /api/command/execute` (valid `OrderCreateCmd`), `GET /api/query/search`, `GET /api/query/admin/outbox/summary` and `GET /api/v1/metamodel` with no header → each `401` with `WWW-Authenticate` starting `Bearer`, problem type `urn:oms:error:unauthorized`. `command_log`, `orders` and `order_events` row counts are unchanged (counted with `JdbcTemplate` before and after, filtered by the command's unique `clOrdId`) |
| AC-1 | unit | `SecurityConfigWebTest#apiPathsNeedAuthenticationAndOpenPathsDoNot` (new; a minimal Spring web context with `SecurityConfig` and stub controllers, no DB or Kafka) | `/api/command/**`, `/api/query/**`, `/api/v1/metamodel/**` and an unmapped `/api/x` → 401. `/actuator/health`, `/v3/api-docs`, `/swagger-ui/index.html` and a CORS preflight `OPTIONS /api/command/execute` → not 401 |
| AC-2 | integration | `ApiAuthenticationIntegrationTest#invalidTokensAreRefusedAndNothingIsWritten` (parameterized: expired, wrong issuer, wrong audience, tampered signature, `not-a-jwt`) | Each answers `401` with `error="invalid_token"`, and no `command_log`, `orders` or `order_events` row for that command's `clOrdId` |
| AC-2 | unit | `OmsJwtAuthenticationConverterTest#nameIsPreferredUsernameElseSub` / `#tokenWithoutAnyPrincipalClaimIsRefused` (new) | Principal claim resolution and refusal |
| AC-3 | integration | `ApiAuthenticationIntegrationTest#restCommandsRecordTheTokenPrincipal` | With `token("trader-1")`: `OrderCreateCmd` → 201, then `OrderCancelRequestCmd` for it → 200. Every `order_events` row and every `command_log` row of the order has `source = REST`, `principal = trader-1`. `GET /api/query/orders/{id}/events` and `/orders/{id}/commands` (with the token) return `principal: "trader-1"` on every entry |
| AC-3 | unit | `CommandControllerWebMvcTest#restOriginCarriesTheAuthenticatedPrincipal` (existing class, new method) | With a `JwtAuthenticationToken` named `trader-1` in the `SecurityContextHolder`, the dispatcher receives `CommandOrigin(REST, "trader-1", …)` (captured on the mocked `CommandLogWriter`) |
| AC-3 | integration | `EventMetadataIntegrationTest#restAndSchedulerCommandsCarryTheirOrigin` (existing, changed) | Its REST command goes through the chain with `token("it-metadata-user")`, and asserts `principal = it-metadata-user` instead of `assertNull` |
| AC-4 | integration | `ApiAuthenticationIntegrationTest#aSpoofedPrincipalIsIgnored` | With `token("trader-1")`, an `OrderCreateCmd` whose JSON has `"principal":"someone-else"` at top level and in `order`, plus headers `X-Principal: someone-else` and `producer: someone-else` → 201. The stored `order_events.principal` and `command_log.principal` are `trader-1` |
| AC-5 | integration | `QueryProfileIntegrationTest#queryServiceNeedsATokenButHealthDoesNot` (existing class, new method; the `query`-profile `QueryInstance` with `springSecurity()`) | `GET /api/query/search` with a token → 200, without → 401. `GET /actuator/health` without a token → not 401 on the query instance, and on the main context (`ApiAuthenticationIntegrationTest#actuatorHealthNeedsNoToken`) |
| AC-5 | e2e (compose) | `oms-core/scripts/query-service-smoke-test.ps1` (changed): new checks "8093 search with token 200", "8093 search without token 401", "8090 and 8093 /actuator/health without token 200" | The same against the real Keycloak issuer |
| AC-6 | unit | `ClientCredentialsTokenProviderTest` (new, oms-streaming-service; JDK `HttpServer` as token endpoint) `#fetchesOnceAndCachesUntilExpiry`, `#refetchesAfterExpiry`, `#sendsBasicClientAuthentication` | Token acquisition and caching |
| AC-6 | unit | `OmsQueryClientTest#snapshotCallsCarryTheBearerToken` and `#a401RefreshesTheTokenAndRetriesOnce` (existing class, new methods) | Both `/api/query/search` and `/api/query/executions/search` requests carry `Authorization: Bearer <token>` |
| AC-6 | e2e (compose) | `oms-core/scripts/auth-smoke-test.ps1` (new) check "streaming snapshot" | It creates an order with a dev-tools token. It then subscribes with `tools/rsc-0.9.1.jar` (`--stream --route orders.stream`, `includeSnapshot: true`, filter on that order's `clOrdId`) and asserts the order arrives. oms-core logs no `unauthorized` for the streaming principal |
| AC-7 | unit (Vitest) | `AuthService.test.ts` (new): `#redirectsToSignInWithoutAUser`, `#completesTheCallbackAndRestoresThePath`, `#returnsTheStoredTokenWhileValid` (`UserManager` mocked) | The sign-in flow |
| AC-7 | unit (Vitest) | `ApiClient.test.ts` (new): `#sendsTheAccessToken`, `#signsInAgainOnce401` | Bearer header; on a 401 exactly one `signInAgain()` even for parallel 401s, and the error is rejected, not rendered as data |
| AC-7 | unit (Vitest) | `App.auth.test.tsx` (new): `#showsSigningInUntilAuthenticated`, `#showsUserNameAndNoAuthorizeButton` | The gate, and the removed modal |
| AC-7 | e2e (Playwright) | SPEC-0110's journey in `oms-ui/frontend/e2e/` (changed) | It opens the base URL and is redirected to Keycloak. It signs in as `trader-1`, sees the blotter, submits a MARKET BUY and sees it FILLED. The order's history shows `.history-principal` = `trader-1` |
| AC-8 | integration | `EventMetadataIntegrationTest#kafkaCommandCarriesHeaderMetadata` (existing, unchanged) and `#restAndSchedulerCommandsCarryTheirOrigin` (scheduler half unchanged) | Kafka `producer` → principal with source KAFKA; `oms-core:expiry` / `oms-core:end-of-day` with source SCHEDULER, after the security change |
| AC-9 | unit | `JwtDecoderCachingTest#cachedKeysServeTokensWhileTheIssuerIsDown` (new; the production `SecurityConfig.jwtDecoder` built against a `TestJwtIssuer`) | It decodes 5 tokens: the JWKS request count is 1. It stops the issuer and decodes a new valid token: it succeeds, and the count is still 1 |
| AC-9 | unit | `SecurityConfigWebTest#unreachableKeysAnswer401Not500` | With `jwk-set-uri` pointing at a closed port, a request with a well-formed token → `401`, problem detail "signing keys could not be fetched". `oms.api.authentication.failures{reason=unavailable}` is incremented |

**Supporting tests** (not an AC on their own):

- `SecurityPropertiesGuardTest` (a blank issuer, JWKS URI or audience refuses start-up);
- `ProblemAuthenticationEntryPointTest` (body shape; the token is not echoed);
- `CommandDispatcherTest` adapted to `CommandOrigin.rest(principal, at)`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The security scheme and descriptions change only in `oms-contracts/src/main/openapi/{oms-cmd-api,oms-query-api}.yml`. The springdoc scheme annotation in oms-core is runtime documentation, not a contract file |
| P-02 | Specification before code, generated models only | comply | The plan puts the two OpenAPI edits and `cd oms-contracts && ./gradlew build` first. No hand-written model; `CommandOrigin` is an internal record |
| P-03 | Never edit generated code | comply | Generated interfaces may gain `@SecurityRequirement` from the generator. Nothing under `build/generated*` is edited |
| P-04 | Contracts evolve compatibly | comply | Model-additive (no generated-class change). The breaking effect on token-less callers is marked **BREAKING** in the proposal with every consumer, all migrated here. Minor version bumps of both APIs. No Avro change |
| P-05 | Every state change is recorded in the event log | comply | No new state change. REST events now carry the principal through the existing `OrderEventAppender` append in the same transaction. Replay is unaffected (principal is metadata, not state) |
| P-06 | Kafka only through the transactional outbox | n/a | No Kafka publishing is added or changed |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change: the `principal` columns exist since SPEC-0049 |
| P-08 | Concurrency and idempotency are explicit | n/a | The dispatch, `txNr` locking and duplicate-command handling are untouched. Only the origin's principal value differs |
| P-09 | Commands and queries stay separate | comply | Both APIs get the same authentication. The query side gains no write. The query-profile instance stays read-only (`QueryProfileGuard` unchanged) |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition, task or pipeline change. Authentication runs before the controller |
| P-11 | Layering and conventions | comply | Security wiring in `org.example.oms.config` next to `WebConfig`. The controller stays thin (one extra argument from `RestPrincipal`). Constructor injection and Lombok as elsewhere. The guard follows `QueryProfileGuard`; the test issuer follows `MockOtlpReceiver` |
| P-12 | Jackson 3 only | comply | The entry point writes the problem with the Boot-provided `tools.jackson` `JsonMapper`. Nimbus parses JWTs internally (no Jackson 2 import in our code) |
| P-13 | Errors and validation follow the framework specs | comply | 401 is RFC 7807 `urn:oms:error:unauthorized` with `WWW-Authenticate` (D6). An unavailable identity provider is 401 with a WARN, not a swallowed exception and not a 500. `exception-handling.md` lists the new type |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC maps to the tests above. The plan writes each failing test before the production change. AC-5/AC-6/AC-7's compose halves are scripted (`query-service-smoke-test.ps1`, `auth-smoke-test.ps1`, Playwright) |
| P-15 | Observability | comply | Counter `oms.api.authentication.failures{reason}`. WARN on an unavailable identity provider, DEBUG for an invalid or missing token, with path and reason, never the token. The principal now also appears on REST `command_log` rows. Existing HTTP server observations keep working (the filter chain runs inside them) |
| P-16 | Security | comply | This ticket closes S-1 and S-2. Tokens are validated at the API boundary (signature, iss, aud, exp). The principal is only taken from the verified token. Secrets come from environment variables, with dev defaults only in compose and the realm placeholders, as `GF_SECURITY_ADMIN_PASSWORD` does. No auth-off switch. Entitlements are not defined by the API yet (SPEC-0098 and SPEC-0105) |
| P-17 | Simplicity and dependencies | comply | New: `spring-boot-starter-oauth2-resource-server` (+ `spring-security-test`), `oidc-client-ts` and the Keycloak container, each with rejected alternatives in D1–D3. The streaming service deliberately takes no new dependency (D5) |
| P-18 | Modules build standalone | comply | No module or `settings.gradle` change. The oms-contracts change is verified against its consumers (`impacts`). oms-core and oms-streaming-service tests need no running identity provider (local test issuer / stub token endpoint) |
| P-19 | Documentation follows behaviour | comply | The pages listed below are updated in this ticket |

## Knowledge Base Updates

- `domain/model/order-event.md`: `principal` on REST is the authenticated caller (token
  `preferred_username`, else `sub`); historic REST rows stay null.
- `domain/model/command-log.md`: the same for `command_log.principal`.
- `domain/interfaces/command-api.md` and `domain/interfaces/query-api.md`: bearer authentication,
  the 401 problem, open paths (actuator, OpenAPI, Swagger UI), and how to get a dev token.
- `capabilities/use-cases/UC-011-work-in-admin-ui.md`: the user signs in through the identity
  provider; the paste-a-token step is gone.
- `capabilities/non-functional-requirements/NFR-003-auditability.md`: the REST principal is now
  recorded (the gap closed by SPEC-0097).
- `infrastructure/local-docker-stack.md`:
  - the `keycloak` service, port 8180;
  - realm `oms`, user `trader-1`, clients `oms-ui`, `oms-streaming-service` and `oms-dev-tools`;
  - the `OMS_*_SECRET` and `OMS_DEV_USER_PASSWORD` overrides;
  - host-native `bootRun` needs `docker compose up -d keycloak`.
- `framework/exception-handling.md`: the problem type `urn:oms:error:unauthorized`.
- New ADR `architecture/decisions/ADR-nnn-development-identity-provider.md`, at the next free
  number at implementation time, plus its row in `architecture/decisions/index.md`.
- `oms-core/README.md` (not KB, listed by the proposal): authentication, dev token, `OmsAuth.psm1`.
