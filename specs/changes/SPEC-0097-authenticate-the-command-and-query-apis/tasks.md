# Tasks — SPEC-0097: Authenticate the command and query APIs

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
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Add the `bearerAuth` security scheme and global `security` requirement to oms-cmd-api.yml (3.7.0 → 3.8.0) and oms-query-api.yml (minor bump), change both `principal` descriptions as in the design's Contract Changes, and rebuild oms-contracts (AC-1, AC-3)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes, and both YAML files contain `components.securitySchemes.bearerAuth` (type http, scheme bearer) and a top-level `security: [ { bearerAuth: [] } ]`
- [x] **T-2** Add `spring-boot-starter-oauth2-resource-server` (implementation) and `spring-security-test` (testImplementation) to oms-core, and regenerate the API interfaces
  - files: oms-core/build.gradle
  - verify: `cd oms-core && ./gradlew openApiGenerateCmd openApiGenerateQuery compileJava compileTestJava` passes
- [x] **T-3** Write `SecurityPropertiesGuardTest` (failing: blank issuer, JWKS URI or audience refuses start-up, naming the property), then add `SecurityPropertiesGuard` and the `spring.security.oauth2.resourceserver.jwt.*` keys (`issuer-uri`, `jwk-set-uri`, `audiences`, `principal-claim-name`, with the `OMS_AUTH_*` defaults) to application.yml (AC-1)
  - files: oms-core/src/main/java/org/example/oms/config/SecurityPropertiesGuard.java, oms-core/src/test/java/org/example/oms/config/SecurityPropertiesGuardTest.java, oms-core/src/main/resources/application.yml
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.SecurityPropertiesGuardTest'` passes
- [x] **T-4** Write `OmsJwtAuthenticationConverterTest#nameIsPreferredUsernameElseSub` and `#tokenWithoutAnyPrincipalClaimIsRefused` (failing), then add `OmsJwtAuthenticationConverter` (configured claim, else `sub`, else `InvalidBearerTokenException`; no authorities) (AC-2, AC-3)
  - files: oms-core/src/main/java/org/example/oms/config/OmsJwtAuthenticationConverter.java, oms-core/src/test/java/org/example/oms/config/OmsJwtAuthenticationConverterTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.OmsJwtAuthenticationConverterTest'` passes
- [x] **T-5** Add the test-scope `TestJwtIssuer` (JDK `HttpServer` serving `/jwks` with a request counter; `NimbusJwtEncoder` minting `token`, `expired`, `wrongIssuer`, `wrongAudience`, `tampered`, `token(claims)`; `properties()`), write `JwtDecoderCachingTest#cachedKeysServeTokensWhileTheIssuerIsDown` (failing), then add `SecurityConfig` with the `jwtDecoder` bean (`NimbusJwtDecoder.withJwkSetUri` + `ConcurrentMapCache("oms-jwks")`, issuer and `aud` validators) (AC-9, AC-2)
  - files: oms-core/src/test/java/org/example/oms/testsupport/TestJwtIssuer.java, oms-core/src/test/java/org/example/oms/config/JwtDecoderCachingTest.java, oms-core/src/main/java/org/example/oms/config/SecurityConfig.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.JwtDecoderCachingTest'` passes (JWKS request count stays 1 after the issuer is stopped)
- [x] **T-6** Write `ProblemAuthenticationEntryPointTest` (failing: 401, `WWW-Authenticate: Bearer`, problem+json `urn:oms:error:unauthorized` with the three details, the token never echoed, `oms.api.authentication.failures{reason}` counted), then add `ProblemAuthenticationEntryPoint` (delegates to `BearerTokenAuthenticationEntryPoint`, Jackson 3 `JsonMapper`, WARN for `unavailable`, DEBUG otherwise) (AC-1, AC-2, AC-9)
  - files: oms-core/src/main/java/org/example/oms/config/ProblemAuthenticationEntryPoint.java, oms-core/src/test/java/org/example/oms/config/ProblemAuthenticationEntryPointTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.ProblemAuthenticationEntryPointTest'` passes
- [x] **T-7** Write `SecurityConfigWebTest#apiPathsNeedAuthenticationAndOpenPathsDoNot` and `#unreachableKeysAnswer401Not500` (failing; minimal web context with stub controllers, no DB or Kafka), then add the `SecurityFilterChain` to `SecurityConfig` (csrf off, stateless, `cors(withDefaults())`, the permitAll list, `/api/**` and anyRequest authenticated, resource server with decoder, converter and entry point, `AuthenticationEntryPointFailureHandler` with `setRethrowAuthenticationServiceException(false)`) (AC-1, AC-9)
  - files: oms-core/src/main/java/org/example/oms/config/SecurityConfig.java, oms-core/src/test/java/org/example/oms/config/SecurityConfigWebTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.SecurityConfigWebTest'` passes
- [x] **T-8** Write `CommandControllerWebMvcTest#restOriginCarriesTheAuthenticatedPrincipal` (failing), then add `RestPrincipal.current()`, change `CommandOrigin.rest(Instant)` to `rest(String principal, Instant receivedAt)`, pass `RestPrincipal.current()` from `CommandController`, and adapt every other caller (`CommandDispatcherTest`, `AbstractOrderTreeIntegrationTest`, `EventMetadataIntegrationTest`, `FillWriteSetIntegrationTest`, `TwoInstanceIntegrationTest`, `ReplayHarnessIntegrationTest`) (AC-3, AC-4)
  - files: oms-core/src/main/java/org/example/oms/api/RestPrincipal.java, oms-core/src/main/java/org/example/oms/service/command/CommandOrigin.java, oms-core/src/main/java/org/example/oms/api/CommandController.java, oms-core/src/test/java/org/example/oms/api/CommandControllerWebMvcTest.java, oms-core/src/test/java/org/example/oms/service/command/CommandDispatcherTest.java, oms-core/src/test/java/org/example/oms/integration/AbstractOrderTreeIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/EventMetadataIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/FillWriteSetIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java, oms-core/src/test/java/org/example/oms/replay/ReplayHarnessIntegrationTest.java
  - verify: `cd oms-core && ./gradlew compileTestJava test --tests 'org.example.oms.api.CommandControllerWebMvcTest' --tests 'org.example.oms.service.command.CommandDispatcherTest'` passes
- [x] **T-9** Register a shared `TestJwtIssuer`'s `properties()` in `AbstractKafkaPostgresIntegrationTest.registerProperties` and the `QueryInstance` / `SecondInstance` argument maps; write `ApiAuthenticationIntegrationTest` (`#withoutATokenEveryApiAnswers401AndNothingIsWritten`, `#invalidTokensAreRefusedAndNothingIsWritten` parameterized over expired / wrong issuer / wrong audience / tampered / `not-a-jwt`, `#restCommandsRecordTheTokenPrincipal`, `#aSpoofedPrincipalIsIgnored`, `#actuatorHealthNeedsNoToken`) with MockMvc `apply(springSecurity())` and real `Authorization` headers, and make it green (AC-1, AC-2, AC-3, AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/AbstractKafkaPostgresIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/QueryInstance.java, oms-core/src/test/java/org/example/oms/integration/SecondInstance.java, oms-core/src/test/java/org/example/oms/integration/ApiAuthenticationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ApiAuthenticationIntegrationTest'` passes
- [x] **T-10** Change `EventMetadataIntegrationTest#restAndSchedulerCommandsCarryTheirOrigin` so its REST command goes through the chain with `token("it-metadata-user")` and asserts `principal = it-metadata-user` instead of `assertNull`; keep `#kafkaCommandCarriesHeaderMetadata` and the scheduler half unchanged (AC-3, AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/EventMetadataIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.EventMetadataIntegrationTest'` passes
- [x] **T-11** Write `QueryProfileIntegrationTest#queryServiceNeedsATokenButHealthDoesNot` (query-profile `QueryInstance` with `springSecurity()`: search with a token 200, without 401, `/actuator/health` without a token not 401) and make it green (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes
- [x] **T-12** Write `ApiAuthenticationIntegrationTest#apiDocsDeclareBearerAuth` (failing: `/v3/api-docs` without a token is 200 and declares the `bearerAuth` scheme and global requirement), then add `OpenApiSecurityConfig` (`@SecurityScheme` + global `@SecurityRequirement` through an `OpenApiCustomizer`) (AC-1)
  - files: oms-core/src/main/java/org/example/oms/config/OpenApiSecurityConfig.java, oms-core/src/test/java/org/example/oms/integration/ApiAuthenticationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.ApiAuthenticationIntegrationTest'` passes
- [x] **T-13** Run the whole oms-core suite: the MockMvc tests without the security chain (decision D4), the Kafka and scheduler principal tests and the ArchUnit rules stay green (AC-8)
  - files: (none expected; fix only what the run shows, within the design)
  - verify: `cd oms-core && ./gradlew check` passes
- [x] **T-14** Write `ClientCredentialsTokenProviderTest` (`#fetchesOnceAndCachesUntilExpiry`, `#refetchesAfterExpiry`, `#sendsBasicClientAuthentication`; JDK `HttpServer` as token endpoint) (failing), then add `ClientCredentialsTokenProvider` and the `streaming.oms.auth.{token-uri,client-id,client-secret}` properties (AC-6)
  - files: oms-streaming-service/src/main/java/org/example/streaming/client/ClientCredentialsTokenProvider.java, oms-streaming-service/src/test/java/org/example/streaming/client/ClientCredentialsTokenProviderTest.java, oms-streaming-service/src/main/resources/application.yml
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.client.ClientCredentialsTokenProviderTest'` passes
- [x] **T-15** Write `OmsQueryClientTest#snapshotCallsCarryTheBearerToken` and `#a401RefreshesTheTokenAndRetriesOnce` (failing), then add `BearerTokenExchangeFilter` and apply it in `OmsQueryClient`'s `WebClient.Builder`; a token-fetch failure logs ERROR with the token URI, never the secret (AC-6)
  - files: oms-streaming-service/src/main/java/org/example/streaming/client/BearerTokenExchangeFilter.java, oms-streaming-service/src/main/java/org/example/streaming/client/OmsQueryClient.java, oms-streaming-service/src/test/java/org/example/streaming/client/OmsQueryClientTest.java
  - verify: `cd oms-streaming-service && ./gradlew check` passes (OmsQueryClientTest included)
- [x] **T-16** Add the Keycloak realm export (realm `oms`; client scope `oms-core-audience`; client `oms-ui` public with PKCE S256; confidential service-account clients `oms-streaming-service` and `oms-dev-tools` with `${ENV:default}` secrets and a hardcoded `preferred_username`; user `trader-1`; access token 300 s, SSO session 10 h) (AC-5, AC-6, AC-7)
  - files: oms-core/keycloak/oms-realm.json
  - verify: `node -e "JSON.parse(require('fs').readFileSync('oms-core/keycloak/oms-realm.json','utf8'))"` exits 0, and the file names realm `oms`, the three clients and user `trader-1`
- [x] **T-17** Add the `keycloak` service to the root docker-compose.yml and wire `OMS_AUTH_*` into `oms-core` and `oms-query` (issuer, JWKS URI, `depends_on: keycloak`), `streaming-service` (token URI, client id, secret) and `oms-ui` (authority, client id) (AC-5, AC-6, AC-7)
  - files: docker-compose.yml
  - verify: `docker compose config --quiet` exits 0; after `docker compose up -d keycloak` the container is healthy, `http://localhost:8180/realms/oms/.well-known/openid-configuration` returns issuer `http://localhost:8180/realms/oms`, and a client-credentials POST as `oms-dev-tools` returns a token with `aud` containing `oms-core` and `preferred_username` = `oms-dev-tools`
- [x] **T-18** Extend `ConfigControllerTest` (failing: `/api/config` carries `auth.authority`, `auth.clientId`, `auth.scope`), then add the `auth` block to the oms-ui server's `ConfigController` and the `oms.ui.auth.*` properties (AC-7)
  - files: oms-ui/src/main/java/org/example/omsui/controller/ConfigController.java, oms-ui/src/test/java/org/example/omsui/controller/ConfigControllerTest.java, oms-ui/src/main/resources/application.yml
  - verify: `cd oms-ui && ./gradlew test --tests 'org.example.omsui.controller.ConfigControllerTest'` passes
- [x] **T-19** Add `oidc-client-ts` to oms-ui, write `AuthService.test.ts` (`#redirectsToSignInWithoutAUser`, `#completesTheCallbackAndRestoresThePath`, `#returnsTheStoredTokenWhileValid`; `UserManager` mocked) (failing), then add `AuthService.ts` and the optional `auth` field on `ConfigService.AppConfig` (AC-7)
  - files: oms-ui/frontend/package.json, oms-ui/frontend/package-lock.json, oms-ui/frontend/src/services/AuthService.ts, oms-ui/frontend/src/services/AuthService.test.ts, oms-ui/frontend/src/services/ConfigService.ts
  - verify: `cd oms-ui/frontend && npm test -- src/services/AuthService.test.ts` passes
- [x] **T-20** Write `ApiClient.test.ts` (`#sendsTheAccessToken`, `#signsInAgainOnce401`) (failing), then make `ApiClient`'s interceptors use `AuthService` (bearer header; one `signInAgain()` per burst of 401s, error rejected) and delete `AuthTokenService.ts` and its test (AC-7)
  - files: oms-ui/frontend/src/services/ApiClient.ts, oms-ui/frontend/src/services/ApiClient.test.ts, oms-ui/frontend/src/services/AuthTokenService.ts, oms-ui/frontend/src/services/AuthTokenService.test.ts
  - verify: `cd oms-ui/frontend && npm test -- src/services/ApiClient.test.ts` passes
- [x] **T-21** Write `App.auth.test.tsx` (`#showsSigningInUntilAuthenticated`, `#showsUserNameAndNoAuthorizeButton`) (failing), then gate `App.tsx` on `ConfigService.getConfig()` + `AuthService.ensureSignedIn()`, show the user name and "Sign out", and delete `AuthorizeModal.tsx`, `.scss` and `.test.tsx` (AC-7)
  - files: oms-ui/frontend/src/App.tsx, oms-ui/frontend/src/App.auth.test.tsx, oms-ui/frontend/src/components/AuthorizeModal.tsx, oms-ui/frontend/src/components/AuthorizeModal.scss, oms-ui/frontend/src/components/AuthorizeModal.test.tsx
  - verify: `cd oms-ui/frontend && npm test` passes, and no source file still imports `AuthTokenService` or `AuthorizeModal`
- [x] **T-22** Add `oms-core/scripts/OmsAuth.psm1` (`Get-OmsToken`, `Get-OmsAuthHeader`; client `oms-dev-tools`, secret from `OMS_DEV_TOOLS_CLIENT_SECRET` else the dev default) and send its header on every `/api/command/**` and `/api/query/**` call of `lgtm-smoke-test.ps1` and `instrumentation-overhead.ps1`; each waits for Keycloak's well-known URL first (AC-1)
  - files: oms-core/scripts/OmsAuth.psm1, oms-core/scripts/lgtm-smoke-test.ps1, oms-core/scripts/instrumentation-overhead.ps1
  - verify: after `docker compose up -d --build` (keycloak, oms-core, oms-query, streaming-service, oms-ui rebuilt), `powershell -File oms-core/scripts/lgtm-smoke-test.ps1` exits 0
- [x] **T-23** Send the token from `query-service-smoke-test.ps1` (including its "POST is 404" check) and add the checks "8093 search with token 200", "8093 search without token 401", "8090 and 8093 /actuator/health without token 200" (AC-5)
  - files: oms-core/scripts/query-service-smoke-test.ps1
  - verify: `powershell -File oms-core/scripts/query-service-smoke-test.ps1` exits 0 against the compose stack
- [x] **T-24** Add `oms-core/scripts/auth-smoke-test.ps1`: create an order with a dev-tools token, subscribe with `tools/rsc-0.9.1.jar` (`--stream --route orders.stream`, `includeSnapshot: true`, filtered on that `clOrdId`), assert the order arrives and oms-core logs no `unauthorized` for `oms-streaming-service` (AC-6)
  - files: oms-core/scripts/auth-smoke-test.ps1
  - verify: `powershell -File oms-core/scripts/auth-smoke-test.ps1` exits 0 against the compose stack
- [x] **T-25** Give `order-generator.ipynb` a first token cell (`OMS_TOKEN_URI`, `OMS_CLIENT_ID`, `OMS_CLIENT_SECRET` with dev defaults, a shared `HEADERS` used by every request), and give `orders.http` and `lifecycle.http` a leading `# @name token` client-credentials request, `Authorization: Bearer {{token.response.body.access_token}}` on every request and an explanatory header comment
  - files: oms-core/scripts/order-generator.ipynb, tools/api-templates/orders.http, tools/api-templates/lifecycle.http
  - verify: `node -e "JSON.parse(require('fs').readFileSync('oms-core/scripts/order-generator.ipynb','utf8'))"` exits 0 and every `requests.` call in it passes `headers=HEADERS`; in each `.http` file the count of `Authorization: Bearer` lines equals the number of requests other than the token request
- [x] **T-26** Add the test-scope `DevTokenClient` (java.net.http, client credentials, cached until expiry − 30 s; `OMS_LOAD_TOKEN_URI`, `OMS_LOAD_CLIENT_ID`, `OMS_LOAD_CLIENT_SECRET` with dev defaults) and send its header on `LoadSuiteRunnerTest`'s order creation and order reads; `PrometheusSnapshot` stays token-less here (SPEC-0098 adds the ops token)
  - files: oms-core/src/test/java/org/example/oms/load/DevTokenClient.java, oms-core/src/test/java/org/example/oms/load/LoadSuiteRunnerTest.java
  - verify: `cd oms-core && ./gradlew compileTestJava` passes, and against the compose stack `OMS_LOAD_SUITE=true OMS_LOAD_ORDERS=50 ./gradlew test --tests 'org.example.oms.load.LoadSuiteRunnerTest'` passes with no 401
- [x] **T-27** Extend SPEC-0110's Playwright journey with sign-in (redirect to Keycloak, `#username` = `trader-1`, `#password` = `OMS_E2E_PASSWORD` else `trader-1`, wait for the blotter) and assert the FILLED order's history shows `.history-principal` = `trader-1` (AC-7)
  - files: oms-ui/frontend/e2e/ (SPEC-0110's journey spec and its Playwright global setup)
  - verify: `cd oms-ui/frontend && npm run e2e` passes against the compose stack (MARKET BUY → FILLED, principal `trader-1`)
- [x] **T-28** Update the knowledge base: order-event.md, command-log.md, command-api.md, query-api.md, UC-011-work-in-admin-ui.md, NFR-003-auditability.md, local-docker-stack.md, exception-handling.md (`urn:oms:error:unauthorized`), and add ADR-nnn-development-identity-provider.md (next free number at implementation time) with its row in decisions/index.md
  - files: oms-knowledge-base/domain/model/order-event.md, oms-knowledge-base/domain/model/command-log.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/domain/interfaces/query-api.md, oms-knowledge-base/capabilities/use-cases/UC-011-work-in-admin-ui.md, oms-knowledge-base/capabilities/non-functional-requirements/NFR-003-auditability.md, oms-knowledge-base/infrastructure/local-docker-stack.md, oms-knowledge-base/framework/exception-handling.md, oms-knowledge-base/architecture/decisions/ADR-nnn-development-identity-provider.md, oms-knowledge-base/architecture/decisions/index.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0, and none of the listed pages still says the REST principal is null until authentication
- [x] **T-29** Document authentication, getting a dev token and `OmsAuth.psm1` in oms-core/README.md
  - files: oms-core/README.md
  - verify: oms-core/README.md has an authentication section naming Keycloak on port 8180, client `oms-dev-tools` and `OmsAuth.psm1`
- [x] **T-30** Run spec verify
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0097` exits 0

- [x] **T-31** (added in verify, review finding) Give mission-control's `OmsClient` a client-credentials token: `OmsClient.test.ts` (`#sendsTheTokenOnCreateAndQueryButNotOnHealth`, `#refetchesTheTokenOnceAfterA401`, `#reportsAnUnreachableTokenEndpointAsAFailedCreate`, `#readsTheDevDefaultsFromTheEnvironment`), then `ClientCredentialsTokens` and its wiring in `index.ts` and `ai/routes.ts`; document it in mission-control/README.md and oms-knowledge-base/tools/mission-control.md (AC-1 consumers, P-04)
  - files: mission-control/src/server/oms/ClientCredentialsTokens.ts, mission-control/src/server/oms/OmsClient.ts, mission-control/src/server/index.ts, mission-control/src/server/ai/routes.ts, mission-control/test/server/OmsClient.test.ts, mission-control/test/support/stubHttp.ts, mission-control/README.md, oms-knowledge-base/tools/mission-control.md
  - verify: `cd mission-control && npm run typecheck && npm test` passes

## Notes

- Implementation order (batch brief): this ticket runs after SPEC-0104 and directly before SPEC-0098.
  It assumes 0106, 0108, 0109, 0102, 0103, 0104 and 0110 are done (design assumptions A1–A6):
  orders in tests and scripts use the seeded accounts (`ACC-SMOKE`, `load-account`, `ACC-PERF`, …)
  and venue XSIM; oms-ui runs on Vite/Vitest with the Playwright journey under `oms-ui/frontend/e2e/`.
- Requester decisions honoured: authenticate-only (no roles, no 403; SPEC-0098 adds them); the
  principal is not added to Avro messages; the developer-cockpit API Explorer is out of scope (a
  separate ticket) and will get 401 until then.
- The load suite keeps its token-less `/actuator/prometheus` scrape here; SPEC-0098 gives it an ops
  token. The simulator needs nothing (it reaches oms-core over Kafka).
- Between T-2 and T-7 the security starter is on the classpath without the filter chain; only each
  task's own test is expected green until T-13 runs the whole oms-core suite.
- Deviations, recorded in design.md ("Changed during implementation"): T-6/T-7 use Nimbus
  `JWKSourceBuilder` (cacheForever + rateLimited) and a non-rethrowing failure handler; T-16 puts the
  audience mappers on the clients (no shared client scope) and drops `profile` from the service
  clients' default scopes; T-25's notebook uses `auth_headers()` instead of `HEADERS`, and
  `oms-core/rest.http` was migrated too; T-27 also reads `OMS_E2E_USER` (default `trader-1`).
- T-22 to T-27 need the compose stack rebuilt with Keycloak (`docker compose up -d --build`). No task
  needs a commit or a human step.
