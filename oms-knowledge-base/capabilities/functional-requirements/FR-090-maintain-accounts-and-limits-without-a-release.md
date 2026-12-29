---
type: Requirement
title: "Maintain accounts and limits without a release"
description: "An operator can add an account or change its limits while the OMS runs."
tags: [functional, accounts, limits, reference-data, maintenance]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-090"
priority: "could"
implementation: "not-implemented"
capability: "/capabilities/market-and-reference-data.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ReferenceDataService.java"
---
# Maintain accounts and limits without a release

An operator can add an account or change its limits while the OMS runs.

- **Given** an operator,
- **when** they add an account or change a limit,
- **then** the next order is checked against it, and the change is recorded with who made it.

Not built. Accounts and limits change only by a database changelog. No ticket asks for it yet.

Capability: [market-and-reference-data](../market-and-reference-data.md).
