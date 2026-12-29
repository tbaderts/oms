---
aliases: [functional-requirements/FR-026-map-blotter-records]
type: Requirement
title: "Map OMS messages to blotter records"
description: "Order and execution messages from Kafka are mapped to blotter rows with every field the UI shows."
tags: [functional, real-time-streaming, blotter, mapping]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-026"
priority: "must"
implementation: "implemented"
capability: "/capabilities/real-time-streaming.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/mapper/OrderMessageMapper.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/mapper/OrderMessageMapperTest.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/mapper/ExecutionMessageMapper.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/mapper/ExecutionMessageMapperTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/model/StreamedFieldsTest.java"
---
# Map OMS messages to blotter records

Orders come from `oms_orders` and fills from `oms_executions`. A test compares the mapped fields with the
list of streamed fields the UI declares, for live messages.

Capability: [real-time-streaming](../real-time-streaming.md).
