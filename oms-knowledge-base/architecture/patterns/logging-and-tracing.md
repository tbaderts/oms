---
type: Pattern
title: "Logging and Tracing"
description: "How a service logs, traces and correlates work in the OMS: one outcome line per command, the correlation block on every log line, the command's ids in the MDC, the payload logger, OTLP export of traces, logs and metrics to Alloy, and how a trace crosses Kafka and the outbox."
tags: [pattern, logging, tracing, opentelemetry, correlation, observability]
status: draft
updated: "2026-12-25T10:30:00Z"
sources:
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/logback-spring.xml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/config/OpenTelemetryLogging.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandMdc.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/command/CommandFacts.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandLogLinesIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/CommandPayloadLogIntegrationTest.java"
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
- `commandId` and `correlationId` come from the MDC (next section); they are empty on lines logged
  outside a command.
- Put an id into the MDC only for the scope of the work it belongs to, in a `try`/`finally`.

## One line per command (SPEC-0141)

`CommandDispatcher.dispatch` logs **one line at INFO or above for each command**, over REST, Kafka
and from the schedulers alike, once the command's transaction has ended:

| Outcome | Level | Line |
|---|---|---|
| applied, committed | INFO | `<Type> applied: orderId=… version=… <facts>` |
| refused, or a type nobody handles | WARN | `<Type> refused: orderId=… reason=…` |
| a repeat of something applied (its `commandId`, or its fill) | INFO | `<Type> repeated: orderId=… commandId=… reason=…` |
| lost to a concurrent command (lock timeout, deadlock, lost version race); one per attempt | WARN, no stack trace | `<Type> lost to a concurrent command: orderId=… cause=<class>: <message>` |
| any other exception; one per attempt | ERROR, with the stack trace | `<Type> failed: orderId=… cause=…` |

An id that is missing prints as `-`. A create that is not applied has no order, unless the client
chose the id; its line adds `clOrdId=…` after the `orderId`. The facts come
from `CommandFacts`:

| Command | Facts |
|---|---|
| `OrderCreateCmd` | `account symbol side orderQty ordType price state` |
| `ExecutionCreateCmd` | `execId lastQty lastPx cumQty leavesQty state` |
| `OrderReplaceRequestCmd`, `OrderReplaceCmd` | `state orderQty price`, and `pendingOrderQty pendingPrice` when set |
| `OrderPlaceCmd` | `state placeQty marketOrderId` |
| `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd` | `execId action cumQty leavesQty state` |
| every other command | `state` |

**The ids are in the MDC of every line logged during a dispatch**, at any level: `commandType`,
`orderId`, and `commandId` and `correlationId` when the command has them. The dispatcher opens the
scope (`CommandMdc`) and closes it; a create that brings no
`orderId` gets it when `AssignOrderIdTask` assigns it.
Nothing else sets these keys.

**The steps are at DEBUG**: the processors, the orchestrator, the tasks, `OrderEventAppender`'s
`Recorded …`, `MessagePublisher`'s `Published …`, the per-order lines of the expiry and end-of-day
jobs, and the Kafka retry listener's line per attempt. Switch one package on to see them, for example
`logging.level.org.example.oms.service.execution=DEBUG`.

**What else is logged at INFO or above**:
- what the error policy did with a Kafka record: kept for an operator, dead-lettered, still in
  conflict after 120 attempts;
- the state of the system: the relay's publish failures, a command-log row that could not be written,
  the price service's circuit, an order whose venue has no calendar, the summaries of the jobs.

**The payload logger.** `oms.command.payload` writes every dispatched command at DEBUG as one line of
bare JSON, in the form the command API accepts. It is off by default, because a payload is client
data. `OMS_COMMAND_PAYLOAD_LOG=DEBUG` switches it on; compose does. To replay a line, post it to
`/api/command/execute`. A create without an `orderId` gets a new one, so the later commands of that
order do not fit the replayed order.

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
- **A task's exception is logged once at ERROR**, by the dispatcher, with the stack trace and the
  name of the task ([above](#one-line-per-command-spec-0141)). Tasks, processors and the orchestrator
  add no line at INFO or above for it.
- **The relay's send is `outbox publish <topic>`**, with the template's `<topic> send` producer
  span inside it. It carries `oms.order_id`, `oms.correlation_id` (from the outbox row's
  `correlation_id`) and `oms.aggregate_id`.
- **Following one flow across the outbox.** In Tempo, search
  `{ span.oms.correlation_id = "<id>" }`: it returns the command trace and the publish trace.
  A command sent without a correlation id is published under its root order id (SPEC-0145), but its own
  spans and log lines carry none: find its command trace with `{ span.oms.order_id = "<id>" }`.
- **Ids go on spans, never on metric tags.** In Micrometer terms, business ids are
  *high-cardinality* key values, which become span attributes only. Pipeline, task, command type,
  topic, outcome and error are *low-cardinality*: they are also timer tags. A context adds its own
  keys through `TaskContext.lowCardinalityObservationKeys()` and
  `highCardinalityObservationKeys()`. `PipelineTracingIntegrationTest#noIdLikeMetricTags` fails
  the build on an id-like tag.

## Do and don't

- Do log at DEBUG in a task or processor. The dispatcher logs the outcome; what a support engineer
  should see of a new command type goes into `CommandFacts`.
- Don't log an exception and rethrow it: whoever ends the work logs it, once.
- Don't log whole payloads or secrets; the payload logger does the first when it is switched on.
- Don't create a logger configuration per service: copy `logback-spring.xml` and
  `OpenTelemetryLogging` ([Service Template](service-template.md)).
