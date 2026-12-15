# Design — SPEC-0129: Show oms-ui features by role entitlements

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Frontend paths are relative to `oms-ui/frontend/src/`; the server is `oms-ui/src/main/`.

**Sign-in (SPEC-0097).**
- `services/AuthService.ts` signs in with oidc-client-ts (authorization code with PKCE) and keeps
  the `User`.
- Its API is `getAccessToken()`, `getUserName()` (from `profile.preferred_username`) and
  `onUserChanged(listener)`, which fires on sign-in, silent renewal and sign-out.
- The settings (`AuthSettings`: `authority`, `clientId`, `scope`) come from oms-ui's
  `GET /api/config` (`java/org/example/omsui/controller/ConfigController.java`, properties
  `oms.ui.auth.*` in `resources/application.yml`), with `DEFAULT_AUTH_SETTINGS` as the fallback.
- `App.tsx#AuthGate` calls `configure()` and then `ensureSignedIn()`.

**Roles in oms-core (SPEC-0098).**
- `TokenRolesConverter` reads the roles from the access token at the claim path
  `oms.security.roles-claim` (`${OMS_SECURITY_ROLES_CLAIM:realm_access.roles}`).
- A missing claim, a missing intermediate object or a value that is not a list gives no roles.
- `SecurityConfig.ADMIN_PATHS` (`/api/query/admin/**`, `/api/command/admin/**`) need `oms-ops`.
- `OrderCreateCmd` is registered with `.roles(OmsRole.CLIENT)` (`CommandRegistrations`).
- The dev realm (`oms-core/keycloak/oms-realm.json`) gives `trader-1` `oms-client` and
  `oms-trader`, and gives `ops-1` `oms-ops`.

**The app shell, `App.tsx#OmsApp`.**
- `TabType` is `'orders' | 'executions' | 'orderEntry' | 'outbox' | 'deadLetters' | 'quotes' |
  'quoteRequests'`.
- The tab buttons are hard-coded in `<nav className="oms-tabs">`. Quotes and Quote Requests are
  behind `featureFlags`.
- **Views.** Order Entry mounts on first open (`orderEntryOpened`). Outbox and Dead letters mount on
  first open (`operationsOpened`, SPEC-0075), and each fetches `/api/query/admin/**` when mounted.
  All of them are then kept mounted while hidden (SPEC-0056).

**Tests.**
- `App.*.test.tsx` mock `AuthService` with `testing/signedInAuthService.ts`, a signed-in
  `trader-1`.
- `App.operations.test.tsx` and `App.orderEntry.test.tsx` open Outbox, Dead letters and Order
  Entry with that user.
- `services/AuthService.test.ts` tests AuthService with a fake `UserManager`.
- `ConfigControllerTest` asserts the `auth` map exactly.

KB pages read: `capabilities/admin-ui.md` (Actors: "The UI does not yet hide what a user may not do
(a later ticket)"), `ui/admin-ui.md` (§1 Main Application Shell), `domain/interfaces/query-api.md`.

## Approach

**1. Roles from the access token: `AuthService.getRoles(): string[]`.**
- `AuthSettings` gains an optional `rolesClaim?: string`. `DEFAULT_AUTH_SETTINGS.rolesClaim` is
  `'realm_access.roles'`, and `configure()` stores the path, split on `.`.
- `getRoles()` reads the current user's `access_token`. It decodes the JWT payload (the second
  segment, base64url, then JSON) and follows the path. It returns the string entries of the list
  it finds, de-duplicated.
- It returns `[]` and never throws when:
  - there is no user, or the token has expired;
  - the token is not a three-segment JWT, or its payload is not JSON;
  - the path is missing, an intermediate is not an object, or the value is not a list;
  - the settings give an empty path.

  These are the same rules as oms-core's `TokenRolesConverter`.
- The decode is a small pure function, `rolesFromToken(token, path)`, exported from a new
  `services/tokenRoles.ts` for direct tests.
- `atob` is used after base64url-to-base64 conversion and padding. A UTF-8 decode through
  `TextDecoder` keeps non-ASCII claims intact.
- The token's signature is not checked: oms-core does that. The roles only decide what the UI
  offers.

**2. The mapping: a new `services/entitlements.ts`.**

```ts
/** The top-level features of oms-ui that depend on the user's roles (SPEC-0129). */
export type Feature = 'orders' | 'executions' | 'orderEntry' | 'outbox' | 'deadLetters';

/** The roles that give each feature, as oms-core requires them; an empty list: every signed-in user. */
export const FEATURE_ROLES: Readonly<Record<Feature, readonly string[]>> = {
  orders: [],
  executions: [],
  orderEntry: ['oms-client'],          // OrderCreateCmd needs oms-client (CommandRegistrations)
  outbox: ['oms-ops'],                 // /api/query/admin/** needs oms-ops (SecurityConfig.ADMIN_PATHS)
  deadLetters: ['oms-ops'],
};

/** Whether a user holding `roles` may use `feature`: it needs none, or the user holds one of them. */
export function isEntitled(feature: Feature, roles: readonly string[]): boolean;
```

**3. `App.tsx#OmsApp` shows only what the roles allow.**
- **State.** `const [roles, setRoles] = useState(() => AuthService.getInstance().getRoles())`. The
  existing `onUserChanged` subscription also calls `setRoles(authService.getRoles())`.
- **Tabs.** `const allowed = (f: Feature) => isEntitled(f, roles)`. The Order Entry, Outbox and
  Dead letters buttons render only when allowed. Orders and Executions have no roles, so they always
  render. Quotes and Quote Requests keep their feature flags only.
- **Views.** The Order Entry, Outbox and Dead letters views render only when allowed, in addition
  to today's "opened or active" condition. A view that is no longer allowed is unmounted, so it sends
  no further Admin requests.
- **Falling back.** An effect on `[roles, activeTab]`: when `activeTab` is a `Feature` that is not
  allowed, `setActiveTab('orders')`. This covers AC-5.
- **Already opened.** The `operationsOpened` and `orderEntryOpened` flags reset to false when their
  feature stops being allowed. If it is allowed again, the view loads fresh.

**4. The roles claim path is served by oms-ui's `/api/config`.**
- `ConfigController` gains
  `@Value("${oms.ui.auth.roles-claim:realm_access.roles}") String authRolesClaim`, added to the
  `auth` map as `"rolesClaim"`.
- `application.yml` gets
  `oms.ui.auth.roles-claim: ${OMS_SECURITY_ROLES_CLAIM:realm_access.roles}`. This is the same
  environment variable oms-core reads, so one setting configures both.
- `docker-compose.yml` does not change. Neither service sets the variable today, so both use the
  default.

**5. Test helper.** `testing/signedInAuthService.ts` gains `getRoles`.
- By default it returns `['oms-client', 'oms-trader', 'oms-ops']`, a user entitled to everything,
  so the existing app-shell tests keep showing every tab. The helper's comment says so.
- `module(roles?)` takes an optional list, so the new tests can sign in as a trader, ops or a user
  without a role.

```mermaid
sequenceDiagram
    participant App as App (OmsApp)
    participant Auth as AuthService
    participant Ent as entitlements.ts
    App->>Auth: getRoles()
    Auth->>Auth: decode access_token payload, follow rolesClaim
    Auth-->>App: ['oms-client','oms-trader']
    App->>Ent: isEntitled('outbox', roles)
    Ent-->>App: false → no Outbox/Dead letters tab or view
    Note over Auth,App: token renewed (onUserChanged)
    Auth-->>App: user changed → setRoles(getRoles())
    App->>App: active tab no longer allowed → Orders
```

| What Changes (proposal) | Where |
|---|---|
| Read the roles from the access token, same claim as oms-core | `tokenRoles.ts`, `AuthService.getRoles`, `AuthSettings.rolesClaim`, `ConfigController`, `application.yml` |
| Outbox and Dead letters only with `oms-ops`; Order Entry only with `oms-client` | `entitlements.ts`, `App.tsx` |
| Orders and Executions for every signed-in user | `FEATURE_ROLES` (empty lists) |
| Tabs follow role changes; a tab no longer allowed falls back to Orders | `App.tsx` (onUserChanged and the fallback effect) |

## Contract Changes

None to oms-contracts: no OpenAPI or Avro file changes, and oms-core's API is untouched.

oms-ui's own `/api/config` response gains one additive field, `auth.rolesClaim`
(e.g. `"realm_access.roles"`). Its only consumer is the oms-ui SPA. When the field is missing, for
example from an older server, the SPA uses the default.

## Data & Persistence

None. No storage; the roles are read from the in-memory token each time.

## Events & Messaging

None. No Kafka or RSocket change.

## Domain, State & Orchestration

None in the OMS. In the UI:
- **Default.** Outbox, Dead letters and Order Entry are hidden unless the token holds their role.
- **Errors.** A malformed token or claim gives no roles, without an error. The blotters stay, since
  they need no role.
- **Enforcement.** oms-core still answers 403 to anything the UI would no longer offer, so a hand-made
  request is still refused.

## Alternatives & Decisions

- **Roles from the access token, not the ID token or a new oms-core endpoint.**
  - *Rejected:* the ID token or userinfo. The dev realm's role mapper puts `realm_access` in the
    access token, the token oms-core authorizes, so reading the same token keeps the UI and backend
    in step.
  - *Rejected:* an `/api/query/me/entitlements` endpoint. It would add a contract, a backend change
    and a request at start-up, for rules that are role-only today. It is worth revisiting if
    entitlements stop being a function of roles.
- **The roles claim path from oms-ui's `/api/config`, defaulting to `realm_access.roles`, through
  the same `OMS_SECURITY_ROLES_CLAIM` variable oms-core reads.**
  - *Rejected:* hard-coding the path in the SPA, which would break AC-6.
  - *Rejected:* a separate variable, which could drift from oms-core's.
- **One mapping, `FEATURE_ROLES`, beside the app shell.** It is a frontend copy of two rules oms-core
  owns, each commented with the class it mirrors.
  - *Rejected:* fetching the rules from oms-core (see above).
  - *Rejected:* scattering role checks in the views.
- **Hide the tabs, don't disable them.** This follows the goal ("only display the features that the
  role is entitled for").
- **Gate Order Entry on `oms-client`, not `oms-trader`** (proposal question 1). `oms-client` is what
  `OrderCreateCmd` requires.
- **A view that stops being allowed is unmounted.** This loses its filter and page state, which is
  acceptable on a role change, which is rare. Keeping it mounted would keep polling an endpoint that
  now answers 403.
- **No JWT library.** The payload decode is about 15 lines with no verification. A dependency such
  as jwt-decode is not justified (P-17).

## Risks & Mitigations

- **The UI and oms-core rules drift**, for example if oms-core lets `oms-trader` create orders.
  *Mitigation:* each `FEATURE_ROLES` entry names the oms-core rule it mirrors, and the KB pages
  state the mapping. A drift shows as a hidden tab or a 403, never as a security hole: oms-core still
  decides. The duplicate itself is removed by the follow-up SPEC-0130 (oms-core serves the user's
  entitlements), as the requester decided at design review.
- **An identity provider that puts the roles elsewhere.** *Mitigation:* the shared claim path
  setting (AC-6).
- **Existing tests assume every tab is visible.** *Mitigation:* the shared test helper signs in a
  user holding all OMS roles by default, and `ConfigControllerTest` adds `rolesClaim` to its
  expected map.
- **A token renewal briefly hides a tab.** No: `getRoles()` reads the renewed token, and the roles
  only change when the realm changes them.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (RTL) | `App.entitlements.test.tsx` › "a trader sees Orders, Executions and Order Entry, not Outbox or Dead letters" | tab buttons by name; `OMSApiService` admin methods (`getOutboxSummary`, `getDeadLetterTopics`) never called |
| AC-2 | unit (RTL) | `App.entitlements.test.tsx` › "ops sees Orders, Executions, Outbox and Dead letters, not Order Entry" | tab buttons by name |
| AC-3 | unit (RTL) | `App.entitlements.test.tsx` › "a user with oms-client and oms-ops sees all five tabs" | five tab buttons |
| AC-4 | unit | `services/tokenRoles.test.ts` › "gives no roles, without throwing, for a missing claim, a non-list, a non-object on the path, a malformed token or an empty path"; `App.entitlements.test.tsx` › "a user without an OMS role sees only Orders and Executions" | `[]` for each bad input; two tabs, no error shown |
| AC-5 | unit (RTL) | `App.entitlements.test.tsx` › "losing oms-ops on renewal hides the ops tabs and shows Orders" | on Outbox, the `onUserChanged` listener fires with new roles; Outbox and Dead letters buttons gone; the Orders view shown; the Outbox view unmounted |
| AC-6 | unit | `services/tokenRoles.test.ts` › "reads the roles at a configured path, e.g. resource_access.oms.roles"; `services/AuthService.test.ts` › "getRoles follows the configured roles claim and defaults to realm_access.roles"; `ConfigControllerTest` › auth map includes `rolesClaim` (default and overridden) | the roles from the configured path; the default path; `/api/config` serves the setting |
| AC-7 | unit (whole suite) | `npm test` (Vitest) including the existing `App.operations`, `App.orderEntry`, `App.keepMounted`, `App.auth`, `App.footer` tests; `gradlew check` (incl. `ConfigControllerTest`) | all pass |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no oms-contracts change; oms-ui's own `/api/config` is not a shared contract |
| P-02 | Specification before code, generated models only | comply | proposal and design before code; the rules mirror oms-core's specified authorization (SPEC-0098) |
| P-03 | Never edit generated code | comply | no generated code touched |
| P-04 | Contracts evolve compatibly | comply | `/api/config` gains an optional field; the SPA tolerates its absence |
| P-05 | Every state change is recorded in the event log | n/a | no OMS state change |
| P-06 | Kafka only through the transactional outbox | n/a | no messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | no commands; the roles are re-read on every user change |
| P-09 | Commands and queries stay separate | n/a | no API use changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no state change |
| P-11 | Layering and conventions | comply | token handling in `services/` (`tokenRoles.ts`, `AuthService`), the mapping in `services/entitlements.ts`, the app shell only renders; config via `ConfigController` like `auth.*` today |
| P-12 | Jackson 3 only | n/a | the ConfigController change adds a map entry, no Jackson usage |
| P-13 | Errors and validation follow the framework specs | comply | bad tokens give no roles, never an exception (the TokenRolesConverter rule); oms-core's 403 stays the enforcement |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | each AC has a named test (table above), written failing first |
| P-15 | Observability | n/a | no backend flow; nothing new to log |
| P-16 | Security | comply | the UI only hides features; oms-core keeps enforcing roles on every request. The token is not logged or stored anew; its signature is not trusted for anything but display |
| P-17 | Simplicity and dependencies | comply | no new dependency (no JWT library); one mapping, one decode function |
| P-18 | Modules build standalone | comply | only oms-ui (SPA and its server) changes; verified by its own commands |
| P-19 | Documentation follows behaviour | comply | KB pages below |

## Knowledge Base Updates

- `ui/admin-ui.md`, §1 Main Application Shell: the tabs by role (table: tab → required role → the
  oms-core rule it mirrors). It also covers the fallback to Orders, and the `auth.rolesClaim`
  config and `OMS_SECURITY_ROLES_CLAIM`.
- `capabilities/admin-ui.md`, Actors: replace "The UI does not yet hide what a user may not do (a
  later ticket)" with the role-based tabs (SPEC-0129). Add the new test files to the verification
  list.
- `capabilities/actors/operations-user.md` and `capabilities/actors/trader.md`: one line each on
  what they see, where they describe the UI.
