---
type: Requirement
title: "Account data stays separate"
description: "A reader gets only the orders, executions and events of the accounts that the token names."
tags: [non-functional, security, entitlements, accounts]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "NFR-013"
priority: "must"
implementation: "implemented"
capability: "/capabilities/access-control.md"
category: "security"
metric: "Orders or events returned from an account that the reader is not entitled to"
target: "0"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlement.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementSpecifications.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/security/AccountEntitlement.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryEntitlementIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/EntitledStreamIntegrationTest.java"
---
# NFR-013 Account data stays separate

A reader gets only the orders, executions and events of the accounts that the token names.

| Category | Metric | Target |
|---|---|---|
| security | Orders or events returned from an account that the reader is not entitled to | 0 |

## How it is met

- The token claim `oms_accounts` lists the reader's accounts. `*` means all, a missing claim means none.
- oms-core adds the accounts to every order and execution query. An order of another account answers 404, like an unknown one.
- The streaming service filters live events by the same claim. It reads the snapshot from oms-core with the subscriber's
  own token.

## How it is verified

- `QueryEntitlementIntegrationTest`: search, single order, tree, events, commands and executions, for a reader with one
  account, with all and with none. A filter never widens the result.
- `EntitledStreamIntegrationTest`: snapshot and live events of both streams.

## Known gaps

- Only reads follow the claim. A command over REST is checked for the caller's role, not for the account, so a caller
  with the role can create, cancel or replace an order of any account.
- The operator views of the outbox and the dead letters are not filtered by account. They need the role `oms-ops`.
- Whoever can read the Kafka topics directly sees every account.

Capability: [Access Control and Entitlements](../access-control.md).
