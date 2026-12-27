# Proposal — SPEC-0130: Serve user entitlements from oms-core

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

SPEC-0129 made oms-ui show only the tabs a user may use. To do that, oms-ui copies oms-core's
authorization rules:
- `oms-ui/frontend/src/services/entitlements.ts` says Order Entry needs `oms-client`, and Outbox and
  Dead letters need `oms-ops`;
- `services/tokenRoles.ts` reads the roles out of the access token at a claim path that oms-ui's
  backend has to be configured with separately (`oms.ui.auth.roles-claim`).

oms-core's own rules are elsewhere:
- each command type's roles are on its registry entry (`CommandRegistrations`, checked by
  `CommandAuthorizer`);
- the admin paths need `oms-ops` (`SecurityConfig.ADMIN_PATHS`);
- the claim path is `oms.security.roles-claim`.

If any of these changes, the ui silently disagrees with the server. It then shows a tab that
answers 403, which is the problem SPEC-0129 fixed, or hides a tab the user may use. Two claim
settings must also be kept equal.

The goal (ticket.md) is to remove the copy: oms-core says what the signed-in user may do, derived
from the rules it enforces, and oms-ui decides only from that answer.

Related pages: `ui/admin-ui.md` (Tabs by role), `capabilities/actors/*.md`, and the authorization
section of `architecture/context/oms-core.md`.

## What Changes

- **oms-contracts:** the query API gains `GET /api/query/me`, returning the caller's entitlements:
  - the user's name;
  - the command types the caller may send over the command API;
  - whether the caller may use the Admin operations.

  It is additive: a new path and a new schema.
- **oms-core** answers it from the same sources it enforces:
  - the command types come from each registry entry's roles, the way `CommandAuthorizer` decides;
  - admin access comes from the role `SecurityConfig` requires on `ADMIN_PATHS`.

  The command instance and the read-only query service (profile `query`) both serve it.
- **oms-ui** fetches it after sign-in and whenever the signed-in user changes, and shows:
  - Order Entry when `OrderCreateCmd` is among the allowed command types;
  - Outbox and Dead letters when admin access is granted;
  - Orders and Executions always.

  If the answer can't be fetched, only Orders and Executions are shown.
- **oms-ui no longer reads roles from the token.** `tokenRoles.ts`, `AuthService.getRoles`, the
  feature-to-role table and the `rolesClaim` setting (`oms.ui.auth.roles-claim`, served by
  `ConfigController`) are removed.
  - **BREAKING** for anyone who set `OMS_SECURITY_ROLES_CLAIM` for oms-ui only. oms-core still reads
    it; oms-ui no longer needs it.

## Scope

### In scope

- The endpoint, its contract, and its implementation on both oms-core profiles.
- Tests proving the answer matches what oms-core enforces, for every role combination.
- oms-ui's tab decisions from the answer, the failure fallback and the refetch on a user change.
- Removing oms-ui's role reading and its `rolesClaim` configuration.
- Knowledge base: `ui/admin-ui.md`, `architecture/context/oms-core.md` (or wherever authorization is
  described), the actor pages, and oms-ui's README if it mentions the claim.

### Out of scope

- Hiding or disabling individual actions (cancel, replace, redrive buttons) by entitlement. Only the
  tabs change, as in SPEC-0129. Later tickets can read the same answer.
- Account entitlements (which accounts' orders a user sees, SPEC-0105). Unchanged.
- Changes to the authorization rules themselves.
- oms-streaming-service, mission-control and the exchange simulator.

## Acceptance Criteria

- **AC-1** — Given a caller whose token holds `oms-client` and `oms-trader`, when it calls
  `GET /api/query/me`, then the answer is 200 with its user name. `commandTypes` lists exactly the
  registered types whose roles include `oms-client` or `oms-trader` (e.g. `OrderCreateCmd` but not
  `ExecutionBustCmd`), and `admin` is false.
- **AC-2** — Given a caller holding only `oms-ops`, when it calls `GET /api/query/me`, then `admin`
  is true and `commandTypes` lists exactly the types whose roles include `oms-ops`, without
  `OrderCreateCmd`.
- **AC-3** — Given every combination of the OMS roles, when `/api/query/me` is called, then:
  - a command type is listed if and only if `CommandAuthorizer` accepts a command of that type from
    the same caller;
  - `admin` is true if and only if a request to an `ADMIN_PATHS` operation is not refused with 403.

  This proves the answer is derived from, and cannot drift from, what oms-core enforces.
- **AC-4** — Given no token, when `/api/query/me` is called, then the answer is 401 as for any query.
  Given a valid token without any OMS role, then it is 200 with no command types and `admin` false.
- **AC-5** — Given the read-only query service (profile `query`), when `/api/query/me` is called with
  a token, then it answers as the command instance does.
- **AC-6** — Given an answer from `/api/query/me`, when oms-ui shows its tabs, then:
  - Order Entry is shown if and only if `OrderCreateCmd` is in `commandTypes`;
  - Outbox and Dead letters are shown if and only if `admin` is true;
  - Orders and Executions are always shown.

  This holds whatever roles the access token carries; a token without any roles claim works too.
- **AC-7** — Given `/api/query/me` fails (an error status or no answer), when oms-ui starts or the user
  changes, then only Orders and Executions are shown and the app stays usable with no blocking error.
  A later user change (sign-in, renewal) fetches again.
- **AC-8** — Given a feature's tab is open, when the user changes and the new answer withdraws that
  feature, then oms-ui shows Orders and the withdrawn tab disappears, as SPEC-0129 does today.
- **AC-9** — Given oms-ui after the change, when its config endpoint is read, then the auth section has
  no `rolesClaim`. oms-ui's source has no token role reading: `tokenRoles.ts` and
  `AuthService.getRoles` are gone.
- **AC-10** — Given the change, when the verify commands of oms-contracts, oms-core and oms-ui and
  their consumers run, then every existing test passes, with the SPEC-0129 tests adapted to the new
  source of truth.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-ui (plus oms-knowledge-base for docs) |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: new `GET /api/query/me` and a `UserEntitlements` schema, both additive. No Avro change |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui calls the new endpoint. Its own config endpoint loses `auth.rolesClaim` (BREAKING only for a client reading that field; oms-ui is its only reader) |
| Knowledge base | `ui/admin-ui.md` (Tabs by role), the oms-core authorization page, `capabilities/actors/operations-user.md` and `trader.md`, oms-ui README |

## Open Questions

- [resolved] What is the path and the shape? → assumption: `GET /api/query/me` (the goal's example)
  returning `{ "user": "…", "commandTypes": ["OrderCreateCmd", …], "admin": false }`. Easy to
  change before release.
- [resolved] One `admin` flag, or a flag per operation (outbox, dead letters, redrive)? → assumption:
  one flag. A single role gates every `ADMIN_PATHS` operation today; if they split, fields can be
  added without breaking anything.
- [resolved] What does oms-ui show when the answer can't be fetched? → assumption: deny by default.
  Only Orders and Executions, the features every signed-in user has. This matches oms-core's own
  deny-by-default.
- [resolved] Should oms-ui keep reading token roles as a fallback when oms-core is down? → no. The
  goal says "without reading roles from the token", and a fallback would bring the duplicate back.
