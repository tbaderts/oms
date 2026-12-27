# Design — SPEC-0130: Serve user entitlements from oms-core

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**oms-core enforces two kinds of rule (SPEC-0097, SPEC-0098).**
- **Command types.** Each type's registry entry declares its roles (`service/command/CommandRegistrations`,
  `CommandType#roles()`). `security/CommandAuthorizer.authorize(command, caller)` lets a command
  through when the caller holds one of them; `held(caller)` maps the caller's authorities to
  `OmsRole`s. It is called by `CommandController` before dispatch.
- **Admin operations.** `config/SecurityConfig` requires `OmsRole.OPS` on `ADMIN_PATHS`
  (`/api/query/admin/**`, `/api/command/admin/**`) and on the operator actuator paths.

Queries are open to any authenticated caller. The roles come from the token claim
`oms.security.roles-claim` (`TokenRolesConverter`), and the caller's name from
`OmsJwtAuthenticationConverter` (`preferred_username`, else `sub`). `CommandRegistrations` and
`CommandAuthorizer` have no `@Profile`, so the `query`-profile query service has them too; only
the command and admin controllers are `@Profile("!query")`.

**oms-ui copies those rules (SPEC-0129).**
- `services/entitlements.ts` maps features to role names.
- `services/tokenRoles.ts` decodes the access token at the claim path
  `AuthService.configure` received as `auth.rolesClaim`.
- `AuthService.getRoles()` returns those roles.
- `App.tsx` holds `roles` in state, refreshes them on `onUserChanged`, and gates the Order Entry,
  Outbox and Dead letters tabs, falling back to Orders when a feature is withdrawn.
- oms-ui's backend serves the claim path from `oms.ui.auth.roles-claim` (`ConfigController`,
  `application.yml`).

**Closest examples.**
- The endpoint follows `/api/query/instruments` (SPEC-0123): a tag of its own in
  `oms-query-api.yml`, a generated `*Api` interface, a small controller with no profile
  (`api/InstrumentQueryController`), a standalone `*WebMvcTest`, and a check in
  `QueryProfileIntegrationTest`.
- The agreement test follows `config/SecurityConfigWebTest` (the real filter chain without a
  database) and `security/CommandAuthorizerTest` (the real registry entries with mocked processors).

**Read:** SPEC-0097, SPEC-0098, SPEC-0105 and SPEC-0129; `ui/admin-ui.md` (Tabs by role);
`architecture/context/oms-core.md`.

## Approach

### oms-core

1. **The rule's single home stays where it is enforced.**
   - `SecurityConfig` gains `public static final OmsRole ADMIN_ROLE = OmsRole.OPS;`, and the
     `ADMIN_PATHS` and operator actuator matchers use `ADMIN_ROLE.roleName()`.
   - `CommandAuthorizer` gets one predicate, `static boolean allows(CommandType<?, ?> type,
     Set<OmsRole> held)` (any of the type's roles held). `authorize` uses it, and so does a new
     `public List<String> allowedTypes(Authentication caller)`, which returns the names of the
     registry types it allows, sorted.
   - A new `public static boolean isAdmin(Authentication caller)` on `CommandAuthorizer` returns
     `held(caller).contains(SecurityConfig.ADMIN_ROLE)`.
2. **The controller.** `api/UserQueryController implements MeApi` (generated), with
   `@RequestMapping("/api/query")` and no `@Profile`.
   - `getMe()` reads `SecurityContextHolder.getContext().getAuthentication()` and returns
     `UserEntitlementsDto(user = caller.getName(), commandTypes = authorizer.allowedTypes(caller),
     admin = CommandAuthorizer.isAdmin(caller))`.
   - The filter chain has already refused a missing token with 401. A caller with no OMS role gets
     an empty list and `false`.

### oms-ui

1. **`services/entitlements.ts`** is rewritten:
   ```ts
   export interface UserEntitlements { user: string; commandTypes: string[]; admin: boolean }
   export const NO_ENTITLEMENTS: UserEntitlements = { user: '', commandTypes: [], admin: false };
   export function isEntitled(feature: Feature, e: UserEntitlements): boolean
   ```
   - `orders` and `executions` are always allowed.
   - `orderEntry` is allowed when `e.commandTypes.includes('OrderCreateCmd')`: the command the
     feature sends.
   - `outbox` and `deadLetters` are allowed when `e.admin`.

   The table now says what each feature does, not who may do it.
2. **`OMSApiService.getMyEntitlements(): Promise<UserEntitlements>`** calls `GET /api/query/me`
   through the existing `client()` (bearer token, error mapping).
3. **`App.tsx`:**
   - `roles` becomes `entitlements`, starting at `NO_ENTITLEMENTS`.
   - An effect loads it on mount and again on every `onUserChanged`. A sequence number drops a stale
     answer.
   - A failure is logged with `console.warn` and sets `NO_ENTITLEMENTS` (AC-7).
   - `allowed(feature)` becomes `isEntitled(feature, entitlements)`. The existing withdrawal effect
     (fall back to Orders, unmount the withdrawn view) is unchanged (AC-8).
4. **Removed:**
   - `services/tokenRoles.ts` and its test;
   - `AuthService.getRoles`, `rolesClaim`, `DEFAULT_ROLES_CLAIM` and `AuthSettings.rolesClaim`, with
     their test case;
   - `ConfigController`'s `rolesClaim` and `oms.ui.auth.roles-claim` in `application.yml`;
   - `ConfigControllerTest.WithAnotherRolesClaim`. The expected auth map no longer has `rolesClaim`,
     and a new assertion says so (AC-9).
5. **Test support.** `testing/signedInAuthService.ts` drops its roles (`ALL_OMS_ROLES`,
   `renewWithRoles`) and keeps a `renew()` that fires the user-changed listeners. Tests that render
   `App` mock `OMSApiService.getMyEntitlements`.

### Proposal → code

| What Changes bullet | Where |
|---|---|
| `GET /api/query/me` contract | `oms-query-api.yml`, tag `User`, schema `UserEntitlementsDto` |
| Derived from the enforced rules | `CommandAuthorizer.allows`, `allowedTypes`, `isAdmin`; `SecurityConfig.ADMIN_ROLE` |
| Both profiles | `UserQueryController` without `@Profile` |
| ui decides from the answer | `entitlements.ts`, `OMSApiService.getMyEntitlements`, `App.tsx` |
| ui stops reading token roles | removals listed above |

## Contract Changes

`oms-contracts/src/main/openapi/oms-query-api.yml`, additive:

```yaml
  /me:
    get:
      operationId: getMe
      summary: What the caller may do
      description: |
        The signed-in caller's entitlements (SPEC-0130), derived from the rules oms-core enforces:
        the command types the command API accepts from this caller (each type's roles, SPEC-0098)
        and whether the Admin operations are open to it (the role ADMIN_PATHS require). Any
        authenticated caller; a caller without OMS roles gets no command types and admin false.
        Clients use it to decide what to offer; oms-core still enforces every request.
      tags:
        - User
      responses:
        '200':
          description: The caller's entitlements
          content:
            application/json:
              schema:
                $ref: '#/components/schemas/UserEntitlementsDto'
        '401':
          description: No valid bearer token
...
    UserEntitlementsDto:
      type: object
      description: What the signed-in caller may do (SPEC-0130)
      required: [user, commandTypes, admin]
      properties:
        user:
          type: string
          description: The caller's name, as recorded on its commands (preferred_username, else sub)
        commandTypes:
          type: array
          description: The command types the command API accepts from the caller, sorted by name
          items:
            type: string
        admin:
          type: boolean
          description: Whether the Admin operations (/api/query/admin/**, /api/command/admin/**) are open to the caller
```

- **Compatibility (P-04):** a new path and a new schema; no existing operation changes.
- **Generated classes:** oms-core's `openApiGenerateQuery` produces `org.example.common.api.MeApi`,
  and oms-contracts publishes `org.example.common.model.query.UserEntitlementsDto`.
- **oms-ui's own config endpoint** (not a contract in oms-contracts) loses `auth.rolesClaim`. Its only
  reader is oms-ui's frontend, changed in the same ticket.

## Data & Persistence

None: nothing is stored. The answer is computed per request from the token and the registry.

## Events & Messaging

None: no events, topics or outbox messages.

## Domain, State & Orchestration

None: no state transitions or commands.
- **Errors.** A missing or invalid token gets the existing 401 problem
  (`ProblemAuthenticationEntryPoint`). There is no 403: any authenticated caller may ask what it may
  do.

## Alternatives & Decisions

- **Derive, don't declare.** The answer is computed from the registry entries and `ADMIN_ROLE` that
  enforcement uses, through the same `allows` predicate.
  - Rejected: a separate feature or permission table in oms-core, which would be a second copy on
    the server.
  - AC-3 pins the agreement over the real filter chain for all 16 role combinations.
- **Answer in command types and an admin flag, not UI features.** oms-core knows commands and
  operations, not tabs. The ui maps each feature to what it uses (Order Entry sends
  `OrderCreateCmd`).
  - Rejected: `features: ["orderEntry", …]` would put the ui's vocabulary in oms-core.
- **Deny by default when the answer is missing.** Only Orders and Executions show.
  - Rejected: falling back to token roles, which the goal excludes and which would bring the copy
    back.
- **One `admin` flag:** one role gates every admin path. Finer fields can be added later.
- **`isAdmin` and `allowedTypes` on `CommandAuthorizer`** keep `held` and `allows` private to the
  class that enforces them.
- **No new dependency or build change.** The generator picks up the new path by its existing
  configuration.
- **Changed during implementation:** the query generator names interfaces by path, not tag
  (`useTags` is off for it), so the interface is `MeApi`.
- **Changed during implementation:** `architecture/context/oms-core.md` has no authorization
  section, so `/api/query/me` is documented in `domain/interfaces/query-api.md` (Caller entitlements,
  next to the role rules), and oms-core.md gets a one-line pointer to it. App tests that make no
  other API call share `testing/entitlements.ts` (`omsApiServiceModule`), so no test reaches the network.

## Risks & Mitigations

- **An authorization change that forgets the endpoint.** It can't happen: the endpoint reads the
  same registry and `ADMIN_ROLE`. A different admin rule written straight into `SecurityConfig`
  would fail AC-3's agreement test.
- **oms-core is down when oms-ui starts.** The tabs shrink to Orders and Executions, and those fail
  too, since oms-core is down. The next user change fetches again. Acceptable, and tested (AC-7).
- **Renewal traffic.** One small GET per token renewal (minutes apart).
- **Deployments that set `OMS_SECURITY_ROLES_CLAIM` for oms-ui.** oms-ui now ignores it; oms-core
  still uses it. Documented in the README and the KB.
- **Older oms-core without `/me`.** It answers 404, which is treated as a failure, so the tabs are
  denied by default. oms-ui and oms-core ship together from this repository.

## Test Strategy

oms-core unit and web tests run with `./gradlew test`; the `@Tag("integration")` tests run with
`integrationTest` (Docker). oms-ui tests are Vitest; oms-ui's backend tests are JUnit.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | web-mvc | `api/UserQueryControllerWebMvcTest#traderGetsItsCommandTypesAndNoAdmin` | A caller with CLIENT and TRADER gets 200, `user`, and `commandTypes` equal to the registry types with CLIENT or TRADER (sorted, includes OrderCreateCmd, excludes ExecutionBustCmd), with `admin` false. |
| AC-2 | web-mvc | `UserQueryControllerWebMvcTest#opsGetsAdminAndItsCommandTypes` | OPS only: `admin` true, the OPS types, no OrderCreateCmd. |
| AC-3 | web (real filter chain) | `security/EntitlementsMatchEnforcementWebTest#answerMatchesWhatIsEnforced` (parameterized over all 16 role subsets) | Uses real JWTs from `TestJwtIssuer` and the real `SecurityConfig`, `CommandAuthorizer` and registry types. `commandTypes` equals the types for which `authorize` does not throw for an `Authentication` with the same roles. `admin` equals "GET of a stub `/api/query/admin/outbox/summary` is not 403". |
| AC-4 | web | `EntitlementsMatchEnforcementWebTest#noTokenIs401` and `UserQueryControllerWebMvcTest#noOmsRoleGetsNothing` | No token gets 401 with `WWW-Authenticate: Bearer`. A token without OMS roles gets 200, an empty list and `false`. |
| AC-5 | integration | `integration/QueryProfileIntegrationTest#servesTheCallersEntitlements` | The query instance's real filter chain answers 200 for an OPS bearer, equal to the primary's answer. |
| AC-6 | unit (component) | `App.entitlements.test.tsx` › "tabs follow the entitlements oms-core serves" (table: client-like, trader-only, ops, none) and › "a token without any roles claim still gets the tabs it is entitled to" | Tab buttons present or absent per answer; the token in the mock has no roles. |
| AC-7 | unit (component) | `App.entitlements.test.tsx` › "when the entitlements can't be fetched only Orders and Executions show" and › "a user change fetches the entitlements again" | A rejected `getMyEntitlements` shows only those tabs and no blocking error. `renew()` triggers a second call, whose answer shows Order Entry. |
| AC-8 | unit (component) | `App.entitlements.test.tsx` › "a withdrawn feature's open tab falls back to Orders" | On Outbox, renew with `admin` false shows Orders and no Outbox tab. |
| AC-9 | web-mvc + unit | `oms-ui ConfigControllerTest` (the auth map has no `rolesClaim`); `services/entitlements.test.ts` › "decides from the answer, not from roles"; tokenRoles.ts and getRoles deleted (compile and lint prove no reference remains) | The config has no claim path, and entitlements depend only on the answer. |
| AC-10 | suite | `spec verify` (oms-contracts, oms-core `check` with integration tests, oms-ui, consumers) | Everything passes. SPEC-0129's tests are adapted: `App.entitlements.test.tsx` is rewritten, `App.auth.test.tsx` drops `getRoles`. |

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | the new path and schema are added only to `oms-contracts/src/main/openapi/oms-query-api.yml` |
| P-02 | Specification before code, generated models only | comply | contract first; `MeApi` and `UserEntitlementsDto` are generated and used as generated |
| P-03 | Never edit generated code | comply | no generated file edited |
| P-04 | Contracts evolve compatibly | comply | additive path and schema; no change to an existing operation |
| P-05 | Every state change is recorded in the event log | n/a | no state change |
| P-06 | Kafka only through the transactional outbox | n/a | nothing published |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | read-only, computed per request |
| P-09 | Commands and queries stay separate | comply | a query operation under `/api/query`, read-only, on both profiles |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no transitions |
| P-11 | Layering and conventions | comply | api controller → security component; ui service → App, following InstrumentQueryController and SPEC-0129's App wiring |
| P-12 | Jackson 3 only | comply | no Jackson use beyond the generated model; Jackson 3 throughout |
| P-13 | Errors and validation follow the framework specs | comply | 401 through the existing problem entry point; no new error type |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | every AC has a named test written first (plan); AC-3 is the agreement proof |
| P-15 | Observability | n/a | a trivial read; existing request metrics and traces cover it |
| P-16 | Security | comply | authenticated only; reveals the caller's own entitlements, nothing about others; enforcement is unchanged, and the ui still relies on oms-core's 403 |
| P-17 | Simplicity and dependencies | comply | no dependency; removes ui code (tokenRoles, role table, a config property) |
| P-18 | Modules build standalone | comply | oms-core builds with the contracts jar as before; oms-ui independently |
| P-19 | Documentation follows behaviour | comply | KB pages below |

## Knowledge Base Updates

- `ui/admin-ui.md`: "Tabs by role" now reads from `/api/query/me`. Covers the mapping, deny on
  failure, the refetch on a user change, and that no token roles are read. The `rolesClaim` config
  is removed from the config section.
- `architecture/context/oms-core.md` (its authorization section): `GET /api/query/me`, derived from
  the registry and `ADMIN_ROLE`.
- `capabilities/actors/operations-user.md` and `trader.md`: the tab sentences now cite oms-core's
  answer.
- `oms-ui/README.md`: drop `OMS_SECURITY_ROLES_CLAIM` from oms-ui's settings, if listed.
