# Proposal — SPEC-0202: Add fault injection to the scenario suite

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The scenario suite in mission-control proves the order flow only while everything works. The knowledge base promises more:

- a repeated answer of the venue takes effect once ([Idempotence](../../../oms-knowledge-base/architecture/concepts/idempotence.md));
- a fact of the venue that the order's state does not allow is kept as a dead letter, holds the order, and can be
  redriven ([Kafka Messaging](../../../oms-knowledge-base/architecture/patterns/kafka-messaging.md));
- while the broker is away, messages wait in the outbox and none is lost;
- a command that meets a locked order is retried from Kafka, and answered 409 over REST.

Tests inside oms-core cover parts of this, with test containers and without a venue. Nothing proves it between the
running services, and nobody can provoke such a case on purpose: the simulated venue always sends each answer once and
in order. In these cases an OMS loses quantity or books it twice, and an error is found late. The
[Software Factory](../../../oms-knowledge-base/delivery/software-factory.md) lists fault injection as the missing part of its evidence
block; SPEC-0196 and SPEC-0200 left their open cases to this ticket.

## What Changes

- **Faults of the venue.** An instruction of the simulator's control API can also say that the venue, for this one order:
  - sends each of its answers **twice**;
  - **loses** its accept or its fill: the venue has done it, but never tells the OMS;
  - sends the fill **before** the accept;
  - reports a fill **larger than the order**;
  - **busts** its fill afterwards, or **corrects** its quantity.
- **Faults of the stack.** A scenario can take the broker away for a while, and can hold the database lock of one order.
  The suite always ends the fault, also when the scenario fails or is interrupted.
- **Eight new scenarios**, which `spec verify` runs with the others. The suite takes longer, by 3 minutes at most.
- **Mission Control** is shown to go on reading after a broker outage during a run, and is changed where it does not.

Nothing changes for an order without an instruction, and the API stays off by default.

## Scope

### In scope

- The additions to the contract, the simulator, and the suite's helpers and scenarios.
- Mission Control's Kafka reader and its load run during a broker outage.
- The knowledge base.

### Out of scope

- **Changing oms-core.** If a scenario shows that it breaks a promise above, I stop and report it; the fix gets a
  ticket of its own.
- Other faults: an outage of PostgreSQL, the Schema Registry, Keycloak or the price service, slow networks, full disks.
- Load runs with faults. This laptop cannot carry them.
- Buttons or an API in Mission Control for causing faults, and running the suite in CI.
- Lost or repeated answers to cancel and replace requests.

## Acceptance Criteria

- **AC-1** — Given an instruction to send each answer twice, when a MARKET order of 300 is created on the running stack, then
  it ends FILLED with `cumQty` 300, each `execId` is stored once, and no command of this order is dead-lettered.
- **AC-2** — Given an instruction to lose the fill, when a MARKET order is created on the running stack and a cancel is then
  requested, then the order stays LIVE with `cumQty` 0, and the venue refuses the cancel with "Too late to cancel"; and given one to
  lose the accept, when its order arrives, then the simulator sends no accept.
- **AC-3** — Given an instruction to send the fill before the accept, when a MARKET order is created on the running stack, then
  both commands are on the dead-letter topic and the order is UNACK with `cumQty` 0; and when they are redriven as the
  runbook says, then the order ends FILLED with the fill booked once.
- **AC-4** — Given an instruction to report a fill larger than the order, when the order is created on the running stack, then
  the fill is dead-lettered, `cumQty` stays 0, and a REST command for the order answers 409 `key-held`; and when the hold is
  released as the runbook says, then the order can be ended.
- **AC-5** — Given an instruction to bust the fill, when a MARKET order of 300 has filled on the running stack, then it is LIVE
  again with `cumQty` 0; and given one to correct the fill to 200, then it is LIVE with `cumQty` 200 and `leavesQty` 100.
- **AC-6** — Given a broker that does not answer, when a MARKET order is created over REST on the running stack, then it is
  accepted with 201 and is UNACK in the query API; and when the broker is back after at least 15 seconds, then the order ends
  FILLED, without a restart of any service, and the suite's Kafka reader has every version of it.
- **AC-7** — Given a database transaction that locks an order for longer than oms-core's lock timeout, when a cancel request for
  it is sent over REST, then it answers 409 with `retryable` true; and when the venue's answer arrives during the lock, then it is
  applied once after the lock ends, and nothing is dead-lettered.
- **AC-8** — Given a load run in Mission Control, when its broker connection is lost and comes back before the completion timeout,
  then the run ends COMPLETED with no order reported as incomplete.
- **AC-9** — Given a scenario that fails, or a suite interrupted with SIGINT, while a fault is active, when the suite ends, then
  the broker runs and the lock is released; and given a stack whose broker and database are not this repository's compose
  containers, when a scenario asks for a fault of the stack, then it fails with that reason and stops nothing.
- **AC-10** — Given an instruction whose faults contradict each other or need a fill that it excludes, when it is sent, then the
  API answers 400 with Problem+JSON and keeps nothing.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-exchange-simulator, mission-control, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-simulator-api.yml`: new optional fields, additive. Avro: none; the bust and correct commands exist |
| Data (tables, migrations) | No migration. Each suite run leaves about ten more finished orders in the local database. AC-4 deletes the hold of its own order, as the runbook describes |
| Events / Kafka topics | No new topic. Each run leaves a few records on `commands.oms-core.DLT` of the local broker; when the observability stack runs, the alerts `oms-dead-letters` and `oms-venue-fact-refused` can fire |
| Consumers (oms-ui, downstream) | During the broker scenario, every user of the local stack is without Kafka for under a minute |
| Knowledge base | `architecture/context/exchange-simulator.md`, `capabilities/functional-requirements/FR-103-instruct-the-venue.md`, `capabilities/exchange-simulation.md`, `domain/concepts/execution-reporting.md` (says the simulator sends no bust), `delivery/testing.md`, `delivery/software-factory.md`, `tools/mission-control.md`, `log.md` |

## Open Questions

- [resolved] One ticket or two (venue faults, stack faults)? → assumption: one. They share the helpers, the scenarios and the
  documentation, and a second ticket would repeat the 40-minute verification. Send it back if you prefer two.
- [resolved] Should every `spec verify` with the `stack` module include the broker outage? → assumption: yes. A check that must
  be asked for is not evidence. The broker scenario runs on its own, so it disturbs no other scenario.
- [resolved] May the suite touch the database directly? → assumption: yes, only the local compose container, and only to lock one of
  its own orders and to release the hold of AC-4. There is no API for the release
  ([TD-30](../../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md)).
- [resolved] How is AC-8 proven without a load run on this laptop? → assumption: by an automated test of the run engine with the real
  Kafka reader and an interrupted connection. AC-6 proves the same reader against the real broker.
- [resolved] What about SPEC-0201, which changes the ports in `docker-compose.yml`? → assumption: no conflict. This ticket does not
  need to change that file.
