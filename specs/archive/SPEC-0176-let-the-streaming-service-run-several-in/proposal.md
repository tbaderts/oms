# Proposal — SPEC-0176: Let the streaming service run several instances

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Only one instance of the streaming service can run. With two, each blotter would silently miss a part
of the live events.

- **Cause.** All instances use the consumer group `streaming-service-group`. Kafka gives each partition
  to one member of a group, so each event reaches one instance, and the service passes it only to the
  blotters connected to itself.
- **Nothing says so.** The setting `CONSUMER_GROUP` is documented as an ordinary option. Starting a
  second instance looks like it works: snapshots are complete and some events arrive.
- **Today's deployment is not affected.** One instance runs.

oms-core can already run twice. The streaming service is where every blotter is connected, so it
cannot be restarted or upgraded without interrupting all of them. If nothing is done, the first
attempt to run a second one, even for a short time during an upgrade, gives traders blotters with
missing updates.

Related pages: [Streaming Service](../../../oms-knowledge-base/architecture/context/streaming-service.md),
[Kafka messaging](../../../oms-knowledge-base/architecture/patterns/kafka-messaging.md).

## What Changes

The ticket names two ways: every instance reads all events, or only one may run. This proposal takes the
first.

- **Every instance reads every event** of `oms_orders` and `oms_executions`, starting with the events
  that arrive after it started. History comes from the snapshot, as today.
- **An instance accepts subscriptions only when it is reading.** Without a stored position, an event
  between a snapshot and the start of the reading would be lost.
- **Instances that no longer run leave no false alarm.** The alert for consumer lag does not fire for
  one that was stopped for good, and still fires for a running one that falls behind.
- **`CONSUMER_GROUP`** keeps a meaning that works with several instances, or is removed. The design decides.

## Scope

### In scope

- How the two consumers join Kafka, the start of an instance, and its readiness.
- The consumer-lag alert, its panels and its runbook, as far as they name the group.
- The documentation: how many instances may run, and what each reads.

### Out of scope

- **Running two instances in the compose stack**, a load balancer, and the address the UI connects to.
- **Moving a blotter to another instance without a new snapshot.** A lost connection already leads to a
  new subscription with a snapshot.
- **Load measurements with several instances.** This laptop cannot run them; the behaviour is tested
  with two instances of the consumer against one Kafka container.
- **oms-core and the simulator.** Their groups must share the work, as they do.

## Acceptance Criteria

- **AC-1** — Given two running instances with a subscriber each and the same filter, when 100 order
  changes and 100 fills over several partitions are published, then each of the two subscribers receives
  all of them, in the order of their versions for each order.
- **AC-2** — Given one running instance, when a second one starts and later stops, then the subscriber of
  the first misses no event published during that time.
- **AC-3** — Given topics that already hold events, when a new instance starts, then it sends none of
  them to its subscribers as live events.
- **AC-4** — Given an instance that is starting, when a client subscribes before the instance reads the
  topics, then the subscription ends with an error and its readiness check says not ready; and an event
  published right after the first accepted subscription read its snapshot reaches the subscriber.
- **AC-5** — Given an instance that loses Kafka and gets it back, when events were published meanwhile,
  then its connected subscribers receive them.
- **AC-6** — Given an instance that was stopped for good while events go on, when the consumer-lag rule is
  evaluated, then it does not fire for it; given a running instance that is more than 1,000 records
  behind for 5 minutes, then it fires.
- **AC-7** — Given a record that cannot be decoded and two instances, when both read it, then each goes on
  with the next record, and the dead-letter topic has at most one copy for each instance.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-streaming-service, oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | No new topic. The streaming service's consumer groups change; `streaming-service-group` is no longer used and expires on the broker |
| Consumers (oms-ui, downstream) | None in behaviour. Kafka delivers every event once for each instance |
| Knowledge base | `architecture/context/streaming-service.md`, `architecture/patterns/kafka-messaging.md`, `infrastructure/observability.md` (lag runbook), README of oms-streaming-service. The alert rules and dashboards are in oms-core |

## Open Questions

- [resolved] Own reading for each instance, or only one instance allowed? → recommendation: own reading.
  Enforcing a single instance needs a lock and still interrupts every blotter at each upgrade.
- [resolved] A record that cannot be decoded is dead-lettered once for each instance. Is that acceptable?
  → assumption: yes. These dead letters are for diagnosis, nothing redrives them, and agreeing on one
  copy would need coordination between the instances.
- [deferred] When will two instances really run? → deployment is a separate decision, with its load
  balancer. Nothing here changes how one instance behaves for its users.
