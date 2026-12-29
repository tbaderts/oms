# User Interface

What the OMS web application shows and how it looks: blotters, order details, order entry and the design system.

Back to the [knowledge base index](../index.md).

## Documents

- [User Interface Specification: OMS Admin Tool](admin-ui.md) — The React and AG Grid admin tool of the OMS: tabs by role, live and historical blotters for orders and executions, filters and columns, order details with executions and history, the operator tabs Outbox and Dead letters, runtime configuration and frontend services.
- [Order Entry](order-entry.md) — The Order Entry tab of the OMS UI: a new order's instrument, economics and account, checked before it is sent to oms-core as an OrderCreateCmd, with instrument lookup and quotes from the price service.
- [Design System](design-system.md) — The visual language of the OMS UI: design tokens in theme/_tokens.scss (surfaces, text, brand accent, status tones, borders, spacing, shape, type), their TypeScript mirror for AG Grid, and the tests that enforce token use and contrast.
