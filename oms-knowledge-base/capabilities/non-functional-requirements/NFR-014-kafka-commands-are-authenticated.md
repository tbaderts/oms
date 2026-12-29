---
type: Requirement
title: "Kafka commands are authenticated"
description: "A command on the Kafka topic is accepted only from a known producer that may send its type."
tags: [non-functional, security, kafka, authentication]
status: draft
updated: "2026-12-28T22:47:40Z"
id: "NFR-014"
priority: "should"
implementation: "not-implemented"
capability: "/capabilities/access-control.md"
category: "security"
metric: "Commands accepted from an unauthenticated producer"
target: "No target agreed"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/CommandListener.java"
  - resource: "repo:docker-compose.yml"
---
# NFR-014 Kafka commands are authenticated

A command on the Kafka topic is accepted only from a known producer that may send its type.

| Category | Metric | Target |
|---|---|---|
| security | Commands accepted from an unauthenticated producer | No target agreed |

## What exists today

It is not built. oms-core accepts every well-formed command that reaches the topic `commands`, venue and operator types
included, and checks no role. The `producer` header is recorded as the principal, but anybody can set it. Over REST the
same commands need a role.

## Known gaps

- The whole requirement: TD-15 in the [debt register](../../architecture/technical-debt/technical-debt-register.md).
  Until it is closed, access to the broker is the only protection.

Capability: [Access Control and Entitlements](../access-control.md).
