# Verification — SPEC-0097: Authenticate the command and query APIs

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Unit and integration tests ran in the latest `spec verify` (oms-core `build/test-results/{test,integrationTest}`,
oms-streaming-service `build/test-results/test`, oms-ui `evidence/oms-ui-1.log`), none failed or
skipped. The compose-stack runs were made after the last image rebuild (2026-12-06) and saved in `evidence/compose-*.log`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | No token → 401 `WWW-Authenticate: Bearer` on command, query, admin and metamodel APIs; nothing written | `ApiAuthenticationIntegrationTest#withoutATokenEveryApiAnswers401AndNothingIsWritten` (real chain, `springSecurity()`; counts `command_log`, `orders`, `order_events` for the `clOrdId`); `SecurityConfigWebTest#apiPathsNeedAuthenticationAndOpenPathsDoNot` (incl. unmapped `/api/x`, open docs and health) | PASS |
| AC-2 | Expired, wrong issuer, wrong audience, tampered, not-a-JWT → 401, nothing written | `ApiAuthenticationIntegrationTest#invalidTokensAreRefusedAndNothingIsWritten` (5 parameterized cases, `error="invalid_token"`); `OmsJwtAuthenticationConverterTest` (3, incl. `#aNameLongerThanThePrincipalColumnIsRefused`); `JwtDecoderCachingTest#issuerAudienceExpiryAndSignatureAreChecked` | PASS |
| AC-3 | `trader-1` create + cancel: REST rows carry `principal = trader-1`, also in the events and commands views | `ApiAuthenticationIntegrationTest#restCommandsRecordTheTokenPrincipal` (create, accept, cancel request; every `order_events` and `command_log` row; both query views); `CommandControllerWebMvcTest#restOriginCarriesTheAuthenticatedPrincipal`; `EventMetadataIntegrationTest#restAndSchedulerCommandsCarryTheirOrigin` (REST through the chain, `it-metadata-user`) | PASS |
| AC-4 | Spoofed body property and headers ignored | `ApiAuthenticationIntegrationTest#aSpoofedPrincipalIsIgnored` (`principal` at top level and in `order`, `X-Principal`, `producer`; stored principal `trader-1` in both tables) | PASS |
| AC-5 | Query service: 200 with token, 401 without; health open on both | `QueryProfileIntegrationTest#queryServiceNeedsATokenButHealthDoesNot`; `ApiAuthenticationIntegrationTest#actuatorHealthNeedsNoToken`; against Keycloak: `evidence/compose-query-service-smoke-test.log` (10/10: 8093 search 200 with / 401 without, health 200 on 8090 and 8093) | PASS |
| AC-6 | Streaming snapshot calls carry a client-credentials token; snapshot received | `OmsQueryClientTest#snapshotCallsCarryTheBearerToken` (both search endpoints), `#a401RefreshesTheTokenAndRetriesOnce`; `ClientCredentialsTokenProviderTest` (4); against the stack: `evidence/compose-auth-smoke-test.log` (5/5: the order is LIVE before subscribing, so only the snapshot can deliver it; it arrives; `oms_api_authentication_failures_total` unchanged at 0; no 401 in the streaming log) | PASS |
| AC-7 | UI signs in at the IdP; `trader-1` submits an order whose events show `principal: trader-1`; 401 → new sign-in | `evidence/compose-e2e.log` (Playwright: redirect to Keycloak, sign in as `trader-1`, header shows `trader-1`, MARKET BUY FILLED, history `.history-principal` = `trader-1`); `AuthService.test.ts` (5), `ApiClient.test.ts#signsInAgainOnce401` (4 tests), `App.auth.test.tsx` (3) in `evidence/oms-ui-1.log`. The expired-token half is proven at unit level only (see Goal Assessment) | PASS |
| AC-8 | Kafka `producer` and scheduler principals unchanged | `EventMetadataIntegrationTest#kafkaCommandCarriesHeaderMetadata` (`sim-1`-style producer, KAFKA) and `#restAndSchedulerCommandsCarryTheirOrigin` (`oms-core:expiry`, `oms-core:end-of-day`, SCHEDULER), run with the security chain active | PASS |
| AC-9 | Cached keys keep serving while the IdP is down; keys never fetchable → 401 not 500 | `JwtDecoderCachingTest#cachedKeysServeTokensWhileTheIssuerIsDown` (production decoder; 5 decodes → 1 JWKS fetch; issuer stopped → a new token still decodes, count still 1); `SecurityConfigWebTest#unreachableKeysAnswer401Not500` (401, detail "signing keys could not be fetched", counter `reason=unavailable` +1). A mutation (dropping `setRethrowAuthenticationServiceException(false)`) makes the latter fail | PASS |

Also kept working with a token (requester's list), all against the rebuilt stack:
`evidence/compose-lgtm-smoke-test.log` (94 checks, exit 0),
`instrumentation-overhead.ps1` (imports `OmsAuth.psm1`, both POSTs send the header),
the load suite `evidence/compose-load-suite.log` (50 orders, pass, no 401), mission-control
`evidence/compose-mission-control-e2e.log` (100/100 FILLED, 0 create errors), and the
`.http` templates and notebook (token request, `Authorization` on every request).

## Goal Assessment

The goal is to know who sent every REST command and to refuse anonymous API calls. The command, query,
admin and metamodel APIs now answer 401 without a valid JWT from the configured issuer and audience
(AC-1, AC-2, AC-5), and every REST event and command-log row records the token's caller, which the
body or headers cannot override (AC-3, AC-4). Every in-repo caller that the requester listed was
migrated and shown working on the real stack: oms-ui with a real sign-in, the streaming service with
client credentials, the scripts, the load suite, the templates and the notebook. mission-control was
not on that list and was found in review; it is migrated too.

Gaps, on purpose or noted:
- Authorization (roles, 403) is SPEC-0098, as the requester decided.
- The developer-cockpit API Explorer will get 401 until its own ticket (out of scope by requester
  decision).
- The expired-token → new sign-in path in the UI is proven by unit tests (`ApiClient.test.ts`) and not
  in the browser journey, because a token cannot expire inside the e2e run without a 5-minute wait.
- The dev identity provider ships default secrets (see Follow-ups); they are compose-only defaults,
  overridable by environment variables.

## Policy Review

Checked against the whole change set: the working tree plus the maintainer's WIP commits a703700
and 0108c2a. The automated policy check from before those commits (`spec check --base 9a54f48`,
`evidence/policy-check-since-9a54f48.log`) passes: its R09 warnings are the env-overridable dev
secrets, and its R10 warnings are recorded in design.md D1–D5 and "Build changes".

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `bearerAuth` added only to `oms-contracts/src/main/openapi/oms-{cmd,query}-api.yml`; `CommandBaseContractTest#bothApisRequireBearerAuth` |
| P-02 | Specification before code, generated models only | PASS | Security scheme in the specs first (T-1); no hand-written API models |
| P-03 | Never edit generated code | PASS | No file under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | Models unchanged (additive); version bumps 3.7.0→3.8.0 and 3.0.0→3.1.0. Requiring a token is BREAKING for callers, marked in the proposal; every in-repo caller is migrated, mission-control included after review (it was missing from the proposal's consumer list, recorded in design.md). developer-cockpit is an out-of-repo follow-up by requester decision |
| P-05 | Every state change is recorded in the event log | PASS | No new state change; the principal flows into the existing `order_events.principal` |
| P-06 | Kafka only through the transactional outbox | PASS | No new publishing; the principal is not added to Avro (requester decision) |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change; the existing `principal varchar(255)` columns are used (a longer name is refused with 401) |
| P-08 | Concurrency and idempotency are explicit | PASS | Command path unchanged apart from the origin's principal; token caches are thread-safe (`Mono.cache`, a shared pending promise) |
| P-09 | Commands and queries stay separate | PASS | Same filter chain on both APIs; no new cross-path calls |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed |
| P-11 | Layering and conventions | PASS | Security in `org.example.oms.config`, `RestPrincipal` in `api`; ArchUnit rules pass in oms-core `check` with no list widened |
| P-12 | Jackson 3 only | PASS | `ProblemAuthenticationEntryPoint` uses `tools.jackson` `JsonMapper` |
| P-13 | Errors and validation follow the framework specs | PASS | 401 is RFC 7807 `urn:oms:error:unauthorized` plus `WWW-Authenticate` (`ProblemAuthenticationEntryPointTest`); documented in exception-handling.md |
| P-14 | Test first, every AC proven by an automated test | PASS | Every AC maps to a passing test above; compose evidence saved in `evidence/compose-*.log` |
| P-15 | Observability | PASS | `oms.api.authentication.failures{reason}` counter; WARN on unavailable keys, DEBUG otherwise; the token is never logged |
| P-16 | Security | PASS | Local JWT validation (issuer, audience, expiry, signature); no secret in a log; dev secrets are `${ENV:default}` in compose, the realm export and the streaming `application.yml` (Follow-up: require them outside dev) |
| P-17 | Simplicity and dependencies | PASS | Three dependencies, each recorded: Boot's resource-server starter and spring-security-test (BOM), `oidc-client-ts` (Apache-2.0), the Keycloak image; the streaming and mission-control token clients are hand-written to avoid oauth2-client's WebFlux security |
| P-18 | Modules build standalone | PASS | Each module's `check`/`npm test` in `spec verify` |
| P-19 | Documentation follows behaviour | PASS | KB: command-api, query-api, order-event, command-log, UC-011, NFR-003, local-docker-stack, exception-handling, admin-ui, tools/mission-control, ADR-007; READMEs of oms-core, oms-ui, mission-control; okf-check 0 errors |

## Independent Review

spec-reviewer verdict on the first pass: NOT MET, with one blocking finding. Each finding and how it was resolved:

1. **[blocking] mission-control calls the API without a token.** Fixed: `ClientCredentialsTokens`
   (client `oms-dev-tools`, cached until expiry − 30 s, one retry on 401), wired into `OmsClient`
   for creates and the investigation's query calls; `OmsClient.test.ts` (4 tests, written first and
   seen red); mission-control added to the ticket's modules (T-31); README and
   `oms-knowledge-base/tools/mission-control.md` updated. A 100-order run on the stack passes
   (`evidence/compose-mission-control-e2e.log`).
2. **[major] admin-ui.md and oms-ui docs describe the deleted AuthorizeModal / AuthTokenService.**
   Fixed in `oms-knowledge-base/ui/admin-ui.md` (component and service sections, header description,
   wireframe, button tables), `oms-ui/README.md`, `oms-ui/docs/ARCHITECTURE.md` (incl. the diagram),
   `OMS_ADMIN_UI_README.md` and `QUICKSTART_OMS_UI.md`. The first fix missed the header, wireframe
   and troubleshooting lines. The re-review caught them, and no doc now mentions an Authorize dialog.
3. **[minor] `OrderEvent.principal` Javadoc outdated.** Fixed.
4. **[minor] `/v3/api-docs.yaml` not open.** Fixed: added to `OPEN_PATHS`, and covered in
   `SecurityConfigWebTest#apiPathsNeedAuthenticationAndOpenPathsDoNot`.
5. **[minor] `depends_on` does not wait for Keycloak's healthcheck.** The design text was wrong; it now says
   so. Not waiting is harmless because JWKS fetching is lazy and an early request gets a 401.
   The smoke scripts retry token fetches for up to 120 s.
6. **[minor] Evidence gaps.** Fixed: compose outputs saved under `evidence/`. The policy check
   was also run from before the WIP commits (`evidence/policy-check-since-9a54f48.log`, PASS). `spec verify` re-run
   after the last change.
7. **[minor] Dev secret default in the streaming `application.yml`.** The design accepted it. It is a
   Follow-up for deployments outside dev.
8. **[minor] `?loadHarness` lost after the sign-in callback.** Fixed: `App` decides between the app and
   the harness after `AuthGate` resolves; `App.auth.test.tsx#opensTheLoadHarnessWhenSignInRestoresItsUrl`.
9. **[minor] A principal longer than 255 characters would fail the insert.** Fixed: refused with 401;
   `OmsJwtAuthenticationConverterTest#aNameLongerThanThePrincipalColumnIsRefused` (red first).

**Re-review** (spec-reviewer, after the fixes): MET. Findings 1–6, 8 and 9 were confirmed fixed, and 7 stays
an accepted follow-up. The re-review raised two new items:
- *[major] remaining Authorize mentions in the UI docs*: fixed as described in item 2 above.
- *[minor] mission-control `OmsClient.orderEvents` throws when the token endpoint is unreachable*:
  not changed. It threw on an unreachable oms-core before this ticket, so its contract is the same,
  and the AI tool call reports the error.

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-06T07:15Z, result **pass**, after the last change (re-review doc fixes included; Gradle reused the 07:10Z run's up-to-date test results, since no code changed between the runs).
- Policy check: PASS, 0 errors; 1 warning (R10 P-17, oms-ui `package.json`: `oidc-client-ts`, recorded as D3). Its scope is HEAD, because the maintainer committed WIP in a703700/0108c2a. The full-scope check since 9a54f48 is in `evidence/policy-check-since-9a54f48.log`: PASS. Its R09 warnings are only the env-overridable dev secrets, and its R10 warnings are recorded in design.md.
- Modules (ticket modules plus consumers):
  - oms-contracts `check` 0;
  - oms-core `check` 0 (769 s; 936 unit + 454 integration tests, 0 failures);
  - oms-streaming-service `check` 0;
  - oms-exchange-simulator `check` 0;
  - oms-price-service `check` 0;
  - oms-ui `npm test` 0 and gradle `check` 0;
  - mission-control `npm run typecheck` 0 and `npm test` 0.
- Compose stack (rebuilt oms-core, oms-query, streaming-service and oms-ui; Keycloak 26.4), all exit 0: `compose-auth-smoke-test.log`, `compose-query-service-smoke-test.log`, `compose-lgtm-smoke-test.log`, `compose-e2e.log`, `compose-load-suite.log`, `compose-mission-control-e2e.log`.

## Follow-ups

- developer-cockpit API Explorer (and its `cockpit.yaml` calls to oms-core) need a token: a separate
  ticket, by requester decision.
- SPEC-0098: roles/authorization, and an ops token for the load suite's `/actuator/prometheus` scrape.
- Outside dev, require `OMS_AUTH_CLIENT_SECRET` (streaming) and the realm secrets instead of the dev
  defaults (fail at start-up rather than fall back).

## Verdict

Verdict: GOAL MET
