# Proposal — SPEC-0197: Add a cross-service scenario suite to mission-control

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

No test drives the order flow through all services except one browser test, which covers a single filled order. Each
service has good tests of its own, but a cancel, a replace or a venue reject between oms-core, Kafka and the exchange
simulator is only checked by hand. A change that is right in each service and wrong between them is found late.

The [Software Factory](../../../oms-knowledge-base/delivery/software-factory.md) plan names this suite as the first part
of its "full-stack evidence", on which the later stages rest. None of it is built. Mission Control is the right place: it
already signs in, sends commands and follows orders on Kafka, and it lives in this repository with the OMS's rules.

## What Changes

- `npm run test:stack` in `mission-control` runs scenarios against the running stack and fails when one fails.
- A scenario sends commands and states what must follow: order states, quantities, events and executions.
- The first scenarios cover fill, venue reject, cancel, replace, immediate-or-cancel, a repeated client order id and a
  bust. The simulator needs no change for them.
- A failure names the scenario, what was expected and what was seen, with the order's id and history.
- The Software Factory page records two changed decisions:
  - automated API testing is built in Mission Control, while the API Explorer stays in the developer cockpit as the
    manual console;
  - stage 1 starts although SPEC-0144, SPEC-0158 and SPEC-0159 are still open.

## Scope

### In scope

- The suite, its first scenarios, the helpers to write more, and a machine-readable report.
- A guide for adding a scenario, and the rule for when to write one.

### Out of scope

- Fault injection, the simulator control API, the `stack` verify module, and running the suite in CI. Each is a later
  ticket.
- What oms-core's integration tests already prove: retries, dead letters, lock timeouts and redrive.
- Market orders placed from a client order. Placing needs the role `oms-trader`, which no development client holds, so
  it needs a change to the identity provider's setup first.
- The stream to the blotter and the browser UI.
- Scenarios in Mission Control's UI.
- Moving code out of the developer cockpit.

## Acceptance Criteria

- **AC-1** — Given a healthy stack, when `npm run test:stack` runs twice in a row, then every scenario passes both times
  and the command exits 0.
- **AC-2** — Given a scenario whose expectation is not met by its deadline, when the suite runs, then it exits non-zero
  and prints the scenario, the expected and the seen values, the order id and the order's states so far.
- **AC-3** — Given a required service that does not answer, when the suite starts, then it exits non-zero within 15 s,
  names the service, and sends no command.
- **AC-4** — Given a load run active in Mission Control, when the suite starts, then it exits non-zero, names the run,
  and sends no command.
- **AC-5** — Given the simulator as venue, when the scenarios run, then each ends as stated:
  - a market order is FILLED, and its executions add up to its quantity;
  - a limit order priced outside the venue's collar is REJ with the venue's reason;
  - a resting limit order that is cancelled is CXL with nothing open;
  - a resting limit order that is replaced is LIVE with the new quantity and price;
  - an immediate-or-cancel limit order that cannot trade is CXL without executions;
  - a bust of a fill lowers the executed quantity and reopens the filled order.
- **AC-6** — Given an order that was accepted, when a second one is sent with the same session and client order id, then
  it is refused with HTTP 400, and only the first order appears on Kafka.
- **AC-7** — Given a scenario that has reached its end state, when it is checked, then the versions seen on Kafka have no
  gap, and the query API shows the version, state and quantities of the last message.
- **AC-8** — Given no Docker and no running stack, when `npm test` runs, then it passes and starts no scenario.

## Impact

| Area | Impact |
|---|---|
| Modules | mission-control, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none; each run leaves its test orders in the development database |
| Events / Kafka topics | none; the suite reads `oms_orders` and `oms_order_executions` |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | `delivery/software-factory.md`, `delivery/testing.md`, `tools/mission-control.md`, `tools/developer-cockpit.md` |

## Open Questions

- [resolved] Which ticket comes first? → SPEC-0196. This one uses its Kafka reader and OMS client.
- [resolved] Is a scenario a data file or code? → assumption: code, run by Vitest, which Mission Control already uses.
  It brings filters, reports and exit codes, so no scenario engine has to be written. The design confirms it.
- [resolved] The factory plan starts stage 1 only when the tickets open on 2026-12-19 are closed. May it start now? →
  assumption: yes. SPEC-0144 and SPEC-0158 wait for other machines and SPEC-0159 is a pilot; none of them changes this
  suite. Approving this proposal approves the exception.
- [deferred] Does the full stack fit in this laptop's memory with the suite? → safe to defer: scenarios send one order at
  a time. The design names the services the suite needs, so that the observability stack can stay off.
