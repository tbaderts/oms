---
type: Capability
title: "Quotes"
description: "Asking for a price and answering with a quote (request for quote, RFQ). Planned: only the message schemas exist."
tags: [quotes, rfq, request-for-quote, price-request, planned]
status: draft
updated: "2026-12-28T23:02:15Z"
maturity: "planned"
commands: ["QuoteCreateCmd", "QuoteRequestCreateCmd"]
features: ["screen:quotes", "screen:quoteRequests"]
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/QuoteCreateCmd.avsc"
  - resource: "repo:oms-contracts/src/main/avro/QuoteRequestCreateCmd.avsc"
---
# Quotes

Nothing is built but the Avro schemas and two empty tabs. The OMS does not handle the two commands.

## What quotes will do

A client asks for the price of a quantity of an instrument. A dealer answers with a price that is valid for a
short time. The client acts on it, or it runs out.

## What to solve before building quotes

- **A second aggregate.** The event appender, the replay and the reconciler know only orders. They must be
  generalised for quotes, not copied.
- **Short deadlines.** A quote runs out within seconds, but the expiry job for orders polls once a minute.
  Quotes need another way to expire on time.

## Actors and use cases of quotes

- [UC-018 Request and provide quotes (planned)](use-cases/UC-018-quote.md): [Trader](actors/trader.md), [Client System](actors/client-system.md)

## Requirements of quotes

- [FR-037 Request quotes](functional-requirements/FR-037-request-quotes.md)
- [FR-038 Provide quotes](functional-requirements/FR-038-provide-quotes.md)

## Interfaces and details of quotes

- [Quote and Quote Request](../domain/model/quote-and-quote-request.md): the schemas
- [User Interface Specification](../ui/admin-ui.md): the placeholders

## Known gaps of quotes

- No entity, command handler or API. The UI tabs are behind the flags `quotesEnabled` and `quoteRequestsEnabled`, which are off.
