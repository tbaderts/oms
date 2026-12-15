# Tasks — SPEC-0129: Show oms-ui features by role entitlements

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

Frontend commands run in `oms-ui/frontend`; `npx vitest run <file>` runs one test file. Server
commands run in `oms-ui`.

- [x] **T-1** Add `services/tokenRoles.ts#rolesFromToken(token, path)`: write the failing tests "reads the roles at realm_access.roles", "reads the roles at a configured path, e.g. resource_access.oms.roles" and "gives no roles, without throwing, for a missing claim, a non-list, a non-object on the path, a malformed token or an empty path", implement, make them green (AC-4, AC-6)
  - files: oms-ui/frontend/src/services/tokenRoles.ts, oms-ui/frontend/src/services/tokenRoles.test.ts
  - verify: `npx vitest run src/services/tokenRoles.test.ts` passes
- [x] **T-2** Add `AuthSettings.rolesClaim` (default `realm_access.roles`) and `AuthService.getRoles()`: write the failing test "getRoles follows the configured roles claim and defaults to realm_access.roles" (no user or an expired one gives []), implement, make it green (AC-6, AC-4)
  - files: oms-ui/frontend/src/services/AuthService.ts, oms-ui/frontend/src/services/AuthService.test.ts
  - verify: `npx vitest run src/services/AuthService.test.ts` passes
- [x] **T-3** Serve `auth.rolesClaim` from oms-ui's `/api/config` (`oms.ui.auth.roles-claim: ${OMS_SECURITY_ROLES_CLAIM:realm_access.roles}`): extend `ConfigControllerTest` for the default and an overridden value first, then implement (AC-6)
  - files: oms-ui/src/main/java/org/example/omsui/controller/ConfigController.java, oms-ui/src/main/resources/application.yml, oms-ui/src/test/java/org/example/omsui/controller/ConfigControllerTest.java
  - verify: `./gradlew test --tests '*ConfigControllerTest'` (in oms-ui) passes
- [x] **T-4** Add `services/entitlements.ts` (`Feature`, `FEATURE_ROLES`, `isEntitled`) and `getRoles` in `testing/signedInAuthService.ts` (default: all OMS roles; `module(roles?)`): write the failing test "each feature needs its oms-core role; orders and executions need none", implement, make it green (AC-1, AC-2, AC-3)
  - files: oms-ui/frontend/src/services/entitlements.ts, oms-ui/frontend/src/services/entitlements.test.ts, oms-ui/frontend/src/testing/signedInAuthService.ts
  - verify: `npx vitest run src/services/entitlements.test.ts` passes
- [x] **T-5** Show only the entitled tabs and views in `App.tsx`: write the failing tests in `App.entitlements.test.tsx` (a trader, ops, both roles, no OMS role), implement, make them green (AC-1, AC-2, AC-3, AC-4)
  - files: oms-ui/frontend/src/App.tsx, oms-ui/frontend/src/App.entitlements.test.tsx
  - verify: `npx vitest run src/App.entitlements.test.tsx` passes
- [x] **T-6** Follow role changes: write the failing test "losing oms-ops on renewal hides the ops tabs and shows Orders", implement the `onUserChanged` roles update and the fallback effect, make it green (AC-5)
  - files: oms-ui/frontend/src/App.tsx, oms-ui/frontend/src/App.entitlements.test.tsx
  - verify: `npx vitest run src/App.entitlements.test.tsx` passes
- [x] **T-7** Run the whole oms-ui suite, lint and type check (AC-7)
  - files: none
  - verify: `npm test`, `npm run lint` (0 errors) and `npx tsc --noEmit -p tsconfig.json` all exit 0
- [x] **T-8** Update the knowledge base: `ui/admin-ui.md` §1, `capabilities/admin-ui.md`, `capabilities/actors/operations-user.md`, `capabilities/actors/trader.md` (AC-1, AC-2, AC-6)
  - files: oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/capabilities/admin-ui.md, oms-knowledge-base/capabilities/actors/operations-user.md, oms-knowledge-base/capabilities/actors/trader.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` (from the repository root) reports 0 errors
- [x] **T-9** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0129` exits 0

## Notes

- T-5 and T-6 depend on T-2 and T-4. The duplicated rules are removed later by SPEC-0130.
- T-4: the shared test helper `testing/signedInAuthService.ts` signs in a user holding every OMS role
  by default, so the existing app-shell tests keep every tab. `renewWithRoles` lets a test change the
  roles and fire `onUserChanged`.
- T-7: `App.auth.test.tsx` has its own AuthService mock; it gained `getRoles`. No assertion changed.
  `ConfigControllerTest`'s expected `auth` map gained `rolesClaim`, which is AC-6's assertion.
