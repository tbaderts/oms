---
type: Use Case
title: "Sign in and work within one's entitlements"
description: "A person or system signs in at the identity provider and can then send only the commands and see only the accounts it is entitled to."
tags: [use-case, login, permissions, roles, accounts]
status: stable
updated: "2026-12-28T23:02:13Z"
id: "UC-023"
actors: [/capabilities/actors/trader.md, /capabilities/actors/operations-user.md, /capabilities/actors/client-system.md, /capabilities/actors/developer.md]
capability: "/capabilities/access-control.md"
---
# UC-023 Sign in and work within one's entitlements

A person or system signs in at the identity provider and can then send only the commands and see only the accounts it is entitled to.

Capability: [access-control](../access-control.md). Actors: [Trader](../actors/trader.md), [Operations User](../actors/operations-user.md), [Client System](../actors/client-system.md), [Developer](../actors/developer.md).

## Preconditions

- The person or system is known to the identity provider with its roles and accounts.

## Main Flow

1. A person signs in at the identity provider and returns to the UI; a client system asks it for a token.
2. Each request and each stream carries the token, and the OMS checks it.
3. The UI asks what the user may do and shows only the matching tabs.
4. The OMS checks the role for every command over REST and returns only orders of entitled accounts.

## Alternative Flows

- The token is missing, invalid or expired: the answer is `401`. The UI renews its token or asks the user to sign in again.
- The role is missing: the command is answered `403` and logged.
- The order belongs to another account: it is answered as unknown.
- The identity provider is down: valid tokens go on working; nobody can sign in.

## Postconditions

- The caller has seen and done only what it is entitled to.

## Requirements

- [FR-060 Authenticate every caller](../functional-requirements/FR-060-authenticate-every-caller.md)
- [FR-061 Authorise commands by role](../functional-requirements/FR-061-authorise-commands-by-role.md)
- [FR-062 Show only entitled accounts](../functional-requirements/FR-062-show-only-entitled-accounts.md)
- [FR-063 Report the caller's entitlements](../functional-requirements/FR-063-report-the-callers-entitlements.md)
- [NFR-012 Every API needs a token](../non-functional-requirements/NFR-012-every-api-needs-a-token.md)
- [NFR-013 Account data stays separate](../non-functional-requirements/NFR-013-account-data-stays-separate.md)
- [NFR-014 Kafka commands are authenticated](../non-functional-requirements/NFR-014-kafka-commands-are-authenticated.md)
- [NFR-030 Signed-in users survive an identity provider outage](../non-functional-requirements/NFR-030-signed-in-users-survive-an-identity-provider-outage.md)
- [NFR-033 Connections are encrypted](../non-functional-requirements/NFR-033-connections-are-encrypted.md)
