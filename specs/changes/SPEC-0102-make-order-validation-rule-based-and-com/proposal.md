# Proposal — SPEC-0102: Make order validation rule-based and complete

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

New orders are validated by `ValidateOrderTask`, one hand-written chain of `if` blocks (required
fields, positive `orderQty`, price for LIMIT, stop price for STOP / STOP_LIMIT, the GTC and GTD
rules of SPEC-0089/0093, no market order under a client order). Three gaps were found in the
2026-12-04 review (finding C-2) and are already in the technical-debt register as **TD-4**
(`architecture/technical-debt/technical-debt-register.md`):

- **Incomplete rules.** A LIMIT order with `price: 0` or `price: -5`, a STOP order with
  `stopPx: -1`, and a STOP_LIMIT order with no `price` are all accepted today: the task only checks
  that the field is present. The contract's `@Digits` annotation bounds the digits, not the sign.
- **No reference data.** Any `symbol` and any `account` string is accepted. An order for an
  instrument nobody trades, or for an account that does not exist, goes LIVE and can be placed at a
  venue. oms-core has no instrument or account data at all; only oms-price-service keeps an
  instrument list (`InstrumentCatalog`).
- **Untested rules.** Of the rules, only sessionId, GTC and GTD have tests
  (`ValidateOrderTaskTest`); FR-002 is marked *partial* for that reason. A rule can be deleted or
  inverted without a test failing.

Who is affected: traders and ops, who can get a nonsensical order into the book; downstream venues,
which receive it; and the next tickets, SPEC-0103 (pre-trade limits per account), which needs a
place for rules and an account to hang limits on. Doing nothing leaves invalid prices and unknown
instruments/accounts reaching venues and keeps every new rule an untested `if`.

Related pages: `framework/validation-engine.md` (the designed, unbuilt rule engine),
`capabilities/functional-requirements/FR-002-validate-new-orders.md`.

## What Changes

- Order validation becomes a declared **list of named rules** (rule id, the orders it applies to,
  the check, the refusal message). `ValidateOrderTask` evaluates the list in its declared order and
  refuses on the first failing rule, as today. Every existing rule keeps its current message, so
  existing behaviour and tests are unchanged.
- **New rules** on order creation (HTTP and Kafka paths alike):
  - `price`, when present, must be greater than zero;
  - `stopPx`, when present, must be greater than zero;
  - a STOP_LIMIT order must have a `price`;
  - `symbol` must name a known, active instrument in oms-core's reference data;
  - `account` must name a known, active account in oms-core's reference data.
- An `OrderPlaceCmd` that carries its own `price` must have it greater than zero (the same gap on
  the placement path; replace already checks it).
- **New reference data in oms-core**: an instrument list and an account list, persisted in Postgres
  via a new Liquibase changelog and seeded with every symbol and account the repository's own
  clients use (oms-ui, exchange simulator, smoke and load scripts, tests).
- **BREAKING (behaviour, not contract)**: orders for a symbol or account that is not in the
  reference data are now refused with 400 / `FAILED`. Affected: any client that sends ad-hoc symbols
  or accounts — oms-ui order entry, oms-exchange-simulator-driven flows, the smoke and load scripts
  under `oms-core/scripts` and `tools/`, and integration tests. The seed covers the values they use
  today.
- One unit test per rule, and a guard test that fails when a declared rule has no test case.
- Knowledge base: FR-002 becomes *built*; `validation-engine.md` status note and TD-4 are updated.

## Scope

### In scope

- Rule-based `ValidateOrderTask` for `OrderCreateCmd` (client and market orders created through it).
- The five new create rules above, plus a positive placement price on `OrderPlaceCmd`.
- Instrument and account reference tables in oms-core with a seed changelog, and a read-only lookup
  used by the rules.
- One test per rule (pass and refuse), the coverage guard test, and an HTTP-level test of a refusal.
- Updating FR-002, `validation-engine.md` and TD-4 (P-19).

### Out of scope

- Pre-trade limits per account (size, notional, open exposure) — **SPEC-0103**, which builds on the
  rule list and the account reference data introduced here.
- Account entitlements (which user may trade or see which account) — **SPEC-0105**; who the caller
  is — **SPEC-0097**.
- Trading calendar and venue sessions (is the instrument's market open) — **SPEC-0104**.
- Declaring pipeline task order in one place — **SPEC-0108** (assumed done before this ticket; the
  rule list here lives inside the one validation task and does not change pipeline order).
- An API or UI to maintain instruments and accounts; reference data changes go through a Liquibase
  changelog for now.
- Synchronising oms-core's instrument list with oms-price-service's `InstrumentCatalog`, symbology
  mapping (`securityId` ↔ `symbol`), tick-size, lot-size and price-reasonableness checks.
- Rules for executions (`ValidateExecutionTask`) and lifecycle commands
  (`ValidateLifecycleActionTask`), which stay as they are.
- The generic, cross-entity `ValidationEngine` / asset-class rule factories of
  `validation-engine.md`; only order rules are built.
- Runtime configuration (enable/disable) of rules.

## Acceptance Criteria

- **AC-1** — Given a valid LIMIT `OrderCreateCmd` except that `price` is `0` (and, separately,
  `-1`), when it is posted to `POST /api/command/execute`, then the answer is 400 with a
  `CommandResult` of status `FAILED` whose message says the price must be positive, and no row is
  written to `orders`, `order_events` or `outbox`.
- **AC-2** — Given a valid STOP or STOP_LIMIT `OrderCreateCmd` except that `stopPx` is `0` or
  negative, when it is processed, then it is refused with a message that the stop price must be
  positive; and given a STOP_LIMIT order with a positive `stopPx` but no `price`, when it is
  processed, then it is refused with a message that a stop-limit order needs a price.
- **AC-3** — Given the instrument reference data does not contain `ZZZZ` (or contains it marked
  inactive), when an otherwise valid `OrderCreateCmd` for `symbol: ZZZZ` is processed on the HTTP
  path and on the Kafka commands topic, then it is refused with a message naming the unknown
  instrument, and no order is persisted.
- **AC-4** — Given the account reference data does not contain `ACC-NOPE` (or contains it marked
  inactive), when an otherwise valid `OrderCreateCmd` for that account is processed, then it is
  refused with a message naming the unknown account, and no order is persisted.
- **AC-5** — Given an instrument and an account that are both in the reference data and active,
  and a positive `price` / `stopPx` where the order type needs them, when the order is created,
  then it is accepted exactly as before this ticket (201, order NEW/LIVE as today, event in
  `order_events`); every symbol and account used by the repository's existing integration tests
  and smoke scripts is in the seed, so those suites pass unchanged.
- **AC-6** — Given an `OrderPlaceCmd` for a LIVE client order that carries `price: 0`, when it is
  processed, then it is refused with the `placement-refused` problem (400) and no market order is
  created.
- **AC-7** — Given the declared list of order rules, when the unit tests run, then every rule id
  has at least one test where an order passes it and one where the rule refuses it with its
  message, and a guard test fails if a rule id is declared without such a case.
- **AC-8** — Given each rule that existed before this ticket (required fields, positive quantity,
  LIMIT needs price, STOP needs stop price, GTC refused, GTD expireTime required and in the future,
  no market order under a client order), when an order breaking it is processed, then it is refused
  with the same message as before this ticket.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (rules, reference data, tests); oms-knowledge-base (FR-002, validation-engine, TD-4) |
| Contracts (OpenAPI / Avro) | none: no field added or changed; refusals use the existing `CommandResult` / problem shapes |
| Data (tables, migrations) | new Liquibase changelog (next free number at implementation time; 027 today) with `instrument` and `account` reference tables and seed rows; additive |
| Events / Kafka topics | none: refused commands write no event, as today |
| Consumers (oms-ui, downstream) | behaviour change: orders for unknown/inactive symbols or accounts and with non-positive prices are now refused; oms-ui, simulator flows, smoke/load scripts must use seeded values (the seed covers today's) |
| Knowledge base | `capabilities/functional-requirements/FR-002-validate-new-orders.md` (rules, *built*), `framework/validation-engine.md` (status note), `architecture/technical-debt/technical-debt-register.md` (close TD-4), `domain/model/` page for the new reference data |

## Open Questions

<!-- The two items marked "confirm at approval" touch risk semantics; they are recorded as
     assumptions so the gate can pass, and the approver should confirm or change them. -->

- [resolved] Where does instrument and account reference data come from? → assumption (confirm at
  approval): oms-core owns two local tables seeded by Liquibase. Not a synchronous call to
  oms-price-service at order time, so order entry does not depend on that service being up, and
  there is no account source anywhere today. Syncing with the price service's catalog is deferred.
- [resolved] Is an unknown instrument or account a hard refusal, or an accepted order with a
  notice? → assumption (confirm at approval): hard refusal, like every other validation rule; the
  goal says "checked against reference data".
- [resolved] Which identifier is checked for the instrument? → assumption: `symbol` only.
  `securityId` is not checked, because there is no symbology mapping (same position as SPEC-0069).
- [resolved] Does "data-driven" mean rules configurable at runtime? → assumption: no. The rules are
  declared as data in code (id, applies-to, check, message), one place to read and test; runtime
  toggles are out of scope and easy to add later.
- [resolved] Does the account check apply to market orders created with `OrderCreateCmd` under a
  parent? → assumption: yes, every created order's `account` is checked; placed orders inherit the
  client order's already-checked account and instrument.
- [deferred] Maintenance of reference data without a release (admin API or import) → safe to
  defer: the seed covers every value in use, and adding a row is a new changelog.
