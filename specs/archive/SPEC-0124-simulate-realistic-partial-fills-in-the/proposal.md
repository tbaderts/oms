# Proposal — SPEC-0124: Simulate realistic partial fills in the exchange simulator

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The exchange simulator fills every marketable order in exactly one execution at the reference
price (ticket Goal). Its only knob, `simulator.fill-slices` (`SIMULATOR_FILL_SLICES`, default 1),
splits every order into the same number of equal slices at one price, with one fixed gap between
them (`FillSlicer`, FR-028). A real stock exchange does not behave like that. A marketable order
takes liquidity from several resting orders, so it prints as a varying number of executions:
- sizes are mostly round lots (100 shares);
- prices step away from the touch tick by tick;
- the gaps between prints are irregular;
- a small or odd-lot order usually prints once.

As it stands, the stack never exercises what multi-fill orders stress in the OMS:
- `avgPx` over fills at different prices;
- PARTIALLY_FILLED states that last;
- cancels and replaces that land between fills;
- the blotter's fill stream, and execution counts that differ from order to order.

Developers and testers using the local stack (`docker compose up`) and mission-control load runs
are affected. If nothing changes, those paths stay untested end to end.

Related pages:
- `oms-knowledge-base/capabilities/exchange-simulation.md`;
- `oms-knowledge-base/capabilities/functional-requirements/FR-028-slice-fills.md`;
- `oms-knowledge-base/architecture/context/exchange-simulator.md`.

## What Changes

- **New fill model.** A setting `simulator.fill-model` (`SIMULATOR_FILL_MODEL`) takes `fixed` (today's
  behaviour) or `random`, the new exchange-like model. In the random model:
  - **Varying fill count.** A marketable order fills in a random number of executions, from one
    up to a configurable maximum. Some orders fill in one print and others in several.
  - **Round lots.** Every execution except possibly the last is a whole number of round lots. An
    order smaller than one round lot fills in a single execution.
  - **Moving prices.** Each execution's price is the reference price moved by a small random
    number of ticks. The price stays on the venue's tick grid and is never through a limit order's
    limit price.
  - **Irregular gaps.** The gap between consecutive executions of one order is random, between a
    configurable minimum and maximum.
  - **Reproducible runs.** An optional seed makes a run repeat exactly.
- **Unchanged in the fixed model.** `fixed` stays the application default, so unit and integration
  tests and the load suite's validity check (one accept plus `fill-slices` fills per order) keep
  their exact expectations. The `fill-slices` and `fill-delay` settings keep their meaning there.
- **Compose default.** The local compose stack (`docker-compose.yml`) defaults the simulator to
  `random`, so the blotter shows realistic fills out of the box. A load-suite run sets
  `SIMULATOR_FILL_MODEL=fixed`, which the load-suite documentation will say.
- **Invalid settings.** The simulator refuses to start with an invalid random-model setting:
  - a maximum fill count below 1;
  - a minimum delay greater than the maximum;
  - a negative tick spread;
  - a round lot below 1.
- No contract, Avro schema, topic or OMS change. The OMS already handles several executions per
  order. Nothing is **BREAKING**.

## Scope

### In scope

- The `random` fill model in oms-exchange-simulator: execution count, sizes, prices and timing.
- Its configuration, validation, and the compose default.
- Simulator README and knowledge-base updates:
  - exchange-simulation capability;
  - FR-028, or a new FR for the random model;
  - the simulator context page;
  - the mission-control/load-suite note about `fixed`.

### Out of scope

- An order book or matching of the OMS's own orders against each other. Resting limit orders
  still never fill later.
- IOC orders filling partly and cancelling the rest. An IOC order still fills in full when it is
  marketable.
- Changing the load suite (oms-core test code) to accept variable fill counts. It keeps requiring
  `fixed`.
- Volume or time-of-day effects, market impact models, and venue fees.
- UI changes.

## Acceptance Criteria

- **AC-1** — Given the random model, a round lot of 100 and an order quantity of at least one
  round lot, when a marketable order is filled, then:
  - it receives between 1 and `max-fills` executions;
  - each execution quantity is positive;
  - the quantities sum to the order quantity;
  - every execution except the last is a whole multiple of 100;
  - the final cumQty equals the order quantity and leavesQty is 0.
- **AC-2** — Given the random model with a fixed seed, when 500 marketable orders of 1000 shares
  are filled, then at least 10 % of the orders have exactly one execution, at least 10 % have more
  than one, and at least three different execution counts occur.
- **AC-3** — Given the random model, when a marketable order smaller than one round lot (e.g. 50
  shares, or 0.5) is filled, then it receives exactly one execution for the whole quantity.
- **AC-4** — Given the random model with a tick spread of N, when a market order is filled, then
  each execution's price is within N ticks of the reference price and lies on the tick grid. When
  a marketable buy limit order is filled, no execution price is above its limit price. When a
  marketable sell limit order is filled, no execution price is below its limit price.
- **AC-5** — Given the random model with a minimum delay of 100 ms and a maximum of 400 ms, when
  an order fills in several executions, then the gap between consecutive executions is at least
  100 ms and at most 400 ms (with a 200 ms scheduling tolerance).
- **AC-6** — Given the random model and the same seed, when the same sequence of orders is
  processed twice by fresh engines, then both runs produce identical execution quantities and
  prices, order by order.
- **AC-7** — Given the random model, when a cancel request arrives after an order's first
  execution and before its last, then the cancel is confirmed and no further execution is sent
  for that order. When a replace lowers the quantity mid-fill, then the executions never total
  more than the new quantity.
- **AC-8** — Given the fixed model (the application default), when an order of 100 is filled with
  `fill-slices` 3, then it receives executions of 33, 33 and 34 at the reference price, as today.
  All existing simulator tests pass unchanged.
- **AC-9** — Given a random-model setting that is invalid (`max-fills` < 1, minimum delay > maximum
  delay, a negative tick spread, a round lot < 1, or an unknown fill model), when the simulator
  starts, then startup fails with a message naming the setting.
- **AC-10** — Given `docker-compose.yml` with no `SIMULATOR_FILL_MODEL` set in the environment,
  when `docker compose config` renders the exchange simulator, then `SIMULATOR_FILL_MODEL` is
  `random`.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-exchange-simulator (plus `docker-compose.yml` and oms-knowledge-base pages) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none. The simulator sends more `ExecutionCreateCmd`s per order on `commands`, in the existing format. |
| Consumers (oms-ui, downstream) | none changed. oms-core, the streaming service and the blotter receive more executions per order on the compose stack, which they already support. Load-suite runs must set `SIMULATOR_FILL_MODEL=fixed`. |
| Knowledge base | `capabilities/exchange-simulation.md`, `capabilities/functional-requirements/FR-028-slice-fills.md` (or a new FR), `architecture/context/exchange-simulator.md`, `tools/mission-control.md` or the load-baseline notes, oms-exchange-simulator README |

## Open Questions

- [resolved] Should the random model be the default everywhere? → assumption: no. The
  application default stays `fixed`, so tests and the load suite keep exact fill counts. The
  compose stack defaults to `random`, which is where the realistic behaviour is wanted. This is
  cheap to reverse with one environment variable.
- [resolved] Should IOC orders partly fill and cancel the rest? → assumption: out of scope. It
  changes the simulator's IOC outcome semantics and could follow in its own ticket.
- [resolved] What should the default maximum fill count, delays and tick spread be? → assumption:
  the design picks modest defaults, for example up to 6 executions, 50–500 ms gaps and ±2 ticks.
  They are all configurable.
- [resolved] Which way should prices move? → assumption: random within ±N ticks of the reference,
  clamped to the limit. It is not a directional "walk the book" model, which can follow later.
