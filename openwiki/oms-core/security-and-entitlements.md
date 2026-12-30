---
type: concept
title: Security and Entitlements
description: How oms-core and the streaming service authenticate callers with JWT bearer tokens, which role each command type and operator endpoint needs, and how the account claim limits what a reader sees on the query API and the live streams (SPEC-0097, SPEC-0098, SPEC-0105, SPEC-0130, ADR-007).
tags: [oms-core, security, oauth2, jwt, keycloak, roles, entitlements, spec-0097, spec-0098, spec-0105]
verified:
  - by: openwiki/0.11.0
    at: 2026-12-30T17:27:07.520Z
sources:
  - id: openwiki-source-77bf02083fc5faf1d8f13192
    resource: repo://oms-core/keycloak/oms-realm.json
  - id: openwiki-source-469bb0148465495af25ed7aa
    resource: repo://oms-core/src/main/java/org/omslab/core/api/UserQueryController.java
  - id: openwiki-source-7fbbf8d703cc1c0b13fa4293
    resource: repo://oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java
  - id: openwiki-source-62a922ea3809cdd673a046fc
    resource: repo://oms-core/src/main/java/org/omslab/core/config/SecurityPropertiesGuard.java
  - id: openwiki-source-6f59151126d88ddd0fcabe07
    resource: repo://oms-core/src/main/java/org/omslab/core/security/AccountEntitlementResolver.java
  - id: openwiki-source-2fb4977b1c5fb6aae630258e
    resource: repo://oms-core/src/main/java/org/omslab/core/security/AccountEntitlementSpecifications.java
  - id: openwiki-source-85507921ab01fddf1143e78a
    resource: repo://oms-core/src/main/java/org/omslab/core/security/CommandAuthorizer.java
  - id: openwiki-source-8bdc831e7a3d769d28bc66fe
    resource: repo://oms-core/src/main/java/org/omslab/core/security/OmsRole.java
  - id: openwiki-source-44af455f79a66321d85cc656
    resource: repo://oms-core/src/main/java/org/omslab/core/service/command/CommandRegistrations.java
  - id: openwiki-source-d39741f92723b09cca47f09a
    resource: repo://oms-core/src/main/resources/application.yml
  - id: openwiki-source-eae78b35e1f8f1fcd886262d
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/security/AccountEntitlement.java
  - id: openwiki-source-7cfa8299782cda9aa82b95f3
    resource: repo://oms-streaming-service/src/main/java/org/omslab/streaming/security/RSocketSecurityConfig.java
generated: { by: "claude-code", at: "2026-12-28T18:47:55.067Z" }
---

# Security and Entitlements

oms-core is an OAuth2 resource server. A caller signs in at an identity provider, Keycloak in the local
stack ([ADR-007](../../oms-knowledge-base/architecture/decisions/ADR-007-development-identity-provider.md)),
and sends the access token on every request. oms-core answers three separate questions from it:

| Question | Answered from | Decided by |
|---|---|---|
| Who is calling? | A valid token; its `preferred_username`, else `sub` | `SecurityConfig`, `OmsJwtAuthenticationConverter` |
| What may the caller send or operate? | The roles in `realm_access.roles` | `CommandAuthorizer`, the filter chain |
| Which orders may the caller see? | The accounts in `oms_accounts` | `AccountEntitlementResolver` |

Each answer denies by default: no token, no role or no account claim means no access.

```mermaid
sequenceDiagram
  participant UI as oms-ui (browser)
  participant KC as Keycloak (realm oms, 8180)
  participant Core as oms-core
  participant S as oms-streaming-service

  UI->>KC: OIDC authorization code with PKCE
  KC-->>UI: access token (roles, oms_accounts)
  UI->>Core: POST /api/command/execute, Authorization: Bearer
  Core->>KC: JWKS, first use or unknown key id only
  Core->>Core: validate token, CommandAuthorizer checks the type's roles
  Core-->>UI: 201, or 401 / 403 problem detail
  UI->>S: RSocket orders.stream, token in the request metadata
  S->>Core: GET /api/query/search, the same token
  Core-->>S: only the orders of the token's accounts
  S-->>UI: snapshot, then live events filtered by the same accounts
```

The streaming service has no token of its own. It passes the subscriber's token on for the snapshot, so
the snapshot and the live events follow the same entitlement.

## Authentication

`SecurityConfig` applies the same rules to the command instance and to the `query` profile:

| Path | Needs |
|---|---|
| `/actuator/health/**`, `/actuator/info`, `/v3/api-docs/**`, Swagger UI | Nothing |
| `/api/**` | A valid token |
| `/api/query/admin/**`, `/api/command/admin/**` | The role `oms-ops` |
| Every other actuator endpoint, such as `metrics` and `projections` | The role `oms-ops` |

- **Validation is local.** The signature, issuer, audience (`oms-core`) and expiry are checked against
  the issuer's signing keys. The keys are fetched once and kept. An unknown key id causes a new fetch, at
  most every 30 seconds. Tokens signed by a known key therefore keep working while Keycloak is down.
- **No off switch.** `SecurityPropertiesGuard` stops the start-up when the issuer, the key URI or the
  audience is blank.
- **A refused token** gets a 401 problem detail, also when the signing keys cannot be fetched. A counter
  records the reason.
- **The caller's name** becomes the principal stored in `order_events` and `command_log`. See
  [Event Log and Versioning](event-log-and-versioning.md).

## Roles

The role a command type needs is declared once, on its entry in the
[command registry](command-processing.md). The caller needs one of the roles listed there:

| Role | May send or do |
|---|---|
| `oms-client` | Create an order, ask to cancel it, ask to replace it |
| `oms-trader` | Place a market order from a client order |
| `oms-venue` | Accept, fill, reject, cancel, refuse a cancel, confirm a replace |
| `oms-ops` | Expire, close, bust, whack and correct; the admin views and redrives; the operator actuator endpoints |

`CommandController` calls `CommandAuthorizer` before it dispatches a command. A caller without the role
gets 403 `urn:oms:error:forbidden`, and one WARN line names the principal, the type, the order, the roles
held and the roles required. A command type without a declared role is refused for everyone.

**This check covers REST only.** Commands that arrive over Kafka, such as those of the
[exchange simulator](../services/exchange-simulator.md), and commands of the internal scheduler do not
pass `CommandAuthorizer`. Whoever can write to the `commands` topic can send any command.

`GET /api/query/me` returns the command types the caller may send and whether it has admin access
(SPEC-0130). It is derived from the same rules, so [oms-ui](../services/oms-ui.md) can hide what the
caller may not do without keeping a copy of them.

## Account entitlements

The claim `oms_accounts` is a list of account ids or a single string. `*` means every account; a missing
or empty claim means none. An order without an account is visible only to a reader of every account.

- **Searches** add the accounts to the SQL condition (`AccountEntitlementSpecifications`), so page
  counts hold only visible rows. An execution belongs to its order's account.
- **One order**, its tree, events and commands: another account's order answers 404, exactly like an
  unknown one, so a reader cannot find out that it exists.
- **Live streams:** `oms-streaming-service` needs the token on each `orders.stream` and
  `executions.stream` request and sends a subscriber only the records of its accounts. Its HTTP port
  8092 is open. See [Streaming Service](../services/streaming-service.md).

Entitlements limit reading. They do not limit which account a command names.

## The development realm

`oms-core/keycloak/oms-realm.json` is imported when the local Keycloak starts. Access tokens last five
minutes.

| Caller | Kind | Roles | Accounts |
|---|---|---|---|
| `trader-1` | User, signs in through the client `oms-ui` | `oms-client`, `oms-trader` | The list in the group `oms-dev-accounts` |
| `ops-1` | User, signs in through the client `oms-ui` | `oms-ops` | `*`, from the group `oms-all-accounts` |
| `oms-dev-tools` | Service account | `oms-client` | `*` |
| `oms-venue-dev` | Service account | `oms-venue` | `*` |
| `oms-ops-dev` | Service account | `oms-ops` | `*` |

The scripts in `oms-core/scripts` and Mission Control get their tokens with the client credentials of
such service accounts. The passwords and client secrets come from environment variables in `docker-compose.yml`; their
defaults are for local use only.

## Configuration

| Variable | Default | Effect |
|---|---|---|
| `OMS_AUTH_ISSUER_URI` | `http://localhost:8180/realms/oms` | The `iss` a token must carry |
| `OMS_AUTH_JWK_SET_URI` | `…/protocol/openid-connect/certs` | Where the signing keys are read |
| `OMS_AUTH_AUDIENCE` | `oms-core` | The `aud` a token must carry |
| `OMS_AUTH_PRINCIPAL_CLAIM` | `preferred_username` | The caller's name |
| `OMS_SECURITY_ROLES_CLAIM` | `realm_access.roles` | Dotted path to the roles |
| `OMS_SECURITY_ACCOUNTS_CLAIM` | `oms_accounts` | The readable accounts |

## Tests

In `oms-core/src/test/java/org/omslab/core/integration`: `ApiAuthenticationIntegrationTest`,
`CommandAuthorizationIntegrationTest` and `QueryEntitlementIntegrationTest`.

Related: [Query API and Projections](query-api-and-projections.md),
[Local Stack and Configuration](../operations/local-stack-and-configuration.md).
