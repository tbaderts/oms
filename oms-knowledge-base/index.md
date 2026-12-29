---
okf_version: "0.2"
---
# OMS Knowledge Base

Domain knowledge, requirements, architecture and ways of working of OMSLab, an open-source Order
Management System (OMS) and a platform for AI-augmented development.
This folder is an Open Knowledge Format bundle; see [Knowledge Base Conventions](okf-conventions.md)
for the format and how to contribute.

**Where to start.** To learn what the OMS does and what is built, read the
[capabilities](capabilities/index.md). To change code, read the [architecture](architecture/index.md)
(especially its implementation patterns and decisions) and the [core framework](framework/index.md).
To understand an order, start with the [domain model](domain/model/index.md) and the
[order lifecycle](domain/concepts/order-lifecycle.md).

## Sections

- [Capabilities](capabilities/index.md) — what the OMS can do (implemented, partial, planned), with use cases, actors and functional and non-functional requirements
- [Domain](domain/index.md) — the domain model, the domain concepts and specifications, and the interfaces (command, query, REST read and message APIs)
- [Core OMS Framework](framework/index.md) — core architecture, CQRS, event log, state machine, validation engine, task orchestrator, query engine, exception handling
- [Architecture](architecture/index.md) — C4 model and components, architecture concepts, decisions (ADRs), implementation patterns, technical debt, performance measurements
- [Infrastructure](infrastructure/index.md) — local Docker stack, observability
- [User Interface](ui/index.md) — UI specifications and the design system
- [Tools](tools/index.md) — knowledge server (MCP), KB explorer, developer cockpit, mission control
- [Software Delivery](delivery/index.md) — spec-driven development, testing, CI/CD and release, software factory, AI-augmented development
- [Semantic Layer](semantic-layer/index.md) — how this knowledge base is organised and checked, the knowledge graph, suggestions for semantic search

Process journeys (storyboards) live in `storyboards/`, managed by the developer cockpit; they are
not part of the bundle.

## Conventions and history

- [Knowledge Base Conventions](okf-conventions.md) — the OKF conventions this bundle follows
- [Log](log.md) — notable changes, newest first
