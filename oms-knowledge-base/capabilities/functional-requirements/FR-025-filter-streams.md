---
aliases: [functional-requirements/FR-025-filter-streams]
type: Requirement
title: "Filter streamed orders and executions"
description: "Streams can be filtered by field conditions (eq, like, gt, gte, lt, lte, between, in) that all apply and mean what they mean in the search; any other filter is refused."
tags: [functional, real-time-streaming, filter, blotter]
status: stable
updated: "2026-12-28T23:02:11Z"
id: "FR-025"
priority: "must"
implementation: "implemented"
capability: "/capabilities/real-time-streaming.md"
generated: { by: claude-code/claude-opus-5-5, at: "2026-10-27T17:30:00Z" }
sources:
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/FilterService.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/FilterFields.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/model/StreamFilter.java"
  - resource: "repo:oms-streaming-service/src/main/java/org/omslab/streaming/service/FilteredRows.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/FilterServiceTest.java"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/FilterCasesTest.java"
  - resource: "repo:oms-contracts/src/testFixtures/resources/filters/filter-cases.json"
  - resource: "repo:oms-streaming-service/src/test/java/org/omslab/streaming/service/FilteredRowsTest.java"
---
# Filter streamed orders and executions

The same filter model is used for the snapshot query and the live stream, and a condition gives the same answer in
both. oms-core answers the snapshot, the streaming service judges each live change, and both are tested
with the same cases (`filters/filter-cases.json` in oms-contracts).

- **All conditions apply (AND)**, also two with the same field and operator. There is no OR, because the search has none.
- **Equals** on a text is exact, upper and lower case included. **Contains** (`LIKE`) ignores case and takes its text
  literally; only one `%` at each end is dropped.
- **Numbers** compare by value, so 100 equals 100.0000. **Times** compare in milliseconds.
- **Between** includes both bounds and may have only one of them.
- **One of** (`IN`) is for enum fields only: a comma-separated list such as `NEW,UNACK,LIVE`, of which the
  row's value must be one. Spaces and repetitions do not matter.
- **A row without a value** matches no condition on that field.
- **A busted, whacked or corrected fill** is judged by the values it is stored with, as in the snapshot, although its
  message shows the order's new quantities.

A subscription is **refused** when it names a field that cannot be filtered, an operator the field does not have, no
value or an unreadable one, a list with a value the field does not have, or OR over two or more conditions. Its stream ends with a reason such as
`Filter not accepted: orderQty LIKE "10": operator not available for this field`, before any row is sent.

A subscription with a filter also says what leaves it: when an order or a fill it was sent
changes so that it no longer matches, it gets a `LEAVE` event with the row's id and version. See
[Rows that leave a filter](../real-time-streaming.md#rows-that-leave-a-filter-spec-0169).

Capability: [real-time-streaming](../real-time-streaming.md).
