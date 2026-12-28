# Proposal — SPEC-0183: Correct the leg and order lifecycle documentation

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Two open items of the
[technical debt register](../../../oms-knowledge-base/architecture/technical-debt/technical-debt-register.md)
are documentation that disagrees with the code. Developers and agents who read these pages before a
change can build on behaviour the OMS does not have.

**TD-10** says `leg` is not populated. The code does populate it. `SetOrderStateTask` runs in the
create and in the placement pipeline and gives every order without a leg `MKT`; a client order
arrives with `CLI` (SPEC-0022). It does so before it stamps the SLA checkpoints, so the four SLA
timers carry the real leg. The register, the *Known gaps* of
[Order SLA Monitoring](../../../oms-knowledge-base/capabilities/order-sla-monitoring.md), the class
comment of `OrderSlaRecorder` and a comment in `OrderSlaRecorderTest` still say otherwise.

**TD-6** says the
[Order Lifecycle](../../../oms-knowledge-base/domain/concepts/order-lifecycle.md) page disagrees with
the state machine. The page's opening note already decides which is right ("the code wins"), but its
diagram, sections, matrix and test scenarios still show NEW → REJ, NEW → CXL, UNACK → CXL and
UNACK → FILLED, which `OrderStateMachineConfig` refuses. They leave out UNACK → EXP and the closes
of finished orders. Section 9.4 also says a fill before the acknowledgement is processed, while
`ValidateExecutionTask` refuses it.

Nothing checks the page against the code, so it can drift again after a correction.

## What Changes

- The Order Lifecycle page describes the transitions of a market order exactly as the state machine
  allows them, in its diagram, its sections, its workflows and its matrix.
- Pages that list the differences between that page and the code no longer list the ones that are gone.
- The SLA page, the register and the code comments say that `leg` is set, and to what.
- TD-6 and TD-10 move from the register's open table to its resolved section.
- A unit test in oms-core fails when the page's diagram or matrix and the state machine disagree.
- No change in the behaviour of the OMS.

## Scope

### In scope

- `domain/concepts/order-lifecycle.md`: every statement about which transitions exist, including the
  terminal states (2.2), IOC orders (5.4), expiry (5.5), duplicate acknowledgements (9.3), fills without an
  acknowledgement (9.4) and the test scenarios (11.2).
- The passages that quote the removed sections: `domain/model/order-state.md`,
  `capabilities/order-capture.md` and `capabilities/execution-processing.md`.
- `capabilities/order-sla-monitoring.md`, the technical debt register and the knowledge base log.
- Comments only: `OrderSlaRecorder`, `OrderSlaRecorderTest`, and the sentence in
  `OrderStateMachineConfig` that says a configuration per leg is still to come.
- The test that compares the page with the state machine.

### Out of scope

- Any change to the state machine, the pipelines or the metrics. The `UNSET` fallback of the leg tag
  stays, as a guard for an order without a leg.
- Separate SLA limits or dashboard panels per leg.
- The design parts of the lifecycle page that are not about transitions: the FIX mappings, the
  conceptual event names (10.1) and the monitoring ideas (12).
- State diagrams on other pages, such as the generic examples in `framework/state-machine.md` and the
  one in `domain/concepts/order-replace.md`.
- The other open items of the register.

## Acceptance Criteria

- **AC-1** — Given the Order Lifecycle page, when a unit test reads the transitions of its state
  diagram (section 3) and of its matrix (section 6), then each set, without the LIVE → LIVE partial
  fill, equals the transitions `OrderStateMachineConfig.product()` allows.
- **AC-2** — Given a diagram or matrix with a transition the state machine refuses, or without one it
  allows, when the comparison of AC-1 runs on it, then it reports that transition by name.
- **AC-3** — Given the Order Lifecycle page, when it is searched for NEW → REJ, NEW → CXL,
  UNACK → CXL, UNACK → FILLED, NEW → LIVE or NEW → FILLED, then a match for a market order appears
  only in a statement that the transition does not exist, and sections 5.4, 9.3, 9.4 and 11.2
  describe what the code does.
- **AC-4** — Given an order created without a leg, when the create pipeline's state task runs, then the
  order has leg `MKT` and `oms.order.time_to_ack` is recorded with the tag `leg=MKT`; given one created
  with leg `CLI`, then the tag is `leg=CLI`.
- **AC-5** — Given the knowledge base and oms-core's sources, when they are searched, then no current
  page or comment says that `leg` is not populated, and the register lists TD-6 and TD-10 as resolved
  and not as open.
- **AC-6** — Given the finished change, when the diff of `oms-core/src/main` is read, then it changes
  comments only, and the verify commands of `oms-core` and `oms-knowledge-base` pass, links included.

## Impact

| Area | Impact |
|---|---|
| Modules | `oms-core` (comments and tests), `oms-knowledge-base` |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | `domain/concepts/order-lifecycle.md`, `domain/model/order-state.md`, `capabilities/order-sla-monitoring.md`, `capabilities/order-capture.md`, `capabilities/execution-processing.md`, `architecture/technical-debt/technical-debt-register.md`, `log.md` |

## Open Questions

- [resolved] Which side of TD-6 is right, the page or the state machine? → The code. The page's own
  note says so, and the goal asks for the page to match the code.
- [resolved] Is a test wanted for a documentation ticket? → assumption: yes, a small one. It is what
  keeps the page from drifting again, and it adds no runtime code.
- [resolved] Should the page also describe the client order's machine? → assumption: no. It says that
  it covers market orders and links to the client section of `order-state.md`; one topic has one page.
