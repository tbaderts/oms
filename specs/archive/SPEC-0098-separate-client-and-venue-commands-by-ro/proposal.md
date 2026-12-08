# Proposal — SPEC-0098: Separate client and venue commands by role

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Ticket goal: separate client commands from venue commands by role, and restrict the actuator and
admin endpoints, so a client cannot accept, reject, fill, bust or correct its own orders. This closes
findings S-1 and S-3 of the review of 2026-12-04. It follows SPEC-0097.

`POST /api/command/execute` is one endpoint for all 15 command types in the `Command` discriminator
of `oms-cmd-api.yml`. Today anyone who reaches port 8090 can send any of them. SPEC-0097 adds
authentication, which tells us who the caller is, but its proposal says explicitly that "any
authenticated caller may send any command". After SPEC-0097, a trader signed in to oms-ui can still
create an order, then send `OrderAcceptCmd` and `ExecutionCreateCmd` for it. The OMS would then
record a fill that no venue ever made, and position, average price and downstream booking would all
follow it. The same caller can bust or correct real executions (`ExecutionBustCmd`,
`ExecutionCorrectCmd`, SPEC-0030), or force-expire and close orders.

The operator surface is open in the same way:
- The admin views under `/api/query/admin/**` (outbox and dead letters, SPEC-0075) expose message
  payloads.
- `/actuator/metrics` and `/actuator/prometheus` are exposed on both oms-core instances.
- `POST /actuator/projections/{name}/rebuild` (a write operation) rebuilds a projection table. Any
  caller can trigger it.
- SPEC-0097 leaves `/actuator/**` unauthenticated on purpose, and leaves restricting it to this ticket.

Today the venue (the exchange simulator) sends its answers to oms-core over Kafka (`CommandGateway`
→ commands topic), never over REST. The only REST senders of venue commands are people and scripts:
the developer cockpit's API Explorer, and `oms-core/scripts/lgtm-smoke-test.ps1`, which sends
`OrderAcceptCmd`. Locking venue commands down on REST therefore breaks no production flow.

If we do nothing, authentication alone gives a false sense of control. Every authenticated user is
effectively a venue and an operator, and the audit trail would only name who forged the fill.

## What Changes

- **BREAKING** `POST /api/command/execute` authorizes each command by its `type` against the
  caller's roles, taken from the SPEC-0097 token. A command the caller's roles do not allow is
  refused before dispatch: `403` with an RFC 7807 problem detail of type `urn:oms:error:forbidden`,
  and nothing is applied or logged in the command log. The proposed role-to-command mapping (to be
  confirmed at approval, see Open Questions):

  | Role | Command types allowed over REST |
  |---|---|
  | `oms-client` | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` |
  | `oms-trader` | `OrderPlaceCmd` (placing market orders for a client order, SPEC-0022) |
  | `oms-venue` | `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` |
  | `oms-ops` | `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`, `OrderCloseCmd` |

  - A caller may hold several roles. The allowed set is the union of its roles' sets.
  - A command type with no mapping is denied to every role (deny by default), so a new command type
    is closed until someone maps it.
  - Breaks: REST callers that send venue or ops commands with a token that lacks the role. These are
    `oms-core/scripts/lgtm-smoke-test.ps1` (`OrderAcceptCmd`) and the developer cockpit's API Explorer
    when it sends venue commands. oms-ui sends only `OrderCreateCmd` and is unaffected if its users
    hold `oms-client`.
- **BREAKING** The admin operations of the API (tag Admin: `/api/query/admin/**` today, plus
  SPEC-0099's redrive operations if that ticket lands first) need the `oms-ops` role. Other
  authenticated callers get `403` with `urn:oms:error:forbidden`. Breaks oms-ui's admin view for users
  without `oms-ops`.
- **BREAKING** Actuator. These stay open without a token, as today:
  - `/actuator/health` and its groups (`/actuator/health/leadership`, and `/actuator/health/replica`
    on the query service);
  - `/actuator/info`.

  Every other exposed actuator endpoint needs `oms-ops`: `/actuator/prometheus`, `/actuator/metrics`
  and `/actuator/projections`. It answers `401` without a token and `403` with a token that lacks the
  role. This applies to both oms-core instances (8090 and the `query` profile on 8093). It breaks the
  load suite's `/actuator/prometheus` scrape (`PrometheusSnapshot`, used by SPEC-0101). Nothing in
  the compose stack scrapes `/actuator/prometheus` any more (metrics are pushed over OTLP), so Alloy
  is unaffected.
- `oms-cmd-api.yml` and `oms-query-api.yml` document a `403` response on `/execute` and on the Admin
  operations. The description of each command type names the role that may send it. These are
  additive documentation changes; the generated models do not change.
- Every refusal for a missing role writes one WARN log line with the principal, the command type
  (or path) and the roles held. This is an audit trail of denied attempts, which the command log does
  not hold because nothing was dispatched.
- The development identity provider's realm (added by SPEC-0097) gets the four roles and dev users
  or clients that hold them:
  - the existing trader user: `oms-client` and `oms-trader`;
  - a venue client (`oms-venue`);
  - an ops user (`oms-ops`).
- Unchanged: Kafka commands and scheduler-originated commands. They are not authorized by role (see
  Out of scope).

## Scope

### In scope

- Role-based authorization of each command type on `POST /api/command/execute`, deny by default.
- `oms-ops`-only access to the API's Admin operations and to the non-health actuator endpoints, on
  both oms-core instances.
- Reading roles from the SPEC-0097 token: a configurable claim, with the identity provider's realm
  roles as the default.
- `403` problem details and the WARN audit line for refusals.
- The `403` responses and role notes in the two OpenAPI files.
- Realm roles and dev users in the compose identity provider.
- Updating `lgtm-smoke-test.ps1` and the load suite's Prometheus scrape to use a token with the role
  they need.
- Knowledge base:
  - `domain/interfaces/command-api.md` (roles per command, `403`);
  - `domain/interfaces/query-api.md` and the admin-UI pages (Admin needs `oms-ops`);
  - the actors pages (`trader`, `client-system`, `venue`, `operations-user`): which role each holds;
  - `infrastructure/observability.md` and `infrastructure/local-docker-stack.md` (actuator access);
  - `oms-core/README.md`.

### Out of scope

- Authentication itself: the resource server, the token, the principal on events and the identity
  provider. That is **SPEC-0097**, a prerequisite.
- Account entitlements, meaning which accounts' orders a caller may see or command. That is
  **SPEC-0105**. Here a holder of `oms-client` may send a cancel request for any order. Restricting a
  client to its own accounts' orders is SPEC-0105's job, or a follow-up to it.
- Role separation on the Kafka commands topic. A Kafka command is still trusted whatever its
  `producer` header says. Closing that needs Kafka authentication and ACLs (SASL), which SPEC-0097
  also leaves out and which is not among SPEC-0097..0111. This is a residual risk to record in the
  technical-debt register.
- Building the redrive endpoints (**SPEC-0099**). This ticket only guards them under the Admin rule.
- Making oms-ui role-aware, for example hiding the admin view or venue actions from users without the
  role. The UI shows the `403` problem as it shows any error. A role-aware UI is a later ticket;
  oms-ui's move to Vite is **SPEC-0110**.
- Restricting read queries by role. Every authenticated role may read, as after SPEC-0097, until
  SPEC-0105.
- Alerting on refused attempts (**SPEC-0100** may pick up the log line or a metric).
- Swagger UI and the OpenAPI document stay open, as SPEC-0097 decided.
- The streaming service's WebSocket and RSocket streams (**SPEC-0105**).

## Acceptance Criteria

- **AC-1** — Given an order created with an `oms-client` token, when the same token sends
  `OrderAcceptCmd`, `OrderRejectCmd`, `ExecutionCreateCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`,
  `OrderReplaceCmd`, `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd`, `OrderExpireCmd`
  or `OrderCloseCmd` for it, then each answers `403` with a problem detail of type
  `urn:oms:error:forbidden`. The order's state and version are unchanged, and no row is added to
  `order_events`, `command_log`, `executions` or `outbox`.
- **AC-2** — Given an `oms-client` token, when it sends `OrderCreateCmd`, then
  `OrderCancelRequestCmd` and `OrderReplaceRequestCmd` for the new order, then each command is applied
  with the same status code and body as before this change (201, 200, 200).
- **AC-3** — Given an order created by an `oms-client` caller and a token holding only `oms-venue`,
  when the venue token sends `OrderAcceptCmd` and then `ExecutionCreateCmd` for it, then both are
  applied (200, 201) and the order is filled as today. When the venue token sends `OrderCreateCmd`,
  the answer is `403` and no order is created.
- **AC-4** — Given every role in the table above, when each of the 15 command types in the `Command`
  discriminator is sent with a token holding exactly that one role, then it is dispatched only if the
  table lists it for that role, and is `403` otherwise. A token with a valid signature but no OMS
  role gets `403` for every command type. With the mapping for a command type removed from
  configuration, that type is `403` for every role.
- **AC-5** — Given tokens holding `oms-client`, `oms-venue` and `oms-ops` respectively, when each
  calls `GET /api/query/admin/outbox/summary` and `GET /api/query/admin/dead-letters`, then the
  `oms-ops` token gets `200` and the others get `403` with `urn:oms:error:forbidden`. If SPEC-0099's
  redrive operations exist when this is verified, they are covered the same way.
- **AC-6** — Given each oms-core instance (the command instance, and the query service in profile
  `query`), when `/actuator/health`, `/actuator/health/leadership` (command instance),
  `/actuator/health/replica` (query service) and `/actuator/info` are called without a token, then
  they answer as today. When `/actuator/prometheus`, `/actuator/metrics` and
  `POST /actuator/projections/{name}/rebuild` (command instance only) are called, the answer is `401`
  without a token, `403` with an `oms-client` token, and the usual success with an `oms-ops` token.
- **AC-7** — Given the Kafka command path and the scheduler, when the exchange simulator sends
  `OrderAcceptCmd` and `ExecutionCreateCmd` over the commands topic and the expiry job expires an
  order, then they are applied exactly as before this change, with no role check and the same
  `source` and `principal` on their events.
- **AC-8** — Given a command refused for a missing role, when the refusal happens, then exactly one
  WARN log line is written that contains the principal, the command type and the order id (when the
  command carries one). No `command_log` row is written.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (authorization of commands, admin and actuator; 403 problem; audit line; tests; scripts and load-suite scrape), oms-contracts (403 responses and role notes in the two OpenAPI files). The compose identity-provider realm export from SPEC-0097 gains roles and users. oms-ui is unchanged; its admin view needs a user with `oms-ops` |
| Contracts (OpenAPI / Avro) | `oms-cmd-api.yml` (`/execute`: 403 response, role per command type in the descriptions) and `oms-query-api.yml` (Admin operations: 403). Documentation is additive; generated models and interfaces are unchanged. **Breaking** in behaviour for callers that lack the role. No Avro change |
| Data (tables, migrations) | None |
| Events / Kafka topics | None. The Kafka command path is unchanged |
| Consumers (oms-ui, downstream) | oms-ui users need `oms-client` to enter orders and `oms-ops` for the admin view. The developer cockpit's API Explorer needs a venue or ops token for venue or ops commands. `lgtm-smoke-test.ps1` (sends `OrderAcceptCmd`) and the load suite (`PrometheusSnapshot`, used by SPEC-0101) need tokens with `oms-venue` and `oms-ops`. Unaffected: mission-control (reads only `/actuator/health`), Alloy (OTLP push, no scrape), oms-streaming-service (query reads only) |
| Knowledge base | `domain/interfaces/command-api.md`, `domain/interfaces/query-api.md`, `capabilities/admin-ui.md`, `capabilities/actors/{trader,client-system,venue,operations-user}.md`, `infrastructure/observability.md`, `infrastructure/local-docker-stack.md`, `architecture/technical-debt/technical-debt-register.md` (unauthenticated Kafka command topic as residual risk), `oms-core/README.md` |

## Open Questions

- [resolved] Is the role-to-command table above right? It decides who may move money-relevant state.
  In particular: `OrderPlaceCmd` sits under a separate `oms-trader` role, not `oms-client`. Busts,
  whacks and corrections are `oms-ops` only, not `oms-venue`. Expire and close are `oms-ops` only.
  → assumption (**confirm at approval**): the table as written. The mapping is configuration, so it is
  cheap to change, but the human approving should check it, because it is risk semantics.
- [resolved] Should the Kafka commands topic also enforce roles, given a client system could publish
  `OrderAcceptCmd` there? → assumption (**confirm at approval**): no, not in this ticket. Without
  Kafka authentication the `producer` header can be spoofed, so a role check on it would be theatre.
  This is recorded as a residual risk in the technical-debt register, and a Kafka-authentication
  ticket is needed to close S-3 fully on that path.
- [resolved] Which token claim carries the roles? → assumption: a configurable claim, defaulting to
  the identity provider's realm roles (`realm_access.roles` for the Keycloak that SPEC-0097 proposes).
  The role names are prefixed `oms-` so they do not clash with other applications in the realm.
- [resolved] Should a forbidden command be written to `command_log` as REFUSED? → assumption: no.
  Authorization happens at the boundary like authentication, so a `403`, like a `401`, writes nothing
  to the order's records. The WARN audit line (AC-8) records the attempt. A metric for alerting can be
  added with SPEC-0100.
- [resolved] Should `/actuator/prometheus` stay open for a Prometheus-style scraper? → assumption: no.
  Since SPEC-0033 metrics are pushed over OTLP and nothing scrapes it. The load suite gets an
  `oms-ops` token.
- [resolved] What about the ticket order? The planned order is SPEC-0097, SPEC-0099, SPEC-0098.
  SPEC-0097's proposal asks whether an authenticated-but-unauthorized interim is acceptable. →
  assumption: this ticket works in either order. If SPEC-0099 is done first, its redrive operations
  are covered by AC-5. Running this ticket directly after SPEC-0097 (before SPEC-0099) would shorten
  the interim in which any signed-in user can forge fills, and would let SPEC-0099 inherit the Admin
  rule. That is a sequencing recommendation for the human, not a scope change.
