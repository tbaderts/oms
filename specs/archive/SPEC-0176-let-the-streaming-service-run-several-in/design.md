# Design — SPEC-0176: Let the streaming service run several instances

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`KafkaConfig`** builds two Reactor Kafka receivers, one per topic, both in the group `${CONSUMER_GROUP:streaming-service-group}`, with
  `auto.offset.reset=latest` and commits by acknowledged record.
- **`KafkaEventStreamProvider`** subscribes to both at startup and passes each event to the subscribers of this process. When a consumer fails, it is
  built again with a growing wait and goes on from the committed offset.
- **A quiet partition has no committed offset.** If its consumer is built again, Kafka applies `latest` again and skips what was published
  meanwhile. This gap exists today, and a new group makes it more common: every partition starts without an offset.
- **Nothing tells whether the service reads yet.** A subscription in the first seconds gets a snapshot and then misses events. `/actuator/health`
  has no part for it.
- **The lag alert** (`oms-kafka-consumer-lag`) reads the lag from the broker for every group, so it also fires for a consumer that is
  down. That is intended for oms-core and the simulator.
- **reactor-kafka 1.3.25** calls its assign listeners inside the poll, where reading a position and seeking are allowed (`ConsumerEventLoop`).

Read: `architecture/context/streaming-service.md`, `architecture/patterns/kafka-messaging.md`, `infrastructure/observability.md` (alerts), SPEC-0071, SPEC-0077,
SPEC-0092, SPEC-0133.

## Approach

**1. A group of its own for each start.** `KafkaConfig` names the group `streaming-service-<8 random hex digits>` once per process, for both
receivers, and logs it. Every instance then gets all partitions. `CONSUMER_GROUP` is removed.

**2. `kafka/LivePositions`** (new component): the next offset for each partition, kept in the process.

| Event | What it does |
|---|---|
| First assignment of a topic with at least one partition | asks each partition for its position, which is its end, and keeps it |
| Later assignment, partition known | seeks to the kept position, whatever was committed |
| Later assignment, partition new (the topic got more partitions) | seeks to its beginning: all its events are newer than this start |
| Record handled or dead-lettered | keeps offset + 1 |

`isReading()` is true once both topics had their first assignment, and stays true. The receivers get it with `addAssignListener`; the provider calls
`handled(record)` after `RecordErrorPolicy#process`. An error in the listener ends the consumer, which is built again as today.

**3. No subscription before that.** Both stream methods of the provider return a `NotReadingYetException` ("The streaming service is starting. Try again
in a few seconds.") while `isReading()` is false, before oms-core is asked. The controller passes it on like a refused filter and logs one
line. oms-ui tries again after 3 s (SPEC-0174).

**4. Readiness.** `KafkaReadingHealthIndicator` (bean `kafkaReading`) is DOWN with the reason until `isReading()`. With `KAFKA_ENABLED=false`, which
only tests use, it is UP and says so.

```yaml
management:
  endpoint:
    health:
      probes:
        enabled: true
      group:
        readiness:
          include: readinessState, kafkaReading
```

```mermaid
sequenceDiagram
  participant K as Kafka
  participant I as Instance
  participant C as Client
  C->>I: subscribe
  I-->>C: error: starting
  K->>I: partitions assigned
  I->>K: positions?
  Note over I: isReading, readiness UP
  C->>I: subscribe
  I->>I: attach live, then read the snapshot
  K->>I: every event after the positions
```

**5. The alert** (`oms-rules.yml`), and the same exclusion in the four panels that show groups:

```promql
max by (consumergroup, topic) (sum by (consumergroup, topic) (
    kafka_consumergroup_lag{service_name="kafka", consumergroup!~"_confluent.*"}))
  unless on (consumergroup)
    (kafka_consumergroup_members{service_name="kafka", consumergroup=~"streaming-service-.+"} == 0)
```

The pattern also matches the old `streaming-service-group`, which stays on the broker for 7 days after the change.

**6. A new rule, `oms-streaming-not-reading`** (warning, 5 minutes): no streaming group has a member. Until now the lag alert was what reported a
streaming service that is down.

```promql
sum(kafka_consumergroup_members{service_name="kafka", consumergroup=~"streaming-service-.+"})
  or on() (0 * max(kafka_brokers{service_name="kafka"})) < 1
```

## Contract Changes

None in OpenAPI or Avro. New: the endpoint `/actuator/health/readiness` of the streaming service. Removed: the setting `CONSUMER_GROUP`; an environment that
still sets it is not harmed, it is ignored.

## Data & Persistence

None. The positions live in memory: an instance that starts again begins at the end of the topics, and its clients take a new snapshot.

## Events & Messaging

- **Topics:** none new. Each instance reads `oms_orders` and `oms_executions` completely.
- **Groups:** one for each start, empty after it, removed by the broker after its retention of 7 days (`offsets.retention.minutes`).
- **Offsets** are still committed, only so that the lag can be measured on the broker.
- **Order:** as today, one partition for an order tree and one record at a time.
- **Read twice:** a record in hand while partitions are assigned again can be read a second time. `LateVersionFilter` drops the repeated order; a
  repeated fill replaces its row. Both as today.
- **Dead letters:** one copy for each instance, with the same source topic, partition and offset in its headers.

## Domain, State & Orchestration

No order state. The state of an instance: starting (refuses subscriptions, not ready), then reading. A lost Kafka does not lead back; see D4.

## Alternatives & Decisions

- **D1 — A random group for each start, not a name for each host.** Two instances with the same name would share the events again, and nobody would
  notice. A lasting name would also go on from its old offset and send past events as live ones (AC-3).
- **D2 — `CONSUMER_GROUP` goes.** Set to one value for all instances it is the trap this ticket removes; as a prefix it could leave the pattern of the
  alert.
- **D3 — The positions are kept in the process.** Rejected: committing the start position, for which reactor-kafka has no way; and reading
  without a group, which would need own code for new partitions and would show no lag on the broker.
- **D4 — A lost Kafka does not make an instance "not ready".** Its events are not lost, and all instances lose Kafka at the same time, so taking
  them out of a load balancer would only disconnect every blotter.
- **D5 — The alert leaves out streaming groups without members, not all of them.** One that runs and falls behind is still reported.
- **D6 — A rule for "nobody reads".** It is not in the proposal. Without it, D5 would silently end the only alert for a streaming service that is down.
- **D7 — The groups of stopped instances are not deleted.** It would need the right to delete groups and does not happen after a crash, so the alert
  has to cope with them anyway.
- **D8 — Changed at the code review: a kept position can go back.** It was "never a lower one". When a topic is created again its offsets start
  at 0, and the old position would skip events. A record read twice corrects itself with the next one. Limit: while a new topic
  has had no record handled, a consumer that is built again starts at its end, as before this ticket. Starting at the beginning instead would send
  days of old events as live ones after a broker that only lost its last records.
- **D9 — Changed at the code review: `oms-streaming-not-reading` also fires without any group.** The broker removes an empty group that has no
  offsets within minutes, and the alert would have ended with it.
- **`docker-compose.yml`** only loses the setting `CONSUMER_GROUP`.
- No new dependency and no build change.

## Risks & Mitigations

- **More load on Kafka and in the services:** every instance reads and decodes every event. Meant so; one instance costs what it costs today.
- **No lag is shown for a partition until its first record is handled**, because nothing was committed. A first record that fails is dead-lettered
  after 2 minutes, so this ends by itself.
- **An instance without Kafka for longer than the topic keeps its records** goes on at the end and misses events. The retention is days; the blotters
  then need a reload, as today.
- **Kafka is down when the instance starts.** It stays "not ready" and refuses subscriptions, where today it shows a snapshot that does not move. History
  still works.
- **Many restarts leave many empty groups** for 7 days. They are hidden in the panels.

## Test Strategy

`TwoInstancesIntegrationTest` (new) starts the service twice in one JVM, with ports of their own, against one Kafka container with topics of 3 partitions;
oms-core is a stub that can be held while it answers a snapshot.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (Kafka, RSocket) | `TwoInstancesIntegrationTest#bothSubscribersGetEveryEventInOrder` | 100 orders and 100 fills each; versions rise for each order |
| AC-2 | integration | `TwoInstancesIntegrationTest#anInstanceThatComesAndGoesCostsTheOtherNothing` | every event published before, during and after |
| AC-3 | integration | `TwoInstancesIntegrationTest#aNewInstanceSendsNoPastEvent` | the first live event is one published after the start |
| AC-4 | unit | `KafkaEventStreamProviderTest#aSubscriptionBeforeTheReadingIsRefused` | the error for both streams; oms-core is not asked |
| AC-4 | unit; integration (HTTP) | `KafkaReadingHealthIndicatorTest`; `TwoInstancesIntegrationTest#readinessFollowsTheReading` | 503 with the topics missing, 200 once they exist and are read |
| AC-4 | integration | `TwoInstancesIntegrationTest#anEventRightAfterTheFirstSnapshotArrives` | published while the first snapshot is held, received after it |
| AC-5 | integration | `TwoInstancesIntegrationTest#eventsPublishedWhileTheConsumerWasGoneArrive` | the consumer is ended with an error; events on a used and on a so far quiet partition arrive |
| AC-5 | integration | `TwoInstancesIntegrationTest#eventsPublishedWhileKafkaWasAwayArrive` | the broker is paused for longer than the session; orders and fills published meanwhile arrive |
| AC-5 | unit | `LivePositionsTest` | each row of the table under Approach 2 |
| AC-6 | integration (Mimir) | `AlertRuleEvaluationTest` with new cases in `rule-tests.yml` | stopped streaming group with lag: quiet; running one: fires; stopped `orders-group`: still fires; no member at all: the new rule fires |
| AC-7 | integration | `TwoInstancesIntegrationTest#aRecordThatCannotBeDecodedIsParkedOncePerInstance` | two dead letters at most; the next event reaches both subscribers |

**Existing tests that change:** `KafkaConfigTest` (the group), `EntitledStreamIntegrationTest` and `StreamErrorPolicyIntegrationTest` (no `group-id`; they wait for the
readiness), `AlertRulesProvisioningTest` (one more rule).

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No contract or model changes |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | A record read twice is dropped (orders) or replaces its row (fills), as today |
| P-09 | Commands and queries stay separate | n/a | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition changes |
| P-11 | Layering and conventions | comply | Positions in the Kafka package, the check in the provider, readiness in the actuator |
| P-12 | Jackson 3 only | n/a | No JSON code changes |
| P-13 | Errors and validation follow the framework specs | comply | The new error reaches the client by the existing way for refused filters |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first |
| P-15 | Observability | comply | Group and first positions are logged; readiness, lag alert and a rule for "nobody reads" |
| P-16 | Security | comply | Subscriptions are authenticated as before; the readiness endpoint shows no detail without a role |
| P-17 | Simplicity and dependencies | comply | No library; Kafka groups, Spring Boot health groups and the existing exporter are used |
| P-18 | Modules build standalone | comply | Each module is checked on its own |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `architecture/context/streaming-service.md`: how many instances may run, the group, the positions, readiness.
- `architecture/patterns/kafka-messaging.md`: when a service shares a group and when each instance needs its own.
- `infrastructure/observability.md`: the changed lag alert and its runbook, the runbook of `oms-streaming-not-reading`, the panels.
- `oms-streaming-service/README.md`: `CONSUMER_GROUP` goes, readiness is added. `log.md`: one entry. CLAUDE.md: the list of alerts.
