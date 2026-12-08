# Tasks — SPEC-0098: Separate client and venue commands by role

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

Class names from earlier tickets are the ones their designs chose: SPEC-0106 `CommandType`,
`CommandRegistry`, `CommandRegistrations`, `CommandRegistryCompletenessTest`; SPEC-0097
`SecurityConfig`, `OmsJwtAuthenticationConverter`, `TestJwtIssuer`, `DevTokenClient`,
`oms-core/keycloak/oms-realm.json`, client `oms-dev-tools`. If the implemented names differ, use the
real ones (design Risks). Single-test commands: `cd oms-core && ./gradlew test --tests '<class>'`
(unit, web-mvc) and `cd oms-core && ./gradlew integrationTest --tests '<class>'` (integration).

### Contracts

- [x] **T-1** Document the 403 on `/execute` and the role of each command type in `oms-cmd-api.yml`, then regenerate (AC-1, AC-4)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml
  - change: a `'403'` response (`application/problem+json`, text from the design's Contract Changes) on `POST /execute`; one sentence "Over REST requires role <role> (SPEC-0098)." in the `description` of each of the 15 command schemas, per the design table (added where no description exists). No schema, property or enum change (P-04)
  - verify: `cd oms-contracts && ./gradlew build` passes; `grep -c "(SPEC-0098)" oms-contracts/src/main/openapi/oms-cmd-api.yml` ≥ 16

- [x] **T-2** Add the reusable `Forbidden` response to every Admin operation of `oms-query-api.yml` and regenerate oms-core's interfaces (AC-5)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml
  - change: `components.responses.Forbidden` (design text); `'403': $ref: '#/components/responses/Forbidden'` on each of the five operations tagged Admin; "Requires role `oms-ops`." in the `info.description` paragraph about `/admin/*`
  - verify: `cd oms-contracts && ./gradlew build` passes; `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery compileJava` passes; `grep -c "responses/Forbidden" oms-contracts/src/main/openapi/oms-query-api.yml` = 5

### Behaviour: roles from the token

- [x] **T-3** Write `TokenRolesConverterTest` (`#readsRealmRoles`, `#configurableClaimPath`, `#missingOrMalformedClaimGivesNoRoles`), then add `OmsRole`, `TokenRolesConverter` and the `oms.security.roles-claim` property until it is green (AC-4)
  - files: oms-core/src/main/java/org/example/oms/security/OmsRole.java, oms-core/src/main/java/org/example/oms/security/TokenRolesConverter.java, oms-core/src/main/java/org/example/oms/security/SecurityProperties.java (or the field on 0097's properties record if one exists), oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/security/TokenRolesConverterTest.java
  - change: enum `CLIENT/TRADER/VENUE/OPS` with `roleName()` and `authority()` (`ROLE_<roleName>`); the converter reads the dotted claim path (default `realm_access.roles`), maps every string to `ROLE_<r>`, and returns an empty set, never throwing, for a missing or malformed claim; `roles-claim: ${OMS_SECURITY_ROLES_CLAIM:realm_access.roles}` with its comment
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.security.TokenRolesConverterTest'` passes

- [x] **T-4** Make 0097's `OmsJwtAuthenticationConverter` attach the `TokenRolesConverter` authorities; test first with `TokenRolesConverterTest#authenticationCarriesRoleAuthorities` (AC-4)
  - files: oms-core/src/main/java/org/example/oms/config/OmsJwtAuthenticationConverter.java (0097's location), oms-core/src/main/java/org/example/oms/config/SecurityConfig.java, oms-core/src/test/java/org/example/oms/security/TokenRolesConverterTest.java
  - change: the converter's `JwtAuthenticationToken` carries the role authorities; the principal-claim logic is unchanged
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.security.TokenRolesConverterTest'` passes, and 0097's `SecurityConfigWebTest` still passes (`./gradlew test --tests '*SecurityConfigWebTest'`)

### Behaviour: the role per command type

- [x] **T-5** Put a required `Set<OmsRole> roles` on each registry entry, declare the approved table for all 15 types, and assert it in the completeness test first (AC-4)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandType.java, oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java, oms-core/src/test/java/org/example/oms/service/command/CommandRegistryCompletenessTest.java
  - change: new test method `#everyEntryDeclaresItsApprovedRoles` (the 15 sets equal the design table: client 3, trader 1, venue 6, ops 5); the `CommandType` builder fails to build without `roles(...)` (empty set allowed = not sendable over REST); `roles()` accessor
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandRegistryCompletenessTest' --tests 'org.example.oms.service.command.CommandRegistryTest'` passes

- [x] **T-6** Write `CommandAuthorizerTest`, then add `CommandForbiddenException` and `CommandAuthorizer` until it is green (AC-4, AC-8)
  - files: oms-core/src/main/java/org/example/oms/security/CommandAuthorizer.java, oms-core/src/main/java/org/example/oms/api/CommandForbiddenException.java, oms-core/src/test/java/org/example/oms/security/CommandAuthorizerTest.java
  - tests: `#eachRoleIsAllowedExactlyItsTable` (parameterised 15 types × 4 roles, real `CommandRegistrations` entries), `#tokenWithoutOmsRoleIsForbiddenEverything`, `#unionOfRoles`, `#typeWithEmptyRoleSetIsForbiddenForEveryRole` (registry copy with `OrderAcceptCmd`'s set emptied: the brief's reading of "mapping removed"), `#unregisteredTypeIsForbidden` (`QuoteCreateCmd`), `#refusalWritesExactlyOneWarnLine` (Logback `ListAppender`: one WARN with principal, type, order id; `execution.orderId` for `ExecutionCreateCmd`; no order id for `OrderCreateCmd`), plus a null `Authentication` is forbidden
  - change: `authorize(Command, Authentication)` per design §3: `held ∩ allowed` empty → one WARN `Command refused for missing role: principal={} type={} orderId={} roles={} required={}` with MDC `orderId` while logging, then throw; exception extends Spring Security's `AccessDeniedException`, carries `commandType` and the two detail texts
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.security.CommandAuthorizerTest'` passes

- [x] **T-7** Authorize in `CommandController` before dispatch and map `AccessDeniedException` to the 403 problem; update `CommandControllerWebMvcTest` first (AC-1, AC-4, AC-8)
  - files: oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java
  - change: new `#forbiddenCommandIs403ProblemAndNeverDispatched` (403, `type urn:oms:error:forbidden`, title "Forbidden", `verify(commandDispatcher, never()).dispatch(...)`); existing cases send `jwt()` with the needed role authority; the former 501 case (unregistered type) now expects 403. Controller: `commandAuthorizer.authorize(command, SecurityContextHolder…getAuthentication())` as the first statement after `receivedTime`; `GlobalExceptionHandler#handleForbidden` exactly as in the design, logging nothing
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.CommandControllerWebMvcTest'` passes

- [x] **T-8** Give the integration tests role-bearing callers: roles in `TestJwtIssuer` tokens, and an all-roles authentication for the existing integration tests whose MockMvc has no security chain (AC-7)
  - files: oms-core/src/test/java/org/example/oms/testsupport/TestJwtIssuer.java, oms-core/src/test/java/org/example/oms/integration/AbstractKafkaPostgresIntegrationTest.java, existing integration tests that call `/api/command/execute` with a token lacking the needed role (found by grep)
  - change: `token(user, OmsRole...)` adds `realm_access.roles`; the base class sets (`@BeforeEach`) and clears (`@AfterEach`) a test `Authentication` holding all four OMS roles in the `SecurityContextHolder`, named so existing principal assertions (e.g. `EventMetadataIntegrationTest`) keep their expected value; tests that go through the chain with `token("trader-1")` and send venue or ops commands get the role they need. No assertion is changed
  - verify: `cd oms-core && ./gradlew integrationTest` passes, `EventMetadataIntegrationTest` included with unchanged assertions

- [x] **T-9** Write `CommandAuthorizationIntegrationTest` through the real chain (`webAppContextSetup(ctx).apply(springSecurity())`, real `Authorization` headers from `TestJwtIssuer`) and make it green (AC-1, AC-2, AC-3, AC-7, AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandAuthorizationIntegrationTest.java
  - tests: `#clientTokenIsForbiddenEveryVenueAndOpsCommand` (11 types, parameterised: 403 `urn:oms:error:forbidden`; state, `txNr` and row counts of `order_events`, `command_log`, `executions`, `outbox` unchanged), `#clientTokenCreatesCancelsAndReplaces` (201/200/200, same `CommandResult` shape), `#venueTokenAcceptsAndFillsButCannotCreate` (200, 201, `FILLED`; create 403, `orders` count unchanged), `#kafkaAndSchedulerCommandsAreNotRoleChecked` (`OrderAcceptCmd` and `ExecutionCreateCmd` on the commands topic with `producer = sim-1` applied with `source KAFKA`, `principal sim-1`; `OrderExpiryService.expireDue` with `source SCHEDULER`, `principal oms-core:expiry`), `#refusalWritesNoCommandLogRow`. Orders use the seeded test account and venue (SPEC-0102/0103/0104, `TestCommands`)
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.CommandAuthorizationIntegrationTest'` passes

### Wiring: admin and actuator rules

- [x] **T-10** Write `OperatorAccessIntegrationTest` for the command instance, then add `ForbiddenAccessHandler`, `ADMIN_PATHS` and the `EndpointRequest` rules to the filter chain until it is green (AC-5, AC-6)
  - files: oms-core/src/main/java/org/example/oms/config/SecurityConfig.java, oms-core/src/main/java/org/example/oms/security/ForbiddenAccessHandler.java, oms-core/src/test/java/org/example/oms/integration/OperatorAccessIntegrationTest.java
  - tests: `#adminOperationsNeedOps` (`GET /api/query/admin/outbox/summary` and `/api/query/admin/dead-letters`: client and venue 403 `urn:oms:error:forbidden`, ops 200), `#healthAndInfoStayOpen` (`/actuator/health`, `/actuator/health/leadership`, `/actuator/info` 200 without a token), `#metricsPrometheusAndRebuildNeedOps` (`/actuator/prometheus`, `/actuator/metrics`, `POST /actuator/projections/{name}/rebuild`: 401 / 403 client / 200 ops)
  - change: matchers placed before 0097's `/api/**` rule, in the design's order; `accessDeniedHandler` writes the WARN `Request refused for missing role: principal={} method={} path={} roles={}` and delegates to the `handlerExceptionResolver` bean; `ADMIN_PATHS = {"/api/query/admin/**"}` documented as "every operation tagged Admin; SPEC-0099 adds its redrive paths here"
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OperatorAccessIntegrationTest'` passes, and 0097's `SecurityConfigWebTest` still passes

- [x] **T-11** Prove the query instance's actuator rules and fix the existing tests that call restricted actuator or admin paths (AC-5, AC-6)
  - files: oms-core/src/test/java/org/example/oms/integration/OperatorAccessIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java, ProjectionRebuildIntegrationTest.java, OutboxHoldIntegrationTest.java, TwoInstanceIntegrationTest.java, QueryServiceReplicaIntegrationTest.java (each only if it calls a non-health actuator endpoint or an admin path), oms-core/src/test/java/org/example/oms/api/AdminControllerWebMvcTest.java (only if its slice applies the chain)
  - change: new `#queryServiceActuatorRules` (starts `QueryInstance`: health, `health/replica`, info open; prometheus and metrics 401 / 403 client / 200 ops); `QueryProfileIntegrationTest#commandAndAdminEndpointsAre404` sends an ops token on its admin calls; the others send an ops token on restricted actuator calls
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*OperatorAccessIntegrationTest' --tests '*QueryProfileIntegrationTest' --tests '*ProjectionRebuildIntegrationTest' --tests '*OutboxHoldIntegrationTest' --tests '*TwoInstanceIntegrationTest' --tests '*QueryServiceReplicaIntegrationTest'` passes

### Wiring: development realm, tools and load suite

- [x] **T-12** Add the OMS roles, user `ops-1` and the dev clients `oms-venue-dev` and `oms-ops-dev` to the realm export (design §5)
  - files: oms-core/keycloak/oms-realm.json, docker-compose.yml (keycloak env defaults only)
  - change: realm roles `oms-client`, `oms-trader`, `oms-venue`, `oms-ops`; `trader-1` → `oms-client` + `oms-trader`; `ops-1` → `oms-ops`, password `${OMS_DEV_OPS_PASSWORD:ops-1}`; confidential service-account client `oms-venue-dev` (role `oms-venue`, secret `${OMS_VENUE_DEV_SECRET:dev-venue-secret}`) and `oms-ops-dev` (role `oms-ops`, secret `${OMS_OPS_DEV_SECRET:dev-ops-secret}`), both with the 0097 audience scope; `oms-dev-tools` service account → `oms-client`; `oms-streaming-service` gets no OMS role
  - verify: `node -e "JSON.parse(require('fs').readFileSync('oms-core/keycloak/oms-realm.json'))"` exits 0; after `docker compose up -d --force-recreate keycloak`, client-credentials tokens of `oms-dev-tools`, `oms-venue-dev` and `oms-ops-dev` decode with `realm_access.roles` containing `oms-client`, `oms-venue` and `oms-ops` respectively

- [x] **T-13** Give the load suite an ops token for its `OrderCloseCmd` pass and its `/actuator/prometheus` scrape
  - files: oms-core/src/test/java/org/example/oms/load/DevTokenClient.java, oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java, oms-core/src/test/java/org/example/oms/load/PrometheusSnapshot.java
  - change: `DevTokenClient.opsToken()` = `OMS_LOAD_OPS_TOKEN` when set, else a cached client-credentials token of `OMS_LOAD_OPS_CLIENT_ID` (default `oms-ops-dev`) / `OMS_LOAD_OPS_CLIENT_SECRET` (default `dev-ops-secret`); close and scrape send it; create and reads keep 0097's `oms-dev-tools` token
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest'` compiles and is skipped without `OMS_LOAD_SUITE`; against the rebuilt stack, an `oms-ops-dev` token gets 200 on `http://localhost:8090/actuator/prometheus` and an `oms-dev-tools` token gets 403

- [x] **T-14** Send venue and ops commands in `lifecycle.http` with their own tokens
  - files: tools/api-templates/lifecycle.http
  - change: `# @name venueToken` (client credentials of `oms-venue-dev`) and `# @name opsToken` (`oms-ops-dev`) requests beside 0097's `token`; accept, reject, fill, cancel and cancel-reject use `venueToken`, expire and close use `opsToken`, create keeps `token`; the header comment names the roles
  - verify: `grep -c "venueToken.response" tools/api-templates/lifecycle.http` ≥ 5 and `grep -c "opsToken.response" tools/api-templates/lifecycle.http` ≥ 2; no venue or ops command request uses the plain `token`

- [x] **T-15** Confirm the smoke scripts and the SPEC-0110 journey still pass against the rebuilt stack (they need only `oms-client`)
  - files: none expected (oms-core/scripts/*.ps1 only if a check fails because of a role)
  - verify: after `docker compose up -d --build oms-core oms-query keycloak`, `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` and `powershell -File oms-core/scripts/query-service-smoke-test.ps1` exit 0, and `cd oms-ui/frontend && npm run e2e` exits 0 (MARKET BUY → FILLED as `trader-1`)

### Documentation

- [x] **T-16** Update the knowledge base for roles, the 403 problem and the actuator rule (P-19)
  - files: oms-knowledge-base/domain/interfaces/command-api.md, domain/interfaces/query-api.md, ui/admin-ui.md, capabilities/admin-ui.md, capabilities/actors/{trader,client-system,venue,operations-user}.md, framework/exception-handling.md, infrastructure/observability.md, infrastructure/local-docker-stack.md, architecture/technical-debt/technical-debt-register.md (new row: unauthenticated Kafka commands topic, S-3 residual)
  - change: the content listed in the design's Knowledge Base Updates; local-docker-stack also names `oms-ops-dev`; observability names `OMS_LOAD_OPS_TOKEN` and the `oms-ops-dev` default
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0; `grep -l "urn:oms:error:forbidden"` finds command-api.md and exception-handling.md

- [x] **T-17** Document roles, the actuator rule and how to get a venue or ops token in dev in the oms-core README
  - files: oms-core/README.md
  - verify: `grep -n "oms-ops" oms-core/README.md` shows the roles section and the venue/ops token instructions

### Verification

- [x] **T-18** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0098` exits 0

## Notes

- Order: this ticket runs after SPEC-0097 (implementation order 0097 → 0098 → 0099). The design's
  assumptions A1–A4 must hold before T-3; if 0106 or 0097 used other class names, use theirs.
- **Plan decision — `oms-ops-dev` client (T-12, T-13, T-14).** The design gives the load suite
  `OMS_LOAD_OPS_TOKEN` "obtained as `ops-1`" and `lifecycle.http` an `@opsToken` from `ops-1`, but
  0097's clients have direct-access grants off, so no tool can fetch a user token without a browser.
  The batch brief requires the load suite to get an ops token. The plan therefore adds a dev
  client-credentials client `oms-ops-dev` (role `oms-ops`), mirroring the design's `oms-venue-dev`,
  and makes it the default source of the load suite's ops token. `OMS_LOAD_OPS_TOKEN` still
  overrides it. `ops-1` remains the human operator for the admin view.
- **Script identity.** 0097's scripts, notebook and load suite use the `oms-dev-tools` client, so
  that service account gets `oms-client` (design §5, "0097's script identity").
- **Existing integration tests (T-8).** 0097 (D4) kept ~18 integration tests on MockMvc without
  the security chain. The controller's role check would refuse them (no authentication), so the base
  class supplies an all-roles authentication. Tests that prove authorization go through the real
  chain (T-9 to T-11).
- The simulator needs no role (Kafka path, AC-7). 501 → 403 for unregistered types over REST is
  accepted (plan brief).
- SPEC-0099 adds its redrive paths to `SecurityConfig.ADMIN_PATHS` (or registry `{OPS}`) and tests
  their 403; not planned here.
- T-12, T-13 (stack part) and T-15 need the compose stack. Nothing in this plan needs a human
  commit or approval.
- **Added during implementation.** `auth-smoke-test.ps1` scrapes `/actuator/prometheus`, so
  `OmsAuth.psm1` gained `Get-OmsOpsAuthHeader` (client `oms-ops-dev`) and the script uses it.
  `oms-core/rest.http` sends its venue commands with a venue token, like `lifecycle.http`.
- **Pool threads (T-8).** Some fill-flow tests post from executor threads, which do not inherit the
  test's security context. `AbstractFillFlowIntegrationTest#mockMvc()` adds a filter that gives such
  a request the all-roles caller; `PreTradeLimitConcurrencyIntegrationTest` wraps its callables in
  `DelegatingSecurityContextCallable`. Six integration tests that do not extend the base class (`CommandLog`, `DuplicateCommand`, `ExecutionLifecycle`, `OrderCommandQuery`, `OrderLifecycle`, `OtlpExport`) carry the test annotation `@WithEveryOmsRole` instead.
- **Not done here (follow-up).** The developer cockpit's scrape tiles for oms-core
  `/actuator/prometheus` send no token and now get 401; the cockpit has no auth support.
