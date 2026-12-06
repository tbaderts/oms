# Proposal — SPEC-0097: Authenticate the command and query APIs

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Ticket goal: authenticate the command and query APIs as an OAuth2 resource server and record the
caller as the principal of each event, so the audit trail says who entered or changed an order.
This closes findings S-1 (unauthenticated APIs) and S-2 (anonymous REST audit trail) of the review
of 2026-12-04.

Today oms-core has no Spring Security at all. Anyone who can reach port 8090 (or the read-only query
service on 8093) can create, amend, cancel, accept or fill any order via `POST /api/command/execute`
and read every order, execution, event log, command log, outbox message and dead letter under
`/api/query/**`. The UI already sends `Authorization: Bearer <token>` from a pasted token
(`AuthorizeModal`, `ApiClient`), but oms-core ignores it.

The audit trail has a hole for the same reason: SPEC-0049 added `principal` and `source` to
`order_events` and `command_log`. A Kafka command's principal is the header's producer and a
scheduler job's is the job name, but a REST command's principal is deliberately left null "until
REST has authentication" (`CommandOrigin.rest`, `domain/model/order-event.md`,
`domain/model/command-log.md`). NFR-003 (auditability) promises a complete audit trail, yet for the
UI, the main way people enter orders, it cannot say who placed, amended or cancelled an order.

If we do nothing, every later security ticket stays blocked: role separation (SPEC-0098), account
entitlements (SPEC-0105) and the redrive admin API (SPEC-0099) all need an authenticated caller.

## What Changes

- **BREAKING** oms-core (both the command instance and the `query`-profile query service) becomes an
  OAuth2 resource server. Every request to `/api/command/**`, `/api/query/**` (the admin views under
  `/api/query/admin/**` included) and `/api/v1/metamodel/**` needs a valid JWT bearer token from the
  configured issuer, with the configured audience. Without a valid token the answer is `401` with a
  `WWW-Authenticate: Bearer` header, and nothing is processed. This breaks every caller that sends
  no token today:
  - oms-ui (browser);
  - oms-streaming-service (`OmsQueryClient`, which reads `/api/query/search` and
    `/api/query/executions/search`);
  - the scripts and templates that call the API: `oms-core/scripts/*.ps1` (smoke tests,
    instrumentation overhead), `oms-core/scripts/order-generator.ipynb`, `tools/api-templates/*.http`.
- Paths that stay open, unchanged: `/actuator/**` (restricting it is SPEC-0098), and the OpenAPI
  document and Swagger UI. Swagger UI gets a bearer "Authorize" button.
- A REST command's principal is the authenticated caller. It is written to `order_events.principal`
  for every event the command causes, to `command_log.principal`, and is returned by the existing
  `principal` field of the event-log and command-log query views. A principal in the request body or
  in any header other than the token is never trusted. Kafka and scheduler principals are unchanged.
- The OpenAPI contracts (`oms-cmd-api.yml`, `oms-query-api.yml`) declare a `bearerAuth` security
  scheme and apply it globally. This is additive to the generated models. The description of
  `principal` ("Absent on REST until authentication exists") is updated.
- The root `docker-compose.yml` gets a development identity provider. It has a realm with a user
  for the UI and a client-credentials client for oms-streaming-service. oms-core and the query
  service point at its issuer.
- oms-streaming-service obtains a client-credentials token and sends it on its query-API calls.
- oms-ui signs the user in against the identity provider (OIDC authorization code with PKCE),
  sends the access token, refreshes it before expiry, and signs in again on a `401`. The
  paste-a-token modal is removed.

## Scope

### In scope

- JWT validation in oms-core: issuer, audience, signature from the issuer's JWKS, and expiry. It
  applies to the command, query, admin-view and metamodel endpoints of both oms-core instances.
- The REST principal on `order_events` and `command_log`, taken from the token.
- The `bearerAuth` security scheme in the two OpenAPI files.
- A development identity provider in `docker-compose.yml` with a committed realm export. It holds no
  real secrets: a client secret comes from an environment variable with a dev default, as
  `GF_SECURITY_ADMIN_PASSWORD` does today.
- Token acquisition in oms-streaming-service and sign-in in oms-ui.
- Making the scripts and `.http` templates fetch or take a token.
- Knowledge base: `domain/model/order-event.md`, `domain/model/command-log.md`,
  `domain/interfaces/` (the command and query API pages), `capabilities/use-cases/UC-011`, the
  Docker-stack page, `oms-core/README.md`, and an ADR for the identity-provider choice.

### Out of scope

- Roles and authorization. Any authenticated caller may send any command and read any query; only
  the principal is recorded. Separating client from venue commands by role, and restricting
  `/actuator/**` and the admin endpoints, is **SPEC-0098**.
- Account entitlements on queries and on the streaming service's WebSocket and RSocket streams, and
  authenticating those streams, are **SPEC-0105**. The streams stay open after this ticket.
- The redrive admin API (**SPEC-0099**). It will sit behind this authentication when it lands.
- Kafka authentication (SASL, ACLs). A Kafka command's principal stays the unauthenticated
  `producer` header. That needs its own ticket and is not one of SPEC-0097..0111.
- Adding the principal to the published Avro messages (`OrderMessage`, `ExecutionMessage`) or to the
  order snapshot.
- Backfilling a principal on historic REST events. Those keep `principal` null.
- Authenticating oms-price-service, oms-exchange-simulator or the oms-ui server's own proxy routes.
  None of them calls oms-core over REST.
- A production identity provider and its operation (user lifecycle, MFA, key rotation policy).
  oms-core is configured only by issuer URI and audience.

## Acceptance Criteria

- **AC-1** — Given oms-core is running against the test issuer, when `POST /api/command/execute`
  (a valid `OrderCreateCmd`), `GET /api/query/search`, `GET /api/query/admin/outbox/summary` or
  `GET /api/v1/metamodel` is called with no `Authorization` header, then each answers `401` with a
  `WWW-Authenticate: Bearer` header, and for the command no row is added to `command_log`, `orders`
  or `order_events`.
- **AC-2** — Given a JWT that is expired, has the wrong issuer, has the wrong audience, has a
  tampered signature, or is not a JWT at all, when it is sent as the bearer token on
  `POST /api/command/execute` with a valid `OrderCreateCmd`, then the answer is `401`, and no row is
  added to `command_log`, `orders` or `order_events`.
- **AC-3** — Given a valid token for user `trader-1`, when it creates an order with
  `POST /api/command/execute` and then cancels that order, then both commands succeed as they do
  today, and every `order_events` row and `command_log` row they cause has `source = REST` and
  `principal = trader-1`. `GET /api/query/orders/{orderId}/events` and
  `GET /api/query/orders/{orderId}/commands` return `principal: "trader-1"` on those entries.
- **AC-4** — Given a valid token for user `trader-1`, when an `OrderCreateCmd` is posted that also
  carries a spoofed principal (an unknown body property `principal: "someone-else"`, and an
  `X-Principal` or `producer` header), then the stored `order_events.principal` and
  `command_log.principal` are `trader-1`.
- **AC-5** — Given a valid token, when the query service (profile `query`, port 8093) is called on
  `GET /api/query/search`, then it answers `200`. Without a token it answers `401`.
  `GET /actuator/health` on both instances answers without a token, as today.
- **AC-6** — Given the compose stack is up with the identity provider, when oms-streaming-service
  replays a snapshot for a new blotter subscription, then its calls to `/api/query/search` and
  `/api/query/executions/search` carry a client-credentials token, oms-core answers `200`, and the
  subscription receives the snapshot.
- **AC-7** — Given the compose stack is up, when a user opens oms-ui without a session, then they
  are sent to the identity provider's sign-in. After signing in as `trader-1` they can load the order
  blotter and submit an order, and that order's events show `principal: "trader-1"`. When oms-core
  answers `401` to an expired token, the UI starts a new sign-in instead of showing data errors.
- **AC-8** — Given a Kafka command with header `producer = sim-1` and an expiry run by the
  scheduler, when they are processed after this change, then their events still carry
  `principal = sim-1` with `source = KAFKA`, and `principal = oms-core:expiry` with
  `source = SCHEDULER`, as SPEC-0049 specifies.
- **AC-9** — Given oms-core has fetched the issuer's signing keys once, when the identity provider
  becomes unreachable, then requests with a valid, unexpired token signed by a cached key still
  answer `200`: there is no call to the identity provider per request. Given the keys can never be
  fetched, a request with a token answers `401`, not `500`.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts (security scheme), oms-core (resource server, principal), oms-streaming-service (client-credentials token on query calls), oms-ui (OIDC sign-in). Not oms-exchange-simulator: it talks to oms-core only over Kafka |
| Contracts (OpenAPI / Avro) | `oms-cmd-api.yml` and `oms-query-api.yml`: a `bearerAuth` security scheme applied globally. This is additive to models and generated interfaces but **breaking** for callers without a token. The `principal` description changes. No Avro change |
| Data (tables, migrations) | None. `order_events.principal` and `command_log.principal` exist since SPEC-0049; REST rows now fill them. No backfill |
| Events / Kafka topics | None. Published messages are unchanged |
| Consumers (oms-ui, downstream) | oms-ui: sign-in replaces the token modal. oms-streaming-service: must fetch a token. Scripts (`oms-core/scripts/*.ps1`, `order-generator.ipynb`), `tools/api-templates/*.http`, and the load generator used by SPEC-0101 must send a token. `docker-compose.yml` gains an identity-provider service |
| Knowledge base | `domain/model/order-event.md`, `domain/model/command-log.md`, the command/query interface pages in `domain/interfaces/`, `capabilities/use-cases/UC-011-work-in-admin-ui.md`, the Docker-stack page in `infrastructure/`, NFR-003 (REST principal now recorded), a new ADR for the identity provider, `oms-core/README.md` |

## Open Questions

- [resolved] Which identity provider runs in the compose stack? → assumption: Keycloak, as a
  container with a committed realm export, recorded in an ADR in the design. oms-core depends only
  on a standard issuer URI and audience, so swapping it is configuration. Tests use locally signed
  JWTs, not the container.
- [resolved] Which token claim becomes the principal? → assumption: `preferred_username` when
  present, else `sub`. For the client-credentials client that is its client id. The claim name is
  configurable.
- [resolved] Should there be a switch that turns authentication off for host-native `bootRun`? →
  assumption: no. With such a switch, a misconfigured deployment could silently reopen S-1.
  Host-native runs point at the compose identity provider, and tests mint their own tokens.
- [resolved] Does the UI need a real sign-in, or does the existing paste-a-token modal suffice? →
  assumption: real OIDC sign-in (authorization code with PKCE), because traders cannot be expected
  to copy tokens and AC-7 needs a principal per person. The modal is removed. This is cheap to
  scale back to the modal at approval if wanted.
- [resolved] Are `/actuator/**` and Swagger UI authenticated here? → assumption: no. They stay as
  they are. Restricting actuator and admin endpoints is SPEC-0098, and the OpenAPI document is not
  sensitive.
- [resolved] Is a valid token from the issuer enough to send any command, including venue commands
  (accept, reject, fill) on any account, until SPEC-0098 and SPEC-0105 land? This ticket only
  authenticates; it does not authorize. → answer (Toni Badertscher, 2026-12-05): yes, accepted as an
  interim exposure, on condition that SPEC-0098 is implemented directly after this ticket (before
  SPEC-0099) to keep the window short.
- [resolved] Must the principal also appear on the published Avro messages (`OrderMessage`,
  `ExecutionMessage`) for downstream audit, or is `order_events` / `command_log` enough? → answer
  (Toni Badertscher, 2026-12-05): no. The principal stays in `order_events` and `command_log` and is
  read through the query API; no Avro contract change. It can be added later as an optional field if
  a consumer needs it.
