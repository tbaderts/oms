---
aliases: [non-functional-requirements/NFR-007-observability]
type: Requirement
title: "Observable command processing"
description: "Every service exports traces, metrics and logs, and a command can be followed from its entry through its tasks to the published message."
tags: [non-functional, observability, tracing, metrics, logs]
status: stable
updated: "2026-12-28T23:31:22Z"
id: "NFR-007"
priority: "should"
implementation: "partial"
capability: "/capabilities/monitoring-and-alerting.md"
category: "observability"
metric: "Services that export all three signals; commands without a trace from entry span to task spans and publish"
target: "All services; 0 (of the sampled commands)"
generated: { by: claude-code/claude-opus-5-5, at: "2026-11-02T13:40:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/orchestration/TaskOrchestrator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/OpenTelemetryLogging.java"
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OtlpExportIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PipelineTracingIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OutboxTraceIntegrationTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/telemetry/OtlpExportIntegrationTest.java"
  - resource: "repo:oms-exchange-simulator/src/test/java/org/omslab/simulator/telemetry/OtlpExportIntegrationTest.java"
  - resource: "repo:oms-core/scripts/lgtm-smoke-test.ps1"
---
# NFR-007 Observable command processing

Every service exports traces, metrics and logs, and a command can be followed from its entry through its tasks to the published message.

| Category | Metric | Target |
|---|---|---|
| observability | Services that export all three signals; commands without a trace from entry span to task spans and publish | All services; 0 (of the sampled commands) |

## How it is met

- oms-core, the streaming service, the exchange simulator and the price service export all three signals over OTLP when
  `OTLP_EXPORT_ENABLED=true`. The default is off; compose switches it on.
- In oms-core a command's trace has a span for the entry, the processor, the pipeline and each task. A failed task marks
  its span and the pipeline span as errors.
- The trace context crosses Kafka and the outbox, so a command, what it publishes and the venue's answers
  are one trace. A later command on the same order, such as a cancel, has a trace of its own.
- Business ids are span attributes, never metric tags.

How a service does this: [Logging and Tracing](../../architecture/patterns/logging-and-tracing.md). The stack,
dashboards and alerts: [Observability](../../infrastructure/observability.md). Policy P-15 requires it of new flows.

## How it is verified

- `OtlpExportIntegrationTest` in oms-core, the streaming service and the simulator: the signals reach an OTLP endpoint.
- `PipelineTracingIntegrationTest`: the span tree over HTTP and Kafka, error spans, the publish span, and no id-like
  metric tag.
- `OutboxTraceIntegrationTest`: a published record is in the trace of its command.
- `oms-core/scripts/lgtm-smoke-test.ps1` checks the running stack. It is started by hand.

## Known gaps

This is why the requirement is partial:
- The Spring backend of oms-ui exports no signals.
- The price service has no automated test of its telemetry export.
- The streaming service, the simulator and the price service have no processing spans of their own below the entry span.

Capability: [System Monitoring and Alerting](../monitoring-and-alerting.md).
