---
aliases: [functional-requirements/FR-038-provide-quotes]
type: Requirement
title: "Provide quotes"
description: "A dealer can answer a quote request with a price."
tags: [functional, quotes, rfq, dealer-price]
status: draft
updated: "2026-12-28T23:02:11Z"
id: "FR-038"
priority: "could"
implementation: "not-implemented"
capability: "/capabilities/quotes.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-contracts/src/main/avro/QuoteCreateCmd.avsc"
  - resource: "repo:oms-contracts/src/main/avro/Quote.avsc"
---
# Provide quotes

A dealer answers an open quote request with a price that is valid for a limited time. The client can then
act on it or let it run out.

Not built. Only the Avro schemas exist.

Capability: [quotes](../quotes.md).
