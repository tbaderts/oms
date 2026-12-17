---
aliases: [oms-framework/task-orchestration-framework_spec]
type: Specification
title: "Task Orchestration Framework Specification"
description: "Spring-based framework for composing business logic from ordered, reusable task components."
tags: [task-orchestration, framework, spring]
status: draft
updated: "2026-12-17T10:00:00Z"
---
# Task Orchestration Framework Specification

> **Implementation status (reviewed 2026-11-14).** Built in `org.example.common.orchestration`:
> `Task`, `ConditionalTask`, `TaskContext`, `TaskResult`, `TaskPipeline`, `TaskOrchestrator` and
> `TaskExecutionException`. The real pipelines are in oms-core: order create
> (`service/command/tasks`), executions (`service/execution/tasks`) and the lifecycle commands
> (`service/lifecycle/tasks`). Classes in the examples that are not in that list
> (`AsyncTask`, `MonitoredTask`, `PipelineInterceptor`, `DetailedTaskResult`, …) are illustrations
> or extension ideas, not code.

## Overview

The Task Orchestration Framework provides a flexible, Spring-based architecture for executing sequences of tasks in a defined order. It enables developers to compose complex business logic from simple, reusable, testable task components.

## Design Principles

1. **Modularity**: Each task represents a single unit of work with clear responsibilities
2. **Reusability**: Tasks are Spring beans that can be composed into different pipelines
3. **Testability**: Tasks can be unit tested independently and pipelines can be integration tested
4. **Flexibility**: Support for conditional execution via predicates
5. **Observability**: Built-in logging and metrics integration
6. **Error Handling**: Comprehensive error handling with configurable failure strategies

## Architecture

```mermaid
graph TB
    subgraph "Client Layer"
        CMD[Command Handler]
        SVC[Business Service]
    end
    
    subgraph "Orchestration Layer"
        ORCH[TaskOrchestrator]
        PIPE[TaskPipeline]
    end
    
    subgraph "Task Layer"
        T1[Task 1]
        T2[Task 2]
        T3[Task 3]
        T4[Task N...]
    end
    
    subgraph "Context"
        CTX[TaskContext]
    end
    
    CMD --> ORCH
    SVC --> ORCH
    ORCH --> PIPE
    PIPE --> T1
    PIPE --> T2
    PIPE --> T3
    PIPE --> T4
    T1 --> CTX
    T2 --> CTX
    T3 --> CTX
    T4 --> CTX
    
    style ORCH fill:#4a90e2
    style PIPE fill:#50c878
    style CTX fill:#f39c12
```

## Core Components

### 1. Task Interface

The `Task<T>` interface defines the contract for all tasks in the framework.

```java
public interface Task<T extends TaskContext> {
    TaskResult execute(T context) throws TaskExecutionException;
    default String getName() { ... }
}
```

**Key Features:**
- Generic type parameter for type-safe context handling
- `execute()` method performs the task logic
- `getName()` provides task identification for logging, metrics and spans
- A task has no order value: where it runs is decided only by the pipeline declaration that lists
  it (SPEC-0108, see [Task order](#task-order-the-declaration-is-the-order))

### 2. ConditionalTask Interface

Extends `Task` to support precondition-based execution.

```java
public interface ConditionalTask<T extends TaskContext> extends Task<T> {
    Predicate<T> getPrecondition();
    default boolean shouldExecute(T context) { ... }
    default String getSkipReason(T context) { ... }
}
```

**Key Features:**
- Predicate-based preconditions
- Automatic skip handling when precondition fails
- Custom skip reason messages

### 3. TaskContext

Central state container that flows through the pipeline.

```java
public class TaskContext {
    private final String contextId;
    private final Instant createdAt;
    private final Map<String, Object> attributes;
    private final Map<String, Object> metadata;
    
    public TaskContext put(String key, Object value) { ... }
    public <T> Optional<T> get(String key) { ... }
    // ... additional methods
}
```

**Key Features:**
- Type-safe attribute storage and retrieval
- Immutable context ID and timestamp
- Separate metadata for non-business data
- Method chaining for fluent API

**Extension Pattern:**
Domain-specific contexts can extend `TaskContext`:

```java
public class OrderTaskContext extends TaskContext {
    private Order order;
    private Transaction transaction;
    private Execution execution;
    // ... domain-specific fields
}
```

### 4. TaskResult

Encapsulates the outcome of task execution.

```java
public class TaskResult {
    public enum Status { SUCCESS, SKIPPED, FAILED, WARNING }
    
    private final Status status;
    private final String message;
    private final String taskName;
    private final List<String> warnings;
    private final List<String> errors;
    private final Exception exception;
}
```

**Factory Methods:**
- `TaskResult.success(taskName)`
- `TaskResult.success(taskName, message)`
- `TaskResult.failed(taskName, message)`
- `TaskResult.failed(taskName, exception)`
- `TaskResult.skipped(taskName, reason)`
- `TaskResult.warning(taskName, message)`

### 5. TaskPipeline

Defines a sequence of tasks to execute.

```java
public class TaskPipeline<T extends TaskContext> {
    private final String name;
    private final List<Task<T>> tasks;
    private boolean stopOnFailure;   // default true

    public static <T extends TaskContext> TaskPipeline<T> of(String name, Task<T>... tasks) { ... }
    public TaskPipeline<T> validate() { ... }
}
```

**Declaring a pipeline** (the form the command processors use):
```java
TaskPipeline<OrderTaskContext> pipeline = TaskPipeline.of("MyPipeline",
        task1,
        task2,
        task3);   // runs task1, task2, task3, in that order; stops on the first failure
```

The fluent forms `builder(name)…build()` and `create(name).addTask(…)` remain for tests and
special cases. Both keep the tasks in the order they were added; nothing sorts them.

#### Task order: the declaration is the order

Since SPEC-0108 the order in which a pipeline lists its tasks is the order they run, and it is the
only source of order. Tasks carry no order value, and a pipeline never sorts its tasks.

A declaration is checked by `TaskPipeline#validate()`, which `build()`, `of(…)` and
`TaskOrchestrator#execute` all call. It throws `IllegalArgumentException`, naming the pipeline, when:

| Malformed declaration | Message |
|---|---|
| no task | `Pipeline 'OrderLifecyclePipeline' declares no tasks` |
| a `null` task | `Pipeline 'OrderLifecyclePipeline': task at position 3 is null` (1-based) |
| the same task instance twice | `Pipeline 'OrderLifecyclePipeline' declares SaveOrderTask twice (positions 6 and 8)` |

The orchestrator validates before it logs or observes anything, so a malformed pipeline runs no task
and records no metric or span.

**The five command pipelines.** Each command processor declares its sequence in a public
`pipeline()` method, the only place that order is stated:

| Pipeline | Declared in | Sequence |
|---|---|---|
| `OrderCreationPipeline` | `OrderCreateCommandProcessor#pipeline()` | CheckExpectedVersionTask, ValidateOrderTask, AssignOrderIdTask, AssignExpireTimeTask, SetOrderStateTask, PersistOrderTask, PublishOrderEventTask |
| `OrderPlacementPipeline` | `OrderPlaceCommandProcessor#pipeline()` | PlaceOrderTask, DeduplicateCommandTask, CheckExpectedVersionTask, ValidatePlacementTask, BuildMarketOrderTask, SetOrderStateTask, PersistOrderTask, PublishOrderEventTask, RecordPlacementTask |
| `OrderLifecyclePipeline` | `OrderLifecycleCommandProcessor#pipeline()` | LoadOrderTask, DeduplicateCommandTask, CheckExpectedVersionTask, ValidateLifecycleActionTask, ApplyLifecycleActionTask, SaveOrderTask, PublishOrderEventTask, FanOutToChildrenTask, RippleToParentTask |
| `ExecutionProcessingPipeline` | `ExecutionCommandProcessor#pipeline()` | DeduplicateCommandTask, DeduplicateExecutionTask, CheckExpectedVersionTask, ValidateExecutionTask, CalculateOrderQuantitiesTask, DetermineOrderStateTask, PersistExecutionTask, UpdateOrderTask, PublishExecutionEventTask, ProjectTask, RippleToParentTask |
| `ExecutionLifecyclePipeline` | `ExecutionLifecycleCommandProcessor#pipeline()` | DeduplicateCommandTask, CheckExpectedVersionTask, ValidateExecutionLifecycleTask, ApplyExecutionLifecycleTask, RecordExecutionLifecycleTask, ProjectTask, RippleToParentTask |

**Inserting a task:** add it at its place in the processor's `pipeline()` list, and extend the
pinned sequence in `CommandPipelineSequenceTest` (oms-core, `org.example.oms.service`), which runs
each declaration and compares the `task <name>` observations with the expected list. A task shared
by several pipelines can sit at a different position in each.

**What a processor returns.** All five processors return one shared type,
`org.example.oms.service.ProcessorResult`: `success`, `duplicate`, `notFound`, `orderId` (the order
the command addresses), `resultId` (the id the API reports), `eventVersion`, `errorMessage`, and for
some flows `action`, `order` and `execution`. The command registry's handlers (SPEC-0106) read it
the same way for every command type.

### 6. TaskOrchestrator

Executes pipelines and manages task lifecycle.

```java
@Component
public class TaskOrchestrator {
    public TaskOrchestrator(ObservationRegistry observationRegistry) { ... }

    public <T extends TaskContext> PipelineResult execute(
        TaskPipeline<T> pipeline, 
        T context
    ) { ... }   // one oms.pipeline observation, one oms.task observation per task (SPEC-0082)
}
```

**PipelineResult:**
```java
public class PipelineResult {
    private final List<TaskResult> taskResults;
    private final boolean success;
    private final Duration executionTime;
    private final String pipelineName;
    
    public boolean hasFailures() { ... }
    public long getSuccessCount() { ... }
    // ... additional methods
}
```

## Execution Flow

```mermaid
sequenceDiagram
    participant Client
    participant Orchestrator
    participant Pipeline
    participant Task1
    participant Task2
    participant Context
    
    Client->>Orchestrator: execute(pipeline, context)
    Orchestrator->>Pipeline: getTasks()
    Pipeline-->>Orchestrator: List<Task>
    
    loop For each task
        Orchestrator->>Task1: Check precondition
        alt Precondition met
            Orchestrator->>Task1: execute(context)
            Task1->>Context: get/put attributes
            Context-->>Task1: values
            Task1-->>Orchestrator: TaskResult (SUCCESS)
        else Precondition not met
            Orchestrator->>Orchestrator: Skip task
        end
        
        alt Task failed AND stopOnFailure
            Orchestrator->>Orchestrator: Stop pipeline
        end
    end
    
    Orchestrator-->>Client: PipelineResult
```

## Task Execution Lifecycle

```mermaid
stateDiagram-v2
    [*] --> CheckPrecondition
    CheckPrecondition --> Execute: Condition Met
    CheckPrecondition --> Skipped: Condition Not Met
    Execute --> Success: No Exception
    Execute --> Failed: Exception Thrown
    Success --> [*]
    Failed --> StopPipeline: stopOnFailure=true
    Failed --> NextTask: stopOnFailure=false
    Skipped --> NextTask
    StopPipeline --> [*]
    NextTask --> CheckPrecondition: More Tasks
    NextTask --> [*]: No More Tasks
```

## Usage Patterns

### Pattern 1: Simple Sequential Pipeline

```java
@Service
public class OrderService {
    
    @Autowired
    private TaskOrchestrator orchestrator;
    
    @Autowired
    private ValidateOrderTask validateTask;
    
    @Autowired
    private PersistOrderTask persistTask;
    
    public void processOrder(OrderTaskContext context) {
        TaskPipeline<OrderTaskContext> pipeline = 
            TaskPipeline.<OrderTaskContext>builder("ProcessOrder")
                .addTask(validateTask)
                .addTask(persistTask)
                .stopOnFailure(true)
                .build();
        
        PipelineResult result = orchestrator.execute(pipeline, context);
        
        if (!result.isSuccess()) {
            // Handle failure
        }
    }
}
```

### Pattern 2: Conditional Task Execution

```java
@Component
public class ValidateInventoryTask implements ConditionalTask<OrderTaskContext> {
    
    @Override
    public TaskResult execute(OrderTaskContext context) {
        // Validation logic
        return TaskResult.success(getName());
    }
    
    @Override
    public Predicate<OrderTaskContext> getPrecondition() {
        return ctx -> ctx.getOrder().getSide() == Side.BUY;
    }
    
    @Override
    public String getSkipReason(OrderTaskContext context) {
        return "Inventory check only for BUY orders";
    }
}
```

### Pattern 3: Ordered Task Execution

The tasks themselves say nothing about order; the declaration does (SPEC-0108).

```java
// In the processor: the one place this sequence is stated
public TaskPipeline<OrderTaskContext> pipeline() {
    return TaskPipeline.of("OrderedPipeline",
            earlyValidationTask,   // runs first
            latePublishTask);      // runs last
}
```

Reversing the two arguments reverses the order they run in. Listing a task twice, a `null` task or
no task at all fails when the pipeline is built.

### Pattern 4: Error Handling Strategies

**Stop on First Failure:**
```java
TaskPipeline<OrderTaskContext> pipeline = 
    TaskPipeline.<OrderTaskContext>builder("StrictPipeline")
        .addTasks(task1, task2, task3)
        .stopOnFailure(true) // Stop on first failure
        .build();
```

**Continue on Failure (Collect All Errors):**
```java
TaskPipeline<OrderTaskContext> pipeline = 
    TaskPipeline.<OrderTaskContext>builder("ResilientPipeline")
        .addTasks(task1, task2, task3)
        .stopOnFailure(false) // Execute all tasks
        .build();

PipelineResult result = orchestrator.execute(pipeline, context);

List<String> problems = result.getTaskResults().stream()
        .filter(TaskResult::isFailed)
        .map(TaskResult::getMessage)
        .toList();
```

The caller collects the failures; it does not log them again (see [Error Handling](#error-handling)).
The command pipelines of oms-core all stop on the first failure.

### Pattern 5: Dynamic Pipeline Construction

```java
@Service
public class DynamicOrderService {
    
    public PipelineResult processOrder(OrderTaskContext context, OrderType type) {
        TaskPipeline.Builder<OrderTaskContext> builder = 
            TaskPipeline.builder("DynamicPipeline");
        
        // Always validate
        builder.addTask(validateTask);
        
        // Conditional tasks based on order type
        if (type == OrderType.MARKET) {
            builder.addTask(marketOrderTask);
        } else if (type == OrderType.LIMIT) {
            builder.addTask(limitOrderTask);
        }
        
        // Always persist and publish
        builder.addTasks(persistTask, publishTask);
        
        TaskPipeline<OrderTaskContext> pipeline = builder.build();
        return orchestrator.execute(pipeline, context);
    }
}
```

## Integration with OMS

### Command Handler Integration

```java
@Component
public class OrderCreateCommandHandler {
    
    @Autowired
    private TaskOrchestrator orchestrator;
    
    @Autowired
    private OrderProcessingOrchestrationService orchestrationService;
    
    public TxInfo handle(OrderCreateCmd cmd) {
        // Create context from command
        OrderTaskContext context = new OrderTaskContext();
        context.setTransaction(convertToTransaction(cmd));
        context.setOrder(convertToOrder(cmd));
        
        // Execute pipeline
        PipelineResult result = orchestrationService.processNewOrder(context);
        
        // Convert to response
        return convertToTxInfo(result, context);
    }
}
```

### OMS Task Examples

The framework includes several OMS-specific task implementations:

1. **ValidateTransactionTask**: Validates transaction data
2. **ValidateOrderTask**: Validates order fields (conditional)
3. **StateTransitionTask**: Manages order state transitions (conditional)
4. **PersistOrderTask**: Persists order to database (conditional)
5. **PublishEventTask**: Publishes order events (conditional)

### Example OMS Pipeline

```mermaid
graph LR
    A[Validate Transaction] --> B[Validate Order]
    B --> C[State Transition]
    C --> D[Business Rules]
    D --> E[Risk Check]
    E --> F[Persist Order]
    F --> G[Publish Event]
    
    style A fill:#e1f5ff
    style B fill:#e1f5ff
    style C fill:#fff4e1
    style D fill:#fff4e1
    style E fill:#ffe1e1
    style F fill:#e1ffe1
    style G fill:#e1ffe1
```

## Context Passing Patterns

### Attribute Storage

```java
// Store computed values
context.put("calculatedPrice", price);
context.put("riskScore", riskScore);
context.put("validationPassed", true);

// Retrieve in later tasks
Optional<BigDecimal> price = context.get("calculatedPrice");
boolean validated = context.getOrDefault("validationPassed", false);
```

### Metadata Usage

```java
// Store metadata (not modified by tasks)
context.putMetadata("correlationId", correlationId);
context.putMetadata("userId", userId);
context.putMetadata("requestTime", Instant.now());

// Retrieve for logging/auditing
Optional<String> correlationId = context.getMetadata("correlationId");
```

## Error Handling

A task ends in one of two ways when it cannot do its work, and the difference decides what the
caller of the command is told (SPEC-0134).

| | Refusal | Fault |
|---|---|---|
| What happened | The command broke a business rule: validation, an illegal state, an overfill, a duplicate | The system failed: a database timeout, a missing context value, a bug |
| What the task does | Returns `TaskResult.failed(getName(), message)` | Throws, and catches nothing |
| What the processor does | Rolls back and returns an unsuccessful result | Rolls back and throws `PipelineFaultException`, with the task's exception as its cause |
| REST | 4xx with the refusal's problem type | 500 `urn:oms:error:internal` |
| Kafka | Acknowledged; a refusal is never retried. A refused fact of the venue that is not a repeat is dead-lettered at once instead (SPEC-0135) | Retried, then dead-lettered, by the cause's class (see [exception-handling.md](exception-handling.md)) |
| Command log | `REFUSED` | `FAILED`, one row per attempt |

### In a task

```java
@Override
public TaskResult execute(OrderTaskContext context) throws TaskExecutionException {
    if (context.getOrder() == null) {
        // A missing input is a fault: an earlier task did not do its work.
        throw new TaskExecutionException(getName(), "Order is required in context");
    }
    if (!rules.allow(context.getOrder())) {
        // A broken business rule is a refusal: say why, throw nothing.
        return TaskResult.failed(getName(), "Order quantity exceeds the limit");
    }
    repository.save(context.getOrder());   // a failure here is a fault: let it through
    return TaskResult.success(getName());
}
```

- **A task does not catch what it cannot handle.** No `catch (Exception e)` that logs and wraps:
  the orchestrator catches the exception, logs it once at ERROR with the task's name, the
  context's ids (`oms.order_id`, `oms.correlation_id`) and the stack trace, and records it on the
  task's span.
- **Catch only to turn a known failure into a refusal.** `PersistOrderTask` catches the
  `DataIntegrityViolationException` of the unique `(session_id, cl_ord_id)` and refuses the order
  as a duplicate. It checks the constraint's name with `ConstraintViolations.names`, and lets any
  other violation through as a fault.
- **A duplicate command is a refusal even when it arrives as an exception.**
  `DuplicateCommandException` anywhere in the cause chain is the one exception the processors
  treat as a refusal.

### In a processor

The orchestrator never throws for a task: it turns the exception into a failed `TaskResult` that
carries it, and returns the `PipelineResult`. The processor decides, with one call:

```java
PipelineResult result = orchestrator.execute(pipeline, context);

if (!result.isSuccess()) {
    // Marks the transaction rollback-only, then throws a concurrency failure as itself or a
    // fault as PipelineFaultException. Returns only for a refusal.
    PipelineResults.rollBackAndRethrowFault(result);
    log.warn("{} refused orderId={}, rolled back: {}", result.getPipelineName(), orderId,
            PipelineResults.refusalReason(result, context, "Processing failed"));
}
return toResult(result, context);
```

- **Every processor that runs a pipeline calls `rollBackAndRethrowFault` first** on a result that
  did not succeed. Returning a fault as an unsuccessful result would acknowledge a Kafka command
  that was never applied.
- **A concurrency failure is thrown as itself**, not wrapped: any Spring
  `ConcurrencyFailureException` in the cause chain, so REST answers 409 and Kafka retries without
  a time limit.
- **A fault is logged once at ERROR inside the pipeline**, by the orchestrator. The processor logs
  refusals at WARN and adds no ERROR line of its own. The entry point reports the failed command
  as it does any other failure: over REST `GlobalExceptionHandler` logs "Unexpected error" with
  the stack trace a second time; over Kafka the listener only counts it, and the container's error
  handler logs the retry and the dead letter.
- **One refusal still writes an ERROR line**: a duplicate that the unique constraint caught
  arrives as an exception, and the orchestrator cannot know the processor will treat it as a
  refusal.
- **A failure that is not a task's is thrown by the orchestrator itself** (its own bookkeeping, an
  observation handler): there is no failed task result to carry it, so it never reaches the
  processor as a result.

## Testing Strategies

### Unit Testing Tasks

```java
@Test
public void testValidateOrderTask_Success() {
    // Given
    ValidateOrderTask task = new ValidateOrderTask();
    OrderTaskContext context = new OrderTaskContext();
    context.setOrder(createValidOrder());
    
    // When
    TaskResult result = task.execute(context);
    
    // Then
    assertTrue(result.isSuccess());
    assertEquals("ValidateOrderTask", result.getTaskName());
}

@Test
public void testValidateOrderTask_MissingSymbol() {
    // Given
    ValidateOrderTask task = new ValidateOrderTask();
    OrderTaskContext context = new OrderTaskContext();
    context.setOrder(createOrderWithoutSymbol());
    
    // When
    TaskResult result = task.execute(context);
    
    // Then
    assertTrue(result.isFailed());
    assertTrue(result.getMessage().contains("Symbol"));
}
```

### Integration Testing Pipelines

```java
@SpringBootTest
@ActiveProfiles("test")
public class OrderPipelineIntegrationTest {
    
    @Autowired
    private TaskOrchestrator orchestrator;
    
    @Autowired
    private ValidateOrderTask validateTask;
    
    @Autowired
    private PersistOrderTask persistTask;
    
    @Test
    public void testCompleteOrderPipeline() {
        // Given
        OrderTaskContext context = createTestContext();
        TaskPipeline<OrderTaskContext> pipeline = 
            TaskPipeline.<OrderTaskContext>builder("TestPipeline")
                .addTask(validateTask)
                .addTask(persistTask)
                .build();
        
        // When
        PipelineResult result = orchestrator.execute(pipeline, context);
        
        // Then
        assertTrue(result.isSuccess());
        assertEquals(2, result.getSuccessCount());
        assertEquals(0, result.getFailedCount());
    }
}
```

### Mocking Tasks

```java
@Test
public void testPipelineWithMockedTasks() {
    // Given
    Task<OrderTaskContext> mockTask = Mockito.mock(Task.class);
    when(mockTask.getName()).thenReturn("MockTask");
    when(mockTask.execute(any())).thenReturn(TaskResult.success("MockTask"));
    
    OrderTaskContext context = new OrderTaskContext();
    TaskPipeline<OrderTaskContext> pipeline = 
        TaskPipeline.<OrderTaskContext>create("TestPipeline")
            .addTask(mockTask);
    
    // When
    PipelineResult result = orchestrator.execute(pipeline, context);
    
    // Then
    assertTrue(result.isSuccess());
    verify(mockTask, times(1)).execute(context);
}
```

## Performance Considerations

### Task Granularity

- **Fine-grained tasks**: Better reusability, more overhead
- **Coarse-grained tasks**: Better performance, less reusability
- **Recommendation**: Balance based on use case

### Context Size

- Keep context lightweight
- Use references to large objects rather than copies
- Consider clearing attributes after use if not needed downstream

### Pipeline Optimization

The command processors build their pipeline per command with `TaskPipeline.of(…)`: one list of at
most ten tasks and an identity check, negligible next to the database round trips. Do not build a
pipeline from an injected `List<Task<…>>`: its order would be the bean registration order, not a
declared sequence.

## Observability

### Logging

The framework provides automatic logging at key points:
- Pipeline start/end
- Task execution start/end
- Task skip events
- Task failures

### Traces and metrics (SPEC-0082)

`TaskOrchestrator` takes the `ObservationRegistry` and opens two Micrometer observations, which
become a span each and a timer each:

| Observation | Span name | Low-cardinality keys (span attributes and metric tags) |
|---|---|---|
| `oms.pipeline` | `pipeline <pipeline name>` | `oms.pipeline`, `outcome` (`success`/`failure`), `oms.command_type`, `error` |
| `oms.task` | `task <task name>`, a child of the pipeline span | `oms.pipeline`, `oms.task`, `outcome` (`success`/`failure`/`skipped`/`warning`), `error` |

- **Every task reached gets a span**, skipped ones included, with `outcome=skipped`.
- **A failed task is an error on both observations.** It is recorded from
  `TaskResult.getException()`. A task that failed with only a message
  (`TaskResult.failed(name, message)`) is recorded as `TaskOrchestrator.TaskFailureException`
  carrying that message. That exception is never thrown and has no stack trace. The span gets
  status ERROR and an `exception` event; the timer gets `error=<exception class>`. The
  `PipelineResult` is unchanged.
- **The context supplies keys**, read when the pipeline ends, through two `TaskContext` methods
  that return an empty map by default:
  - `lowCardinalityObservationKeys()`, for bounded values only;
  - `highCardinalityObservationKeys()`, which become span attributes, never metric tags.

  `OrderTaskContext` supplies `oms.command_type` (low), and `oms.order_id` and
  `oms.correlation_id` (high).
- **Timers** reach Mimir as `oms_pipeline_*` and `oms_task_*`, with histogram buckets. They are
  shown on the **OMS Pipeline** dashboard (`oms-pipeline`).
- **Callers outside Spring** (tests) use the no-arg constructor, which observes nothing.

The command processors around the orchestrator carry `@Observed`
(`oms.order-create-processor.process`, `oms.execution-processor.process`,
`oms.order-lifecycle-processor.process`). It is active because
`management.observations.annotations.enabled` is `true`, so a command's trace reads: entry span
(HTTP server or Kafka consumer) → processor → pipeline → tasks.

### Custom Observability

A task needs no annotation to be traced and timed: the orchestrator observes every task. To add
detail inside a long task, open a child observation in the task. It nests under the task span,
because the task runs in the task observation's scope.

## Best Practices

1. **Single Responsibility**: Each task should do one thing well
2. **Immutability**: Don't modify shared objects in context; create new ones
3. **Idempotency**: Tasks should be safe to retry
4. **Preconditions**: Use `ConditionalTask` for optional logic
5. **Error Messages**: Provide clear, actionable error messages
6. **Logging**: Log at appropriate levels (debug for start/end, info for key events)
7. **Testing**: Unit test tasks individually, integration test pipelines
8. **Ordering**: Declare the sequence once, in the processor's `pipeline()`, and pin it in `CommandPipelineSequenceTest`
9. **Context Cleanup**: Remove temporary attributes when no longer needed
10. **Documentation**: Document task purposes and dependencies clearly

## Extension Points

### Custom Task Types

```java
public interface AsyncTask<T extends TaskContext> extends Task<T> {
    CompletableFuture<TaskResult> executeAsync(T context);
}
```

### Custom Result Types

```java
public class DetailedTaskResult extends TaskResult {
    private final Map<String, Object> metrics;
    private final Duration executionTime;
    // ... additional fields
}
```

### Pipeline Interceptors

```java
public interface PipelineInterceptor<T extends TaskContext> {
    void beforePipeline(TaskPipeline<T> pipeline, T context);
    void afterPipeline(TaskPipeline<T> pipeline, T context, PipelineResult result);
    void beforeTask(Task<T> task, T context);
    void afterTask(Task<T> task, T context, TaskResult result);
}
```

## Future Enhancements

1. **Parallel Task Execution**: Support for concurrent task execution
2. **Compensating Transactions**: Automatic rollback on failure
3. **Task Retry Policies**: Configurable retry with backoff
4. **Dynamic Task Registration**: Runtime task discovery
5. **Pipeline Visualization**: GraphQL/REST API for pipeline inspection
6. **Event Sourcing**: Task execution event logging
7. **Circuit Breaker**: Integration with resilience patterns
8. **Distributed Tracing**: Enhanced OpenTelemetry integration

## Conclusion

The Task Orchestration Framework provides a robust, flexible foundation for building complex business workflows in a maintainable, testable manner. By composing simple tasks into pipelines, developers can:

- Build complex logic from simple components
- Easily test individual tasks and complete workflows
- Adapt pipelines to changing requirements
- Monitor and observe workflow execution
- Handle errors consistently across the application

This framework is production-ready and can be extended to meet evolving business needs.

---

## Related Documents

- [Domain Model](../domain/model/domain-model.md) — OrderTaskContext extends TaskContext for order processing workflows
- [State Machine Framework](state-machine.md) — StateTransitionTask for state validation in pipelines
- [Order Replace](../domain/concepts/order-replace.md) — Cancel/replace workflows using task orchestration
- [Order Grouping](../domain/concepts/order-grouping.md) — Group creation and allocation workflows using task pipelines
- [OMS State Store](../architecture/concepts/state-store.md) — PersistOrderTask implementation patterns for event sourcing
- [Task Orchestration Diagrams](../architecture/illustrations/task-orchestration-diagrams.md) — Visual architecture and sequence diagrams
