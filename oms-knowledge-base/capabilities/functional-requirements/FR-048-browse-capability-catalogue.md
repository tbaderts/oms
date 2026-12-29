---
type: Requirement
title: "Browse the capability catalogue"
description: "People can browse capabilities with their maturity, use cases, actors and requirements, and see the implementation status of each requirement, in the developer cockpit."
tags: [functional, knowledge-services, catalogue, requirements]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-048"
priority: "should"
implementation: "implemented"
capability: "/capabilities/knowledge-services.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-14T12:00:00Z" }
sources:
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/main/services/RequirementsService.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/src/renderer/views/requirements/CapabilitiesTab.tsx"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/test/main/RequirementsService.test.ts"
  - resource: "https://github.com/tbaderts/developer-cockpit/blob/main/test/renderer/RequirementsView.test.tsx"
---
# FR-048 Browse the capability catalogue

People can browse capabilities with their maturity, use cases, actors and requirements, and see the implementation status of each requirement, in the developer cockpit.

The Requirements view of the [developer cockpit](../../tools/developer-cockpit.md) opens on a Capabilities tab (maturity, number of use cases and requirements, details on selection) and has tabs for use cases, functional and non-functional requirements (with implementation) and actors, all read from the folders `okf-check` enforces.

Capability: [knowledge-services](../knowledge-services.md).
