# Use Cases

How actors use a capability, one per document (UC-nnn): preconditions, main and alternative flows, postconditions and the requirements exercised.

Part of [the parent section](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [UC-001 Submit a new order](UC-001-submit-order.md) — A trader or client system sends a new order to the OMS, which checks it, gives it an id and sends it towards the market.
- [UC-002 Acknowledge an order at the venue](UC-002-acknowledge-order.md) — The venue confirms it has the order, and the OMS marks it as working.
- [UC-003 Cancel a working order](UC-003-cancel-order.md) — The client asks to cancel a working order; the venue confirms or refuses, and the OMS records each step.
- [UC-004 Reject an order at the venue](UC-004-reject-order.md) — The venue refuses an order; the OMS records the refusal and its reason, so the trader can see it.
- [UC-005 Report a fill](UC-005-report-fill.md) — The venue reports an execution; the OMS applies it to the order and publishes both.
- [UC-006 Correct an execution](UC-006-correct-execution.md) — A wrong trade is busted, whacked or corrected, and the order is recomputed as if it had traded only what still counts.
- [UC-007 Search and inspect orders](UC-007-inspect-orders.md) — A user finds orders or executions with filters and looks at an order, its tree, its history and its fills.
- [UC-008 Audit and replay an order's history](UC-008-audit-order-history.md) — Someone needs to know what happened to an order, who caused it, and what the order looked like at any point.
- [UC-009 Receive order and execution events downstream](UC-009-consume-events.md) — A downstream system receives every order and execution change from Kafka, in order for each order tree.
- [UC-010 Watch orders live on the blotter](UC-010-watch-blotter.md) — A trader sees orders and fills change live, filtered to what they care about.
- [UC-011 Work orders in the admin UI](UC-011-work-in-admin-ui.md) — A user follows orders and executions in the web UI, looks into an order, and enters new ones.
- [UC-012 Run the order lifecycle against a simulated venue](UC-012-simulate-venue.md) — A developer runs orders end to end without a real market, with the simulator as the venue.
- [UC-013 Monitor order latency and processing](UC-013-monitor-latency.md) — Operations watches how long orders take from receipt to the market.
- [UC-014 Expire and close orders at end of day](UC-014-end-of-day.md) — Orders whose time in force ran out expire, and at the end of the trading day of a venue its finished orders are closed.
- [UC-015 Ask an AI assistant about the OMS](UC-015-ask-ai-assistant.md) — A developer asks an AI assistant a question about the OMS, and it answers from the knowledge base with citations.
- [UC-016 Browse the knowledge base and capability catalogue](UC-016-browse-knowledge.md) — A person reads the knowledge base and the capability catalogue in a UI.
- [UC-017 Replace a working order](UC-017-replace-order.md) — The client changes the quantity or price of a working order; the venue confirms or refuses.
- [UC-018 Request and provide quotes (planned)](UC-018-quote.md) — A client asks for a price and the desk answers with a quote. Not built.
- [UC-019 Group client orders into a market order (planned)](UC-019-group-orders.md) — Many small client orders are worked as one market order, and its fills are shared among them. Not built: a market order can have only one client order today.
- [UC-020 Allocate a block execution to accounts (planned)](UC-020-allocate-block.md) — A block order for several accounts is executed and allocated to them at one average price. Not built.
- [UC-021 Book executions downstream (planned)](UC-021-book-executions.md) — Fills are booked in the back-office booking system from the events of the OMS. Not built.
- [UC-022 Analyse post-trade data (planned)](UC-022-analyse-post-trade.md) — An analytics platform outside the OMS collects its events for reports and trade analysis. Not built.
- [UC-023 Sign in and work within one's entitlements](UC-023-sign-in-and-work-within-entitlements.md) — A person or system signs in at the identity provider and can then send only the commands and see only the accounts it is entitled to.
- [UC-024 Recover a stuck message or dead-lettered command](UC-024-recover-a-stuck-message-or-dead-lettered-command.md) — An operator finds a message that failed for good, removes the cause and sends it again.
- [UC-025 Work a client order with market orders](UC-025-work-a-client-order-with-market-orders.md) — A trader places a client's order in the market in one or more pieces, and the client order collects their fills.
- [UC-026 Look up an instrument and its price](UC-026-look-up-an-instrument-and-its-price.md) — A trader finds an instrument by name or symbol, sees its price and whether the OMS accepts orders for it.
- [UC-027 Archive closed orders and read them later](UC-027-archive-closed-orders-and-read-them-later.md) — Old closed orders leave the primary database by themselves and stay readable on the archive replica.
- [UC-028 Respond to an alert](UC-028-respond-to-an-alert.md) — An alert tells an operator that something needs attention, and its runbook leads to the cause.
- [UC-029 Run a load test and investigate it](UC-029-run-a-load-test-and-investigate-it.md) — A developer sends a steady load of orders, reads how long each step took, and asks an AI agent why.
- [UC-030 Trade on a real venue (planned)](UC-030-trade-on-a-real-venue-planned.md) — Market orders reach a real venue over FIX and its answers come back to the OMS. Not built.
