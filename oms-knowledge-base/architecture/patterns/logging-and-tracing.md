---
type: Pattern
title: "Logging and Tracing"
description: "How a service logs, traces and correlates work in the OMS: one outcome line per command, the correlation block on every log line, the command's ids in the MDC, the payload logger, OTLP export of traces, logs and metrics to Alloy, and how a trace crosses Kafka and the outbox."
tags: [pattern, logging, tracing, opentelemetry, correlation, observability]
status: stable
updated: "2026-12-29T00:15:59Z"
sources:
  - resource: "repo:oms-core/src/main/resources/application.yml"
  - resource: "repo:oms-core/src/main/resources/logback-spring.xml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/OpenTelemetryLogging.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandDispatcher.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandMdc.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/command/CommandFacts.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandLogLinesIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/CommandPayloadLogIntegrationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/config/KafkaConsumerConfig.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/LoggingConfigTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/config/TelemetryConfigurationTest.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/orchestration/TaskOrchestrator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/MessagePublisher.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/PipelineTracingIntegrationTest.java"
relations:
  specifies: [/capabilities/monitoring-and-alerting.md]
---
# Logging and Tracing

**Use this pattern in every Spring service** (oms-core, the streaming service, the exchange
simulator, the price service). Where the telemetry goes and how to look at it:
[Observability](../../infrastructure/observability.md).

## Every log line is correlated

In oms-core the log pattern starts with a correlation block (`logging.pattern.correlation`):

```
[<service>,<traceId>,<spanId>,<commandId>,<correlationId>]
```

- `traceId` and `spanId` come from Micrometer Tracing (the current span).
- `commandId` and `correlationId` come from the MDC (next section); they are empty on lines logged
  outside a command.
- The other services do not set the pattern. They have Spring Boot's default block, with the trace and
  span ids only.
- Put an id into the MDC only for the scope of the work it belongs to, in a `try`/`finally`.

## One line per command (SPEC-0141)

`CommandDispatcher.dispatch` logs **one line at INFO or above for each command**, over REST, Kafka
and from the schedulers alike, once the command's transaction has ended:

| Outcome | Level | Line |
|---|---|---|
| applied, committed | INFO | `<Type> applied: orderId=… version=… <facts>` |
| refused, or a type nobody handles | WARN | `<Type> refused: orderId=… reason=…` |
| held behind a dead letter of its order tree | WARN | `<Type> held: orderId=… behind=<topic>/<partition>/<offset>` |
| a repeat of something applied (its `commandId`, or its fill) | INFO | `<Type> repeated: orderId=… commandId=… reason=…` |
| lost to a concurrent command (lock timeout, deadlock, lost version race); one per attempt | WARN, no stack trace | `<Type> lost to a concurrent command: orderId=… cause=<class>: <message>` |
| any other exception; one per attempt | ERROR, with the stack trace | `<Type> failed: orderId=… cause=…` |

A duplicate create is logged as `refused`, not `repeated`. An id that is missing prints as `-`. A create that is not applied has no order, unless the client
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

### Log context and the other lines

**The ids are in the MDC of every line logged during a dispatch**, at any level: `commandType`,
`orderId`, and `commandId` and `correlationId` when the command has them. The dispatcher opens the
scope (`CommandMdc`) and closes it; a create that brings no
`orderId` gets it when `AssignOrderIdTask` assigns it.
In oms-core only `CommandAuthorizer` sets one of these keys as well: `orderId`, for its line about a missing role.

**The steps are at DEBUG**: the processors, the orchestrator, the tasks, `OrderEventAppender`'s
`Recorded …`, `MessagePublisher`'s `Published …`, the per-order lines of the expiry and end-of-day
jobs, and the Kafka retry listener's line per attempt. Switch one package on to see them, for example
`logging.level.org.omslab.core.service.execution=DEBUG`.

**What else is logged at INFO or above** in oms-core:
- **Kafka commands:** a record that is dead-lettered, held or kept for an operator, or still in conflict
  after 120 attempts.
- **Outbox relay:** failed publishes, drains that time out, dead letters.
- **REST errors:** a request that fails validation, and any error the dispatcher has not logged, except a 404.
- **Security and audit:** a caller without the role, signing keys that cannot be fetched, each `[redrive]`.
- **Queries:** each order and execution search with its filters, each metamodel request, ignored filters,
  dead letters that cannot be read.
- **Price service:** failed quotes, a symbol without a price, the circuit opening and closing.
- **Jobs:** summaries and failures, each reconciliation finding, each order archived or not archived, each order
  skipped because it is held, partitions dropped or not created, projection rebuilds, each
  `[instrument-sync]` run that changed instruments, found no listing, refused one or failed.
- **The instance:** start-up lines, topics created, leadership gained or lost, the replica's state.
- **Fallbacks:** a command-log row or payload that could not be written, a gauge that could not be read, an
  order whose venue has no calendar.

### Payload logger

`oms.command.payload` writes every dispatched command at DEBUG as one line of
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
  ids. Grafana links a Tempo trace to its Loki lines, not a line to its trace.
- Sampling is `TRACING_SAMPLING_PROBABILITY` (0.1 by default, 1.0 in compose).
- Everything is labelled `service_name`. Metrics are pushed too: no service has a Prometheus endpoint.
  `/actuator/metrics/{name}` shows a meter's current value.

## Crossing service boundaries

- **HTTP.** Spring's observed `RestClient`/`WebClient` propagate the W3C `traceparent` header.
  The price service clients of the simulator and of oms-ui are not observed, so their calls start a trace of
  their own in the price service.
- **Kafka.** Templates and listener containers have observation enabled
  (`setObservationEnabled(true)`, or `observation-enabled: true` in the simulator), so the
  consumer's span continues the producer's trace.
- **The outbox carries the trace (SPEC-0148).** An outbox row stores the W3C `traceparent` of the span that
  staged it (`trace_parent`), and the relay starts its publish span as a child of that span
  (`OutboxTraceContext`). So one flow is one trace: the command, the publish, the consumers that continue the
  record's `traceparent`, and the commands the venue sends back.
  - **Sampling is decided once**, where the flow starts. A sampled command has its publish spans exported; an
    unsampled one has none, and its records say so to the consumers.
  - **Every send of a row is in the same trace**, also a retry, and a redrive days later. In Tempo such a trace is
    as long as the wait; the gap before the publish span is the time in the outbox.
  - **A row without a stored context** (its command ran in no trace) is
    published in a new trace of its own.
  - **The ids stay** what joins flows in the data: `commandId`, `correlationId` and `causationId` are stored on
    every event, a trace id is not. Traces also expire long before events do.

## Spans inside oms-core

A command's trace in oms-core reads:

```
http post /api/command/execute        (or: commands process — the Kafka consumer span)
└─ OrderCreateCommandProcessor#process  (@Observed on each processor)
   └─ pipeline OrderCreationPipeline    (TaskOrchestrator: oms.pipeline)
      ├─ task ValidateOrderTask         (oms.task, one per task reached)
      ├─ task AssignOrderIdTask
      ├─ …
      └─ task PublishOrderEventTask
         └─ outbox publish <topic>      (the relay, after commit: SPEC-0148)
            └─ <topic> send
               └─ …                     (the streaming service, and the venue with what it answers)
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

### Following one flow in Tempo

- **Search by correlation id.** In Tempo, search
  `{ span.oms.correlation_id = "<id>" }`: it returns the trace that holds the command and its publishes.
  Commands of one flow that arrive separately, such as a client's later cancel, have traces of their own.
  A command sent without a correlation id is published under its root order id, but its own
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
