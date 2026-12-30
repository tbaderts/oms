---
aliases: [oms-framework/state-machine-framework_spec]
type: Specification
title: "State Machines"
description: "The state machine classes of oms-core and the machines built with them: market order, client order, cancel state and execution status, who asks them, and what happens when a transition is not allowed."
tags: [state-machine, order-state, cancel-state, execution-status, transitions]
status: stable
updated: "2026-12-28T23:28:12Z"
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/StateMachine.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/StateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachines.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/CancelStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/ExecutionStatusMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/LifecycleAction.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/lifecycle/tasks/ValidateLifecycleActionTask.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/state/OrderStateMachineConfigTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/state/CancelStateMachineConfigTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/common/state/ExecutionStatusMachineConfigTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/architecture/StateTransitionArchitectureTest.java"
relations:
  decidedBy: [ADR-004]
---
# State Machines

Every change of an order's or an execution's state is checked against a declared state machine; the cancel state
has [one exception](#cancel-state-machine). Four machines exist: two for the
order state, one for the cancel state and one for the execution status. They only say which transitions are
allowed. The task pipelines decide which one a command asks for.

## The framework

The classes are in `org.omslab.common.state` and work on any enum.

| Class | Role |
|---|---|
| `StateMachineConfig` | Immutable set of initial states, transitions and terminal states, made with a builder |
| `StateMachine` | Answers questions about a configuration; production code asks `isValidTransition(from, to)` |
| `StateTransitionException` | Reports a transition that is not allowed |

A configuration is a few lines, here from `ExecutionStatusMachineConfig.java`:

```java
return StateMachineConfig.builder(ExecutionStatus.class)
        .addInitialState(ExecutionStatus.APPLIED)
        .addTransitions(ExecutionStatus.APPLIED, ExecutionStatus.BUSTED, ExecutionStatus.CORRECTED)
        .addTransition(ExecutionStatus.CORRECTED, ExecutionStatus.BUSTED)
        .addTerminalState(ExecutionStatus.BUSTED)
        .build();
```

A machine holds no order and no current state. The state is a column of the order.

## Market order machine

`OrderStateMachineConfig.product()` governs market orders and every order without a leg. Its diagram and its
full transition matrix are on
[Order Lifecycle](../domain/concepts/order-lifecycle.md). `OrderLifecyclePageTest` compares that page with the
code.

`OrderStateMachines.forOrder(order)` picks the machine: leg `CLI` gets the client machine, everything else this
one.

## Client order machine

`OrderStateMachineConfig.client()` governs client orders, which are never sent to a venue. They have no
UNACK and no REJ.

```mermaid
stateDiagram-v2
  [*] --> NEW
  NEW --> LIVE
  LIVE --> FILLED
  LIVE --> CXL
  LIVE --> EXP
  LIVE --> CLOSED
  FILLED --> LIVE
  FILLED --> CLOSED
  CXL --> CLOSED
  EXP --> CLOSED
  CLOSED --> [*]
```

How the market orders move their client order is on [Order Tree Handling](../domain/concepts/order-tree.md).

## Cancel state machine

`CancelStateMachineConfig` governs `cancelState`, which tracks a cancel or replace request beside the order
state. `NONE` stands for an empty cancel state.

| From | To |
|---|---|
| NONE | PCXL, CXL, PMOD |
| PCXL (cancel pending) | CXL, REJ |
| PMOD (replace pending) | PCXL, REJ, NONE |
| REJ (request refused) | PCXL, PMOD |
| CXL | PCXL |

A cancel by the venue sets CXL from any cancel state, and the immediate cancel of a client order from any but
PCXL and PMOD. Only the order machine is asked for them, so a venue can cancel an order without a request or
while a replace is pending.

## Execution status machine

`ExecutionStatusMachineConfig` governs the status of an execution.

| From | To |
|---|---|
| APPLIED | BUSTED, CORRECTED |
| CORRECTED | BUSTED |
| BUSTED | none, terminal |

No command takes CORRECTED to BUSTED today: `ValidateExecutionLifecycleTask` accepts only an execution that is
APPLIED. To take off a corrected fill, bust the correcting execution.

## Lifecycle actions

`LifecycleAction` is the rule table of the lifecycle commands. Each action names the target state, the cancel
state, the event to append and whether the open quantity is closed. Validation can change the action to fit the
order:

| Asked | Becomes | When |
|---|---|---|
| `CANCEL_REQUEST` | `CANCEL_CLIENT` | A client order without open market orders: it is cancelled at once |
| `REPLACE_REQUEST` | `REPLACE_CLIENT` | A client order whose change needs no venue: it applies at once |
| `CANCEL_REJECT` | `REPLACE_REJECT` | The order has a replace pending |

## Who asks the machines

A transition that is not allowed ends in a refusal or in a fault, depending on who asked.

| Caller | When it is not allowed |
|---|---|
| `SetOrderStateTask`, `ValidateLifecycleActionTask` | The command is refused |
| `DetermineOrderStateTask`, `ApplyExecutionLifecycleTask`, `FanOutToChildrenTask` | Fault: the task throws and the command fails |
| `RippleToParentTask` | It asks to decide how the client order follows |
| `PendingRequestResolver` | It asks to decide how the client order follows; a cancel state that is not allowed is a fault |
| `OrderEventAppender` | Fault: it throws `StateTransitionException` rather than record the change |

The validation tasks catch what a sender can cause. The later checks are safeguards. See
[Error Handling](exception-handling.md) for refusals and faults.

## Stricter than the machine

Some rules depend on more than the two states, so they are not in the machines.

- An acknowledgement is accepted only from UNACK. The machine allows FILLED to LIVE, but only a bust or
  correction that reopens quantity uses it.
- A partial fill leaves the order LIVE. It is not a transition, and the machine is not asked.
- One request at a time: a cancel or replace is refused while another is pending. The one exception is a cancel
  of a market order whose replace is pending.

## Changing a machine

1. Change the configuration and its test in `oms-core/src/test/java/org/omslab/common/state`.
2. For the market order machine, change [Order Lifecycle](../domain/concepts/order-lifecycle.md) as well, or
   `OrderLifecyclePageTest` fails.
3. A new state is an enum value in `oms-contracts` first.

Only the task pipelines may set a state (policy P-10). `StateTransitionArchitectureTest` checks it.

## Related

- [Order State](../domain/model/order-state.md), [Execution](../domain/model/execution.md)
- [Task Orchestrator and Pipelines](task-orchestrator.md), [Validation](validation-engine.md)
