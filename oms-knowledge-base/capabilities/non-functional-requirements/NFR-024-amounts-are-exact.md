---
type: Requirement
title: "Amounts are exact"
description: "Prices and quantities with eight decimal places pass from command to storage, query and message without rounding."
tags: [non-functional, correctness, decimal, precision]
status: stable
updated: "2026-12-28T23:11:09Z"
id: "NFR-024"
priority: "must"
implementation: "implemented"
capability: "/capabilities/order-capture.md"
category: "correctness"
metric: "Decimal places kept from command to message"
target: "8"
generated: { by: claude-code/claude-opus-5-6, at: "2026-12-28T22:47:40Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/mapper/OrderMessageMapper.java"
  - resource: "repo:oms-contracts/src/main/avro/OrderMessage.avsc"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/DecimalPrecisionIntegrationTest.java"
  - resource: "repo:oms-contracts/src/test/java/org/omslab/common/contracts/DecimalPrecisionContractTest.java"
---
# NFR-024 Amounts are exact

Prices and quantities with eight decimal places pass from command to storage, query and message without rounding.

| Category | Metric | Target |
|---|---|---|
| correctness | Decimal places kept from command to message | 8 |

## How it is met

Amounts are `BigDecimal` in the code, `numeric(18,8)` in the database and decimals with scale 8 in Avro. No service uses a
binary floating point number for them.

## How it is verified

`DecimalPrecisionIntegrationTest#eightDecimalsSurviveEveryLayer` sends values with eight decimals over REST and Kafka and
compares them in the order, execution and projection tables, the query API and the three topics.
`DecimalPrecisionContractTest` checks the contracts.

## Known gaps

- The test ends at the Kafka topics. The streaming service and the UI are not covered. The UI holds
  amounts as JavaScript numbers, which are binary floating point.

Capability: [Order Capture](../order-capture.md).
