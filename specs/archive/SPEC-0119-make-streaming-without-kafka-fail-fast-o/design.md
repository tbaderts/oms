# Design — SPEC-0119: Make streaming without Kafka fail fast or work

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**The switch.** `streaming.kafka.enabled` is bound to `${KAFKA_ENABLED:true}` in
`oms-streaming-service/src/main/resources/application.yml`. It gates, with
`@ConditionalOnProperty(..., havingValue = "true", matchIfMissing = true)`:
- `KafkaEventStreamProvider`, the only `EventStreamProvider`;
- in `ErrorPolicyConfig`: `deadLetterTopicProvisioner`, `streamingDeadLetterPublisher` and
  `recordErrorPolicy`.

`KafkaConfig` (the receivers and the `AvroRecordDecoder`) is unconditional. Its receivers do not
connect until subscribed.

**The consumer.** `TradeBlotterController` is the only injection point of `EventStreamProvider`: a
constructor parameter. With the switch off and no other provider, Spring's
`NoSuchBeanDefinitionFailureAnalyzer` prints "Parameter 0 of constructor in TradeBlotterController
required a bean of type 'org.example.streaming.service.EventStreamProvider' that could not be
found". That message does not mention Kafka.

**The tests.** Context tests that need no broker set `streaming.kafka.enabled=false` and add
`@MockitoBean EventStreamProvider`: `StreamingServiceApplicationTests`, `TestStreamControllerTest`,
`TelemetryConfigurationTest` and `RSocketAuthenticationIntegrationTest`. The Testcontainers tests
(`EntitledStreamIntegrationTest`, `StreamErrorPolicyIntegrationTest`, `OtlpExportIntegrationTest`)
set it to `true` and autowire the real provider.

**Compose.** The root `docker-compose.yml`, service `streaming-service` (container `oms-streaming-service`), has
`KAFKA_ENABLED: ${KAFKA_ENABLED:-true}`, which takes the host shell's value. oms-core reads the same
variable with the default `false` (`oms-core/src/main/resources/application.yml:100`).

**Docs.** `oms-streaming-service/README.md` → Configuration ends: "Kafka is required: the stream
provider exists only while `KAFKA_ENABLED` is `true`, its default." The knowledge-base page
`architecture/context/streaming-service.md` does not mention the switch.

**Closest example.** oms-core's `QueryProfileGuard` refuses a contradictory configuration at
startup with an `IllegalStateException` that names the setting. This design copies its message
style. It does not copy its mechanism: an `InitializingBean` guard could be created after
`TradeBlotterController`, and then Spring's missing-bean error would come first.

## Approach

**1. The controller asks for the provider itself and explains when none is available.**
In `TradeBlotterController`:

```java
/** Why startup stops when there is no stream provider (SPEC-0119). */
static final String NO_PROVIDER = "oms-streaming-service needs Kafka: KAFKA_ENABLED "
        + "(streaming.kafka.enabled) is false, so there is no stream provider. There is no mock mode. "
        + "Set KAFKA_ENABLED=true, or leave it unset.";

public TradeBlotterController(ObjectProvider<EventStreamProvider> eventStreamProviders,
        @Value("${streaming.security.entitlements.accounts-claim:oms_accounts}") String accountsClaim) {
    this.eventStreamProvider = eventStreamProviders.getIfAvailable(() -> {
        throw new IllegalStateException(NO_PROVIDER);
    });
    this.accountsClaim = accountsClaim;
}
```

- `ObjectProvider` turns the missing bean into our own exception. It is thrown while the
  controller is constructed, so no other error about this bean can come first.
- Spring Boot reports it as "Application run failed", with the `IllegalStateException` as the root
  cause.
- When a provider exists, behaviour is unchanged: the real `KafkaEventStreamProvider`, or a test's
  `@MockitoBean`.
- Constructor injection stays, as does the single field the handlers use.

**2. The switch stays.** It remains the test seam. Its yml comment says so: "false only in tests
that supply their own EventStreamProvider; the service refuses to start without one (SPEC-0119)".

**3. Compose.** Remove `KAFKA_ENABLED: ${KAFKA_ENABLED:-true}` from the `streaming-service`
service. The default `true` in application.yml applies, and `oms-streaming-service/.env` sets
`KAFKA_ENABLED=true` anyway. A host shell's `KAFKA_ENABLED` no longer reaches the container. It
still reaches oms-core and anything else that passes it on, which is unchanged.

**4. README.** Replace the Configuration sentence with: "Kafka is required. `KAFKA_ENABLED`
(default `true`) exists so tests can supply their own stream provider. With `KAFKA_ENABLED=false`
and no provider, the service refuses to start and says so. There is no mock mode, and compose
always runs the service with Kafka."

| What Changes (proposal) | Where |
|---|---|
| A clear startup failure with the switch off and no provider | `TradeBlotterController` constructor, `NO_PROVIDER` |
| A context with its own provider still starts | unchanged tests with `@MockitoBean` |
| Compose stops passing the host's `KAFKA_ENABLED` | `docker-compose.yml`, the `streaming-service` environment |
| README states it | `oms-streaming-service/README.md` → Configuration |

## Contract Changes

None — no OpenAPI, Avro or RSocket route change.

## Data & Persistence

None — the service has no store.

## Events & Messaging

None — same topics, consumer group and error policy. Only startup with the switch off changes.

## Domain, State & Orchestration

None — no order state involved. The only new error is the startup `IllegalStateException`; nothing
reaches a client.

## Alternatives & Decisions

- **Decision: fail fast; no mock provider** (proposal, resolved question).
  - Rejected: an in-memory provider that emits nothing or fake orders. It is new code with no user,
    since the compose stack always runs Kafka.
  - Reversible: a provider bean added later makes the check pass on its own.
- **Decision: the check lives at the injection point, through `ObjectProvider`.**
  - Rejected: a guard bean like `QueryProfileGuard`. Bean creation order would decide whether its
    message or Spring's missing-bean message comes first.
  - Rejected: a `FailureAnalyzer` for `NoSuchBeanDefinitionException`. It needs a
    `META-INF/spring.factories` entry and only rewrites the report. The exception would still be
    the unclear one, and AC-1 asks for an `IllegalStateException`.
- **Decision: keep the switch as a test seam.** Removing it would make the four broker-less context
  tests connect to Kafka: the dead-letter topic provisioner talks to the broker at startup.
- **Decision: remove the compose pass-through rather than pin it to `true`.** The yml default and
  the module's `.env` already give `true`, and fewer lines in compose is simpler. AC-4 allows both.
- No new dependency or build change.

## Risks & Mitigations

- **A future second injection point of `EventStreamProvider` brings back the generic error.**
  `TradeBlotterControllerKafkaRequiredTest` pins the message only for the controller. The
  interface's Javadoc gets a line saying "inject through ObjectProvider, see
  TradeBlotterController".
- **Someone relied on compose passing `KAFKA_ENABLED=false` to streaming.** That combination never
  worked: the container died. Nothing is lost.

## Test Strategy

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (no Docker) | `org.example.streaming.KafkaRequiredStartupTest#refusesToStartWithoutKafkaOrAProvider` | `new SpringApplicationBuilder(StreamingServiceApplication.class)` with `streaming.kafka.enabled=false` and random ports throws on `run()`. The root cause is an `IllegalStateException` whose message contains `KAFKA_ENABLED`, `needs Kafka`, `no mock mode` and `KAFKA_ENABLED=true`. No exception in the chain is a `NoSuchBeanDefinitionException` |
| AC-1 | unit | `org.example.streaming.controller.TradeBlotterControllerKafkaRequiredTest#noProviderFailsWithTheKafkaMessage` | Constructing the controller with an empty `ObjectProvider` throws `IllegalStateException` with `NO_PROVIDER` |
| AC-2 | integration (no Docker) | `org.example.streaming.StreamingServiceApplicationTests#contextLoads` (existing), plus a new `KafkaRequiredStartupTest#startsWithTheSwitchOffWhenAProviderIsSupplied` | The context loads with `streaming.kafka.enabled=false` and a provider. The new test runs the app with a provider bean added through `SpringApplicationBuilder.initializers(ctx -> ctx.getBeanFactory().registerSingleton(...))` and asserts `run()` succeeds |
| AC-3 | unit + integration | `TradeBlotterControllerKafkaRequiredTest#aProviderIsUsedAsIs`; `org.example.streaming.kafka.EntitledStreamIntegrationTest#theProviderIsKafka` (new method, Testcontainers) | With a provider, the controller keeps it. With `streaming.kafka.enabled=true`, the context's `EventStreamProvider` is a `KafkaEventStreamProvider` |
| AC-4 | repo | `org.example.streaming.KafkaRequiredDocsTest#composeDoesNotPassTheHostSwitch` | Parses `../docker-compose.yml` (SnakeYAML, already on the classpath through Spring Boot). The `streaming-service` service's `environment` has no `KAFKA_ENABLED`, or its value is `true` |
| AC-5 | repo | `KafkaRequiredDocsTest#readmeSaysKafkaIsRequired` | `README.md` → `## Configuration` contains `KAFKA_ENABLED=false`, `refuses to start` and `no mock mode` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model change |
| P-03 | Never edit generated code | comply | No generated file touched |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | n/a | No order state touched |
| P-06 | Kafka only through the transactional outbox | n/a | This service only consumes. No publishing change |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | n/a | Startup only. No concurrent path changed |
| P-09 | Commands and queries stay separate | n/a | No command or query path changed |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changed |
| P-11 | Layering and conventions | comply | Constructor injection stays, through Spring's `ObjectProvider`; the message is a named constant. Spring Boot 4 / Jackson 3 conventions are unaffected |
| P-12 | Jackson 3 only | n/a | No JSON code touched |
| P-13 | Errors and validation follow the framework specs | comply | A startup misconfiguration fails with an `IllegalStateException` naming the setting, as `QueryProfileGuard` does. No client-facing error changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Each AC has a named test in Test Strategy, written red first |
| P-15 | Observability | n/a | No telemetry change. The startup failure is logged by Spring Boot as before, now with a clear cause |
| P-16 | Security | comply | No auth change. Compose no longer lets the host shell flip the container's Kafka setting |
| P-17 | Simplicity and dependencies | comply | No new dependency. One constructor change, one compose line removed, no mock provider |
| P-18 | Modules build standalone | comply | No Gradle change. The repo test reads `../docker-compose.yml` and skips with an assumption when it is absent, as in a standalone checkout of the module |
| P-19 | Documentation follows behaviour | comply | The README's Configuration states the refusal and that there is no mock mode; log.md gets an entry |

## Knowledge Base Updates

- `log.md`: a SPEC-0119 entry saying that the streaming service refuses to start without Kafka and
  that compose no longer passes `KAFKA_ENABLED` to it.
- `architecture/context/streaming-service.md` does not describe the switch: no change.
