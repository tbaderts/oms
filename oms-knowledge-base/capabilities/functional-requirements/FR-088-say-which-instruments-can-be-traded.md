---
type: Requirement
title: "Say which instruments can be traded"
description: "The OMS answers which of a list of symbols it accepts orders for."
tags: [functional, instruments, tradable, reference-data]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-088"
priority: "should"
implementation: "implemented"
capability: "/capabilities/market-and-reference-data.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ReferenceDataService.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentQueryIntegrationTest.java"
---
# Say which instruments can be traded

The OMS answers which of a list of symbols it accepts orders for.

- **Given** a list of symbols,
- **when** the UI calls `GET /api/query/instruments`,
- **then** the active instruments among them are returned.

One request takes at most 100 symbols.

Capability: [market-and-reference-data](../market-and-reference-data.md).
