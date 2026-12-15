# Proposal — SPEC-0129: Show oms-ui features by role entitlements

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

oms-core decides what a user may do from the roles in their access token (SPEC-0098):
- the **Outbox** and **Dead letters** views read Admin operations (`/api/query/admin/**`,
  `/api/command/admin/**`), which need `oms-ops`;
- **Order Entry** sends an `OrderCreateCmd`, which needs `oms-client`.

oms-ui ignores the roles and shows every tab to everyone. So `trader-1` (`oms-client`,
`oms-trader`) can open Outbox and Dead letters and gets "403 request failed", and `ops-1`
(`oms-ops` only) is offered an order ticket that oms-core will refuse. The knowledge base records
this gap ("The UI does not yet hide what a user may not do (a later ticket)",
`capabilities/admin-ui.md`).

The cost of doing nothing:
- users see features they cannot use, and learn it from an error;
- support questions keep coming ("what other logins are there?").

Goal: only display the features the signed-in user's roles entitle them to.

## What Changes

- oms-ui reads the signed-in user's roles from the access token, from the same claim oms-core uses
  (`realm_access.roles` by default).
- **The Outbox and Dead letters tabs** are shown only to a user holding `oms-ops`.
- **The Order Entry tab** is shown only to a user holding `oms-client`, the role oms-core requires
  for `OrderCreateCmd`.
- **The Orders and Executions blotters** stay visible to every signed-in user, as today. What they
  list is already filtered by account entitlements (SPEC-0097).
- **When the roles change** (a token renewal or a sign-in as someone else), the tabs follow. If the
  open tab is no longer allowed, the view falls back to Orders.
- This is not a breaking change: no API or contract changes, and oms-core still enforces every
  rule (the UI only stops offering what would be refused).

## Scope

### In scope

- Role-based visibility of the oms-ui top-level tabs: Orders, Executions, Order Entry, Outbox,
  Dead letters.
- One place in oms-ui that maps a feature to the roles it needs, and reads the user's roles.
- Knowledge-base updates (`ui/admin-ui.md`, `capabilities/admin-ui.md`).

### Out of scope

- **Any change to oms-core's authorization.** The UI is not a security boundary, and the backend
  keeps refusing with 403.
- **Finer actions inside a view.** This covers lifecycle commands from the blotters, if any, and
  Redrive inside Dead letters, which is already ops-only through its tab.
- **An entitlements API from oms-core.** The token's roles are enough for these rules.
- **The Quotes and Quote requests tabs.** They stay behind their feature flags, unchanged.
- **Hiding the account-filtered data,** which is SPEC-0097's job.

## Acceptance Criteria

- **AC-1** — Given a signed-in user whose token holds `oms-client` and `oms-trader` but not
  `oms-ops` (as `trader-1`), when the app shell renders, then the tabs Orders, Executions and
  Order Entry are shown, and Outbox and Dead letters are not, and no Admin request
  (`/api/query/admin/**`) is sent.
- **AC-2** — Given a signed-in user whose token holds only `oms-ops` (as `ops-1`), when the app
  shell renders, then the tabs Orders, Executions, Outbox and Dead letters are shown and Order Entry
  is not.
- **AC-3** — Given a token holding both `oms-client` and `oms-ops`, when the app shell renders, then
  all five tabs are shown.
- **AC-4** — Given a token with no OMS role, or without the roles claim, or with a claim that is not
  a list, when the app shell renders, then only Orders and Executions are shown, and no error is
  raised.
- **AC-5** — Given a user on the Outbox tab whose renewed token no longer holds `oms-ops`, when the
  user changes, then the Outbox and Dead letters tabs disappear and the Orders view is shown.
- **AC-6** — Given the roles claim is configured as another path (e.g. `resource_access.oms.roles`),
  when the token carries the roles there, then the tabs follow those roles. The default path is
  `realm_access.roles`, matching oms-core's `oms.security.roles-claim`.
- **AC-7** — Given the existing oms-ui tests (app shell, blotters, Order Entry, Outbox, Dead
  letters), when the oms-ui test suite runs, then they all pass.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui; oms-knowledge-base for the docs |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui only. A user sees fewer tabs when their roles don't allow them; nothing changes for a user holding the roles |
| Knowledge base | `ui/admin-ui.md` (app shell, tabs by role), `capabilities/admin-ui.md` (remove "does not yet hide"), possibly `capabilities/actors/operations-user.md` and `trader.md` |

## Open Questions

- [resolved] Which role gates Order Entry: `oms-client` or `oms-trader`? → assumption: `oms-client`.
  oms-core requires it for `OrderCreateCmd`, and showing the ticket to anyone else would only
  produce a 403. Cheap to change (one mapping).
- [resolved] Where do the roles come from: the ID token, the access token or an oms-core endpoint? →
  assumption: the access token's roles claim, the token oms-core authorizes. No new endpoint. Its
  path is the same configurable claim path oms-core uses, defaulting to `realm_access.roles`.
- [resolved] Should hidden features stay reachable another way (e.g. a URL)? → The app has no
  routes, only tabs, so hiding the tab is enough. oms-core still refuses any request.
- [resolved] Should a user with no OMS role see the blotters? → yes, unchanged from today. The query
  API and its account entitlements decide what they list.
