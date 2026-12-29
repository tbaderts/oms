---
type: Requirement
title: "Synchronise tradable instruments with the price service"
description: "A newly listed instrument becomes tradable in the OMS, and a delisted one stops being tradable, without a release."
tags: [functional, instruments, reference-data, new-listing, sync]
status: stable
updated: "2026-12-28T23:52:58Z"
id: "FR-089"
priority: "should"
implementation: "implemented"
capability: "/capabilities/market-and-reference-data.md"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:02:11Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentSync.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncIntegrationTest.java"
---
# Synchronise tradable instruments with the price service

A newly listed instrument becomes tradable in the OMS, and a delisted one stops being tradable, without a release.

- **Given** an instrument that is new in the listing of the price service,
- **when** the synchronisation runs,
- **then** the OMS accepts orders for it; an instrument that left the listing is refused.

The sync runs every hour. It refuses a listing that would deactivate too many instruments, and it leaves alone what a
changeset added or deactivated: [Reference Data](../../domain/model/reference-data.md#the-instrument-sync).

Capability: [market-and-reference-data](../market-and-reference-data.md).
