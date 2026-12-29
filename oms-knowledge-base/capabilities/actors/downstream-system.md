---
type: Actor
title: "Downstream System"
description: "A system that consumes what the OMS publishes: the streaming service today, booking and analytics later."
tags: [actor, system, consumer]
status: stable
updated: "2026-12-28T23:02:16Z"
kind: "system"
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/KafkaEventStreamProvider.java"
---
# Downstream System

A system that consumes what the OMS publishes: the streaming service today, booking and analytics later.

## Responsibilities of the Downstream System

- Consumes order and execution events from Kafka.
- Recognises a repeated record by its keys.
- Books or analyses fills (planned).
