---
type: Requirement
title: "Synchronise tradable instruments with the price service"
description: "A newly listed instrument becomes tradable in the OMS, and a delisted one stops being tradable, without a release."
tags: [functional, instruments, reference-data, new-listing, sync]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-089"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/market-and-reference-data.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ReferenceDataService.java"
---
# Synchronise tradable instruments with the price service

A newly listed instrument becomes tradable in the OMS, and a delisted one stops being tradable, without a release.

- **Given** an instrument that is new in the listing of the price service,
- **when** the synchronisation runs,
- **then** the OMS accepts orders for it; an instrument that left the listing is refused.

Not built. The instruments of oms-core are a one-time copy of the listing, changed only by a database changelog (TD-18, SPEC-0182).

Capability: [market-and-reference-data](../market-and-reference-data.md).
