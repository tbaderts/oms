# Implementation Patterns

How recurring technical problems are solved in this codebase: messaging, transactions, logging and tracing, the service template, contract-first code generation. Follow these when adding code.

Part of [Architecture](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [Contract-first Code Generation](contract-first-codegen.md) — How an API or message change flows from the OpenAPI and Avro sources in oms-contracts to generated models and interfaces, and the rules that keep every consumer compatible.
- [Kafka Messaging](kafka-messaging.md) — Kafka consumer and producer setup in every OMS service, with the shared error policy: which exceptions are retried and for how long, dead-letter topics and their headers, order trees held behind a dead letter, and how an operator redrives a message.
- [Logging and Tracing](logging-and-tracing.md) — How a service logs, traces and correlates work in the OMS: one outcome line per command, the correlation block on every log line, the command's ids in the MDC, the payload logger, OTLP export of traces, logs and metrics to Alloy, and how a trace crosses Kafka and the outbox.
- [Service Template](service-template.md) — The shape every Java microservice in the OMS repository shares: Gradle composite build with oms-contracts, Java 25 and Spring Boot 4.1, configuration by environment variable, OTLP telemetry, actuator health, a two-stage Dockerfile and an entry in the root docker-compose.yml.
- [Transactions and Locking](transaction-handling.md) — One command, one database transaction in oms-core: where the transaction begins and ends for each command, the lock order in an order tree, isolation, the version check, the limits on every database wait, what is retried, and what runs after commit.
