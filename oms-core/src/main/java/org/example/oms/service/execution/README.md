# Execution Task Pipeline

This document describes the execution task pipeline implementation, which processes execution reports (fills) for orders according to the OMS Task Orchestration Framework specification.

## Overview

The execution pipeline handles incoming execution reports from market venues, updates order state, calculates quantities, and publishes events for downstream systems.

## Architecture

The pipeline follows the **Task Orchestration Framework** pattern with these components:

- **ExecutionCommandProcessor**: Orchestrates the pipeline execution
- **OrderTaskContext**: Carries order and execution state through the pipeline
- **Execution Tasks**: Individual units of work (validation, calculation, persistence, etc.)
- **TaskOrchestrator**: Framework component that executes the pipeline

## Pipeline Flow

The sequence is declared once, in `ExecutionCommandProcessor#pipeline()`
(`TaskPipeline.of("ExecutionProcessingPipeline", …)`), and runs in exactly that order. Tasks carry
no order value. `CommandPipelineSequenceTest` pins it.

```mermaid
graph LR
    A[Execution Report] --> A1[DeduplicateCommandTask]
    A1 --> A2[CheckExpectedVersionTask]
    A2 --> B[ValidateExecutionTask]
    B --> C[CalculateOrderQuantitiesTask]
    C --> D[DetermineOrderStateTask]
    D --> E[PersistExecutionTask]
    E --> F[UpdateOrderTask]
    F --> G[PublishExecutionEventTask]
    G --> G1[ProjectTask]
    G1 --> G2[RippleToParentTask]
    G2 --> H[ProcessorResult]
```

The numbered sections below describe the core fill tasks. `DeduplicateCommandTask`,
`CheckExpectedVersionTask`, `ProjectTask` and `RippleToParentTask` are shared with other pipelines.

## Tasks

### 1. ValidateExecutionTask

**Purpose**: Validates execution fields and business rules before processing.

**Validations**:
- Execution and order must be present in context
- Required fields: orderId, execId, lastQty, lastPx
- lastQty and lastPx must be positive
- Order must be in LIVE state

**Failure Behavior**: Stops pipeline execution

---

### 2. CalculateOrderQuantitiesTask

**Purpose**: Calculates updated order quantities based on the execution.

**Calculations**:
```
cumQty = previous_cumQty + execution.lastQty
leavesQty = orderQty - cumQty
avgPx = (previous_cumQty × previous_avgPx + lastQty × lastPx) / cumQty
```

**Context Updates**:
- `calculatedCumQty`: New cumulative quantity
- `calculatedLeavesQty`: New leaves quantity
- `calculatedAvgPx`: New average price

**Failure Behavior**: Stops pipeline if cumQty exceeds orderQty

---

### 3. DetermineOrderStateTask

**Purpose**: Determines the new order state based on fill status.

**State Transitions**:
- `LIVE → LIVE`: Partial fill (leavesQty > 0)
- `LIVE → FILLED`: Full fill (leavesQty = 0)

**Context Updates**:
- `newOrderState`: Determined state (State enum)

---

### 4. PersistExecutionTask

**Purpose**: Persists the execution report to the database.

**Implementation**:
- Saves execution entity using `ExecutionRepository`
- Updates context with persisted execution (includes generated ID)

**Conditional**: Only runs if execution is present in context

**Failure Behavior**: Stops pipeline if persistence fails

---

### 5. UpdateOrderTask

**Purpose**: Updates the order entity with calculated quantities and state.

**Updates**:
- `cumQty`: From context `calculatedCumQty`
- `leavesQty`: From context `calculatedLeavesQty`
- `avgPx`: From context `calculatedAvgPx`
- `state`: From context `newOrderState`

**Implementation**:
- Applies calculated values to order entity
- Persists updated order using `OrderRepository`
- Updates context with persisted order

**Conditional**: Only runs if order is present in context

**Failure Behavior**: Stops pipeline if persistence fails

---

### 6. PublishExecutionEventTask

**Purpose**: Publishes execution event for downstream consumers.

**Event Consumers**:
- Risk management systems
- Position tracking systems
- Client notification services
- Audit and compliance systems

**Conditional**: Only runs if both order and execution are present

**Failure Behavior**: Returns warning but doesn't stop pipeline (non-critical)

---

## Bust, Whack and Correction (SPEC-0030)

`ExecutionLifecycleCommandProcessor` takes an execution off its order again: `ExecutionBustCmd` (the
venue broke the trade), `ExecutionWhackCmd` (an operator cancelled it) and `ExecutionCorrectCmd` (a
correcting execution replaces it). It locks the tree's root, then runs the tasks `ExecutionLifecycleCommandProcessor#pipeline()` declares, in this order:

| # | Task | Does |
|---|---|---|
| 1 | `DeduplicateCommandTask` | Refuses a command id the order already applied |
| 2 | `CheckExpectedVersionTask` | The optional expected version |
| 3 | `ValidateExecutionLifecycleTask` | The execution exists and is APPLIED; a correction's values, its `execId`, and no overfill of the order or its client |
| 4 | `ApplyExecutionLifecycleTask` | `cumQty`, `leavesQty` (nothing open on a finished order), `avgPx` from the applied executions, FILLED ↔ LIVE; saves the order |
| 5 | `RecordExecutionLifecycleTask` | `OrderEventAppender.recordExecutionLifecycle`: the `EXEC_*` event, the status, the correcting execution, the record on `oms_executions` |
| 6 | `ProjectTask` | The projection row and the `OrderExecution` (ExecType H or G, `execRefId`) |
| 7 | `RippleToParentTask` | The client order: `CHILD_EXEC_BUST` / `CHILD_EXEC_CORRECT` |

A refusal is a result, rolled back, with its reason. See
`oms-knowledge-base/capabilities/execution-processing.md`.

## Usage Example

```java
@Autowired
private ExecutionCommandProcessor executionProcessor;

public void handleExecutionReport(Execution execution, ExecutionCreateCmd command) {
    // Process the execution
    ProcessorResult result = executionProcessor.process(execution, command);
    
    if (result.isSuccess()) {
        log.info("Execution processed successfully");
        Order updatedOrder = result.getOrder();
        // ... handle success
    } else {
        log.error("Execution processing failed");
        // ... handle failure
    }
}
```

## Testing

### Unit Testing Individual Tasks

```java
// See CalculateOrderQuantitiesTaskTest. The task reads the notional of the fills already applied
// from ExecutionRepository to compute avgPx (SPEC-0041).
@Test
void secondFillAveragesThePrice() throws Exception {
    ExecutionRepository executions = mock(ExecutionRepository.class);
    when(executions.sumNotionalByOrderId("ORD-1")).thenReturn(new BigDecimal("400")); // 40 @ 10

    Order order = Order.builder()
        .orderId("ORD-1")
        .orderQty(new BigDecimal("100"))
        .cumQty(new BigDecimal("40"))
        .build();
    OrderTaskContext context = new OrderTaskContext(order);
    context.setExecution(Execution.builder()
        .lastQty(new BigDecimal("60"))
        .lastPx(new BigDecimal("11"))
        .build());

    TaskResult result = new CalculateOrderQuantitiesTask(executions).execute(context);

    assertTrue(result.isSuccess());
    assertEquals(new BigDecimal("100.00000000"), context.getCalculatedCumQty());
    assertEquals(new BigDecimal("10.60000000"), context.getCalculatedAvgPx());
}
```

### Integration Testing Pipeline

```java
@SpringBootTest
@Transactional
public class ExecutionPipelineIntegrationTest {
    
    @Autowired
    private ExecutionCommandProcessor processor;
    
    @Autowired
    private OrderRepository orderRepository;
    
    @Test
    public void testCompleteExecutionPipeline() {
        // Given: Order in LIVE state
        Order order = createLiveOrder();
        orderRepository.save(order);
        
        Execution execution = createExecution(order.getOrderId());
        
        // When
        ProcessorResult result = processor.process(execution, fillCommand);
        
        // Then
        assertTrue(result.isSuccess());
        assertEquals(State.FILLED, result.getOrder().getState());
    }
}
```

## Error Handling

### Pipeline-Level Errors

The pipeline is configured with `stopOnFailure(true)`, meaning:
- First failed task stops the entire pipeline
- Subsequent tasks are not executed
- Transaction is rolled back (due to `@Transactional`)

### Task-Level Errors

Tasks can return different result types:
- `TaskResult.success()`: Task completed successfully
- `TaskResult.failed()`: Task failed (soft error, returned as result)
- `TaskResult.warning()`: Task succeeded with warnings
- `TaskExecutionException`: Critical error (stops pipeline immediately)

## Observability

### Metrics

The processor is annotated with `@Observed(name = "oms.execution-processor.process")` for Micrometer integration:

```
oms.execution-processor.process
  - Execution duration
  - Success/failure counts
```

### Logging

Structured logging at key points:
- Pipeline start (INFO): orderId, execId, quantities
- Each task execution (DEBUG/INFO)
- Pipeline completion (INFO): duration, task counts
- Errors (ERROR): with full context

### Log Example

```
INFO  - Processing execution report: orderId=OMS-123, execId=EXEC-456, lastQty=100, lastPx=50.25
DEBUG - Validating execution in context: ctx-789
INFO  - Quantity calculations completed - orderId=OMS-123, newCumQty=100, newLeavesQty=900
INFO  - Order state determined - orderId=OMS-123, currentState=LIVE, newState=LIVE, leavesQty=900
INFO  - Execution persisted successfully - execId=EXEC-456
INFO  - Order updated successfully - orderId=OMS-123, cumQty: 0 -> 100
INFO  - Execution event published - orderId=OMS-123, execId=EXEC-456
INFO  - Pipeline execution completed - Success: true, Duration: 45ms
```

## Best Practices

1. **Transactional Boundaries**: The `@Transactional` annotation on `process()` ensures all database operations are atomic

2. **Context Passing**: Use context attributes to pass calculated values between tasks rather than modifying shared objects

3. **Conditional Tasks**: Use `ConditionalTask` for optional logic (persistence, event publishing)

4. **Task Ordering**: The sequence is the list in `ExecutionCommandProcessor#pipeline()` and nothing else; tasks carry no order value. To insert a task, add it at its place in that list and in the pinned sequence in `CommandPipelineSequenceTest`

5. **Error Messages**: Provide clear, actionable error messages for debugging

6. **Immutability**: Calculate new values rather than modifying existing ones in-place

## Future Enhancements

1. **Allocation Support**: Add tasks for order allocation (grouped orders, client order updates)

2. **Event Sourcing**: Enhance event publishing with full event store integration

3. **Retry Logic**: Add configurable retry for transient failures

4. **Parallel Execution**: Support for parallel task execution where tasks are independent

5. **Compensation**: Add compensating transactions for rollback scenarios

## References

- [Task Orchestration Framework Specification](../../../oms-knowledge-base/framework/task-orchestrator.md)
- [Order Quantity Calculations Specification](../../../oms-knowledge-base/domain/concepts/order-quantity-calculations.md)
- [State Machine Framework Specification](../../../oms-knowledge-base/framework/state-machine.md)
