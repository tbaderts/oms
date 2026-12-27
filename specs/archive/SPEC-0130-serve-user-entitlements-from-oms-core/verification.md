# Verification — SPEC-0130: Serve user entitlements from oms-core

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `oms-client`+`oms-trader` get their command types, `admin` false | `UserQueryControllerWebMvcTest#traderGetsItsCommandTypesAndNoAdmin`: exact sorted list `OrderCancelRequestCmd, OrderCreateCmd, OrderPlaceCmd, OrderReplaceRequestCmd`, no `ExecutionBustCmd`, `admin` false (evidence/oms-core-1.log) | PASS |
| AC-2 | `oms-ops` only: `admin` true, no `OrderCreateCmd` | `UserQueryControllerWebMvcTest#opsGetsAdminAndItsCommandTypes`: exact OPS list, `admin` true (evidence/oms-core-1.log) | PASS |
| AC-3 | Every role combination: answer = what is enforced | `EntitlementsMatchEnforcementWebTest#answerMatchesWhatIsEnforced` over all 16 role sets with real JWTs and the real `SecurityConfig` chain, plus `#everyRoleSetIsCovered`. Command types are compared with `CommandAuthorizer.authorize` over every registered type; `admin` with whether an admin path answers 403. Mutation check: a different role on `ADMIN_PATHS` makes it fail. (evidence/oms-core-1.log) | PASS |
| AC-4 | No token: 401 | `EntitlementsMatchEnforcementWebTest#noTokenIs401` (401 with `WWW-Authenticate: Bearer`); `UserQueryControllerWebMvcTest#noOmsRoleGetsNothing` and the empty role set in AC-3 cover a token without roles (evidence/oms-core-1.log) | PASS |
| AC-5 | Query service (profile `query`) answers the same | `QueryProfileIntegrationTest#servesTheCallersEntitlements`: the query profile's answer equals the primary's, through both real chains (integration tests, evidence/oms-core-1.log) | PASS |
| AC-6 | oms-ui tabs follow the answer, whatever the token holds | `App.entitlements.test.tsx` › "tabs follow the entitlements oms-core serves" (5 answers) and › "a token without any roles claim still gets the tabs it is entitled to" (evidence/oms-ui-*.log) | PASS |
| AC-7 | Fetch fails: Orders and Executions only, usable; a user change fetches again | `App.entitlements.test.tsx` › "when the entitlements can't be fetched only Orders and Executions show" (no alert, blotter visible, warning logged) and › "a user change fetches the entitlements again" (second call, Order Entry appears) | PASS |
| AC-8 | Withdrawn feature's open tab falls back to Orders | `App.entitlements.test.tsx` › "a withdrawn feature's open tab falls back to Orders": the Outbox view unmounts, Orders shows, the tab is offered again on a later answer | PASS |
| AC-9 | No `rolesClaim` in config, no token role reading | `ConfigControllerTest#offersTheSignInSettings` requires the auth map to be exactly `{authority, clientId, scope}`; `tokenRoles.ts`, `AuthService.getRoles` and `rolesClaim` are deleted, and a grep of oms-ui finds none of them (only the assertion that `getRoles` is undefined) | PASS |
| AC-10 | All verify commands pass | `spec verify SPEC-0130`: see Automated Evidence | PASS |

## Goal Assessment

The goal: oms-ui should show only the features the user's role is entitled to (no Outbox or Dead
letters for a trader that end in 403, no Order Entry for ops), and since SPEC-0129 did that from a
copy of the rules in the UI, the entitlements should now come from oms-core. That is what happens:

- oms-core answers `GET /api/query/me` from the same registry and admin role it enforces with, on
  both the primary and the read-only query service, and a test proves the answer equals enforcement
  for every role combination.
- oms-ui decides its tabs only from that answer; the role table, token role reading and the
  `rolesClaim` setting are gone, so there is one place to change a rule.
- On failure oms-ui denies rather than guesses, and stays usable.

No material gap. Left out on purpose (proposal non-goals): per-action entitlements inside a view
(for example hiding busts), and account entitlements, which stay on the query filters.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `/me` and `UserEntitlementsDto` in `oms-contracts/src/main/openapi/oms-query-api.yml` only |
| P-02 | Specification before code, generated models only | PASS | `MeApi` and `UserEntitlementsDto` are generated and implemented/used as generated |
| P-03 | Never edit generated code | PASS | nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | additive path and schema; the removal of oms-ui's `auth.rolesClaim` config field is declared BREAKING in the proposal, and its only consumer (the SPA) changes with it |
| P-05 | Every state change is recorded in the event log | N/A | read-only endpoint, no state change |
| P-06 | Kafka only through the transactional outbox | N/A | no messaging |
| P-07 | Schema changes through new Liquibase changesets | N/A | no schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | a pure read derived from the token |
| P-09 | Commands and queries stay separate | PASS | served on the query API by a query controller on both profiles; `CommandQuerySeparationArchitectureTest` passes |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no transitions |
| P-11 | Layering and conventions | PASS | controller → `CommandAuthorizer`; `LayeringArchitectureTest` passes |
| P-12 | Jackson 3 only | PASS | no Jackson 2 imports added |
| P-13 | Errors and validation follow the framework specs | PASS | 401 comes from the existing security chain's problem handling; no new error types |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | every AC has a test that ran in this verify (table above); the tests were written red first |
| P-15 | Observability | N/A | no new flow worth a metric; refusals keep their existing WARN line |
| P-16 | Security | PASS | the endpoint needs authentication, reveals only the caller's own entitlements, and enforcement is unchanged; the UI only hides tabs |
| P-17 | Simplicity and dependencies | PASS | no new dependency; one predicate (`CommandAuthorizer.allows`) and one admin role constant shared by enforcement and the answer |
| P-18 | Modules build standalone | PASS | each module's verify ran standalone in `spec verify` |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md`, `domain/interfaces/query-api.md` (Caller entitlements), `architecture/context/oms-core.md`, actor pages, `capabilities/admin-ui.md`, `oms-ui/README.md`; okf-check 0 errors |

## Independent Review

spec-reviewer verdict: MET (pending this verify run, now green). Findings:

1. [minor] The `query-api.md` example listed venue command types for `trader-1`. **Fixed:** it now
   shows the four types oms-core actually serves for `oms-client`+`oms-trader`.
2. [minor] The oms-ui test fixtures used venue command names for trader and ops users. **Fixed:**
   `testing/entitlements.ts` and `App.entitlements.test.tsx` use the lists oms-core serves.
3. [minor] A failed refetch on a routine silent renewal denies until the next renewal and closes an
   operator's open Outbox. **Accepted as specified** (AC-7: failure means deny); recorded as a
   follow-up, since keeping the last good answer for the same user changes an AC.
4. [minor] `UserQueryController` would return a null `user` with no `Authentication`. **Rejected:**
   unreachable, the chain answers 401 first (AC-4 test).

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-15T10:14Z, result **pass**, policy check PASS (no errors, no
warnings; changes since main, merge-base 3310b694). Modules and commands, all exit 0:

| Module | Command | Exit | Log |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | evidence/oms-contracts-1.log |
| oms-core | `./gradlew check` (unit + integration) | 0 | evidence/oms-core-1.log |
| oms-streaming-service | `./gradlew check` | 0 | evidence/oms-streaming-service-1.log |
| oms-exchange-simulator | `./gradlew check` | 0 | evidence/oms-exchange-simulator-1.log |
| oms-price-service | `./gradlew check` | 0 | evidence/oms-price-service-1.log |
| oms-ui | `npm test` / `npm run lint` / `gradlew check` | 0 / 0 / 0 | evidence/oms-ui-1..3.log |

oms-core's check was up to date in this run: its full run (883 s, unit and integration tests) passed
in the run before, with the same inputs. Its test reports show UserQueryControllerWebMvcTest 3/3,
EntitlementsMatchEnforcementWebTest 18/18, CommandAuthorizerTest 99/99 and
QueryProfileIntegrationTest 10/10, with no failure or error in any of the 108 integration test
classes. That earlier run failed only on oms-streaming-service's
`OtlpExportIntegrationTest#orderUpdateIsReceivedInTheProducersTraceAndExported`: a 30 s wait for an
OTLP trace export, in a module and code path this ticket does not touch. It passed when run alone
and in this run, so it is flaky. Recorded under Follow-ups.

## Follow-ups

- `OtlpExportIntegrationTest` (oms-streaming-service) timed out once waiting 30 s for the trace
  export during a full verify, then passed alone and in the next run: a flaky test to harden.

- On a failed refetch for the same user, keep the last good entitlements instead of denying, so a
  transient error during a silent renewal doesn't close an operator's open view (needs an AC change).
- Per-action entitlements inside views (for example the bust and redrive buttons) from the same
  answer.

## Verdict

Verdict: GOAL MET
