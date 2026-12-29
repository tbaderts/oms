# Domain Concepts

How the business behaviour of the OMS works across several objects: the lifecycle of an order, executions, and trees
of client and market orders. One page describes planned work.

Part of [Domain](../index.md). Back to the [knowledge base index](../../index.md).

## Built behaviour

- [Order Lifecycle](order-lifecycle.md) — Every state transition of a market order, its trigger, command and FIX code, the cancel flow and the edge cases
- [Order Tree Handling](order-tree.md) — Client orders and the market orders placed from them: placement, roll-up of fills and rejects, fan-out of cancel and replace, locking
- [Execution Reporting: Fills, Busts, Whacks and Corrections](execution-reporting.md) — How execution reports become commands, how a fill is applied, and how a trade is undone or corrected

## Planned

- [Planned Allocation, Grouping, Booking and Post-Trade Analytics](planned-allocation-and-booking.md) — Rules and open questions for grouping, account allocation, downstream booking and analytics; not built
