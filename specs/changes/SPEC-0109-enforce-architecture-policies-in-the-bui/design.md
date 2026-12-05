# Design — SPEC-0109: Enforce architecture policies in the build

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Where the four policies stand today** (checked against the code on 2026-12-05):

- **P-06.** Only four main classes touch `KafkaTemplate` or `MessagePublisher`:
  `config/KafkaProducerConfig`, `config/KafkaConsumerConfig` (the dead-letter template),
  `service/MessagePublisher` (it also implements `kafka/errors/DeadLetterSender`) and
  `service/OutboxRelay`. `OutboxDeadLetterPublisher` reaches Kafka through `DeadLetterSender` only.
  `admin/DeadLetterReader` uses a raw consumer (reading, not publishing). The only automated check is
  `R04` in `specs/policies/rules.json`, a text pattern with an allow list of the same files, run by
  `spec check`, not by Gradle.
- **P-09.** The query side is the three controllers that implement the generated query interfaces
  (`api/QueryController implements SearchApi`, `api/OrderQueryController implements OrdersApi`,
  `api/ExecutionViewController implements ExecutionsApi`) and the services they call:
  `OrderQueryService`, `ExecutionQueryService`, `OrderExecutionProjectionQueryService`,
  `OrderEventReadService`, `CommandLogReadService`. Those services import only entities and
  repositories. The command side is `api/CommandController implements ExecuteApi`, which imports only
  `org.example.common.model.cmd` models. `AdminController` (`AdminApi`, outbox and dead-letter views)
  is an operator view, not part of either side (see Decisions).
- **P-10.** `Order` (`org.example.common.model.Order`) is `@SuperBuilder(toBuilder = true)`,
  `@Getter`, with `@Setter` on `txNr`, `state` and `cancelState` (corrected during implementation:
  this line first said `txNr` only), so state can be set through `Order.OrderBuilder#state(State)` /
  `#cancelState(CancelState)` or `Order#setState` / `#setCancelState`. The callers in main code are
  `SetOrderStateTask`, `UpdateOrderTask`, `ApplyExecutionLifecycleTask`, `ApplyLifecycleActionTask`,
  `FanOutToChildrenTask`, `RippleToParentTask` (all implement `org.example.common.orchestration.Task`,
  directly or through `ConditionalTask`) and `service/tree/PendingRequestResolver` (a helper called by
  `RippleToParentTask`; the known exception). The `setState`/`setCancelState` calls in
  `OrderMessageMapper`, `OrderExecutionMessageMapper`, `OrderExecutionProjection` and the MapStruct
  `QueryOrderDtoMapperImpl` target Avro records, projection rows and DTOs, not `Order`.
- **P-11.** No controller in `api` depends on a repository, `JdbcTemplate` or `EntityManager`.
  Repositories (`org.example.oms.repository`) import only entities. Every `@Autowired` in main code
  is on a constructor (`TaskOrchestrator`, `DeadLetterReader`, `PartitionMaintenance`,
  `ReplicationHeartbeat`, `RetentionJob`, `ReplicationHealthIndicator`, `OutboxRecordMapper`, and the
  MapStruct `*Impl` classes generated with `InjectionStrategy.CONSTRUCTOR`). All classes compiled into
  `oms-core/build/classes/java/main` are in `org.example.oms..` or `org.example.common..` (including
  the generated `org.example.common.api.*Api` interfaces).
- **Coverage.** oms-core's `build.gradle` applies no `jacoco` plugin. `delivery/testing.md` §11
  documents `./gradlew test jacocoTestReport`, which does not exist.
- **Jackson 2.** `org.example.common.util.JsonHelper` is the only `com.fasterxml.jackson.databind`
  import in `oms-core/src` and `oms-streaming-service/src` (`R03` has it as "known legacy"); it has no
  callers. The application's Jackson 3 mapper is Spring Boot 4's auto-configured `JsonMapper`
  (injected as `tools.jackson.databind.ObjectMapper`, e.g. in `CommandJsonConverter`); there is no
  `spring.jackson.*` configuration.

**Closest existing examples.**
- Structural tests over the code: `testsupport/TestTierGuard` (+ `TestTierGuardTest`, which proves
  the guard catches a deliberately bad class) and `kafka/errors/KafkaClientCoverageTest`.
- A post-run report check: `oms-core/scripts/test-split-report.mjs` (reads Gradle output and exits
  0/1).

**Read:** `specs/policies/architecture-policies.md`, `specs/policies/rules.json` (`R03`, `R04`),
`specs/project.md`, `oms-knowledge-base/delivery/testing.md`,
`architecture/technical-debt/technical-debt-register.md`, `architecture/patterns/service-template.md`,
and the approved proposals of the tickets before this one in the batch order
(SPEC-0107, SPEC-0106, SPEC-0108).

### Assumptions about earlier tickets (batch order 0107 → 0106 → 0108 → **0109**)

- **SPEC-0107** is done: `ErrorClassifier`, `ErrorPolicyProperties`, `DeadLetters`, `DeadLetterMetrics`,
  `DeadLetterTopicProvisioner` live in the `oms-kafka-errors` jar (package `org.example.kafka.errors`),
  so they are not in oms-core's main classes. The oms-core wiring stays in
  `org.example.oms.kafka.errors` (`ErrorPolicyConfig`, `DeadLetterSender`), `config/CommandBackOffs`
  and `service/OutboxDeadLetterPublisher`. The P-06 allowed set names those.
- **SPEC-0106** is done: a command registry in the command side (`service/command`) maps types to
  processors. `CommandController` still implements `ExecuteApi`. No registry class is on the query side.
- **SPEC-0108** is done: `Task` stays `org.example.common.orchestration.Task` (without `getOrder()`);
  the state-setting task classes listed above still implement it; `PendingRequestResolver` is
  unchanged. SPEC-0106 AC-7 and SPEC-0108 AC-4 guard tests stay as plain JUnit tests; this ticket does
  not fold them in (Decisions).
- If, at implementation time, one of these rules fails on production code because an earlier ticket
  moved a state write or a Kafka use, the implementer stops and reports it. The exception lists are
  not widened silently.

## Approach

Three independent pieces, all in oms-core, plus documentation.

### 1. Architecture tests (ArchUnit core, plain JUnit 5 tests)

New test package `org.example.oms.architecture` (test sources):

| Class | Role |
|---|---|
| `OmsCoreClasses` | Imports oms-core's **production** classes once per JVM (lazy static holder). It imports exactly the directory `OmsApplication.class.getProtectionDomain().getCodeSource().getLocation()` (= `build/classes/java/main`) with `new ClassFileImporter().importPath(...)`. Test classes, fixtures and jars (oms-contracts, `oms-kafka-errors`, Spring) are therefore not *checked*; they are only resolved as dependency targets. |
| `ArchitectureRules` | `final` holder of the four policies' `ArchRule` constants and the predicates and lists they use (allowed sets, exception list). Every rule is created with `.as("P-NN <policy title>: <rule>")` and `.because("<why>, see specs/policies/architecture-policies.md")`, so ArchUnit's failure text starts with the policy id. ArchUnit's violation lines name the violating class (fully qualified) and the line. |
| `KafkaOutboxArchitectureTest` | P-06 |
| `CommandQuerySeparationArchitectureTest` | P-09 |
| `StateTransitionArchitectureTest` | P-10 |
| `LayeringArchitectureTest` | P-11 |

Each `*ArchitectureTest` has:
- `productionClassesComply()`: `RULE.check(OmsCoreClasses.get())`. A violation throws
  `AssertionError`, which fails `./gradlew test` (AC-5).
- one `reports<Something>Violation()` per rule (or a `@ParameterizedTest` over fixtures): imports one
  fixture class with `new ClassFileImporter().importClasses(Fixture.class)` and asserts that
  `RULE.check(fixtureClasses)` throws an `AssertionError` whose message contains the policy id and
  `Fixture.class.getName()` (helper `ArchitectureRules.assertViolation(rule, policyId, fixture)`).

The test classes are untagged and start no Spring context or container, so they run in `test`, and
`TestTierGuard` (auto-detected extension) passes them.

**Fixtures** live in test sources in package `org.example.archfixtures` (and `org.example.archfixtures.api`).
That package is outside `OmsApplication`'s `@ComponentScan({"org.example.oms", "org.example.common"})`,
so no `@SpringBootTest`/`@WebMvcTest` context ever picks up a fixture annotated `@RestController`.
Fixtures are never instantiated; abstract classes are used where a generated API interface would
force method bodies. Names start with the policy, e.g. `P06KafkaTemplateFixture`.

#### The rules

**P-06 — `KAFKA_ONLY_THROUGH_OUTBOX`**

```java
noClasses().that(not(KAFKA_ALLOWED))
    .should().dependOnClassesThat(
        assignableTo(KafkaOperations.class)                 // KafkaTemplate and its interface
        .or(assignableTo(org.apache.kafka.clients.producer.Producer.class))
        .or(assignableTo(MessagePublisher.class)))
    .as("P-06 Kafka only through the transactional outbox: only OutboxRelay, MessagePublisher, "
        + "the Kafka configuration and the Kafka error-policy wiring may use a Kafka producer")
```

`KAFKA_ALLOWED` (an explicit list in `ArchitectureRules`, same intent as `R04`'s allow list):
- `org.example.oms.service.OutboxRelay`, `org.example.oms.service.MessagePublisher`;
- the Kafka configuration: simple name matching `Kafka.*Config` in `org.example.oms.config`
  (`KafkaProducerConfig`, `KafkaConsumerConfig`, `KafkaTopicsConfig`);
- the Kafka error-policy wiring: package `org.example.oms.kafka.errors..`,
  `org.example.oms.config.CommandBackOffs`, `org.example.oms.service.OutboxDeadLetterPublisher`.

Nested and lambda classes of an allowed class are allowed (predicate checks the top-level enclosing
class). Fixtures: `P06KafkaTemplateFixture` (field `KafkaTemplate<String, Object>`),
`P06MessagePublisherFixture` (field `MessagePublisher`).

**P-09 — two rules**

```java
// QUERY_SIDE_IS_READ_ONLY
noClasses().that(QUERY_SIDE)
    .should().dependOnClassesThat(
        COMMAND_PROCESSOR                                    // simple name ends with "CommandProcessor"
        .or(assignableTo(Task.class))
        .or(assignableTo(OrderEventAppender.class))
        .or(OUTBOX_STAGING)                                  // OutboxMessage, OutboxRepository, OutboxPayloads, OutboxRecordMapper
        .or(resideInAPackage("org.example.common.model.cmd..")))
    .as("P-09 Commands and queries stay separate: the query side must not reach the command path")

// COMMAND_CONTROLLER_HAS_NO_QUERY_MODELS
noClasses().that(COMMAND_CONTROLLER)                         // assignableTo(ExecuteApi.class)
    .should().dependOnClassesThat().resideInAPackage("org.example.common.model.query..")
    .as("P-09 Commands and queries stay separate: the command controller must not use query models")
```

`QUERY_SIDE` = classes assignable to one of `QUERY_API_INTERFACES = {SearchApi, OrdersApi,
ExecutionsApi}` (the query controllers), or whose simple name ends with `QueryService` or
`ReadService` (the query and read services they call). Rules check **direct** dependencies only: the
query mappers (`OrderEventDtoMapper` → `CommandJsonConverter` renders the stored command as JSON) are
not query-side classes by this definition, which is intended. Fixtures:
`P09QueryControllerFixture` (abstract, `implements SearchApi`, field `OrderEventAppender`),
`P09QueryServiceFixture` (named `P09FixtureQueryService`, method taking an `OrderCreateCmd`),
`P09CommandControllerFixture` (abstract, `implements ExecuteApi`, method returning `OrderDto`).

**P-10 — `ORDER_STATE_ONLY_IN_TASKS`**

```java
noClasses().that(not(ORDER_ITSELF))                          // Order and its nested builder classes
        .and(not(TASK_OR_NESTED_IN_TASK))                    // assignableTo(Task), or enclosing class is
        .and(not(STATE_WRITE_EXCEPTIONS))
    .should().callMethodWhere(ORDER_STATE_WRITE)
    .as("P-10 State transitions go through the state machine and task pipeline: "
        + "Order state and cancel state are set only by pipeline tasks")
```

`ORDER_STATE_WRITE`: target owner assignable to `Order.OrderBuilder` and name `state` or
`cancelState`; or target owner `Order` and name `setState` or `setCancelState` (none exist today;
this keeps a future `@Setter` honest).

`STATE_WRITE_EXCEPTIONS` is a `Map<Class<?>, String>` (class → reason), held in
`ArchitectureRules`:

```java
Map.of(PendingRequestResolver.class,
    "Resolves a child's pending cancel/replace on the parent; called from RippleToParentTask, "
    + "not itself a Task. Moving it into a task is a separate refactor (SPEC-0109 out of scope).")
```

A second test, `StateTransitionArchitectureTest#exceptionListHasNoStaleEntries`, asserts that every
listed class still calls an `ORDER_STATE_WRITE` method; otherwise it fails with "remove <class> from
STATE_WRITE_EXCEPTIONS". So the list can only shrink, and it is not a freeze store. Fixture:
`P10StateWriteFixture` (`order.toBuilder().state(State.FILLED).build()` in a plain method).

**P-11 — four rules**

```java
// CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE
noClasses().that().resideInAPackage("..api..")
        .and(annotatedWith(RestController.class).or(annotatedWith(Controller.class)))
    .should().dependOnClassesThat(
        resideInAPackage("org.example.oms.repository..")
        .or(assignableTo(org.springframework.data.repository.Repository.class))
        .or(assignableTo(JdbcOperations.class))             // JdbcTemplate
        .or(assignableTo(NamedParameterJdbcOperations.class))
        .or(assignableTo(EntityManager.class)))
    .as("P-11 Layering and conventions: controllers call services, never repositories, JDBC or the EntityManager")

// REPOSITORIES_DO_NOT_DEPEND_UPWARDS
noClasses().that().resideInAPackage("org.example.oms.repository..")
        .or().areAssignableTo(org.springframework.data.repository.Repository.class)
    .should().dependOnClassesThat(
        resideInAnyPackage("org.example.oms.service..", "org.example.oms.api..")
        .or(annotatedWith(Service.class)).or(annotatedWith(RestController.class)).or(annotatedWith(Controller.class)))
    .as("P-11 Layering and conventions: repositories do not depend on services or controllers")

// NO_FIELD_INJECTION and NO_SETTER_INJECTION: two separate constants, both checked by
// productionClassesComply; separate so a fixture with only a field (or only a method) is not
// rejected by ArchUnit's failOnEmptyShould for the other half
noFields().should().beAnnotatedWith(Autowired.class).orShould().beAnnotatedWith("jakarta.inject.Inject")
    .as("P-11 Layering and conventions: constructor injection only (no field injection)")
noMethods().should().beAnnotatedWith(Autowired.class).orShould().beAnnotatedWith("jakarta.inject.Inject")
    // ArchUnit's methods() excludes constructors, so constructor @Autowired stays legal
    .as("P-11 Layering and conventions: constructor injection only (no setter or method injection)")

// PRODUCTION_PACKAGES
classes().should().resideInAnyPackage("org.example.oms..", "org.example.common..")
    .as("P-11 Layering and conventions: production classes live in org.example.oms.. or org.example.common..")
```

(Upper-case names are predicate constants in `ArchitectureRules`; ArchUnit DSL details may differ
slightly, the semantics above are binding.) `jakarta.inject.Inject` is referenced by name, so no
dependency is needed. Fixtures: `org.example.archfixtures.api.P11ControllerRepositoryFixture`
(`@RestController`, field `OrderRepository`), `P11RepositoryServiceFixture` (interface in
`org.example.archfixtures.repository` extending `JpaRepository<Order, Long>`, default method using
`OrderQueryService`), `P11FieldInjectionFixture` (`@Autowired` field) and `P11SetterInjectionFixture`
(`@Autowired` setter), and `P11MisplacedFixture` (any class in `org.example.archfixtures`, which is
outside both allowed packages).

### 2. JaCoCo coverage report

In `oms-core/build.gradle`:

```groovy
plugins {
    // … existing …
    id 'jacoco'
}

jacoco {
    // Pinned: must read Java 25 class files (0.8.14 or later).
    toolVersion = '0.8.14'
}

// SPEC-0109: one coverage report from the unit and the integration tests. Report only, no threshold.
tasks.named('jacocoTestReport', JacocoReport) {
    description = 'Coverage of test and integrationTest together (SPEC-0109); no threshold.'
    dependsOn tasks.named('test'), integrationTest
    executionData.setFrom(files(
        tasks.named('test').map { it.extensions.getByType(JacocoTaskExtension).destinationFile },
        integrationTest.map { it.extensions.getByType(JacocoTaskExtension).destinationFile }))
    reports {
        xml.required = true
        html.required = true
    }
}

tasks.named('check') {
    dependsOn integrationTest
    dependsOn tasks.named('jacocoTestReport')
}
```

- The `jacoco` plugin attaches its agent to every `Test` task (`test` →
  `build/jacoco/test.exec`, `integrationTest` → `build/jacoco/integrationTest.exec`).
- Reports: `build/reports/jacoco/test/jacocoTestReport.xml` and
  `build/reports/jacoco/test/html/index.html` (Gradle's default location for the
  `jacocoTestReport` task; the `test` segment is the task's naming, the data covers both suites).
- No `jacocoTestCoverageVerification` is wired and no `violationRules` are declared, so no coverage
  value can fail the build.
- `buildAll` runs `:assemble` and `:test` only, so it does not produce the report and does not start
  integration tests (unchanged SPEC-0091 behaviour). `checkAll`, `spec verify` and the CI workflow run
  `check` and therefore produce it. No change to `specs/config.json`, the root `build.gradle` or
  `.github/workflows/build.yml`.

**The integration-only class for AC-6: `org.example.oms.service.OrderSpecifications`.** No unit
test references it (only `integration/OrderSpecificationsIntegrationTest`), and its
`Specification` lambdas only run against a JPA `CriteriaBuilder`, i.e. with Postgres. A covered-line
count above zero for it in the XML proves `integrationTest.exec` is merged.

**Report check script** `oms-core/scripts/coverage-report-check.mjs` (sibling of
`test-split-report.mjs`, Node, no dependencies), run after `./gradlew check`:
1. `build/reports/jacoco/test/jacocoTestReport.xml` and `build/reports/jacoco/test/html/index.html`
   exist;
2. in the XML, the `<class name="org/example/oms/service/OrderSpecifications">` element's class-level
   `<counter type="LINE" … covered="N"/>` has `N > 0`;
3. prints the totals (line coverage of the whole module) for information; exits 0 if 1 and 2 hold,
   1 otherwise. It never compares coverage to a threshold.

### 3. `JsonHelper` on Jackson 3

```java
package org.example.common.util;

import tools.jackson.databind.json.JsonMapper;

/** JSON for diagnostics and tests, with the same defaults as the application's Jackson 3 mapper. */
public final class JsonHelper {

    private static final JsonMapper MAPPER = JsonMapper.builder().findAndAddModules().build();

    private JsonHelper() {
    }

    /** @throws tools.jackson.core.JacksonException (unchecked) if the value cannot be serialized */
    public static String toJson(Object object) {
        return MAPPER.writeValueAsString(object);
    }
}
```

Jackson 3 exceptions are unchecked, so the old `catch (Exception) → RuntimeException` wrapper goes;
nothing is swallowed. Same builder as `OutboxDeadLetterPublisher`. If `JsonHelperTest` shows a
difference from Boot's mapper, the builder is adjusted to match (the test is the referee).

### Mapping of the proposal's What Changes

| What Changes bullet | Where |
|---|---|
| Architecture tests for P-06, P-09, P-10, P-11 in `test` | `oms-core/src/test/java/org/example/oms/architecture/*`, fixtures in `oms-core/src/test/java/org/example/archfixtures/**` |
| One new library | `testImplementation 'com.tngtech.archunit:archunit:<1.4.x>'` in `oms-core/build.gradle` |
| JaCoCo XML + HTML from both suites | `oms-core/build.gradle` (plugin, `jacocoTestReport`, `check`), `oms-core/scripts/coverage-report-check.mjs` |
| `JsonHelper` on Jackson 3 | `oms-core/src/main/java/org/example/common/util/JsonHelper.java`, new `JsonHelperTest` |
| Documentation | see Knowledge Base Updates |
| No API/message/schema/runtime change | nothing under `oms-contracts`, no changelog, no main-code change except `JsonHelper` (no callers) |

```mermaid
flowchart LR
  T["./gradlew test"] --> A["architecture/*ArchitectureTest<br/>(ArchUnit, imports build/classes/java/main)"]
  T --> U["other unit tests"]
  C["./gradlew check"] --> T
  C --> I["integrationTest (Testcontainers)"]
  C --> R["jacocoTestReport<br/>test.exec + integrationTest.exec"]
  R --> X["build/reports/jacoco/test/<br/>jacocoTestReport.xml + html/"]
  X -. "verify" .-> S["scripts/coverage-report-check.mjs"]
```

## Contract Changes

None — the ticket changes tests, the build script, an uncalled utility and documentation. No
OpenAPI path, schema or Avro field changes; no generated class changes.

## Data & Persistence

None — no entity, table or Liquibase changelog changes.

## Events & Messaging

None — no `order_events`, outbox, topic or consumer change. The P-06 test only pins the existing
outbox-only publishing.

## Domain, State & Orchestration

None — no state machine transition, task or validation changes. The P-10 test pins the existing
rule that `Order` state is written only by pipeline tasks (plus the one listed exception).

## Alternatives & Decisions

**D1 — ArchUnit (core artifact) as the rule engine (P-17).** Chosen: `com.tngtech.archunit:archunit`
(core, test scope only), driven from ordinary JUnit 5 `@Test` methods via `rule.check(classes)`.
Alternatives:
- *Plain reflection / hand-written bytecode scan* (like `TestTierGuard`): reflection sees fields,
  annotations and signatures but **not method bodies**, so it cannot see `toBuilder().state(...)` calls
  (P-10) or a `KafkaTemplate` used as a local variable (P-06). Writing an ASM visitor ourselves is the
  same engine, worse. Rejected.
- *More `R04`-style text patterns in `rules.json`*: they run only in the spec workflow, not in
  `./gradlew check` or CI, which is exactly finding C-8; and text cannot tell `Order.OrderBuilder#state`
  from `OrderDto.state` or the Avro `setState`. Rejected (R04 stays as the spec-time check).
- *`archunit-junit5` (`@AnalyzeClasses`/`@ArchTest`)*: adds a second JUnit engine and its own class
  cache and discovery; the class-level `@AnalyzeClasses(packages=…)` imports from the whole classpath
  unless more options are configured, and fixtures would need a different importer anyway. Plain
  `@Test` methods keep one engine, let `TestTierGuard` see the classes, and make fixture tests trivial.
  Rejected.
- *ArchUnit `FreezingArchRule`*: would silently accept existing and new violations in a store. The
  proposal requires an explicit, shrinking exception list instead. Rejected.

Version: the newest ArchUnit 1.4.x at implementation time that reads Java 25 class files (1.4.1 or
later); pinned in `build.gradle`. Test scope only, no runtime dependency.

**D2 — JaCoCo through Gradle's core `jacoco` plugin**, report-only, both suites merged in the
standard `jacocoTestReport` task, `check` depends on it. Alternatives: a separate
`jacocoIntegrationReport` per suite (two reports, AC-6 wants one including integration data;
rejected); making `test` `finalizedBy` the report (would run integration tests from `buildAll`'s
`test`, breaking SPEC-0091's tiering; rejected); a coverage threshold (out of scope). The plugin is
part of Gradle, the agent is downloaded by Gradle; `toolVersion` is pinned for Java 25 support.

**D3 — Rules scoped to oms-core's own main classes** by importing the main output directory
(`build/classes/java/main`), not by package from the classpath. This excludes the oms-contracts and
`oms-kafka-errors` jars and all test sources (fixtures included) without hand-maintained exclusion
lists, while generated sources compiled into oms-core (API interfaces, MapStruct `*Impl`) are checked,
which they should be because they run in oms-core.

**D4 — Policy boundaries chosen for the rules** (each is the narrowest reading of the AC that holds
today):
- *Query side* = implementors of the query API interfaces `SearchApi`, `OrdersApi`, `ExecutionsApi`,
  plus `*QueryService` / `*ReadService`. `AdminController` (`AdminApi`) is deliberately excluded: it is
  an operator view and SPEC-0099 adds mutating redrive operations to it in the command service.
  Rejected alternative: "everything under `/api/query`" (would wrongly include `AdminController`, and
  routes are not visible in bytecode as a reliable predicate).
- *Command controller* = implementors of `ExecuteApi`. If SPEC-0098 adds another generated command
  interface, it is added to `COMMAND_API_INTERFACES`.
- *P-06 targets* add `KafkaOperations` and the raw `Producer` to the AC's `KafkaTemplate` and
  `MessagePublisher`, so a producer cannot be smuggled in through the interface; consumers
  (`DeadLetterReader`) stay legal because P-06 is about publishing.

**D5 — Fixtures outside the component-scanned packages** (`org.example.archfixtures`), so a
deliberately bad `@RestController` cannot leak into a Spring test context. Rejected: fixtures under
`org.example.oms.architecture` with `@TestComponent`-style exclusions (fragile; every new context
would need the exclusion).

**D6 — `JsonHelper` is ported, not deleted**, as the proposal assumes. Deleting would equally close
TD-1, but the port is ten lines and keeps a utility the proposal wants available. The existing
SPEC-0106 AC-7 and SPEC-0108 AC-4 structural tests are **not** rewritten as ArchUnit rules: they work,
and folding them in is not needed for any AC (P-17).

**Changed during implementation (verify-stage review):**
- *P-06 targets* also include `org.example.oms.kafka.errors.DeadLetterSender`, because it publishes any
  `ProducerRecord` (`MessagePublisher` implements it); only allowed classes use it today. Fixture
  `P06DeadLetterSenderFixture`.
- *P-06 allowed set* names the error-policy wiring classes (`DeadLetterSender`, `ErrorPolicyConfig`)
  instead of the whole `org.example.oms.kafka.errors..` package, so a new class there needs an entry
  with a reason. This narrows the list; nothing was widened.
- *P-10* matches method references as well as calls (`accessTargetWhere` on code-unit accesses
  instead of `callMethodWhere`), and the setter and builder `cancelState` paths have their own
  fixtures (`P10SetterFixture`, `P10CancelStateFixture`, `P10MethodReferenceFixture`), because
  `Order` already has `@Setter` on `state` and `cancelState`.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| ArchUnit or JaCoCo cannot read Java 25 class files (unsupported major version) | Pin versions that support Java 25 (ArchUnit ≥ 1.4.1, JaCoCo ≥ 0.8.14). `productionClassesComply` would fail loudly; JaCoCo would log instrumentation errors and the AC-6 script would see zero coverage. |
| A rule fails on production code after SPEC-0106/0107/0108 land (a moved Kafka use or state write) | Implementer stops and reports (see Assumptions). Exception lists change only with a recorded reason, reviewed in verify. |
| Later tickets in the batch (0111, 0102, 0103, 0104, 0097, 0098, 0099, 0105) break a rule | That is the point: the build tells them. Known pressure point: SPEC-0099's command redrive publishes to Kafka from an admin path; its design must go through the outbox or add its class to `KAFKA_ALLOWED` with a reason (a P-06 decision for that ticket). |
| A fixture accidentally becomes a Spring bean | Fixtures live outside `org.example.oms`/`org.example.common` (D5). |
| Rules too loose (pass vacuously) | Every rule has a fixture test proving it reports a violation; `exceptionListHasNoStaleEntries` keeps the P-10 list honest. ArchUnit's default `failOnEmptyShould` stays on, so a rule whose `that()` selects nothing in production fails. |
| JaCoCo agent changes behaviour under test (adds static synthetic `$jacocoData` to classes) | Only `MetamodelService` reflects over `Order.getDeclaredFields()`; its tests use `containsAll`, not an exact list, and production runs without the agent. If a test breaks, filter `field.isSynthetic()` there (a one-line, behaviour-neutral fix) and record it in this section. |
| Integration test run gets slower with the agent | JaCoCo on-the-fly instrumentation typically costs a few percent; accepted. |
| `JsonHelper` output differs from Boot's mapper | `JsonHelperTest` compares against Boot's auto-configured `JsonMapper`; adjust the builder to match. |
| AC-9 time budget | Production classes are imported once per JVM (`OmsCoreClasses`); fixture tests import single classes. |

## Test Strategy

All classes below are new, in `oms-core/src/test/java`, untagged (unit tier). Package
`org.example.oms.architecture` unless noted.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (ArchUnit) | `KafkaOutboxArchitectureTest#productionClassesComply`, `#reportsKafkaTemplateOutsideAllowedSet`, `#reportsMessagePublisherOutsideAllowedSet` | Production classes pass `KAFKA_ONLY_THROUGH_OUTBOX`; `P06KafkaTemplateFixture` and `P06MessagePublisherFixture` each fail it with a message containing `P-06` and the fixture's class name |
| AC-2 | unit (ArchUnit) | `CommandQuerySeparationArchitectureTest#productionClassesComply`, `#reportsQueryControllerReachingCommandPath`, `#reportsQueryServiceUsingCommandModel`, `#reportsCommandControllerUsingQueryModel` | Production passes both P-09 rules; each of the three fixtures fails its rule with `P-09` and its class name |
| AC-3 | unit (ArchUnit) | `StateTransitionArchitectureTest#productionClassesComply`, `#reportsStateWriteOutsideTask`, `#exceptionListHasNoStaleEntries` | Production passes `ORDER_STATE_ONLY_IN_TASKS` with only `PendingRequestResolver` (with reason) excepted; `P10StateWriteFixture` fails with `P-10` and its name; every listed exception still writes state |
| AC-4 | unit (ArchUnit) | `LayeringArchitectureTest#productionClassesComply` (all four rules), `#reportsControllerUsingRepository`, `#reportsRepositoryUsingService`, `#reportsFieldInjection`, `#reportsSetterInjection`, `#reportsClassOutsideAllowedPackages` | Production passes the four P-11 rules; each fixture fails its rule with `P-11` and its class name |
| AC-5 | unit | all four `*ArchitectureTest#productionClassesComply` + the fixture tests above (helper `ArchitectureRules.assertViolation`); `testsupport/TestTierGuard` (auto-detected) | A rule violation surfaces as `AssertionError` from `check`, failing the `test` task, with the policy id and the class name in the message (proven on fixtures); the classes carry no `@Tag("integration")` and run in `./gradlew test` without Docker |
| AC-6 | build + script | `./gradlew check` then `node oms-core/scripts/coverage-report-check.mjs` | XML and HTML reports exist under `build/reports/jacoco/test/`; `OrderSpecifications` (integration-only) has covered lines > 0; `check` has no coverage rule (inspected in `build.gradle`: no `violationRules`) |
| AC-7 | unit + gate | `org.example.common.util.JsonHelperTest#serializesNestedObjectAndInstantLikeTheApplicationMapper`, `#throwsUncheckedForUnserializableValue`; `spec check`; grep `import com.fasterxml.jackson.(databind\|core\|datatype)` over `oms-core/src` | `toJson` of a record with a nested record and an `Instant` equals `JsonMapper` from Boot's `JacksonAutoConfiguration` (via `ApplicationContextRunner`, no web or DB); a value whose getter throws raises a `RuntimeException`; no Jackson 2 import and `R03` clean |
| AC-8 | doc check | `node tools/okf-check/okf-check.mjs oms-knowledge-base`; `grep '| TD-1 |'` on the register (no match); grep the Check lines of P-06/P-09/P-10/P-11 for the test class names and P-12 for `JsonHelper` (no match); grep `testing.md` for `jacocoTestReport` and `build/reports/jacoco/test/jacocoTestReport.xml` | 0 errors and the three text checks |
| AC-9 | unit (timing) | `./gradlew test --tests 'org.example.oms.architecture.*'` (warm daemon), sum of `time` in `build/test-results/test/TEST-org.example.oms.architecture.*.xml` | Total < 15 s |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract touched; the architecture tests only reference generated classes from the oms-contracts jar. |
| P-02 | Specification before code, generated models only | n/a | No API or message change; no hand-written models. |
| P-03 | Never edit generated code | comply | Generated `*Api` and MapStruct `*Impl` classes are only read by the tests; nothing under `build/generated*` is edited. |
| P-04 | Contracts evolve compatibly | n/a | No contract change. |
| P-05 | Every state change is recorded in the event log | n/a | No state change or write path changes. |
| P-06 | Kafka only through the transactional outbox | comply | Now enforced in `./gradlew test` by `KafkaOutboxArchitectureTest`; `R04` kept as the spec-time check. |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. |
| P-08 | Concurrency and idempotency are explicit | n/a | No order update, command or natural key changes. |
| P-09 | Commands and queries stay separate | comply | Enforced by `CommandQuerySeparationArchitectureTest` (both directions). |
| P-10 | State transitions go through the state machine and task pipeline | comply | Enforced by `StateTransitionArchitectureTest`; the one existing exception (`PendingRequestResolver`) is listed with its reason and the list can only shrink. |
| P-11 | Layering and conventions | comply | Enforced by `LayeringArchitectureTest`; the new test code follows `TestTierGuard`'s style (plain JUnit 5, `org.example.oms.<area>` package). |
| P-12 | Jackson 3 only | comply | `JsonHelper` moves to `tools.jackson.databind.json.JsonMapper`; no `com.fasterxml.jackson.(databind\|core\|datatype)` import is left in oms-core; the "known legacy" note goes. |
| P-13 | Errors and validation follow the framework specs | comply | `JsonHelper` no longer wraps exceptions; Jackson's unchecked `JacksonException` propagates, nothing is swallowed. No API error change. |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test or scripted check in Test Strategy; fixture tests are written before the rules (red: rule absent → no violation reported). |
| P-15 | Observability | n/a | No runtime flow, log or metric change. |
| P-16 | Security | n/a | No secrets, input boundaries or entitlements touched. |
| P-17 | Simplicity and dependencies | comply | One test-scope library (ArchUnit core) and Gradle's built-in `jacoco` plugin, both recorded in D1/D2 with rejected alternatives; no runtime dependency; no threshold machinery. |
| P-18 | Modules build standalone | comply | All changes are inside oms-core (and the knowledge base); `cd oms-core && ./gradlew check` stays self-contained. No other module or the composite root changes. |
| P-19 | Documentation follows behaviour | comply | Policy Check lines, debt register, service template and testing guide updated in this ticket (below). |

## Knowledge Base Updates

- `specs/policies/architecture-policies.md`:
  - P-06 **Check:** `auto R04; build: KafkaOutboxArchitectureTest (oms-core ./gradlew test)`.
  - P-09 **Check:** `build: CommandQuerySeparationArchitectureTest (oms-core ./gradlew test); review`.
  - P-10 **Check:** `build: StateTransitionArchitectureTest (oms-core ./gradlew test); review against … state-machine.md and task-orchestrator.md`.
  - P-11 **Check:** `build: LayeringArchitectureTest (oms-core ./gradlew test); review`.
  - P-12 **Check:** `auto R03` (the "new lines only; known legacy: `JsonHelper`" note removed).
- `oms-knowledge-base/architecture/technical-debt/technical-debt-register.md`: delete the `| TD-1 |`
  row and the `JsonHelper.java` entry under `sources`; bump `updated`.
- `oms-knowledge-base/architecture/patterns/service-template.md`: "Known deviations" no longer names
  `JsonHelper`; it keeps the note that `com.fasterxml.jackson.annotation` imports are fine.
- `oms-knowledge-base/delivery/testing.md`:
  - "Unit and integration test tasks" section: the architecture tests (`org.example.oms.architecture`,
    run in `test`, the policies they enforce, fixtures in `org.example.archfixtures`, how to read a
    failure, and that the P-10 exception list needs a reason and may only shrink);
  - §11 "Running Tests": replace `./gradlew test jacocoTestReport` with `./gradlew check` (or
    `./gradlew jacocoTestReport`, which runs both suites), reports
    `build/reports/jacoco/test/jacocoTestReport.xml` and `build/reports/jacoco/test/html/index.html`,
    and `node oms-core/scripts/coverage-report-check.mjs`;
  - "Test Coverage Guidelines": state that coverage is reported, not enforced (no threshold yet).
- Run `node tools/okf-check/okf-check.mjs oms-knowledge-base` (0 errors).
