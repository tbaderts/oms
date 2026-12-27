# Proposal — SPEC-0151: Give simulator accepts a stable command id

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A replayed order record makes the exchange simulator send a second accept that oms-core cannot
recognise as a repeat. The independent review of SPEC-0135 found it (2026-12-17).

- The simulator derives the `commandId` of its reject, cancel, cancel reject and replace from the
  order event it answers: `<orderId>-<kind>-<eventId>` (`ExchangeEngine.commandId`). A replay of
  the same `oms_orders` record yields the same id, and oms-core acknowledges the second one as a
  duplicate.
- **The accept has no such id.** `ExchangeEngine` calls `sink.accept(cause, orderId)` without one,
  and `CommandHeaders` then assigns a random UUID.
- **Since SPEC-0135 that matters.** A second accept under a new id is refused by the order's
  state, kept as a refused venue fact on the dead-letter topic, and raises `oms-dead-letters`. A
  consumer rebalance or a restart of the simulator is enough to replay a record.
- **The fill is in the same position for its `commandId`.** Its `execId` is stable, so oms-core
  recognises a resent fill by `(orderId, execId)`. But its `commandId` is a new UUID on every
  send, so the command log shows two different commands for one fact.

If nothing is done, every replay on the simulator's side raises a dead-letter alert that an
operator has to look at and dismiss.

## What Changes

- **The simulator's `OrderAcceptCmd` carries a `commandId` derived from the order event it
  answers**, in the same form as its other answers.
- **The simulator's fill carries a `commandId` derived from its `execId`.**
- A replayed `oms_orders` record therefore yields an accept with the same `commandId` as the
  first, which oms-core acknowledges as a repeat: no dead letter and no alert.
- An answer to an order message without an event id still gets a random id, as today.

## Scope

### In scope

- The `commandId` of the simulator's accept and fill.
- The knowledge-base page on the exchange simulator.

### Out of scope

- **oms-core.** It already refuses a repeated `commandId` as a duplicate and acknowledges it.
- **Whether the simulator should answer a replayed record at all.** It stays stateless about what
  it has already answered; stable ids make the repeat harmless.
- **The `execId` of a fill.** It is already stable.
- **Other producers of commands.**

## Acceptance Criteria

- **AC-1** — Given an order message with event id 1 for a new market order, when the simulator
  handles the same message twice, then both `OrderAcceptCmd` records carry the same `commandId`,
  and it is derived from the order id and the event id.
- **AC-2** — Given two order messages of one order with different event ids, or of two different
  orders, when the simulator accepts them, then their `commandId`s differ.
- **AC-3** — Given a fill the simulator sends twice with the same `execId`, when both records are
  read, then they carry the same `commandId`. Two fills of one order with different `execId`s
  carry different ones.
- **AC-4** — Given an order id of 36 characters and the largest event id, when an accept or a fill
  id is built, then it is at most 64 characters, the limit of `commandId` in the command API.
- **AC-5** — Given an order message without an event id, when the simulator accepts it, then the
  accept still carries a `commandId`, as today.
- **AC-6** — Given a simulator that is restarted, when it handles a message it handled before the
  restart, then the accept carries the same `commandId` as before.
- **AC-7** — Given an order in oms-core that was accepted, when a second `OrderAcceptCmd` with the
  same `commandId` arrives over Kafka, then it is acknowledged as a repeat, the order has one
  accept event, and nothing is on the dead-letter topic. This is today's behaviour of oms-core; the
  design names the existing test that proves it, or adds one.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-exchange-simulator, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None. `CommandHeader.commandId` exists |
| Data (tables, migrations) | None |
| Events / Kafka topics | The `commandId` of the simulator's accepts and fills on the commands topic changes from a random UUID to a derived value |
| Consumers (oms-ui, downstream) | oms-core's command log and event log show the derived ids. Nothing reads their form |
| Knowledge base | `architecture/context/exchange-simulator.md`, `capabilities/exchange-simulation.md` if it names the ids, `log.md` |

## Open Questions

- [resolved] What is the form of the accept's id? → `<orderId>-ACK-<eventId>`, following the
  existing `<orderId>-<kind>-<eventId>`.
- [resolved] What is the form of the fill's id? → assumption: derived from the `execId`, which is
  already unique per order and stable. The design checks the length against the limit of 64.
- [resolved] Does AC-7 need a change in oms-core? → assumption: no. If no existing test proves it
  for an accept, the test is added in oms-core and the module joins the ticket.
