---
aliases: [architecture/task-pipeline-and-state-machine]
type: Decision
id: "ADR-004"
title: "Decision: Task Pipelines and State Machines"
description: "Every command runs as an ordered pipeline of small tasks, and every change of order, cancel and execution state is checked by a declared state machine."
tags: [decision, task-orchestration, state-machine]
status: stable
updated: "2026-12-28T22:50:28Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/common/orchestration/TaskOrchestrator.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachineConfig.java"
  - resource: "repo:specs/policies/architecture-policies.md"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/OrderStateMachines.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/CancelStateMachineConfig.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/common/state/ExecutionStatusMachineConfig.java"
---
# Decision: Task Pipelines and State Machines

## Context
Illegal transitions and skipped validation are the costliest OMS defects.

## Decision
- Every command processor declares a pipeline of small tasks (validate, set the state, persist,
  publish), run by the [task orchestrator](../../framework/task-orchestrator.md) in one transaction.
- Every change of state is checked by a declared [state machine](../../framework/state-machine.md)
  (policy P-10). There is one per kind of state, not one for everything:

| State machine | Configuration | Checks |
|---|---|---|
| Market order | `OrderStateMachineConfig` | an order with `leg` MKT, or none |
| Client order | `OrderStateMachineConfig` | an order with `leg` CLI, whose fills arrive through its market orders |
| Cancel state | `CancelStateMachineConfig` | requests to cancel or replace and their answers |
| Execution status | `ExecutionStatusMachineConfig` | bust and correction of a fill |

`OrderStateMachines.forOrder` picks the order machine.

## Consequences

- Rules are tested task by task, and new commands follow the same shape
  ([Order Capture](../../capabilities/order-capture.md) is an example).
- A transition that no machine declares is refused, wherever the command came from.

Context: [C4 Model](../context/c4-model.md).
