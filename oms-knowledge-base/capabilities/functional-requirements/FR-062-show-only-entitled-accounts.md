---
type: Requirement
title: "Show only entitled accounts"
description: "A reader sees the orders and fills of the accounts in their token only, in searches, single reads and streams."
tags: [functional, security, accounts, entitlement, data-separation]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-062"
priority: "must"
implementation: "implemented"
capability: "/capabilities/access-control.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementResolver.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/security/AccountEntitlementSpecifications.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/QueryEntitlementIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/EntitledStreamIntegrationTest.java"
---
# Show only entitled accounts

A reader sees the orders and fills of the accounts in their token only, in searches, single reads and streams.

- **Given** a reader whose token names some accounts,
- **when** they search, read one order or subscribe to a stream,
- **then** they get only those accounts' orders and fills, and an order of another account answers like an unknown one.

The accounts come from the `oms_accounts` claim of the token; `*` means all accounts, and a token without the claim sees none.

Capability: [access-control](../access-control.md).
