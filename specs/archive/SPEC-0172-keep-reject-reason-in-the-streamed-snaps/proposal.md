# Proposal — SPEC-0172: Keep reject reason in the streamed snapshot

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

An order that was rejected before the blotter was opened shows no reject reason and no notices. The
same order shows both when the rejection arrives live.

- **Cause.** The search response has both fields. `OmsQueryClient.toOrderDto` copies the response field
  by field and reads neither. `KafkaEventStreamProvider` maps them afterwards, from values that are
  always missing.
- **It was reported as done.** SPEC-0114 (reject reason) and SPEC-0094 (notices) tested the mapping with
  a mocked `OmsQueryClient`, so the tests passed and the fields stayed empty. The knowledge base says the
  snapshot carries the reject reason.
- **It is the second fault of this kind.** Before SPEC-0057 the same method did not read `eventVersion`.

A trader who opens the blotter in the morning sees that an order was rejected but not why, and must
open History or the order detail. The next live event of the order fills the fields in, which makes
the behaviour look random.

Related pages: [Real-time Streaming](../../../oms-knowledge-base/capabilities/real-time-streaming.md),
[FR-012](../../../oms-knowledge-base/capabilities/functional-requirements/FR-012-expose-reject-reason.md).

## What Changes

- A snapshot row of an order carries its reject reason and its notices, as a live event of the same
  order does.
- A field the blotter can show can no longer get lost between the search response and the stream
  without a test failing.

## Scope

### In scope

- Reading the two fields from the search response.
- A test from the JSON response to the streamed event, for every order field and every execution field
  the live blotters can show.
- Any further field that this test finds missing.

### Out of scope

- **New columns.** The list of streamed fields stays as it is.
- **Replacing the hand-written reading by generated models.** Worth considering, but it touches every
  field; the test gives the protection this ticket needs.
- **How the UI shows the two fields.** It already does.

## Acceptance Criteria

- **AC-1** — Given a search response as oms-core writes it, with an order that has a reject reason, when
  a client subscribes with a snapshot, then the `SNAPSHOT` event of the order carries that reject reason.
- **AC-2** — Given an order with two notices in the search response, when the snapshot is streamed, then
  the event carries both, oldest first, each with type, severity, text and time equal to those of a live
  event of the same order.
- **AC-3** — Given an order without a reject reason and without notices, when the snapshot is streamed,
  then the event has no reject reason and an empty list of notices, as a live event has.
- **AC-4** — Given a notice with a severity the service does not know or without a time, when the
  snapshot is streamed, then the notice arrives with its text and without that value, and the snapshot
  completes.
- **AC-5** — Given a search response with a value in every field, when the snapshot is streamed, then
  every field listed for the order and the execution blotter in oms-ui's `streamedFields.json` has the
  response's value in the event. The test reads the list, so a field added there is checked too.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-streaming-service, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None. The query API already returns both fields |
| Data (tables, migrations) | None |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | The blotter shows the two fields for snapshot rows, without a change in oms-ui |
| Knowledge base | `capabilities/real-time-streaming.md`: notices, the test, and since when it is true |

## Open Questions

None.
