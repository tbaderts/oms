# Actors

People and systems that interact with the OMS.

Part of [the parent section](../index.md). Back to the [knowledge base index](../../index.md).

## Documents

- [AI Agent](ai-agent.md) — An AI assistant (Claude Code, Copilot, the cockpit assistant) that reads the knowledge base through MCP.
- [Client System](client-system.md) — An upstream system (in-house trading, online banking, portfolio management, another bank) that sends orders to the OMS.
- [Developer](developer.md) — A person building the OMS who reads its specifications, runs it locally, and tests and loads it against the simulator.
- [Downstream System](downstream-system.md) — A system that consumes what the OMS publishes: the streaming service today, booking and analytics later.
- [Operations User](operations-user.md) — A middle-office or support person who monitors the order flow, investigates and repairs failures, and corrects trades.
- [Scheduler](scheduler.md) — The OMS's own background jobs: outbox relay, expiry, end of day, reconciliation, retention, partition maintenance and instrument sync.
- [Trader](trader.md) — A person on the trading desk who enters client orders, works them in the market and watches their fills.
- [Venue](venue.md) — The market an order is sent to. Today the exchange simulator plays it; later a market adapter will connect real venues.
