---
type: Use Case
title: "Browse the knowledge base and capability catalogue"
description: "A person reads the knowledge base and the capability catalogue in a UI."
tags: [use-case, browse, catalogue, documentation]
status: stable
updated: "2026-12-28T23:27:55Z"
id: "UC-016"
actors: [/capabilities/actors/developer.md]
capability: "/capabilities/knowledge-services.md"
---
# UC-016 Browse the knowledge base and capability catalogue

A person reads the knowledge base and the capability catalogue in a UI.

Capability: [knowledge-services](../knowledge-services.md). Actors: [Developer](../actors/developer.md).

## Preconditions

- The KB explorer or the developer cockpit runs.

## Main Flow

1. In the KB explorer, the person browses by type or folder, filters by status and follows links.
2. In the developer cockpit, the person opens the catalogue: capabilities with their maturity, use cases, requirements and actors.

## Alternative Flows

- The knowledge server is down: the KB explorer lists no documents and a search shows an error; the cockpit still
  reads the files.

## Postconditions

- The person knows what the OMS does and what is built.

## Requirements

- [FR-035 Browse the knowledge base in a web UI](../functional-requirements/FR-035-browse-knowledge-base.md)
- [FR-046 Browse the knowledge base by OKF type, metadata and links](../functional-requirements/FR-046-okf-aware-kb-explorer.md)
- [FR-048 Browse the capability catalogue](../functional-requirements/FR-048-browse-capability-catalogue.md)
