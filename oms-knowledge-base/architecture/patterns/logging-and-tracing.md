---
type: Pattern
title: "Logging and Tracing"
description: "How a service logs, traces and correlates work in the OMS: the correlation block on every log line, commandId and correlationId in the MDC, OTLP export of traces, logs and metrics to Alloy, and how a trace crosses Kafka and the outbox."
tags: [pattern, logging, tracing, opentelemetry, correlation, observability]
status: draft
updated: "2026-12-17T08:00:00Z"
sources:
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/logback-spring.xml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/OpenTelemetryLogging.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/CommandListener.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/config/LoggingConfigTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/config/TelemetryConfigurationTest.java"
  - resource: "repo:oms-core/src/main/java/org/example/common/orchestration/TaskOrchestrator.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/MessagePublisher.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/PipelineTracingIntegrationTest.java"
---
# Logging and Tracing

**Use this pattern in every Spring service** (oms-core, the streaming service, the exchange
simulator, the MCP server). Where the telemetry goes and how to look at it:
[Observability](../../infrastructure/observability.md).

## Every log line is correlated

The log pattern starts with a correlation block (`logging.pattern.correlation`):

```
[<service>,<traceId>,<spanId>,<commandId>,<correlationId>]
```

- `traceId` and `spanId` come from Micrometer Tracing (the current span).
- `commandId` and `correlationId` come from the MDC. `CommandListener` puts them there for the
  duration of one Kafka command and removes them afterwards; they are empty on other lines.
- Put an id into the MDC only for the scope of the work it belongs to, in a `try`/`finally`.

## Telemetry export

- Traces, logs and metrics are exported over OTLP/HTTP to Grafana Alloy when
  `OTLP_EXPORT_ENABLED=true` (compose sets it; host-native runs default to off), at
  `OTLP_ENDPOINT` (`http://alloy:4318` in compose, `http://localhost:4318` on the host).
- Logs reach OTLP through the `OTEL` appender in `logback-spring.xml`, which `OpenTelemetryLogging`
  connects to the SDK at startup. It exports the MDC as attributes and the current trace and span
  ids, so Loki lines link to Tempo traces.
- Sampling is `TRACING_SAMPLING_PROBABILITY` (0.1 by default, 1.0 in compose).
- Everything is labelled `service_name`. Nothing scrapes `/actuator/prometheus` any more: metrics are
  pushed.

## Crossing service boundaries

- **HTTP.** Spring's observed `RestClient`/`WebClient` propagate the W3C `traceparent` header.
- **Kafka.** Templates and listener containers have observation enabled
  (`setObservationEnabled(true)`, or `observation-enabled: true` in the simulator), so the
  consumer's span continues the producer's trace.
- **The outbox breaks the trace on purpose.** A command's trace ends at commit; the relay publishes
  later, on its own thread, in a new trace. To follow one business flow across it, use the ids that
  travel with the data: `commandId`, `correlationId` and `causationId` (stored on every event,
  SPEC-0049) rather than the trace id. In Tempo the publish span carries `oms.correlation_id`
  (SPEC-0082, below).

## Spans inside oms-core (SPEC-0082)

A command's trace in oms-core reads:

```
http post /api/command/execute        (or: commands process — the Kafka consumer span)
└─ OrderCreateCommandProcessor#process  (@Observed on each processor)
   └─ pipeline OrderCreationPipeline    (TaskOrchestrator: oms.pipeline)
      ├─ task ValidateOrderTask         (oms.task, one per task reached)
      ├─ task AssignOrderIdTask
      └─ …
```

- **The pipeline span carries the business ids** as attributes: `oms.order_id`,
  `oms.correlation_id` and `oms.command_type`. It also carries `oms.pipeline` and `outcome`.
- **Task spans carry** `oms.task` and `outcome` (`success`, `failure`, `skipped`, `warning`).
- **A failed task marks its span and the pipeline span as ERROR**, with an `exception` event. A
  failure without an exception is recorded as `TaskOrchestrator.TaskFailureException`.
- **A task's exception is logged once at ERROR**, by `TaskOrchestrator`, with the task's name, the
  context's ids (`oms.order_id`, `oms.correlation_id`) and the stack trace (SPEC-0134). Tasks and
  processors add no ERROR line of their own for it. A refusal is logged at WARN by the processor
  and writes no ERROR line, with one exception: a duplicate caught by the unique constraint, which
  reaches the orchestrator as an exception.
- **The relay's send is `outbox publish <topic>`**, with the template's `<topic> send` producer
  span inside it. It carries `oms.order_id`, `oms.correlation_id` (from the outbox row's
  `correlation_id`) and `oms.aggregate_id`.
- **Following one flow across the outbox.** In Tempo, search
  `{ span.oms.correlation_id = "<id>" }`: it returns the command trace and the publish trace.
- **Ids go on spans, never on metric tags.** In Micrometer terms, business ids are
  *high-cardinality* key values, which become span attributes only. Pipeline, task, command type,
  topic, outcome and error are *low-cardinality*: they are also timer tags. A context adds its own
  keys through `TaskContext.lowCardinalityObservationKeys()` and
  `highCardinalityObservationKeys()`. `PipelineTracingIntegrationTest#noIdLikeMetricTags` fails
  the build on an id-like tag.

## Do and don't

- Do log at INFO what a support engineer needs to follow one order (command received, applied or
  refused, published), with the order id in the message.
- Don't log whole payloads or secrets; the command is already in `order_events` and `command_log`.
- Don't create a logger configuration per service: copy `logback-spring.xml` and
  `OpenTelemetryLogging` ([Service Template](service-template.md)).
