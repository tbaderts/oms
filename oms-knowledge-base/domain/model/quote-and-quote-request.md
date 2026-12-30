---
aliases: [domain/quote-and-quote-request]
type: Domain Concept
title: "Quote and Quote Request"
description: "Quote request (RFQ, request for quote) and quote: today only Avro schemas and create commands, with no entity, processor or API behind them."
tags: [quotes, rfq, schema-only]
status: draft
updated: "2026-12-28T22:49:40Z"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/Quote.avsc"
  - resource: "repo:oms-contracts/src/main/avro/QuoteRequest.avsc"
  - resource: "repo:oms-contracts/src/main/avro/QuoteCreateCmd.avsc"
  - resource: "repo:oms-contracts/src/main/avro/QuoteRequestCreateCmd.avsc"
relations:
  specifies: [/capabilities/quotes.md]
---
# Quote and Quote Request

A **quote request** asks for a price for a quantity of an instrument (`symbol`, `quantity`,
`currency`); a **quote** answers one (`quoteRequestId`, `price`).

Today both exist only as Avro records with create commands (`QuoteRequestCreateCmd`,
`QuoteCreateCmd`). There is no entity, table, processor, API or UI behind them, and no dispatcher
handles the commands. See the planned capability [Quotes](../../capabilities/quotes.md).

## Related

- [Avro Messages](../interfaces/message-api.md), [Glossary](glossary.md)
