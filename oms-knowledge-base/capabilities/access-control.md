---
type: Capability
title: "Access Control and Entitlements"
description: "Who may sign in, which commands they may send and which accounts they may see: authentication, roles and permissions."
tags: [security, login, permissions, roles, entitlements, accounts, token, authentication]
status: stable
updated: "2026-12-28T23:27:55Z"
maturity: "implemented"
commands: []
features: ["openapi:/me"]
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:15Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/OmsRole.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/CommandAuthorizer.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementResolver.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/security/RSocketSecurityConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/ApiAuthenticationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandAuthorizationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryEntitlementIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/security/RSocketAuthenticationIntegrationTest.java"
---
# Access Control and Entitlements

People and client systems sign in at an identity provider. Its token says who they are, which roles they have
and which accounts they may see. oms-core checks the token on every request, and the streaming service on
every stream.

## What a role allows

| Role | Commands over REST |
|---|---|
| `oms-client` | create an order, ask to cancel or replace it |
| `oms-trader` | place market orders from a client order |
| `oms-venue` | the answers of a venue: accept, reject, fill, cancel, replace |
| `oms-ops` | bust, whack, correct, expire and close; the admin views, redrives and operator endpoints |

- A caller may hold several roles. The exact list per command is in the
  [Command API](../domain/interfaces/command-api.md#roles-per-command-type).
- **No token:** `401`. **Missing role:** `403`; nothing changes, and a refused command is in the
  command log.
- Every command and event records who sent it.

## Which accounts a reader sees

The claim `oms_accounts` of the token lists the accounts; `*` means all of them, and no claim means none.
Search, single reads and streams all follow it. An order of another account answers like one that does not
exist, so nobody learns that it does.

Commands do not follow the claim: a caller with the role can send a command for any account
([TD-34](../architecture/technical-debt/technical-debt-register.md#open-debt)).

`GET /api/query/me` tells the UI what the user may do, and the UI shows only the matching tabs.

## Actors and use cases of access control and entitlements

- [UC-023 Sign in and work within one's entitlements](use-cases/UC-023-sign-in-and-work-within-entitlements.md): [Trader](actors/trader.md), [Client System](actors/client-system.md), [Operations User](actors/operations-user.md), [Developer](actors/developer.md)

## Requirements of access control and entitlements

- [FR-060 Authenticate every caller](functional-requirements/FR-060-authenticate-every-caller.md)
- [FR-061 Authorise commands by role](functional-requirements/FR-061-authorise-commands-by-role.md)
- [FR-062 Show only entitled accounts](functional-requirements/FR-062-show-only-entitled-accounts.md)
- [FR-063 Report the caller's entitlements](functional-requirements/FR-063-report-the-callers-entitlements.md)
- [NFR-012 Every API needs a token](non-functional-requirements/NFR-012-every-api-needs-a-token.md)
- [NFR-013 Account data stays separate](non-functional-requirements/NFR-013-account-data-stays-separate.md)
- [NFR-014 Kafka commands are authenticated](non-functional-requirements/NFR-014-kafka-commands-are-authenticated.md)
- [NFR-030 Signed-in users survive an identity provider outage](non-functional-requirements/NFR-030-signed-in-users-survive-an-identity-provider-outage.md)
- [NFR-033 Connections are encrypted](non-functional-requirements/NFR-033-connections-are-encrypted.md)

## Interfaces and details of access control and entitlements

- [Command API](../domain/interfaces/command-api.md)
- [Query API: caller entitlements](../domain/interfaces/query-api.md#caller-entitlements)
- [Development identity provider](../architecture/decisions/ADR-007-development-identity-provider.md)
- [Local Docker Stack](../infrastructure/local-docker-stack.md): the identities of the local stack

## Known gaps of access control and entitlements

- **Commands on the Kafka topic `commands` are neither authenticated nor role-checked** (TD-15). Whoever reaches the broker can send any command.
- The price service, the market data proxy of the UI and the HTTP endpoints of the streaming service need no
  token (TD-33).
