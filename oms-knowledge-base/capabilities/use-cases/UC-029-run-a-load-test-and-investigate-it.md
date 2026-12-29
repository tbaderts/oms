---
type: Use Case
title: "Run a load test and investigate it"
description: "A developer sends a steady load of orders, reads how long each step took, and asks an AI agent why."
tags: [use-case, performance, benchmark, latency]
status: stable
updated: "2026-12-28T23:16:14Z"
id: "UC-029"
actors: [/capabilities/actors/developer.md, /capabilities/actors/ai-agent.md]
capability: "/capabilities/load-testing.md"
---
# UC-029 Run a load test and investigate it

A developer sends a steady load of orders, reads how long each step took, and asks an AI agent why.

Capability: [load-testing](../load-testing.md). Actors: [Developer](../actors/developer.md), [AI Agent](../actors/ai-agent.md).

## Preconditions

- The stack runs with the exchange simulator and is otherwise idle.

## Main Flow

1. The developer sets the rate, the duration and the kind of orders, and starts the run.
2. Mission Control checks the targets, sends the orders and follows them on Kafka.
3. The developer reads the latency figures of the finished run.
4. The developer asks the AI agent a question about the run; it queries metrics, logs and order events.

## Alternative Flows

- A target is not allowed or does not answer: no order is sent.
- The load generator did not keep the rate: the run is marked, since its figures then describe the generator.
- No model provider is set up: the investigation is off and the rest works.

## Postconditions

- The run and its figures are stored.

## Requirements

- [FR-096 Run a load test](../functional-requirements/FR-096-run-a-load-test.md)
- [FR-097 Investigate a run with an AI agent](../functional-requirements/FR-097-investigate-a-run-with-an-ai-agent.md)
- [NFR-017 Sustained throughput](../non-functional-requirements/NFR-017-sustained-throughput.md)
