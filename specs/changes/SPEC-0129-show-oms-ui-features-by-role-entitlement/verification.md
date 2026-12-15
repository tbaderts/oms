# Verification — SPEC-0129: Show oms-ui features by role entitlements

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Frontend tests are under `oms-ui/frontend/src/` and ran in the latest `spec verify`
(`evidence/oms-ui-1.log`: 56 files, 447 tests, 0 failed, 0 skipped). The server test ran in
`gradlew check` (`evidence/oms-ui-2.log`; reports in `oms-ui/build/test-results/test/`,
`ConfigControllerTest` 3 of 3 and `ConfigControllerTest$WithAnotherRolesClaim` 1 of 1, no failures).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A trader sees Orders, Executions and Order Entry; no Outbox or Dead letters; no Admin request | `App.entitlements.test.tsx` › "a trader sees Orders, Executions and Order Entry, not Outbox or Dead letters" (exact tab list; `getOutboxSummary`, `getOutboxMessages` and `getDeadLetterTopics` never called) | PASS |
| AC-2 | Ops sees Orders, Executions, Outbox and Dead letters; no Order Entry | `App.entitlements.test.tsx` › "ops sees Orders, Executions, Outbox and Dead letters, not Order Entry" | PASS |
| AC-3 | `oms-client` and `oms-ops` together see all five tabs | `App.entitlements.test.tsx` › "a user with oms-client and oms-ops sees all five tabs" | PASS |
| AC-4 | No role, a missing claim or a non-list gives Orders and Executions only, without an error | `tokenRoles.test.ts` › "gives no roles, without throwing, for …" (missing claim, non-list, non-object on the path, malformed token, non-JSON, null token, empty path); `App.entitlements.test.tsx` › "a user without an OMS role sees only Orders and Executions" (no alert); `AuthService.test.ts` (no user or an expired one gives []) | PASS |
| AC-5 | Losing `oms-ops` on renewal hides the ops tabs and shows Orders | `App.entitlements.test.tsx` › "losing oms-ops on renewal hides the ops tabs and shows Orders" (on Outbox, roles renewed: tabs updated, Live orders visible, the Outbox view unmounted; the tabs come back when the role is regained) | PASS |
| AC-6 | A configurable roles claim path, default `realm_access.roles` like oms-core | `tokenRoles.test.ts` › "reads the roles at a configured path, e.g. resource_access.oms.roles"; `AuthService.test.ts` › "getRoles follows the configured roles claim and defaults to realm_access.roles"; `ConfigControllerTest#offersTheSignInSettings` (default `rolesClaim`) and `WithAnotherRolesClaim#offersTheConfiguredRolesClaim` | PASS |
| AC-7 | Existing oms-ui tests pass | the whole Vitest suite (`evidence/oms-ui-1.log`), including `App.operations`, `App.orderEntry`, `App.keepMounted`, `App.auth` and `App.footer`; `gradlew check` (`evidence/oms-ui-2.log`) | PASS |

## Goal Assessment

The goal asks for two things:
- **Only display the features a role is entitled to.** The trader no longer sees Outbox and Dead
  letters, so the 403 they used to get no longer happens through the UI. The ops role no longer sees
  Order Entry. Both hold for the dev users (`trader-1`, `ops-1`), and for any token, through the
  claim rules.

**Left out on purpose:**
- **The rules live in two places.** The UI holds a copy of two oms-core rules. The requester
  accepted that at design review, and SPEC-0130 removes it.
- **Actions inside a view are not gated.** There is no such action outside the ops-only views today.
- **The Quotes and Quote requests tabs keep their feature flags.**

**Not checked:** no manual check in a browser against Keycloak. The claim decode is tested with
realistic tokens.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no oms-contracts change |
| P-02 | Specification before code, generated models only | PASS | proposal and design before code; the mapping mirrors oms-core's specified roles (SPEC-0098) |
| P-03 | Never edit generated code | PASS | no generated file in the diff |
| P-04 | Contracts evolve compatibly | PASS | oms-ui's `/api/config` gained an optional `auth.rolesClaim`; the SPA defaults it when it is missing |
| P-05 | Every state change is recorded in the event log | N/A | no OMS state change |
| P-06 | Kafka only through the transactional outbox | N/A | no messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | N/A | no commands |
| P-09 | Commands and queries stay separate | N/A | no API use changes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no state change |
| P-11 | Layering and conventions | PASS | token decode in `services/tokenRoles.ts`, roles in `AuthService`, the mapping in `services/entitlements.ts`, rendering in `App.tsx`; server config through `ConfigController` and `application.yml` like `auth.*` |
| P-12 | Jackson 3 only | N/A | no Jackson usage added |
| P-13 | Errors and validation follow the framework specs | PASS | bad tokens give no roles, never an exception, as in `TokenRolesConverter` |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | the table above; each test was run red before the code (tasks.md) |
| P-15 | Observability | N/A | no backend flow |
| P-16 | Security | PASS | oms-core enforces every rule unchanged; the UI only hides tabs; the token is neither logged nor stored anew |
| P-17 | Simplicity and dependencies | PASS | no new dependency (no JWT library) |
| P-18 | Modules build standalone | PASS | oms-ui's own verify commands pass |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md` (Tabs by role), `capabilities/admin-ui.md`, `actors/operations-user.md`, `actors/trader.md`; okf-check 0 errors |

## Independent Review

The spec-reviewer agent concluded **MET**: every AC proven, and all policies pass except P-19,
pending finding 1. It also confirmed that `rolesFromToken` matches oms-core's
`TokenRolesConverter` rule for rule, and that the admin API methods asserted in AC-1 are the SPA's
only callers of `admin/` paths.

Its findings:
1. **[major] Stale passages in `ui/admin-ui.md`.** §5 Roles still said the UI "does not yet hide
   what the user may not do", and §9 still said `trader-1` sees the `403`. Fixed: both now point
   to Tabs by role (SPEC-0129), and §9 notes that a view is closed when the roles stop allowing it.
   A grep of the KB for the old wording finds nothing, and `spec verify` was re-run afterwards
   (pass, 05:41Z).
2. **[minor] verification.md unfilled.** The reviewer read it before the draft was written.
   Resolved: this document.
3. **[minor] `App.auth.test.tsx`'s mock gives `['oms-client','oms-trader']`, not every role.** No
   change: those tests assert only the sign-in gate, as the reviewer notes. tasks.md's note is
   accurate: the mock gained `getRoles`, and no assertion changed.

With finding 1 fixed, P-19 passes.

## Automated Evidence

`evidence/last-run.json`, run 2026-12-15T05:41Z (after the KB fix), result **pass**, modules oms-ui and
oms-knowledge-base.

| Module | Command | Exit code |
|---|---|---|
| oms-ui | `npm test` | 0 (56 files, 447 tests) |
| oms-ui | `gradlew check` | 0 |
| oms-knowledge-base | okf-check | 0 |
| oms-knowledge-base | okf-check tests | 0 |
| oms-knowledge-base | check-kb-refs | 0 |
| oms-knowledge-base | docs-check | 0 |
| oms-knowledge-base | docs-check tests | 0 |

The policy check found 0 errors and 0 warnings.

## Follow-ups

- SPEC-0130: serve the user's entitlements from oms-core and drop the UI's copy of the rules.

## Verdict

Verdict: GOAL MET
