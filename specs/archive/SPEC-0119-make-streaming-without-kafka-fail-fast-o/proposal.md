# Proposal — SPEC-0119: Make streaming without Kafka fail fast or work

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

oms-streaming-service needs Kafka. `KafkaEventStreamProvider`, the only `EventStreamProvider`, and the
dead-letter beans in `ErrorPolicyConfig` exist only while `streaming.kafka.enabled` is true. That
property is bound to `KAFKA_ENABLED` with the default `true`.

With `KAFKA_ENABLED=false` there is no provider. `TradeBlotterController` needs one, so Spring stops
with its generic "Parameter 0 of constructor in TradeBlotterController required a bean of type
EventStreamProvider that could not be found". That message says nothing about Kafka. The README
once documented a mock mode behind the same switch; it is gone, and SPEC-0117 removed the claim.

The trap is real. oms-core reads the same variable with the opposite default (`KAFKA_ENABLED:false`),
and the root compose file passes the host's `KAFKA_ENABLED` through to the streaming container. A
developer who exports `KAFKA_ENABLED=false` for a host-native oms-core run, then runs
`docker compose up`, gets a streaming container that dies with that message.

The switch still has one legitimate use. The context tests set `streaming.kafka.enabled=false` and
supply a mock provider, so they start without a broker.

## What Changes

- Starting the service with `KAFKA_ENABLED=false` (`streaming.kafka.enabled=false`) and no other
  `EventStreamProvider` fails at startup with a message that:
  - says the service needs Kafka and has no mock mode;
  - names `KAFKA_ENABLED`;
  - says to set it to `true` (or leave it unset).
- A context that supplies its own `EventStreamProvider` (the tests) still starts with the switch off.
- The root `docker-compose.yml` no longer passes the host's `KAFKA_ENABLED` to the streaming
  container, which always runs with Kafka. A shell setting meant for oms-core cannot reach it.
- The module README's Configuration section says this.

## Scope

### In scope

- A startup guard in oms-streaming-service, with its tests.
- The compose environment of the `oms-streaming-service` service.
- `oms-streaming-service/README.md` and, if it states the switch, the knowledge-base page
  `architecture/context/streaming-service.md`.

### Out of scope

- A mock or in-memory `EventStreamProvider` for running without Kafka. The compose stack brings up
  Kafka with everything else, and nothing needs a broker-less streaming service. Rejected for now;
  a later ticket can add one if a need shows up.
- Renaming `KAFKA_ENABLED` per service. oms-core's use of it is unchanged.
- Making the service survive Kafka being unreachable at runtime. That is the error policy's concern
  (SPEC-0077).

## Acceptance Criteria

<!-- One criterion per bullet, numbered AC-1, AC-2, …, in the form
       - **AC-n** — Given <context>, when <action>, then <observable outcome>.
     Rules:
       * Objectively testable by an automated test, with no judgement needed.
       * Observable from outside the unit (API response, persisted state, event in order_events,
         message on a topic, metric, log line), not "the code uses X".
       * Cover the unhappy paths: invalid input, illegal state transition, duplicate delivery,
         concurrency conflict, where relevant.
       * Include non-functional criteria (latency, throughput, observability) when the change
         affects them, with a number and how it is measured. -->

- **AC-1** — Given `streaming.kafka.enabled=false` and no `EventStreamProvider` bean, when the
  application starts, then startup fails with an `IllegalStateException` whose message contains
  `KAFKA_ENABLED`, says the service needs Kafka and has no mock mode, and says to set it to `true`.
  No "required a bean of type" error comes first.
- **AC-2** — Given `streaming.kafka.enabled=false` and a context that supplies an
  `EventStreamProvider` (as the tests do), when the application starts, then the context loads.
- **AC-3** — Given `streaming.kafka.enabled` unset or `true`, when the application starts, then the
  guard does not object, and `KafkaEventStreamProvider` is the provider.
- **AC-4** — Given the root `docker-compose.yml`, when the `oms-streaming-service` service's
  environment is read, then it does not take `KAFKA_ENABLED` from the host. It is either absent or
  the literal `true`.
- **AC-5** — Given `oms-streaming-service/README.md`, when its Configuration section is read, then it
  says that `KAFKA_ENABLED=false` is refused at startup and that there is no mock mode.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-streaming-service (the root `docker-compose.yml` too) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none: same topics and consumers |
| Consumers (oms-ui, downstream) | none. A run with `KAFKA_ENABLED=false` already failed; now it fails with a clear message |
| Knowledge base | `architecture/context/streaming-service.md` if it describes the switch; `log.md` |

## Open Questions

- [resolved] Restore a mock mode, or fail fast? → assumption: fail fast. Nothing needs a
  broker-less streaming service, and the compose stack runs Kafka. A provider without Kafka would be
  new code with no user. Cheap to reverse: a later ticket can add a provider, and the guard steps
  aside for any provider bean.
- [resolved] Keep the switch at all? → assumption: yes, as a test seam. The context tests switch it
  off and supply a mock provider (AC-2).
