---
aliases: [non-functional-requirements/NFR-010-contract-compatibility]
type: Requirement
title: "Backward-compatible contracts"
description: "Avro schemas and OpenAPI contracts change only in backward-compatible ways, unless a breaking change is versioned and announced."
tags: [non-functional, compatibility, contracts, avro, openapi]
status: stable
updated: "2026-12-28T22:47:40Z"
id: "NFR-010"
priority: "must"
implementation: "partial"
capability: "/capabilities/event-publication.md"
category: "compatibility"
metric: "Breaking contract changes released unannounced"
target: "0"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/OrderMessage.avsc"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/CommandCompatibilityTest.java"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/OrderMessageCompatibilityTest.java"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/ExecutionCompatibilityTest.java"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/OrderExecutionCompatibilityTest.java"
  - resource: "repo:specs/policies/architecture-policies.md"
---
# NFR-010 Backward-compatible contracts

Avro schemas and OpenAPI contracts change only in backward-compatible ways, unless a breaking change is versioned and announced.

| Category | Metric | Target |
|---|---|---|
| compatibility | Breaking contract changes released unannounced | 0 |

## How it is met

Policy P-04 states the rule. The command records and the three published messages (`OrderMessage`, `Execution`,
`OrderExecution`) are compared with a frozen copy of their released schema in `oms-contracts/src/test/resources/compat/`.
A baseline is replaced only when a new version has been released.

## How it is verified

`CommandCompatibilityTest`, `OrderMessageCompatibilityTest`, `ExecutionCompatibilityTest` and
`OrderExecutionCompatibilityTest` run with every `./gradlew build` of oms-contracts.

## Known gaps

- **OpenAPI is not checked**, which is why the requirement is partial. A breaking API change is found only in review
  (TD-31 in the [debt register](../../architecture/technical-debt/technical-debt-register.md)).

Capability: [Event Publication](../event-publication.md).
