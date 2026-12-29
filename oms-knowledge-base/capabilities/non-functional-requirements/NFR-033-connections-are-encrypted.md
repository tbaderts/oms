---
type: Requirement
title: "Connections are encrypted"
description: "Traffic to and between the services, to Kafka and to the databases is encrypted, so that nobody on the network can read orders or tokens."
tags: [non-functional, security, tls, encryption, transport]
status: draft
updated: "2026-12-28T23:20:44Z"
id: "NFR-033"
priority: "must"
implementation: "not-implemented"
capability: "/capabilities/access-control.md"
category: "security"
metric: "Share of network connections that use TLS"
target: "100% outside a developer machine"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T23:13:38Z" }
sources:
  - resource: "repo:docker-compose.yml"
  - resource: "repo:oms-core/src/main/resources/application.yml"
---
# NFR-033 Connections are encrypted

Traffic to and between the services, to Kafka and to the databases is encrypted, so that nobody on the network can read orders or tokens.

| Category | Metric | Target |
|---|---|---|
| security | Share of network connections that use TLS | 100% outside a developer machine |

## What exists today

It is not built. The local stack uses plain HTTP, WebSocket, Kafka (`PLAINTEXT` listeners) and PostgreSQL
connections. That is enough on one developer machine, and no other environment exists.

## Known gaps

- Bearer tokens travel unencrypted, so a shared environment must not run like this.
- Kafka clients do not sign in to the broker either ([NFR-014](NFR-014-kafka-commands-are-authenticated.md)).

Capability: [Access Control and Entitlements](../access-control.md).
