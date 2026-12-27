# Tasks — SPEC-0130: Serve user entitlements from oms-core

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

- [x] **T-1** Add GET /me and UserEntitlementsDto to the query API and regenerate (AC-1)
  - files: oms-contracts/src/main/openapi/oms-query-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes and `cd oms-core && ./gradlew openApiGenerateQuery` produces `build/generated/src/main/java/org/example/common/api/MeApi.java`
- [x] **T-2** Give admin access and command types one home: SecurityConfig.ADMIN_ROLE, CommandAuthorizer.allows/allowedTypes/isAdmin, test first (AC-1, AC-2, AC-3)
  - files: oms-core/src/main/java/org/example/oms/config/SecurityConfig.java, oms-core/src/main/java/org/example/oms/security/CommandAuthorizer.java, oms-core/src/test/java/org/example/oms/security/CommandAuthorizerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.security.CommandAuthorizerTest' --tests 'org.example.oms.config.SecurityConfigWebTest'` passes
- [x] **T-3** Serve /api/query/me from UserQueryController, test first (AC-1, AC-2, AC-4)
  - files: oms-core/src/main/java/org/example/oms/api/UserQueryController.java, oms-core/src/test/java/org/example/oms/api/UserQueryControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.UserQueryControllerWebMvcTest'` passes
- [x] **T-4** Prove the answer matches enforcement over the real filter chain for all 16 role sets, and 401 without a token (AC-3, AC-4)
  - files: oms-core/src/test/java/org/example/oms/security/EntitlementsMatchEnforcementWebTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.security.EntitlementsMatchEnforcementWebTest'` passes
- [x] **T-5** Check the query service serves the same answer (AC-5)
  - files: oms-core/src/test/java/org/example/oms/integration/QueryProfileIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.QueryProfileIntegrationTest'` passes
- [x] **T-6** oms-ui: entitlements from the answer: rewrite entitlements.ts, add OMSApiService.getMyEntitlements, test first (AC-6, AC-9)
  - files: oms-ui/frontend/src/services/entitlements.ts, entitlements.test.ts, OMSApiService.ts, OMSApiService.test.ts
  - verify: `cd oms-ui/frontend && npx vitest run src/services/entitlements.test.ts src/services/OMSApiService.test.ts` passes
- [x] **T-7** oms-ui: App fetches the entitlements on start and user change, denies on failure, test first (AC-6, AC-7, AC-8)
  - files: oms-ui/frontend/src/App.tsx, App.entitlements.test.tsx, App.auth.test.tsx, testing/signedInAuthService.ts
  - verify: `cd oms-ui/frontend && npx vitest run src/App.entitlements.test.tsx src/App.auth.test.tsx` passes
- [x] **T-8** oms-ui: remove token role reading and the rolesClaim setting (AC-9)
  - files: oms-ui/frontend/src/services/tokenRoles.ts (+test, deleted), services/AuthService.ts (+test), oms-ui/src/main/java/org/example/omsui/controller/ConfigController.java, oms-ui/src/main/resources/application.yml, oms-ui/src/test/java/org/example/omsui/controller/ConfigControllerTest.java
  - verify: `cd oms-ui/frontend && npx vitest run && npx tsc --noEmit -p . && npm run lint` pass, and `cd oms-ui && ./gradlew test --tests '*ConfigControllerTest'` passes
- [x] **T-9** Update the knowledge base and oms-ui README
  - files: oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/architecture/context/oms-core.md, oms-knowledge-base/capabilities/actors/operations-user.md, trader.md, oms-ui/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-10** Run spec verify (AC-10)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0130` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
