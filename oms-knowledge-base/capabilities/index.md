# Capabilities

What the OMS can do, built or planned. Each capability links its requirements, interfaces, domain concepts and detailed specifications.

Back to the [knowledge base index](../index.md).

## Implemented

- [Access Control and Entitlements](access-control.md) — Who may sign in, which commands they may send and which accounts they may see: authentication, roles and permissions.
- [Admin UI](admin-ui.md) — The web screens of the OMS: live blotters and history of orders and executions, order details, the order entry ticket, and the operator tabs.
- [Event Publication](event-publication.md) — Getting every order and execution change onto Kafka reliably and in order, for downstream systems, through the transactional outbox.
- [Event Sourcing and Replay](event-sourcing-and-replay.md) — The audit trail of an order: every change recorded as an event with who, when and what, from which the order can be rebuilt at any version.
- [Exchange Simulation](exchange-simulation.md) — A simulated venue that accepts, fills, rejects, cancels and replaces market orders, so the whole order lifecycle runs without a real market.
- [Execution Processing](execution-processing.md) — Applying the fills a venue reports, and undoing or correcting a wrong trade: bust, whack and correction.
- [Failure Inspection and Recovery](failure-recovery.md) — Finding messages and commands that failed for good, sending them again (redrive), and rebuilding a projection.
- [History Retention and Archive](retention-and-archive.md) — Moving old closed orders out of the primary database after the retention period, while they stay readable on an archive replica.
- [Knowledge Services](knowledge-services.md) — Making this knowledge base available to AI assistants (MCP) and to people: search, reading, relations between pages, and the capability catalogue.
- [Load Runs and Latency Investigation](load-testing.md) — Sending a controlled load of orders, recording how long each step took, and asking an AI agent why it was slow (Mission Control).
- [Order Acceptance](order-acceptance.md) — The venue acknowledges an order, and the OMS marks it as working (LIVE), so it can be filled, replaced or cancelled.
- [Order Cancellation](order-cancellation.md) — Pulling a working order from the market: the client asks to cancel, and the venue confirms or refuses.
- [Order Capture](order-capture.md) — Taking a new order into the OMS: checking its fields, instrument, account and pre-trade limits (fat-finger and credit check), giving it an id and recording it.
- [Order Expiry and Close](order-expiry-and-close.md) — Orders expire when their time in force runs out, by the trading calendar of their venue with its holidays, and finished orders are closed at end of day.
- [Order Query](order-query.md) — Finding and reading orders and executions: search with filters, one order or its tree, its history, its commands and its fills.
- [Order Rejection](order-rejection.md) — The venue refuses an order, and the OMS records that and why, so a trader sees the reject reason.
- [Order SLA Monitoring](order-sla-monitoring.md) — Measuring the latency of orders: how long the OMS takes to accept an order, publish it, and get the answer of the venue.
- [Real-time Streaming](real-time-streaming.md) — Pushing orders and fills live to the trade blotter over RSocket: first the current rows, then every change, filtered and limited to the entitled accounts.
- [System Monitoring and Alerting](monitoring-and-alerting.md) — Dashboards, health checks and alerts with runbooks that tell an operator when the OMS needs attention.
- [Working Client Orders](client-order-working.md) — Holding a client's order in the OMS and working it in the market in pieces: placing market orders from it, and rolling their fills, rejects and cancels up to it.

## Partially implemented

- [Market and Reference Data](market-and-reference-data.md) — Finding an instrument and its price, and knowing which instruments, accounts and limits the OMS checks orders against.
- [Order Replace](order-replace.md) — Changing the quantity or price of a working order (amend, modify, FIX cancel/replace): the venue confirms or refuses; a client order can change by itself.

## Planned

- [Block Allocation and Average Pricing](block-allocation.md) — Trading one block for many accounts and allocating it to them at one average price. Planned, not built.
- [Booking Integration](booking-integration.md) — Booking every trade in the back-office system for settlement, from the events of the OMS. Planned, not built.
- [Market Connectivity](market-connectivity.md) — Connecting the OMS to real venues over FIX in place of the simulator. Planned, not built.
- [Order Grouping](order-grouping.md) — Combining many small client orders (bulk order, rebalance) into one market order and sharing its fills among them. Planned, not built.
- [Post-Trade Analytics](post-trade-analytics.md) — Reporting, best-execution checks and trade cost analysis on an own platform that the OMS feeds with its events. Planned, not built.
- [Quotes](quotes.md) — Asking for a price and answering with a quote (request for quote, RFQ). Planned: only the message schemas exist.

## Catalogue

- [Use Cases](use-cases/index.md) — how actors use each capability (UC-nnn)
- [Actors](actors/index.md) — the people and systems that interact with the OMS
- [Functional Requirements](functional-requirements/index.md) — FR-nnn, one per document, traced to code and tests
- [Non-functional Requirements](non-functional-requirements/index.md) — NFR-nnn with metric and target

The developer cockpit's *Requirements* view shows this catalogue: capabilities with their maturity,
use cases, requirements and actors.
