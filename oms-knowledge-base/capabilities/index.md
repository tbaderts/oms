# Capabilities

What the OMS can do, built or planned. Each capability links its requirements, interfaces, domain concepts and detailed specifications.

Back to the [knowledge base index](../index.md).

## Implemented

- [Admin UI](admin-ui.md) — The React admin tool and trade blotter for viewing and managing orders, executions, quotes and quote requests.
- [Event Publication](event-publication.md) — Getting order and execution changes onto Kafka reliably through the transactional outbox.
- [Event Sourcing and Replay](event-sourcing-and-replay.md) — The append-only order event log and the ability to rebuild any order from it.
- [Execution Processing](execution-processing.md) — Applying venue fills to orders, and taking executions off again: busts, whacks and corrections (SPEC-0030).
- [Exchange Simulation](exchange-simulation.md) — A simulated venue that acknowledges, fills, rejects and cancels OMS orders so the lifecycle runs end to end.
- [Knowledge Services](knowledge-services.md) — Making the knowledge base and OMS data available to AI assistants (MCP) and to people (KB explorer).
- [Order Acceptance](order-acceptance.md) — Moving an order to LIVE when the market acknowledges it.
- [Order Cancellation](order-cancellation.md) — Client cancel requests and the market's cancel confirmations and refusals.
- [Order Capture](order-capture.md) — Taking a new client order into the OMS: validation, identity, initial state, persistence and the first event.
- [Order Query](order-query.md) — Reading orders, executions, event logs and entity metadata.
- [Order Expiry and Close](order-expiry-and-close.md) — Orders expiring when their time in force runs out, and orders being closed administratively or at end of day.
- [Order Rejection](order-rejection.md) — The market refusing an order, and what the OMS records about the refusal.
- [Order SLA Monitoring](order-sla-monitoring.md) — Timestamping order checkpoints and exposing latency metrics for service-level monitoring.
- [Real-time Streaming](real-time-streaming.md) — Pushing live orders and executions to the trade blotter over RSocket, after an initial snapshot.

## Partially implemented

- [Order Replace](order-replace.md) — Amending a working order's quantity or price (FIX OrderCancelReplaceRequest): built for quantity and price, on market orders through the venue and on client orders (SPEC-0023).

## Planned

- [Block Allocation and Average Pricing](block-allocation.md) — Block orders for multi-account institutional clients, allocation to accounts and average pricing.
- [Booking Integration](booking-integration.md) — Turning OMS events into bookings in the synchronous downstream booking system.
- [Order Grouping](order-grouping.md) — Combining many small client orders into one market order and allocating the fills back.
- [Post-Trade Analytics](post-trade-analytics.md) — An analytics platform fed by OMS events, kept out of the OMS itself.
- [Quotes](quotes.md) — Requesting and providing quotes (RFQ); schemas exist, nothing else.

## Catalogue

- [Use Cases](use-cases/index.md) — how actors use each capability (UC-nnn)
- [Actors](actors/index.md) — the people and systems that interact with the OMS
- [Functional Requirements](functional-requirements/index.md) — FR-nnn, one per document, traced to code and tests
- [Non-functional Requirements](non-functional-requirements/index.md) — NFR-nnn with metric and target

The developer cockpit's *Requirements* view shows this catalogue: capabilities with their maturity,
use cases, requirements and actors.
