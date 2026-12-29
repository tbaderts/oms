---
type: Requirement
title: "One Kafka error policy in every service"
description: "Every service that uses Kafka retries, classifies and dead-letters failures by the same shared policy."
tags: [non-functional, reliability, kafka, retry, dead-letter]
status: stable
updated: "2026-12-28T23:25:34Z"
id: "NFR-022"
priority: "must"
implementation: "implemented"
capability: "/capabilities/failure-recovery.md"
category: "reliability"
metric: "Retry window before a record is dead-lettered; Kafka clients without the policy"
target: "2 min, with waits of 0.5 s doubling to 30 s (configured defaults); 0 clients"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-kafka-errors/src/main/java/org/omslab/kafka/errors/ErrorClassifier.java"
  - resource: "repo:oms-kafka-errors/src/main/java/org/omslab/kafka/errors/ErrorPolicyProperties.java"
  - resource: "repo:oms-kafka-errors/src/test/java/org/omslab/kafka/errors/ErrorPolicyPropertiesTest.java"
  - resource: "repo:oms-kafka-errors/src/test/java/org/omslab/kafka/errors/NoServiceCopiesTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/kafka/errors/KafkaClientCoverageTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandErrorPolicyIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/kafka/StreamErrorPolicyIntegrationTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/kafka/OrderListenerErrorPolicyIntegrationTest.java"
---
# NFR-022 One Kafka error policy in every service

Every service that uses Kafka retries, classifies and dead-letters failures by the same shared policy.

| Category | Metric | Target |
|---|---|---|
| reliability | Retry window before a record is dead-lettered; Kafka clients without the policy | 2 min, with waits of 0.5 s doubling to 30 s (configured defaults); 0 clients |

## How it is met

The library `oms-kafka-errors` holds the policy. oms-core, the streaming service and the exchange simulator import it and
set the same values under `kafka.error-policy`:
- a failure that may pass is retried for the window, then dead-lettered;
- a failure that a retry cannot cure is dead-lettered at once;
- dead letters go to `<topic>.<service>.DLT`.

oms-core adds one exception: a conflict between concurrent commands is retried without end. Details:
[Kafka Messaging](../../architecture/patterns/kafka-messaging.md).

## How it is verified

- `CommandErrorPolicyIntegrationTest`, `StreamErrorPolicyIntegrationTest` and `OrderListenerErrorPolicyIntegrationTest`:
  retry, window and immediate dead letter in each service.
- `KafkaClientCoverageTest` in each service fails when a Kafka client is neither covered nor exempt with a reason.
- `NoServiceCopiesTest` fails when a service carries its own copy of a policy class.
- `ErrorPolicyPropertiesTest`: the default values.

## Known gaps

- Mission Control reads the order topics without the policy. It only measures load runs.
- The API redrives only `commands.oms-core.DLT` and parked outbox messages. The dead letters of the streaming service and
  the simulator have no redrive.

Capability: [Failure Inspection and Recovery](../failure-recovery.md).
