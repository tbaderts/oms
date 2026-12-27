# Proposal — SPEC-0138: Fetch reference price outside the database transaction

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A MARKET (or MARKET_ON_CLOSE) order has no price of its own. The pre-trade limits value it at the
price service's last price (SPEC-0103): the rule `reference-price-available` in `OrderRules` calls
`PreTradeLimitService.checkPrice`, which calls `PriceServiceReferencePriceSource.lastPrice` over
HTTP. That rule runs in the create's task pipeline, **inside the create's database transaction**,
after earlier rules have already used its connection
([architecture review R-3](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md)).

- **The cost.** The call can take about 4 s (connect 1 s, read 3 s) before it gives up. There is no
  retry, no cache and no circuit breaker. So a slow or unreachable price service holds one pool
  connection per MARKET create for up to 4 s.
  - Creates and Kafka commands share the pool (32), so a burst of MARKET creates during a price
    service outage can take the connections that fills need. The pool timeout of 5 s (SPEC-0136)
    then fails those fills and sends them into retries.
  - Every MARKET create during an outage still pays the full 4 s before it is refused.
- **Not the account lock.** The call comes before the open-exposure rule takes the account's limit
  row lock, so creates do not queue on that lock behind a slow price call. The note that SPEC-0136
  left on this ticket overstated that; the held connection is the real cost.
- **Who is affected.** Traders entering MARKET orders (REST and Kafka creates), and every command
  on the same instance whose connection is taken while the price service is slow.
- **Doing nothing** leaves an outside dependency able to drain the database pool.

## What Changes

- A MARKET or MARKET_ON_CLOSE create asks the price service for its reference price **before** its
  database transaction begins. While it waits it holds no database connection, and the price is used
  inside the transaction without a second call.
- A **circuit breaker** guards the price service. After a number of consecutive failures (no
  connection, timeout, error status, unreadable answer) it opens. While it is open, a MARKET create
  is refused at once with the existing "price service is unavailable" refusal, without a call.
  After the open period one trial call is let through, and a success closes the circuit. "No quote"
  (404, or no positive last) is a healthy answer, not a failure.
- Operators see the circuit: a WARN line when it opens, an INFO line when it closes, and a gauge of
  its state. The pre-trade refusal metrics stay as they are.
- Unchanged:
  - the refusals and their messages, fail closed, and SPEC-0103's bound of 5 s for a refusal;
  - LIMIT, STOP and STOP_LIMIT creates and all other commands, which make no price call.
- No contract, schema or topic changes. Two new settings (failure threshold, open period) with
  defaults.

## Scope

### In scope

- Fetching the reference price of a MARKET or MARKET_ON_CLOSE create before its transaction, for
  REST and Kafka creates, and using it in the rules without a second call.
- A circuit breaker around `PriceServiceReferencePriceSource`, its settings, log lines and gauge.
- Tests and knowledge base (pre-trade limits, transaction handling, observability runbook);
  `log.md` with R-3 closed.

### Out of scope

- **A price cache.** Valuing a risk check at an older price changes the meaning of the limit (see
  Open Questions). The goal allows "fetched before … or served from a cache"; this ticket fetches
  before.
- **A separate connection budget for REST and Kafka.** Considered as the goal asks: see Open
  Questions.
- **Retries of the price call**, and any change to the limits themselves, the refusal texts or the
  price service.
- The exchange simulator's own price client.

## Acceptance Criteria

- **AC-1** — Given oms-core with a pool of one connection, a price service that answers after 2 s,
  and an account with limits, when a MARKET create is sent over REST and, while it waits for its
  price, a fill for another `LIVE` order is sent over REST, then the fill is applied and answered
  within 1 s. The MARKET create is then accepted with its `referencePx` equal to the quoted price.
- **AC-2** — Given the same setup, when a MARKET create is sent over Kafka while the price service
  is slow, then a fill sent over REST meanwhile is answered within 1 s, and the create is stored once
  with the quoted `referencePx`.
- **AC-3** — Given a MARKET create, when it is processed, then the price service is called exactly
  once for it. A LIMIT, STOP or STOP_LIMIT create, and any other command, makes no call.
- **AC-4** — Given a price service that fails for the configured number of consecutive MARKET
  creates (default 5), when the next MARKET create arrives within the open period (default 30 s),
  then:
  - it is refused within 200 ms with the existing refusal "No reference price is available for
    <symbol>: the price service is unavailable" and the existing pre-trade refusal metric;
  - the price service receives no request for it;
  - a WARN line says the circuit opened, and the circuit gauge reads open.
- **AC-5** — Given an open circuit whose open period has passed, when the next MARKET create
  arrives, then one call is made. On success the create is accepted, the circuit closes (INFO line,
  gauge reads closed), and the following creates call normally. On failure the circuit stays open
  for another period.
- **AC-6** — Given a price service that answers "no quote" (404) for any number of creates, when
  MARKET creates for that symbol are sent, then each is refused "has no quote" as today, and the
  circuit stays closed.
- **AC-7** — Given the existing pre-trade limit tests (SPEC-0103: valuation, limits, refusal
  messages, metrics, refusal within 5 s when the price service never answers), when `./gradlew
  check` runs, then they pass unchanged.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None: the same answers. A MARKET create during a price-service outage is refused faster |
| Knowledge base | Pre-trade limits page (where the price comes from, the circuit), `architecture/patterns/transaction-handling.md` (no outside call in a transaction), `infrastructure/observability.md` (circuit runbook), `oms-core/README.md` (two settings), `log.md` (R-3 closed) |

## Open Questions

- [resolved] Fetch before the transaction, or serve from a cache? → assumption: **fetch before**,
  no cache. A cache would value a risk check at a price up to its lifetime old. That changes the
  limit's meaning, and the goal names either option. Fetching before removes the held connection
  without that trade-off. A cache can follow in its own ticket if call volume asks for it.
- [resolved] Circuit settings → assumption: open after **5** consecutive failures, for **30 s**,
  one trial call afterwards. Both can be changed by environment variable, and setting the threshold
  to 0 switches the breaker off. These are operational values, cheap to change.
- [resolved] Does "no quote" count as a failure? → No: the service answered. Only no connection, a
  timeout, an error status other than 404, or an unreadable answer count.
- [deferred] A separate connection budget for REST creates and Kafka commands (the goal says
  "consider") → after this ticket no command waits on an outside call while it holds a connection,
  and every database wait is bounded (SPEC-0136). That removes the reason for the split R-3 gave.
  Two pools would halve each side's headroom and complicate sizing. Revisit if load tests show REST
  creates starving Kafka commands; the design records this.
- [resolved] Should a create whose account turns out to have no limits still fetch a price? →
  assumption: yes, a MARKET create always fetches before its transaction. Deciding whether the
  price is needed takes database reads, which belong inside the transaction. A create for an account
  without limits is refused anyway (`account-has-limits`), so the extra call happens only on that
  refusal path.
