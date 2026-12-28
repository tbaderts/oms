---
id: SPEC-0182
title: Sync tradable instruments with the price service
type: feature
status: proposal
awaiting:
autopilot: false
modules: [oms-core, oms-price-service, oms-contracts, oms-knowledge-base]
approvals: []
owner: Toni Badertscher
created: 2026-12-28
blocked_from:
blocked_reason:
---

# SPEC-0182 — Sync tradable instruments with the price service

<!-- This file belongs to the requester and the spec CLI. Agents change state only through
     `node specs/tools/spec.mjs …`; the hooks block direct edits. -->

## Goal

Close TD-18 of the technical debt register. The tradable instruments of oms-core are a one-time snapshot of the price service's US listing and are not synchronised with its daily-refreshed InstrumentCatalog. Keep them in step with a scheduled or event-driven sync that adds newly listed instruments and deactivates delisted ones, so that traders can trade newly listed symbols and orders for delisted symbols are refused by the OMS instead of failing at the venue.

## Log

- 2026-12-28 created
