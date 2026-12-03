# Proposal — SPEC-0090: Generate compact client order ids in order entry

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The order entry ticket in oms-ui (SPEC-0072) makes its client order id in `newClOrdId()`
(`oms-ui/frontend/src/services/orderTicket.ts`) as `UI-<uuid>`, e.g.
`UI-3f2b8c1e-9a4d-4e7b-b1c2-5d6e7f8a9b0c`: 39 characters. That id is what a trader sees in the
Orders blotter and detail panel, quotes to a colleague, and types into a search. It is hard to read,
compare or say aloud, and it dominates the id columns. The requester's goal: a compact,
human-friendly id that is still unique, because a full UUID is more than this needs.

Uniqueness cannot be relaxed carelessly. oms-core refuses a repeated `(sessionId, clOrdId)`
(`uq_orders_session_cl_ord_id`), and every oms-ui shares one session id by default (`OMS-UI`). The
order entry screen reads such a refusal of its own ticket's clOrdId as "an earlier attempt of this
ticket was applied" and shows the order found under that id. A collision between two different
tickets would therefore show the trader someone else's order as theirs and drop the new one. The
new id has to stay collision-safe across browsers and days at the volumes a desk enters by hand.

If nothing changes, the UI keeps showing 39-character ids that people cannot work with.

## What Changes

- New order entry tickets get a compact clOrdId instead of `UI-<uuid>`: still prefixed `UI-` (so it
  remains recognisable as entered in oms-ui), at most 20 characters, made of upper-case letters
  and digits from an alphabet without look-alike characters (no `I`, `L`, `O`, `U`), with a
  readable date part. Working shape, fixed in the design: `UI-YYMMDD-XXXXXXXX`, e.g.
  `UI-261203-7K4M2Q9D`.
- Nothing else in the ticket's behaviour changes: one clOrdId per ticket, kept on every retry, a
  new one only after a successful submit or **Reset**.
- The knowledge base page `ui/order-entry.md` describes the new format.

No breaking change: the contract only requires `clOrdId` to be a non-empty string, oms-core
stores it in `VARCHAR(255)`, and existing orders keep their ids.

## Scope

### In scope

- The clOrdId generator of the oms-ui order entry ticket and its unit tests.
- The `ui/order-entry.md` description of the clOrdId.

### Out of scope

- Ids made elsewhere: the load harness (`SyntheticStreamingService`, `C-<n>`), test scripts,
  oms-exchange-simulator, and oms-core's own `orderId` / `execId` formats.
- Rewriting the ids of existing orders.
- Any change to the contract, oms-core validation or the uniqueness constraint.
- Letting the trader type their own clOrdId.

## Acceptance Criteria

- **AC-1** — Given a fresh order entry ticket, when its clOrdId is read, then it matches
  `^UI-[0-9A-HJKMNP-TV-Z-]+$` (prefix `UI-`, upper-case letters and digits without `I`, `L`, `O`,
  `U`, plus `-` separators) and is at most 20 characters long.
- **AC-2** — Given a fresh ticket created on a given local date, when its clOrdId is read, then it
  contains that date as `YYMMDD` directly after the `UI-` prefix.
- **AC-3** — Given 100,000 tickets created in one tight loop (so many share the same millisecond),
  when their clOrdIds are compared, then all 100,000 are distinct.
- **AC-4** — Given two generators that would read the same clock value (simulating two browsers
  creating a ticket at the same instant), when each makes 10,000 clOrdIds, then no id appears in
  both sets.
- **AC-5** — Given a browser without `crypto.randomUUID` / `crypto.getRandomValues`, when a ticket
  is created, then it still gets a clOrdId that satisfies AC-1 (the generator does not throw).
- **AC-6** — Given a submitted ticket that fails to reach oms-core, when the trader presses
  **Retry**, then the same compact clOrdId is sent again; and when a submit succeeds or **Reset**
  is pressed, the next ticket gets a different one (the SPEC-0072 AC-4 behaviour is unchanged).
- **AC-7** — Given the order entry screen, when an order is submitted, then the `OrderCreateCmd`
  sent to oms-core carries the compact clOrdId (it satisfies AC-1).

## Impact

| Area | Impact |
|---|---|
| Modules | oms-ui (frontend only) |
| Contracts (OpenAPI / Avro) | none; `clOrdId` stays a free string with `minLength: 1` |
| Data (tables, migrations) | none; `cl_ord_id` is `VARCHAR(255)`, existing rows keep their ids |
| Events / Kafka topics | none; clOrdId values just get shorter |
| Consumers (oms-ui, downstream) | none break; anything that relied on the `UI-` prefix still works |
| Knowledge base | `oms-knowledge-base/ui/order-entry.md` (clOrdId format) |

## Open Questions

- [resolved] Does "the test order id generator" mean the order entry ticket's clOrdId generator? →
  assumption: yes. It is the only generator that makes client order ids for the order entry
  screen (`newClOrdId()` in `orderTicket.ts`); the load harness and test scripts are out of scope.
- [resolved] How unique is unique enough? → assumption: practically collision-free across all
  oms-ui browsers sharing the default session id, at manual-entry volumes (well under 100,000
  tickets per day). The date part resets the collision space every day, and the random part has
  at least 40 bits per day, which puts the chance of any collision among 10,000 tickets in one day
  below 1 in 20,000. The design may trade the exact split between time and randomness, within the
  20-character limit of AC-1.
- [resolved] Keep the `UI-` prefix? → assumption: yes. It shows where an order was entered and
  costs 3 characters.
- [resolved] Should the date be the browser's local date or UTC? → assumption: local date, because
  that is what the trader reads it as. Uniqueness does not depend on it.
