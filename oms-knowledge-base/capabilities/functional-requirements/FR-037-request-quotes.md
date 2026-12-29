---
aliases: [functional-requirements/FR-037-request-quotes]
type: Requirement
title: "Request quotes"
description: "A client can create a quote request for a quantity of an instrument in a currency."
tags: [functional, quotes, rfq, price-request]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-037"
priority: "could"
implementation: "not-implemented"
capability: "/capabilities/quotes.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/QuoteRequestCreateCmd.avsc"
  - resource: "repo:oms-contracts/src/main/avro/QuoteRequest.avsc"
---
# Request quotes

A client asks for a price: a quantity of an instrument, a side and a currency. The request gets an id and
stays open until it is answered or runs out.

Not built. Only the Avro schemas exist.

Capability: [quotes](../quotes.md).
