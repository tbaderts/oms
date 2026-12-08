---
aliases: [oms-framework/testing-patterns]
type: Specification
title: "Testing Patterns Specification"
description: "Testing conventions for the OMS: unit, integration and end-to-end tiers, fixtures and Testcontainers."
tags: [testing, junit, testcontainers, vitest, playwright, archunit, jacoco]
status: stable
version: "1.0"
updated: "2026-12-06T12:00:00Z"
---
# Testing Patterns Specification

> **How tests are written here (reviewed 2026-11-14).** oms-core's tests live in
> `oms-core/src/test/java/org/example/oms/` by layer (`api`, `service`, `mapper`, `model`, `replay`,
> `load`) and `integration/`. Integration tests that touch PostgreSQL or Kafka extend
> `AbstractKafkaPostgresIntegrationTest` (Testcontainers); fill flows extend
> `AbstractFillFlowIntegrationTest` and build commands with `TestCommands`. Every acceptance
> criterion of a spec ticket is proven by a named test (policy P-14). The classes in the examples
> below (`OrderTestDataBuilder`, `OrderAssertions`, `WebIntegrationTest`, …) illustrate the patterns
> and are not in the code. Order by `(order_id, version)` when a test compares events: ids are drawn
> in blocks and are not commit order across instances.

## Unit and integration test tasks

oms-core splits its tests into two Gradle tasks over the one `src/test` source set (SPEC-0091):

| Task | Runs | Docker | Results |
|---|---|---|---|
| `./gradlew test` | every class without `@Tag("integration")`: unit tests, Mockito, MockMvc | no | `build/test-results/test/` |
| `./gradlew integrationTest` | every class tagged `integration` | yes (Testcontainers) | `build/test-results/integrationTest/` |
| `./gradlew check` / `build` | both; this is what spec verify runs | yes | both |

From the repository root, `./gradlew buildAll` compiles, packages and runs each module's `test`, the
quick build (root `build` too), and `./gradlew checkAll` runs each module's `check`, everything.

- **Tag a class that needs Docker.** `AbstractKafkaPostgresIntegrationTest` carries
  `@Tag("integration")` and JUnit inherits it, so its subclasses need nothing. A class that starts
  Testcontainers itself (`@Testcontainers`, a field of a container or other `Startable`) or loads the whole `OmsApplication`
  context tags itself.
- **The guard.** In `test`, `TestTierGuard` (`org.example.oms.testsupport`) fails a class that needs
  Docker but has no tag, so the quick build cannot quietly turn slow again. A container started in a
  local variable is invisible to it; `oms-core/scripts/test-split-check.ps1` watches Docker's events
  instead.
- **Waiting in integration tests** (SPEC-0113) goes through `Await` and the deadlines of
  `TestWindows` (`org.example.oms.integration`); no other code in the integration support sleeps, and
  `WaitDisciplineTest` fails the quick build if a `Thread.sleep` or a literal deadline reappears.
  - A positive wait is `Await.until(what, PATIENT, condition)`, `REPLICATION` for the archive replica.
    It returns as soon as the condition holds and fails naming what it waited for.
  - "Nothing happens" is watched, never slept: `Await.holdsFor(what, QUIET, condition)` fails the
    moment the condition breaks. A window is at least twice the slowest interval it watches.
  - A lookup that expects records returns once they arrive, then reads `SETTLE` (500 ms) more for a
    duplicate. Readers of the shared outbound topics start at the topic's end
    (`TestConsumers.atEnd`, opened before the action), never at `earliest` through the run's backlog.
  - Commands are sent through one producer per configuration and JVM (`TestCommands`), with
    `PATIENT` timeouts rather than the error policy's short ones.
- `oms-core/scripts/test-split-report.mjs` summarises both tasks' results: failures, skips, wall
  times, and with `--baseline` the coverage and timing of a saved run.

### Context worlds

Every distinct test-context configuration starts a Spring context of its own, about 5 to 30 s each.
The integration classes therefore share a few *worlds* (SPEC-0113), each a base class that fixes
the database, command topic, consumer group, spies and properties:

| World (base class) | Database, topic | For |
|---|---|---|
| default (`AbstractKafkaPostgresIntegrationTest`, `AbstractFillFlowIntegrationTest`) | `oms`, `commands` | most Kafka classes |
| spied (`AbstractSpiedWorldIntegrationTest`) | `oms_spied`, `commands-spied` | spies on the dispatcher, publishers or projection |
| shared (`AbstractSharedWorldIntegrationTest`) | `oms_shared`, `commands-shared` | classes that must stay apart from the default world, without spies |
| archive (`AbstractSharedArchiveWorldIntegrationTest`) | `oms_archive` + replica, `commands-archive` | archive and replica classes without properties of their own |
| Kafka-off (`AbstractKafkaOffIntegrationTest`) | `oms_kafka_off`, Kafka off | classes that need only the database |
| SQL-counting (`AbstractSqlCountingIntegrationTest`) | `oms_sqlcount`, Kafka off | statement and sequence-call counts |

Every world's database lives in the one shared Postgres container; migration tests take a fresh
database there too (`MigrationDatabase`). A class that needs a property, `@Import` or more than one
instance of its own (two-instance, retention leadership, pipeline tracing, nudge, calendars)
keeps a context of its own.

- **Join a world, don't shape one.** A class extends a world base and declares no
  `@DynamicPropertySource`, `@TestPropertySource`, spy, mock or `@Import` of its own, or it starts
  another context.
- **Share safely.** Assert on your own ids, or wipe what you assert on in `@BeforeEach`; assert
  meter deltas, not absolute values; read the configured topic and group
  (`${kafka.command-topic}`, `DeadLetters.topicFor`), never a literal.
- **Leadership.** Classes run one at a time and Spring pauses the other cached contexts, which
  releases their leadership. A class that needs to lead the relay states it in `@BeforeEach`
  (`Await.until(..., () -> leadership.holds(Role.OUTBOX_RELAY))`).
- **No background schedules.** A resumed context runs its overdue scheduled jobs at once, in the
  middle of whichever class resumed it. Every world sets `oms.reconciliation.enabled=false`; the
  reconciler's own test calls `reconcile()` directly.
- **A new world** is justified only when a class cannot share one of these. The run report checks
  the count (at most 25 cached contexts and 18 instances started by tests).

### Load harness and run report

- `powershell -File oms-core/scripts/integration-load-harness.ps1` runs the integration classes that
  used to be flaky 5 times, with 8 busy-spinning processes (`-Spinners`, the agreed load). With
  `-Tests '<class>.<method>' -Runs 10` it runs one test. A run passes only if Gradle exits 0, every
  requested class or method has results, and there are no failures, errors or skips. Results and
  `summary.tsv` go to `oms-core/build/load-harness/<stamp>/`; the exit code is 0 only if every run passed.
- `node oms-core/scripts/integration-run-report.mjs [--baseline <tsv>] [--list-contexts]` reads a
  finished `integrationTest` run and checks cached contexts, instances started by tests, wall time,
  the baseline cases (each ran exactly once, none failed or skipped), and that nothing retries
  failed tests automatically.

### Architecture tests

Four architecture policies of `specs/policies/architecture-policies.md` fail the build instead of
relying on review (SPEC-0109). They are ArchUnit rules over oms-core's production classes
(`build/classes/java/main`, generated sources compiled into oms-core included), in
`org.example.oms.architecture`, run as plain, untagged JUnit tests in `./gradlew test` (no Docker):

| Test | Policy | Rule |
|---|---|---|
| `KafkaOutboxArchitectureTest` | P-06 | only `OutboxRelay`, `MessagePublisher`, `Kafka*Config` and the named Kafka error-policy classes use a Kafka producer, `MessagePublisher` or `DeadLetterSender` |
| `CommandQuerySeparationArchitectureTest` | P-09 | query controllers and `*QueryService` / `*ReadService` reach no command processor, task, `OrderEventAppender`, outbox staging or command model; the command controller uses no query model |
| `StateTransitionArchitectureTest` | P-10 | `Order` state and cancel state are set (builder, setter or method reference) only by pipeline `Task`s, or by a class on the exception list |
| `LayeringArchitectureTest` | P-11 | controllers use no repository, JDBC or `EntityManager`; repositories use no service or controller; constructor injection only; every class in `org.example.oms..` or `org.example.common..` |

- **Reading a failure.** The message starts with `Rule 'P-NN …' was violated`, followed by one line
  per violation naming the class, member and source line. Fix the code; do not loosen the rule.
- **The rules, their allowed sets and the exception list** are in `ArchitectureRules`. The P-10
  exception list (`STATE_WRITE_EXCEPTIONS`, today only `PendingRequestResolver`) needs a reason per
  entry and may only shrink: `exceptionListHasNoStaleEntries` fails when a listed class no longer
  sets state.
- **A new Kafka publisher** outside the outbox is a P-06 exception. It is decided in its ticket's
  design (SPEC-0099's dead-letter redrive is the expected first case) and then added to
  `KAFKA_ALLOWED_CLASSES` as one entry with its reason and ticket id. The patterns are not widened.
- **Fixtures.** Each rule has a deliberately bad class in `org.example.archfixtures` (outside the
  component-scanned packages, so no Spring test context picks one up) and a test proving the rule
  reports it, naming the policy and the class.

### Coverage

The `jacoco` plugin records coverage in both test tasks. `./gradlew jacocoTestReport` (which runs
`test` and `integrationTest`) and `./gradlew check` write one report from both:
`build/reports/jacoco/test/jacocoTestReport.xml` and `build/reports/jacoco/test/html/index.html`.
`node oms-core/scripts/coverage-report-check.mjs` checks that both exist and that the
integration-only `OrderSpecifications` has covered lines, then prints the module's line coverage.
Coverage is reported, not enforced: there is no threshold yet. `buildAll` runs only `test` and
produces no report.

## oms-ui: unit tests and the browser end-to-end test

Since SPEC-0110 the oms-ui frontend (`oms-ui/frontend`) builds with Vite and tests with Vitest.

| Command (in `oms-ui/frontend`) | Runs | Needs |
|---|---|---|
| `npm test` | every `src/**/*.test.*` and the tooling tests in `scripts/` and `e2e/*.test.ts`, once, in jsdom (Vitest + React Testing Library); the oms-ui `verify` command and the CI `npm` job | nothing |
| `npm run e2e` | the Playwright browser tests, `e2e/*.spec.ts`, in Chromium | a running compose stack; `npx playwright install chromium` once |

- **Unit tests** mock with `vi.*` (`vi.mock`, `vi.fn`, `vi.spyOn`). Mocks are reset before each
  test (`mockReset: true`, as CRA's Jest preset did). A mocked module with a default export returns
  `{ default: … }`; a partial mock uses `vi.mock(path, async (importOriginal) => …)`.
- **The browser e2e test** (`e2e/order-fill.spec.ts`) is the trader's main journey with nothing
  mocked: it enters a MARKET BUY in the Order Entry tab, then waits for the order to show FILLED
  with `cumQty` equal to the quantity in the streaming Orders blotter and for its fill in the
  Executions blotter, all within 30 s of submitting. It identifies the order by the `clOrdId` the UI
  generated (read from the submit request) and the `orderId` in the "created" banner.
  - Target and order: `E2E_BASE_URL` (default `http://localhost:8080`, the compose `oms-ui`),
    `E2E_SYMBOL` (`AAPL`), `E2E_ACCOUNT` (`ACC-SMOKE`), `E2E_QTY` (`10`), the same order as the
    smoke scripts. Tickets that change reference data, limits, sessions or authentication keep
    this journey passing.
  - If nothing answers at `E2E_BASE_URL`, global setup stops the run at once with an error naming
    the URL. A failure names the step that did not complete (e.g. `order … not FILLED`) and keeps
    a screenshot and `trace.zip` under `test-results/`.
  - It runs on demand and its result is recorded in a ticket's verification. It is not in
    `npm test`, the `verify` command or CI, which has no compose stack.

---

## Related Documents

- [Domain Model Specification](../domain/model/domain-model.md) - Entity models used in tests
- [Task Orchestration Framework](../framework/task-orchestrator.md) - Testing task pipelines
- [State Machine Framework](../framework/state-machine.md) - Testing state transitions
- [OpenAPI Contracts](../architecture/patterns/contract-first-codegen.md) - Testing API contracts

---

## 1. Overview

This document specifies the testing patterns and conventions used in the OMS project. The testing strategy follows a three-tier approach:

1. **Unit Tests** - Isolated component testing with mocks
2. **Integration Tests** - Multi-component testing with real dependencies
3. **End-to-End Tests** - Full workflow testing with containers

### Technology Stack

- **JUnit 5** (Jupiter) - Test framework
- **Mockito** - Mocking framework
- **Spring Boot Test** - Spring integration testing
- **Testcontainers** - Container-based integration testing
- **AssertJ** (optional) - Fluent assertions

---

## 2. Test Organization

### Directory Structure

```
oms-core/
└── src/
    └── test/
        └── java/
            └── org/
                └── example/
                    ├── common/              # Common framework tests
                    │   ├── orchestration/   # Task orchestration tests
                    │   └── state/           # State machine tests
                    └── oms/
                        ├── api/             # API controller tests
                        ├── config/          # Configuration tests
                        ├── integration/     # Integration tests
                        ├── model/           # Model/entity tests
                        └── service/         # Service layer tests
```

### Naming Conventions

- **Unit tests**: `{ClassName}Test.java`
- **Integration tests**: `{Feature}IntegrationTest.java`
- **Abstract base classes**: `Abstract{Feature}Test.java`

### Test Method Naming

Use descriptive snake_case or camelCase with clear Given-When-Then semantics:

```java
// Pattern: methodName_when{Condition}_then{ExpectedResult}
@Test
void execute_whenSessionIdMissing_returnsFailedValidation() { }

// Pattern: methodName_should{Behavior}
@Test
void handleOrderEvent_shouldDeleteOutboxAfterPublish() { }

// Pattern: test{Feature}
@Test
void testExecuteEmptyPipeline() { }
```

---

## 3. Unit Testing with JUnit 5

### Basic Structure

```java
package org.example.oms.service.command.tasks;

import static org.junit.jupiter.api.Assertions.*;

import org.example.common.model.Order;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ValidateOrderTaskTest {

    private ValidateOrderTask task;

    @BeforeEach
    void setUp() {
        task = new ValidateOrderTask();
    }

    @Test
    void execute_whenSessionIdMissing_returnsFailedValidation() throws Exception {
        // Given: Order without sessionId
        Order order = Order.builder()
            .symbol("AAPL")
            .side(Side.BUY)
            .account("ACC-1")
            .clOrdId("CL-1")
            .ordType(OrdType.MARKET)
            .orderQty(BigDecimal.ONE)
            .build();
        OrderTaskContext context = new OrderTaskContext(order);

        // When: Task executes
        TaskResult result = task.execute(context);

        // Then: Validation fails
        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertEquals("SessionId is required", result.getMessage());
        assertEquals("SessionId is required", context.getErrorMessage());
    }

    @Test
    void execute_whenAllFieldsValid_returnsSuccess() throws Exception {
        // Given: Valid order
        Order order = Order.builder()
            .sessionId("SESSION-1")
            .symbol("AAPL")
            .side(Side.BUY)
            .account("ACC-1")
            .clOrdId("CL-1")
            .ordType(OrdType.MARKET)
            .orderQty(BigDecimal.ONE)
            .build();
        OrderTaskContext context = new OrderTaskContext(order);

        // When: Task executes
        TaskResult result = task.execute(context);

        // Then: Validation succeeds
        assertEquals(TaskResult.Status.SUCCESS, result.getStatus());
    }
}
```

### JUnit 5 Assertions

```java
// Equality assertions
assertEquals(expected, actual);
assertEquals(expected, actual, "Custom failure message");
assertNotEquals(notExpected, actual);

// Boolean assertions
assertTrue(condition);
assertFalse(condition);

// Null assertions
assertNull(object);
assertNotNull(object);

// Exception assertions
assertThrows(IllegalArgumentException.class, () -> {
    service.methodThatThrows();
});

Exception exception = assertThrows(TaskExecutionException.class, () -> {
    task.execute(context);
});
assertEquals("Expected error message", exception.getMessage());

// Collection assertions
assertIterableEquals(expectedList, actualList);
assertArrayEquals(expectedArray, actualArray);

// Timeout assertions
assertTimeout(Duration.ofSeconds(1), () -> {
    service.performOperation();
});
```

### Parameterized Tests

```java
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class OrderValidationTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "\t", "\n"})
    void validate_whenSymbolIsBlank_shouldFail(String symbol) {
        Order order = Order.builder().symbol(symbol).build();
        ValidationResult result = validator.validate(order);
        assertFalse(result.isValid());
    }

    @ParameterizedTest
    @CsvSource({
        "BUY,  100.00, 10.00, 1000.00",
        "SELL, 50.00,  5.00,  250.00"
    })
    void calculateNotional_shouldReturnCorrectValue(
            Side side, BigDecimal price, BigDecimal qty, BigDecimal expected) {
        BigDecimal notional = calculator.calculateNotional(side, price, qty);
        assertEquals(expected, notional);
    }

    @ParameterizedTest
    @MethodSource("provideInvalidOrders")
    void validate_whenOrderInvalid_shouldReturnErrors(Order order, String expectedError) {
        ValidationResult result = validator.validate(order);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().contains(expectedError));
    }

    static Stream<Arguments> provideInvalidOrders() {
        return Stream.of(
            Arguments.of(Order.builder().build(), "Symbol is required"),
            Arguments.of(Order.builder().symbol("AAPL").build(), "Side is required")
        );
    }
}
```

### Test Lifecycle Annotations

```java
import org.junit.jupiter.api.*;

class OrderServiceTest {

    @BeforeAll
    static void initAll() {
        // Runs once before all tests in this class
        System.out.println("Initializing test suite");
    }

    @BeforeEach
    void setUp() {
        // Runs before each test method
        orderRepository.deleteAll();
    }

    @AfterEach
    void tearDown() {
        // Runs after each test method
        // Cleanup resources
    }

    @AfterAll
    static void cleanUpAll() {
        // Runs once after all tests in this class
        System.out.println("Test suite complete");
    }

    @Test
    void testMethod() {
        // Test logic
    }
}
```

---

## 4. Mocking with Mockito

### Basic Mocking

```java
package org.example.oms.service;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MessagePublisherTest {

    @Mock
    private OrderOutboxRepository orderOutboxRepository;

    @Mock
    private KafkaTemplate<String, OrderMessage> kafkaTemplate;

    @Mock
    private OrderMessageMapper orderMessageMapper;

    private MessagePublisher messagePublisher;

    @BeforeEach
    void setUp() {
        // Manual instantiation with mocks
        messagePublisher = new MessagePublisher(
            orderOutboxRepository,
            kafkaTemplate,
            orderMessageMapper,
            "orders",
            true
        );
    }

    @Test
    void handleOrderEvent_whenPublishSucceeds_deletesOutboxEntry() {
        // Given: Order and outbox entry
        Order order = Order.builder().orderId("ORD-1").build();
        OrderOutbox outbox = OrderOutbox.builder().id(10L).order(order).build();
        ProcessingEvent event = ProcessingEvent.builder().orderOutbox(outbox).build();

        // Mock mapper behavior
        when(orderMessageMapper.toOrderMessage(order)).thenReturn(null);

        // Mock Kafka send with successful result
        RecordMetadata metadata = new RecordMetadata(
            new TopicPartition("orders", 0), 0L, 1, 0L, 0, 0
        );
        SendResult<String, OrderMessage> sendResult = new SendResult<>(
            new ProducerRecord<>("orders", "ORD-1", null), metadata
        );
        when(kafkaTemplate.send(eq("orders"), eq("ORD-1"), any()))
            .thenReturn(CompletableFuture.completedFuture(sendResult));

        // When: Event is handled
        messagePublisher.handleOrderEvent(event);

        // Then: Outbox entry is deleted
        verify(orderOutboxRepository).deleteById(10L);
    }

    @Test
    void handleOrderEvent_whenPublishFails_keepsOutboxEntry() {
        // Given: Order and outbox entry
        Order order = Order.builder().orderId("ORD-2").build();
        OrderOutbox outbox = OrderOutbox.builder().id(11L).order(order).build();
        ProcessingEvent event = ProcessingEvent.builder().orderOutbox(outbox).build();

        when(orderMessageMapper.toOrderMessage(order)).thenReturn(null);

        // Mock Kafka send with failed future
        CompletableFuture<SendResult<String, OrderMessage>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("Kafka unavailable"));
        when(kafkaTemplate.send(eq("orders"), eq("ORD-2"), any())).thenReturn(failed);

        // When: Event is handled
        messagePublisher.handleOrderEvent(event);

        // Then: Outbox entry is NOT deleted
        verify(orderOutboxRepository, never()).deleteById(11L);
    }
}
```

### Mockito Annotations

```java
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.InjectMocks;
import org.mockito.Captor;
import org.mockito.ArgumentCaptor;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private MessagePublisher messagePublisher;

    @Spy
    private OrderMapper orderMapper = new OrderMapperImpl();

    @InjectMocks  // Injects @Mock/@Spy dependencies automatically
    private OrderService orderService;

    @Captor
    private ArgumentCaptor<Order> orderCaptor;

    @Test
    void testWithCaptor() {
        orderService.createOrder(new CreateOrderRequest());

        verify(orderRepository).save(orderCaptor.capture());
        Order capturedOrder = orderCaptor.getValue();
        assertEquals("AAPL", capturedOrder.getSymbol());
    }
}
```

### Stubbing Patterns

```java
// Basic stubbing
when(repository.findById(1L)).thenReturn(Optional.of(order));

// Multiple calls with different results
when(service.getNextId())
    .thenReturn(1L)
    .thenReturn(2L)
    .thenReturn(3L);

// Conditional stubbing with argument matchers
when(repository.findBySymbol(eq("AAPL"))).thenReturn(orders);
when(repository.findBySymbol(anyString())).thenReturn(emptyList());

// Throw exception
when(repository.save(any())).thenThrow(new DataAccessException("DB error"));

// Answer for complex logic
when(calculator.calculate(any())).thenAnswer(invocation -> {
    Order order = invocation.getArgument(0);
    return order.getPrice().multiply(order.getOrderQty());
});

// Void method stubbing
doNothing().when(publisher).publish(any());
doThrow(new RuntimeException()).when(publisher).publish(any());
```

### Verification Patterns

```java
// Basic verification
verify(repository).save(order);

// Verify with argument matcher
verify(repository).save(argThat(o -> o.getSymbol().equals("AAPL")));

// Verify number of invocations
verify(repository, times(1)).save(any());
verify(repository, times(3)).findById(anyLong());
verify(repository, atLeastOnce()).findAll();
verify(repository, atMost(5)).save(any());
verify(repository, never()).delete(any());

// Verify no interactions
verifyNoInteractions(repository);

// Verify no more interactions (after previous verifications)
verify(repository).save(order);
verifyNoMoreInteractions(repository);

// Verify order of invocations
InOrder inOrder = inOrder(repository, publisher);
inOrder.verify(repository).save(order);
inOrder.verify(publisher).publish(any());

// Argument captor
ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
verify(repository).save(captor.capture());
assertEquals("AAPL", captor.getValue().getSymbol());
```

---

## 5. Spring Boot Integration Testing

### Basic Integration Test

```java
package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.*;

import org.example.oms.OmsApplication;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = OmsApplication.class)
@Testcontainers
class OrderLifecycleIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("oms")
        .withUsername("oms")
        .withPassword("oms");

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.write.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.write.username", postgres::getUsername);
        registry.add("spring.datasource.write.password", postgres::getPassword);
        registry.add("spring.datasource.read.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.read.username", postgres::getUsername);
        registry.add("spring.datasource.read.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("kafka.enabled", () -> "false");
    }

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    // Accept is a lifecycle action since SPEC-0046.
    private OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;

    @BeforeEach
    void setup() {
        orderRepository.deleteAll();
    }

    @Test
    void orderAccept_shouldTransitionFromUnackToLive() {
        // Given: Order in UNACK state
        Order order = orderRepository.save(Order.builder()
            .orderId("ORD-1")
            .clOrdId("CL-1")
            .account("ACCT-1")
            .symbol("AAPL")
            .state(State.UNACK)
            .build());

        // When: Accept command is processed
        var result = orderLifecycleCommandProcessor.process(
            new OrderAcceptCmd("ORD-1", "OrderAcceptCmd")
        );

        // Then: Order transitions to LIVE
        assertTrue(result.isSuccess());
        Optional<Order> updated = orderRepository.findByOrderId("ORD-1");
        assertTrue(updated.isPresent());
        assertEquals(State.LIVE, updated.get().getState());
    }
}
```

### Spring Boot Test Annotations

```java
// Full application context
@SpringBootTest
class FullContextTest { }

// With specific configuration
@SpringBootTest(classes = {OmsApplication.class, TestConfig.class})
class CustomConfigTest { }

// With web environment
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebIntegrationTest { }

// Test specific slices
@DataJpaTest  // JPA components only
class RepositoryTest { }

@WebMvcTest(OrderController.class)  // Web layer only
class ControllerTest { }

@JsonTest  // JSON serialization only
class JsonMappingTest { }
```

### Test Configuration

```java
@TestConfiguration
public class TestConfig {

    @Bean
    @Primary  // Override production bean
    public OrderService testOrderService() {
        return new OrderServiceTestImpl();
    }

    @Bean
    public TestDataBuilder testDataBuilder() {
        return new TestDataBuilder();
    }
}
```

---

## 6. Testcontainers Integration

### Abstract Base Class Pattern

```java
package org.example.oms.integration;

import org.example.oms.OmsApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(classes = OmsApplication.class)
@Testcontainers
abstract class AbstractKafkaPostgresIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("oms")
        .withUsername("oms")
        .withPassword("oms");

    @Container
    static KafkaContainer kafka = new KafkaContainer(
        DockerImageName.parse("confluentinc/cp-kafka:7.9.3")
    );

    @DynamicPropertySource
    static void registerCommonProperties(DynamicPropertyRegistry registry) {
        // PostgreSQL properties
        registry.add("spring.datasource.write.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.write.username", postgres::getUsername);
        registry.add("spring.datasource.write.password", postgres::getPassword);
        registry.add("spring.datasource.read.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.read.username", postgres::getUsername);
        registry.add("spring.datasource.read.password", postgres::getPassword);

        // Hibernate properties
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");

        // Kafka properties
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("spring.kafka.consumer.properties.schema.registry.url", () -> "mock://oms-it");
        registry.add("spring.kafka.producer.properties.schema.registry.url", () -> "mock://oms-it");
        registry.add("kafka.enabled", () -> "true");
        registry.add("kafka.command-topic", () -> "commands");
        registry.add("kafka.order-topic", () -> "orders");
    }
}
```

### Concrete Test Using Base Class

Commands are produced as the exchange simulator produces them (SPEC-0025): the bare command record
with a `CommandHeader`, under its own subject. `TestCommands` builds both; the base class turns
on schema auto-registration (`KAFKA_AUTO_REGISTER_SCHEMAS=true`), because the mock registry starts
empty.

```java
class CommandListenerKafkaIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    @Autowired private OrderRepository orderRepository;
    @Autowired private ProducerFactory<Object, Object> producerFactory;

    @Test
    void kafkaOrderAcceptCommand_isConsumedAndTransitionsOrderToLive() throws Exception {
        OrderAcceptCmd command = new OrderAcceptCmd(TestCommands.header(), "ORD-KAFKA-ACCEPT-1");

        TestCommands.commandTemplate(producerFactory)   // TopicRecordNameStrategy
            .send("commands", "ORD-KAFKA-ACCEPT-1", command).get(10, TimeUnit.SECONDS);

        // then wait until the order is LIVE
    }
}
```

oms-core's consumer factory reads values as bytes (for `CommandDecoder`). A test that reads the
event topics through it passes `TestCommands.avroValues()` as consumer overrides to get Avro
records.

### Supported Containers

```java
// PostgreSQL
@Container
static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
    .withDatabaseName("testdb")
    .withUsername("user")
    .withPassword("pass")
    .withInitScript("init.sql");

// Kafka
@Container
static KafkaContainer kafka = new KafkaContainer(
    DockerImageName.parse("confluentinc/cp-kafka:7.9.3")
);

// Redis
@Container
static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
    .withExposedPorts(6379);

// MongoDB
@Container
static MongoDBContainer mongo = new MongoDBContainer("mongo:7");

// LocalStack (AWS services)
@Container
static LocalStackContainer localstack = new LocalStackContainer(
    DockerImageName.parse("localstack/localstack:3.0")
).withServices(LocalStackContainer.Service.S3, LocalStackContainer.Service.SQS);
```

---

## 7. Test Data Builders

### Lombok Builder Pattern

```java
// Domain entity with Lombok @Builder
@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Order {
    private Long id;
    private String orderId;
    private String symbol;
    private Side side;
    private BigDecimal orderQty;
    private State state;
}

// Usage in tests
Order order = Order.builder()
    .orderId("ORD-1")
    .symbol("AAPL")
    .side(Side.BUY)
    .orderQty(new BigDecimal("100.00"))
    .state(State.NEW)
    .build();
```

### Test Data Builder Class

```java
public class OrderTestDataBuilder {

    public static Order defaultOrder() {
        return Order.builder()
            .orderId("ORD-" + UUID.randomUUID())
            .clOrdId("CL-" + UUID.randomUUID())
            .sessionId("SESSION-1")
            .account("ACCT-TEST")
            .symbol("AAPL")
            .side(Side.BUY)
            .ordType(OrdType.LIMIT)
            .orderQty(new BigDecimal("100.00"))
            .price(new BigDecimal("150.00"))
            .cumQty(BigDecimal.ZERO)
            .leavesQty(new BigDecimal("100.00"))
            .state(State.NEW)
            .transactTime(Instant.now())
            .build();
    }

    public static Order liveOrder() {
        return defaultOrder().toBuilder()
            .state(State.LIVE)
            .build();
    }

    public static Order filledOrder() {
        return defaultOrder().toBuilder()
            .state(State.FILLED)
            .cumQty(new BigDecimal("100.00"))
            .leavesQty(BigDecimal.ZERO)
            .build();
    }

    public static Order partiallyFilledOrder(BigDecimal filledQty) {
        BigDecimal orderQty = new BigDecimal("100.00");
        return defaultOrder().toBuilder()
            .state(State.LIVE)
            .orderQty(orderQty)
            .cumQty(filledQty)
            .leavesQty(orderQty.subtract(filledQty))
            .build();
    }
}

// Usage
@Test
void testWithBuilder() {
    Order order = OrderTestDataBuilder.liveOrder();
    // ... test logic
}
```

### Object Mother Pattern

```java
public class TestOrders {

    private static final AtomicLong ID_GENERATOR = new AtomicLong(1000);

    public static Order appleMarketBuyOrder() {
        return Order.builder()
            .orderId("ORD-" + ID_GENERATOR.incrementAndGet())
            .symbol("AAPL")
            .side(Side.BUY)
            .ordType(OrdType.MARKET)
            .orderQty(new BigDecimal("100"))
            .state(State.NEW)
            .build();
    }

    public static Order microsoftLimitSellOrder() {
        return Order.builder()
            .orderId("ORD-" + ID_GENERATOR.incrementAndGet())
            .symbol("MSFT")
            .side(Side.SELL)
            .ordType(OrdType.LIMIT)
            .price(new BigDecimal("400.00"))
            .orderQty(new BigDecimal("50"))
            .state(State.NEW)
            .build();
    }

    public static Execution executionForOrder(Order order, BigDecimal fillQty) {
        return Execution.builder()
            .executionId("EXEC-" + ID_GENERATOR.incrementAndGet())
            .orderId(order.getOrderId())
            .execID("EX-" + UUID.randomUUID())
            .lastQty(fillQty)
            .lastPx(order.getPrice())
            .build();
    }
}
```

---

## 8. Assertion Patterns

### JUnit 5 Assertions

```java
// Basic assertions
assertEquals(expected, actual);
assertNotEquals(unexpected, actual);
assertTrue(condition);
assertFalse(condition);
assertNull(value);
assertNotNull(value);
assertSame(expected, actual);  // Reference equality
assertNotSame(expected, actual);

// Collection assertions
assertIterableEquals(expectedList, actualList);
assertLinesMatch(expectedLines, actualLines);

// Exception assertions
assertThrows(IllegalArgumentException.class, () -> service.method());

Exception ex = assertThrows(TaskExecutionException.class, () -> task.execute(context));
assertEquals("Expected message", ex.getMessage());

// assertDoesNotThrow
assertDoesNotThrow(() -> service.validMethod());

// Grouped assertions (all execute even if some fail)
assertAll("Order validation",
    () -> assertEquals("AAPL", order.getSymbol()),
    () -> assertEquals(Side.BUY, order.getSide()),
    () -> assertEquals(State.LIVE, order.getState())
);
```

### Custom Assertion Methods

```java
public class OrderAssertions {

    public static void assertOrderState(Order order, State expectedState) {
        assertNotNull(order, "Order should not be null");
        assertEquals(expectedState, order.getState(),
            () -> String.format("Expected order state %s but was %s", expectedState, order.getState())
        );
    }

    public static void assertOrderQuantities(Order order,
                                              BigDecimal expectedOrderQty,
                                              BigDecimal expectedCumQty,
                                              BigDecimal expectedLeavesQty) {
        assertAll("Order quantities",
            () -> assertEquals(expectedOrderQty, order.getOrderQty(), "orderQty mismatch"),
            () -> assertEquals(expectedCumQty, order.getCumQty(), "cumQty mismatch"),
            () -> assertEquals(expectedLeavesQty, order.getLeavesQty(), "leavesQty mismatch")
        );
    }

    public static void assertTaskSuccess(TaskResult result) {
        assertEquals(TaskResult.Status.SUCCESS, result.getStatus(),
            () -> "Expected task success but got: " + result.getMessage()
        );
    }

    public static void assertTaskFailure(TaskResult result, String expectedMessage) {
        assertEquals(TaskResult.Status.FAILED, result.getStatus());
        assertTrue(result.getMessage().contains(expectedMessage),
            () -> String.format("Expected message to contain '%s' but was '%s'",
                expectedMessage, result.getMessage())
        );
    }
}

// Usage
@Test
void testOrderState() {
    Order order = service.createOrder(request);
    OrderAssertions.assertOrderState(order, State.UNACK);
    OrderAssertions.assertOrderQuantities(order,
        new BigDecimal("100"), BigDecimal.ZERO, new BigDecimal("100")
    );
}
```

---

## 9. Testing Async Operations

### CompletableFuture Testing

```java
@Test
void testAsyncOperation() throws Exception {
    CompletableFuture<Order> future = orderService.createOrderAsync(request);

    // Wait for completion
    Order order = future.get(5, TimeUnit.SECONDS);

    assertNotNull(order);
    assertEquals("AAPL", order.getSymbol());
}

@Test
void testAsyncOperationWithCallback() throws Exception {
    CompletableFuture<Order> future = orderService.createOrderAsync(request);

    AtomicReference<Order> result = new AtomicReference<>();
    CountDownLatch latch = new CountDownLatch(1);

    future.thenAccept(order -> {
        result.set(order);
        latch.countDown();
    });

    assertTrue(latch.await(5, TimeUnit.SECONDS));
    assertNotNull(result.get());
}
```

### Awaitility for Async Assertions

```java
import static org.awaitility.Awaitility.*;

@Test
void testEventualConsistency() {
    // Trigger async operation
    orderService.createOrder(request);

    // Wait for eventual consistency
    await()
        .atMost(5, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .until(() -> orderRepository.findByOrderId("ORD-1").isPresent());

    Order order = orderRepository.findByOrderId("ORD-1").get();
    assertEquals(State.UNACK, order.getState());
}

@Test
void testKafkaMessageProcessing() {
    kafkaTemplate.send("commands", message);

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
            Optional<Order> order = orderRepository.findByOrderId("ORD-1");
            assertTrue(order.isPresent());
            assertEquals(State.LIVE, order.get().getState());
        });
}
```

---

## 10. Testing Best Practices

### Test Independence

```java
// BAD: Tests depend on execution order
@Test
void test1_createOrder() {
    orderService.create(order);  // Creates order with ID 1
}

@Test
void test2_updateOrder() {
    orderService.update(1L, updates);  // Depends on test1
}

// GOOD: Each test is independent
@Test
void createOrder_shouldPersistToDatabase() {
    Order order = orderService.create(testOrder());
    assertNotNull(order.getId());
}

@Test
void updateOrder_shouldModifyExistingOrder() {
    Order existing = orderRepository.save(testOrder());
    Order updated = orderService.update(existing.getId(), updates);
    assertEquals(updates.getSymbol(), updated.getSymbol());
}
```

### Test Readability (Given-When-Then)

```java
@Test
void executionReport_whenOrderFilled_shouldUpdateQuantities() {
    // Given: Order with 100 shares unfilled
    Order order = orderRepository.save(Order.builder()
        .orderId("ORD-1")
        .orderQty(new BigDecimal("100"))
        .cumQty(BigDecimal.ZERO)
        .leavesQty(new BigDecimal("100"))
        .state(State.LIVE)
        .build());

    // When: Execution report for full fill
    Execution execution = Execution.builder()
        .orderId("ORD-1")
        .lastQty(new BigDecimal("100"))
        .lastPx(new BigDecimal("150.00"))
        .build();
    // A fill is always applied with the command that reported it (SPEC-0046).
    executionProcessor.process(execution, TestCommands.fillOf(execution));

    // Then: Order is fully filled
    Order updated = orderRepository.findByOrderId("ORD-1").orElseThrow();
    assertEquals(State.FILLED, updated.getState());
    assertEquals(new BigDecimal("100"), updated.getCumQty());
    assertEquals(BigDecimal.ZERO, updated.getLeavesQty());
}
```

### Test Coverage Guidelines

- Coverage is reported (see [Coverage](#coverage)), not enforced: no build fails on a coverage value
  until a threshold is decided from the baseline.
- **Unit tests**: 80%+ coverage for service layer and business logic
- **Integration tests**: Cover critical workflows and edge cases
- **E2E tests**: Cover primary user journeys

### Performance Testing

```java
@Test
void queryOrders_shouldCompleteWithin100ms() {
    // Given: 10,000 orders in database
    List<Order> orders = IntStream.range(0, 10_000)
        .mapToObj(i -> testOrder())
        .toList();
    orderRepository.saveAll(orders);

    // When/Then: Query completes within 100ms
    assertTimeout(Duration.ofMillis(100), () -> {
        Page<Order> result = orderQueryService.search(
            Map.of("symbol", "AAPL"), 0, 50, "id,desc"
        );
        assertTrue(result.getTotalElements() > 0);
    });
}
```

For measured throughput and latency of the whole command path, use the load suite rather than a
timeout assertion; see [Exchange Simulator §8](../architecture/context/exchange-simulator.md#8-load-suite).

### Replay Harness and Golden Event Fixtures

These tools are from SPEC-0024 and live in oms-core test scope, package `org.example.oms.replay`.
They make "the event log reproduces behaviour" a test rather than a claim.

**What a replay proves.**
- The harness reads every `order_events` row of a source database in `id` order. It reads them
  with plain JDBC, so ORM caching plays no part.
- It replays them in that order, except that an event waits until the previous version of its
  order has been replayed (SPEC-0047). Ids are drawn in blocks of 50 per instance, so with
  several instances an order's later event can have a smaller id. Where ids follow versions,
  this is plain id order.
- It decodes each row's stored command through `StoredEventDecoder`, which applies the upcasting
  rule; see [OMS State Store](../architecture/concepts/state-store.md).
- It re-executes each command through `CommandDispatcher.dispatch`, the entry point REST, Kafka
  and the scheduler use, in a second application context on a fresh, empty database.
- Finally, it diffs every replayed `order_snapshot` against the recorded one for the same
  (orderId, version).

If today's code turns the same commands into different states, quantities or prices, that shows
up as a test failure that names the order, the version and the field.

| Class | Role |
|---|---|
| `ReplayTarget` | Starts the second context on a fresh database. Liquibase migrates it, and it runs with `kafka.enabled=false`, so it has no listener and no outbox relay. Replay command-log rows have source `REST` and principal `replay`. |
| `ReplayHarness` | Reads the source history, replays it into the target, and reads the replayed history back. A create command keeps the source orderId (`AssignOrderIdTask` keeps an id that is already set). |
| `SnapshotDiff` / `DiffSummary` / `DiffItem` | Compares two histories by (orderId, version). Numbers are compared by value. Fields a replay cannot reproduce are ignored by name (`SnapshotDiff.IGNORED`): the row id, and clock instants such as `sendingTime` (defaulted to the clock when the command
carries none), `transactTime` and the SLA checkpoints. Events present on one side only are reported. |
| `ReplayResult` | Holds the outcome. `assertNoDifferences()` throws an `AssertionError` that lists every diff item. `legacyOrderIds()` lists the orders read as legacy (no `schema_version`); the harness also logs them at WARN. |

```java
try (ReplayTarget target = ReplayTarget.start(jdbcUrl("replay_target"), user, password)) {
    ReplayResult result = ReplayHarness.replay(sourceDataSource, target);
    result.assertNoDifferences();
}
```

`ReplayHarnessIntegrationTest` covers four cases:
- **Zero differences:** create → accept → split fills → cancel replays cleanly.
- **Divergence fails:** a tampered recorded snapshot fails the replay with a named diff.
- **Legacy rows:** rows without `schema_version` replay, with a WARN.
- **Ids out of version order:** two fills of one order with swapped ids still replay with zero
  differences.

**Replaying a production dump.**
1. Restore the dump into a Postgres database.
2. Point a test's source `DataSource` at that database.
3. Replay into an empty target database on the same server.

Replay runs the *current* build against the old events. Replaying with an older binary is not
supported. Outbox rows written during replay are ignored, because publication is covered by the
outbox tests.

**Golden event fixtures.**
- `oms-core/src/test/resources/fixtures/order-events/*.json` holds `order_events` rows in column
  shape (`order_id`, `version`, `event`, `transaction`, `order_snapshot`, and `schema_version` where
  the row had one). There are five:
  - `legacy-create-event.json` and `legacy-execution-event.json`: legacy rows without
    `schema_version` and without a snapshot `txNr`;
  - `legacy-hibernate-epoch-instants-event.json` (SPEC-0111): a legacy snapshot in the form Hibernate
    wrote before SPEC-0111, with instants as epoch-second decimals to the nanosecond. It proves that
    the upcast path keeps them exact;
  - `legacy-pre-spec-0027-txnr-event.json` (SPEC-0111): a legacy row whose snapshot `txNr` (17) is
    the old counter, not its `version` (3);
  - `v2-fill-event.json` (SPEC-0111): a row stamped `schema_version` 2, with `txNr` equal to its
    `version`.
- Each fixture holds only fields the model of its time could write.
- `OrderEventSchemaVersionTest` decodes each fixture through `StoredEventDecoder`, which delegates
  the snapshot to the production `OrderSnapshotCodec`, so the fixtures exercise the rule every
  production reader applies. It asserts:
  - that a legacy fixture reads as version 1 and the v2 fixture as version 2;
  - that its command's type and orderId, and its snapshot, match the fixture, with `txNr` equal to
    the event version;
  - that it loses no field on read (`fixtureLosesNoFieldOnRead`): every field and value of the
    fixture must come back when the decoded command and snapshot are encoded again. The one
    documented correction, the v1 → v2 step's `txNr` := `version`, is applied to the fixture before
    the comparison. Without that check, the models' ignore-unknown would drop a renamed field
    silently.
- `SnapshotUpcastRecipeTest` is the recipe for a non-additive change. A test-only step (2 → 3)
  renames `clOrdId` to `clientOrderId` and turns `transactTime` from an ISO string into an
  epoch-millis number. Every fixture, upcast through the production steps plus that one, has the
  value under its new name and type, and no value is lost.
- A model change that breaks an old shape therefore fails here first. The fix is an upcast step
  plus a new fixture and a recipe-style test, never an edit to an existing fixture
  ([State Store](../architecture/concepts/state-store.md), "Event schema versions and upcasting").

---

## 11. Running Tests

### Gradle Commands

```bash
# Run all tests
./gradlew test

# Run specific test class
./gradlew test --tests OrderLifecycleIntegrationTest

# Run specific test method
./gradlew test --tests OrderLifecycleIntegrationTest.testOrderAccept

# Run tests with pattern
./gradlew test --tests '*Integration*'

# Run tests continuously
./gradlew test --continuous

# Coverage of test and integrationTest together (needs Docker); check produces it too
./gradlew jacocoTestReport     # or: ./gradlew check
# Reports: build/reports/jacoco/test/jacocoTestReport.xml and build/reports/jacoco/test/html/index.html
node scripts/coverage-report-check.mjs   # both reports exist, integration data included
```

### Test Execution Configuration

```gradle
// build.gradle
test {
    useJUnitPlatform()

    // Test logging
    testLogging {
        events "passed", "skipped", "failed"
        exceptionFormat "full"
        showStandardStreams = false
    }

    // Parallel execution
    maxParallelForks = Runtime.runtime.availableProcessors().intdiv(2) ?: 1

    // JVM args
    jvmArgs '-Xmx2g'

    // System properties
    systemProperty 'spring.profiles.active', 'test'
}
```

---

## 12. Summary

### Testing Pyramid

```
       /\
      /  \     E2E Tests (few)
     /----\    - Full workflow with containers
    /      \   - Testcontainers (Postgres + Kafka)
   /--------\
  /          \ Integration Tests (some)
 /------------\ - Spring Boot Test
/              \ - Real dependencies
----------------
  Unit Tests (many)
  - JUnit 5 + Mockito
  - Fast, isolated
```

### Key Takeaways

1. **Write unit tests first** - Fast feedback, isolated components
2. **Use builders for test data** - Consistent, readable test setup
3. **Leverage Testcontainers** - Real dependencies in integration tests
4. **Follow Given-When-Then** - Readable, maintainable tests
5. **Mock external dependencies** - Avoid network calls, focus on logic
6. **Test behavior, not implementation** - Refactor-safe tests

---

**End of Testing Patterns Specification**
