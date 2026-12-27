# Verification — SPEC-0119: Make streaming without Kafka fail fast or work

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Switch off, no provider → startup fails with a Kafka `IllegalStateException`, no missing-bean error first | `KafkaRequiredStartupTest#refusesToStartWithoutKafkaOrAProvider`: full app run with `--streaming.kafka.enabled=false`, root cause `IllegalStateException` containing `KAFKA_ENABLED`, "needs Kafka", "no mock mode", `KAFKA_ENABLED=true`, and no `NoSuchBeanDefinitionException` anywhere in the chain. `TradeBlotterControllerKafkaRequiredTest#noProviderFailsWithTheKafkaMessage` (evidence/oms-streaming-service-1.log) | PASS |
| AC-2 | Switch off with a supplied provider → context loads | `KafkaRequiredStartupTest#startsWithTheSwitchOffWhenAProviderIsSupplied`; the existing context tests with `@MockitoBean` still pass: `StreamingServiceApplicationTests#contextLoads`, `TestStreamControllerTest`, `TelemetryConfigurationTest`, `RSocketAuthenticationIntegrationTest` | PASS |
| AC-3 | Switch unset or true → `KafkaEventStreamProvider` is the provider | `EntitledStreamIntegrationTest#theProviderIsKafka` (Testcontainers Kafka, ran, not skipped; the property is left unset, so the yml default is what is tested); `TradeBlotterControllerKafkaRequiredTest#aProviderIsUsedAsIs` | PASS |
| AC-4 | Compose does not take `KAFKA_ENABLED` from the host | `KafkaRequiredDocsTest#composeDoesNotPassTheHostSwitch` (service `streaming-service`); `docker compose config --quiet` exit 0. With `KAFKA_ENABLED=false` exported on the host, `docker compose config streaming-service` still gives the container `KAFKA_ENABLED: "true"`, from `oms-streaming-service/.env` | PASS |
| AC-5 | README says `KAFKA_ENABLED=false` is refused and there is no mock mode | `KafkaRequiredDocsTest#readmeSaysKafkaIsRequired` | PASS |

## Goal Assessment

Met, by the goal's second option. The ticket offered two outcomes: restore a mock provider, or
reject `KAFKA_ENABLED=false` at startup with a clear message. This ticket does the second. A run
with the switch off and no provider now stops with a message naming the variable, the reason
(Kafka is needed, no mock mode) and the fix. Before, Spring's missing-bean error never mentioned
Kafka. The module README documents it, as the goal asks.

Two things go a step beyond the goal:
- Compose no longer lets the host shell flip the switch. That was the realistic way to hit the
  problem, because oms-core reads the same variable with the opposite default.
- The switch stays as the context tests' seam, which the proposal recorded.

Left out on purpose: a mock provider, and per-service variable names (proposal, Out of scope).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or model change |
| P-03 | Never edit generated code | PASS | No generated file in the diff |
| P-04 | Contracts evolve compatibly | N/A | No contract change |
| P-05 | Every state change is recorded in the event log | N/A | No order state touched |
| P-06 | Kafka only through the transactional outbox | N/A | The service only consumes; no publishing change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No database |
| P-08 | Concurrency and idempotency are explicit | N/A | Startup only |
| P-09 | Commands and queries stay separate | N/A | No command or query path changed |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No transition changed |
| P-11 | Layering and conventions | PASS | Constructor injection through `ObjectProvider`, and a named `NO_PROVIDER` constant. The handlers use the same final field as before |
| P-12 | Jackson 3 only | N/A | No JSON code touched |
| P-13 | Errors and validation follow the framework specs | PASS | The misconfiguration fails at startup with an `IllegalStateException` naming the setting, in the style of `QueryProfileGuard`. No client-facing error changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a named test that ran in `./gradlew check` (105 tests, 0 failures, 0 skipped). T-1 and T-4 were seen red first. T-2 was written after the constructor change, so it was not seen red; under the old code its root cause would have been the `NoSuchBeanDefinitionException` it rejects |
| P-15 | Observability | N/A | No telemetry change |
| P-16 | Security | PASS | No auth change. The host shell can no longer flip the container's Kafka setting |
| P-17 | Simplicity and dependencies | PASS | No new dependency (SnakeYAML is already on the test classpath through Spring Boot). The policy check's R10 warning on docker-compose.yml is answered in design.md → Alternatives & Decisions ("remove the compose pass-through rather than pin it") |
| P-18 | Modules build standalone | PASS | No Gradle change. The compose test skips through `assumeTrue` when `../docker-compose.yml` is absent |
| P-19 | Documentation follows behaviour | PASS | The README Configuration, the application.yml comment, the `EventStreamProvider` Javadoc and log.md are updated |

## Independent Review

The spec-reviewer agent returned **MET**. It found every AC proven and every policy PASS or N/A, with
three minor findings and one process note:
1. **AC-3's "unset" case was untested.** Every Kafka test set `streaming.kafka.enabled=true`
   explicitly. Fixed: `EntitledStreamIntegrationTest` now leaves it unset, so
   `#theProviderIsKafka` proves that the application.yml default gives the Kafka provider.
2. **The README's settings table did not list `KAFKA_ENABLED`.** Fixed: a row says it is a test
   seam and that `false` without a provider refuses to start.
3. **The clear message appears as the root cause**, under Spring's "Error creating bean
   'tradeBlotterController'" line, not in a failure-analyzer box. Not changed. AC-1 asks for the
   root cause, and the design rejected a `FailureAnalyzer` as extra wiring. Recorded under
   Follow-ups.
4. **verification.md was unfilled when the review ran.** Filled in now.

The reviewer also confirmed three things:
- No other bean fails first with the switch off. The dead-letter beans share the provider's
  condition, and `DeadLetters`, `DeadLetterMetrics` and `KafkaConfig` need no broker.
- With the host at `false`, compose still resolves the container's `KAFKA_ENABLED` to `"true"`.
- The README's claims match the behaviour.

After the fixes, `spec verify` was re-run (see Automated Evidence).

## Automated Evidence

`evidence/last-run.json`: ran 2026-12-11T11:32:12Z (after the review fixes), result pass, fingerprint 2cdb465dfb5f5ed4, module
oms-streaming-service.
- Policy check (changes since main, merge-base a59fb790): PASS, no errors, one warning: R10 P-17 on
  `docker-compose.yml`, answered in the design (see P-17 above).
- `./gradlew check`: exit 0 after 90 s (evidence/oms-streaming-service-1.log). Its test results
  are 105 tests, 0 failures, 0 errors, 0 skipped, Testcontainers included.

Also run: `docker compose config --quiet` exit 0; `node tools/docs-check/docs-check.mjs` 0 errors;
`node tools/okf-check/okf-check.mjs oms-knowledge-base` 0 errors and the two OMS-DRIFT warnings that
predate this ticket (from commit a59fb79, recorded in SPEC-0118).

## Follow-ups

- A `FailureAnalyzer` for the missing-provider `IllegalStateException` would put the message in
  Spring Boot's "APPLICATION FAILED TO START" box instead of a `Caused by:`. Worth it only if the
  startup log proves hard to read in practice.
- `KAFKA_ENABLED` still means opposite defaults in oms-core (`false`) and here (`true`).
  Per-service names would remove the ambiguity; out of scope here (proposal).

## Verdict

Verdict: GOAL MET
