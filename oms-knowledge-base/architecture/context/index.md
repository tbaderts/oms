# System Context and Components

The OMS in its environment, and each deployable module: what it does, what it talks to, where its code lives.

Part of [Architecture](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [C4 Model](c4-model.md) — The architecture diagrams of the OMS: system context, containers with ports, the component list, Kafka topics with producers and consumers, storage and replication, and the round trip of an order.
- [oms-core](oms-core.md) — The command and query service of the OMS: what it owns, its packages and command processors, its run profiles (oms-core and the read-only oms-query), and which page describes each part.
- [Streaming Service](streaming-service.md) — The service that streams orders and executions to the trade blotter over RSocket: snapshot then live events, version and filter handling, Kafka failures, running several instances, settings.
- [Exchange Simulator](exchange-simulator.md) — The simulated venue: which order messages it answers with accept, fill, reject, cancel or replace commands, how it prices and splits fills, its settings, metrics and limits.
- [Price Service](price-service.md) — Owns market data for the other services: instrument search from a local list, quotes from Alpha Vantage within a daily request budget, end-of-day closes as the fallback, and why this provider was chosen.
- [OMS UI](oms-ui.md) — The web application of the OMS: a React frontend for order entry, blotters and administration, served by a small Spring Boot backend that forwards market data; how it is built and tested.
- [oms-contracts](oms-contracts.md) — The library with the only copy of the OpenAPI specs and Avro schemas: what each file defines, which model packages are generated, which service uses what, and the checks that protect compatibility.
- [Market Adapter (planned)](market-adapter.md) — The planned venue adapter that will connect the OMS to real markets over FIX, taking the exchange simulator's place behind the same Kafka contract: consume oms_orders, answer with commands.
