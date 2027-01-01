# Proposal — SPEC-0200: Add a control API to the exchange simulator

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A scenario of the suite in mission-control cannot choose what the venue does. The
[exchange simulator](../../../oms-knowledge-base/architecture/context/exchange-simulator.md) decides from the order's price, its
type and the settings it was started with. So a scenario can only provoke the few answers that a price leads to:

- **Reject:** only for a price or symbol the venue refuses, with the venue's own reason.
- **Partial fill:** not possible on purpose. An order that can trade always fills completely, after at most a few
  seconds and in a random number of executions. A scenario that wants to cancel a half-filled order would have to win
  a race.
- **Late answer:** not possible. The venue answers within milliseconds, so no scenario can look at an order that waits
  for its acknowledgement.
- **Cancel by the venue:** only for an immediate-or-cancel order that cannot trade, never after a fill.

These are the cases in which an OMS loses quantity or stays in a wrong state. Today only tests inside oms-core cover
them, without Kafka and without a venue. The [Software Factory](../../../oms-knowledge-base/delivery/software-factory.md) lists this
API as a missing part of its first stage, and some of the later fault injection builds on it.

## What Changes

- The exchange simulator has a REST API through which a caller leaves an **instruction** for one order, before the order
  is created. The order is named by its `sessionId` and `clOrdId`. An instruction says one of:
  - **reject** the order, with a given reason;
  - **fill only a given quantity**, 0 included, in one execution, and leave the rest open;
  - the same, and then **cancel the rest** without a request.

  Each can be combined with a **delay** before the venue answers the new order. A delay alone is also possible.
- An instruction is used once. Every other order is handled as today.
- The API is off by default and answers 404 then. `docker-compose.yml` turns it on for the local stack.
- A scenario can pass such an instruction when it creates an order, and the suite has four new scenarios.

## Scope

### In scope

- The OpenAPI contract, the API in the simulator, a metric and log lines for used instructions.
- The helper in the scenario suite, four scenarios, and a check before the suite starts that the API is on.
- The knowledge base.

### Out of scope

- Instructions for an order the venue already knows, such as "fill 100 more now".
- Changing how the venue answers a cancel or replace request, or delaying that answer or single fills.
- Busts and corrections by the venue, wrong or duplicate messages, lost messages, broker outages and database locks.
  They belong to the fault injection ticket.
- Changing the simulator's settings, such as the fill model, while it runs.
- A screen in Mission Control or oms-ui. Keeping instructions over a restart of the simulator.

## Acceptance Criteria

- **AC-1** — Given an instruction to reject an order with the reason "no capacity", when that order is created in the OMS
  on the running stack, then it ends in REJ with this `rejectReason` and `cumQty` 0.
- **AC-2** — Given an instruction to fill 100, when a MARKET order of 300 is created on the running stack, then it is LIVE
  with `cumQty` 100 and `leavesQty` 200 after exactly one execution, and a cancel request ends it in CXL with `cumQty`
  100.
- **AC-3** — Given an instruction to fill 100 and then cancel the rest, when a MARKET order of 300 is created on the
  running stack, then it ends in CXL with `cumQty` 100 and `leavesQty` 0, without a cancel request.
- **AC-4** — Given an instruction with a delay, when its order arrives, then the venue sends no answer to it before the
  delay has passed, and answers another order that arrives meanwhile without waiting; and when the OMS finishes the
  delayed order first, for example because it expires, then the venue never answers it.
- **AC-5** — Given an instruction, when another order arrives, including one with the same `clOrdId` in another session, or
  when the instructed order's message arrives a second time, then the instruction has no effect on that other order, and
  the second message causes no further command.
- **AC-6** — Given an instruction that the venue could not follow (no order named, no action at all, reject together with a
  fill, a negative quantity, a delay above the limit in the contract), when it is sent, then the API answers 400 with
  Problem+JSON; and given an order that the venue has already received, then it answers 409 with Problem+JSON and the
  order is unaffected.
- **AC-7** — Given a simulator started without the setting for the API, when an instruction is sent, then it answers 404; and
  given the scenario suite against such a simulator, when it starts, then it exits non-zero, names exchange-simulator and the
  setting, and sends no command.
- **AC-8** — Given an instruction that was used, when `/actuator/metrics` of the simulator is read, then a counter of used
  instructions has risen by 1, and the log line about it carries the `orderId`.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-exchange-simulator, mission-control, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | A new OpenAPI file for the simulator. Avro: none |
| Data (tables, migrations) | none. Instructions are kept in memory. Each suite run leaves four more finished orders in the local database |
| Events / Kafka topics | none. The venue sends the same commands as today |
| Consumers (oms-ui, downstream) | mission-control's scenario suite is the only one |
| Knowledge base | `architecture/context/exchange-simulator.md`, `capabilities/exchange-simulation.md` with a new requirement page, `delivery/testing.md`, `delivery/software-factory.md`, the setting in `infrastructure/local-docker-stack.md` if it lists such settings, `log.md` |

## Open Questions

- [resolved] How does a scenario name an order that does not exist yet? → assumption: by `sessionId` and `clOrdId`, which the
  client chooses, which are unique together, and which the venue sees in the order message. The `orderId` is known only after the
  create, and the venue has usually answered by then. A market order placed from a client order has the client's
  `clOrdId` with `-1`, `-2` and so on, so it can be named too.
- [resolved] Who may use the API? → assumption: anyone who reaches port 8094, but only where it is turned on. The simulator
  has no login today and never runs next to a real market. With the API off, nothing changes.
- [resolved] Does an instruction override the venue's own rules? → assumption: no. An order with an unknown symbol or a price
  outside the collar is rejected as today, and a limit order that cannot trade does not fill because of an instruction.
  The instructed quantity fills at the reference price, and a quantity above the order's fills the order completely. An
  immediate-or-cancel order never keeps a rest open: the venue cancels it.
- [resolved] What about a cancel request during the delay? → no case for the market order itself: oms-core refuses such a request until the
  venue has acknowledged the order. A cancel of its client order does reach the venue; the design says in which
  order it answers then.
- [resolved] What if a scenario never creates the order? → assumption: the instruction stays in memory, limited in number, and
  the oldest is dropped first. A restart drops all.
- [resolved] What about SPEC-0199, which is being implemented in the same checkout and changes the simulator's
  `build.gradle`? → assumption: the implementation of this ticket starts only after SPEC-0199 is committed, so that
  each commit has only its own changes. Proposal, design and plan do not need to wait.
