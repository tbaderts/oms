# Design — SPEC-0172: Keep reject reason in the streamed snapshot

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The snapshot's way.** `client/OmsQueryClient.java` reads the search response as a JSON tree. `toOrderDto` copies it field by field
  into the generated query `OrderDto`; `toStoredExecutionDto` copies a fill straight into the streaming `ExecutionDto`.
  `service/KafkaEventStreamProvider#convertQueryDtoToOrderDto` then makes the streaming `OrderDto`.
- **The fault.** `toOrderDto` reads neither `rejectReason` nor `notices`. The second step maps both, from a value that is never there.
- **Why no test noticed.** `KafkaEventStreamProviderTest#convertsQueryNotices` and `#snapshotCarriesRejectReason` mock `OmsQueryClient`
  and so start after the fault. `model/StreamedFieldsTest` checks oms-ui's list `streamedFields.json` for live messages only.
- **The live way.** `mapper/OrderMessageMapper` takes the notices from `OrderMessage`, whose notice time has milliseconds
  (`timestamp-millis`). The search answers with the time as stored, which can have microseconds.

Read: `capabilities/real-time-streaming.md`, FR-012, `domain/model/order.md` (notices), the `OrderNotice` schema of
`oms-query-api.yml`. The example followed is `StreamedFieldsTest`.

## Approach

1. **`OmsQueryClient#toOrderDto`** reads `rejectReason` with `getText`, and `notices` with a new `toNotices(JsonNode)`: one `OrderNotice`
   for each entry of the list, in its order, with the existing helpers `getText`, `parseEnum` and `getOffsetDateTime`. These return
   nothing for a value that is missing or cannot be read, which gives AC-4. A missing list gives an empty one.
2. **`KafkaEventStreamProvider#convertQueryDtoToOrderDto`** cuts a notice's time to milliseconds, as the live message has it. The rest of
   that mapping is right and stays.
3. **A test over the whole way**, `service/SnapshotFieldsTest`: the real `OmsQueryClient` over a stubbed HTTP exchange, the real
   provider, and the streamed event written as JSON, as the client gets it. It reads two responses from
   `src/test/resources/search/{orders,executions}.json`, each with one row that has a value in every field of the contract.

```mermaid
graph LR
  R[search response] --> C[OmsQueryClient] --> P[KafkaEventStreamProvider] --> E[SNAPSHOT event as JSON]
  L[streamedFields.json] -. every field listed .-> T{same value?}
  R -.-> T
  E -.-> T
```

The test keeps itself honest in three ways:

- Each response must be readable as the generated `PagedOrderDto` / `PagedExecutionDto` with unknown properties refused. A field the
  contract does not have, or a misspelt one, fails.
- A field on oms-ui's list without a value in the response fails, so a field added there must be added here.
- Values are compared by kind: numbers by value, times as instants (notice times in milliseconds), the rest as it is.

## Contract Changes

None — the query API returns both fields since SPEC-0003 and SPEC-0094, and `OrderDto` of the stream has them.

## Data & Persistence

None — nothing is stored.

## Events & Messaging

No message changes. The `SNAPSHOT` event of an order now fills two fields that it already has.

## Domain, State & Orchestration

None. A notice the service cannot read fully is passed on with what could be read; the snapshot goes on.

## Alternatives & Decisions

- **D1 — Read the two fields by hand, like the others.** Reading the response into the generated model would remove this kind of fault,
  but a single unknown enum value would then fail the whole page, unless each enum gets a lenient reader. The proposal leaves it out.
- **D2 — The test compares with oms-ui's list**, not with every field of the contract. The search returns fields the stream does not carry on
  purpose, such as the SLA times. The list says what a blotter can show.
- **D3 — The notice time is cut in the provider**, where the snapshot row becomes a stream row, not in the client, which reads what
  oms-core says.
- No new dependency and no build change.

## Risks & Mitigations

- **The hand-written response differs from what oms-core sends.** Reading it with the generated model ties it to the contract. oms-core's own
  tests check that its answer follows that contract.
- **A larger snapshot.** An order has at most 50 notices of 255 characters; most have none. The limit of 16 MB for one page
  of 500 orders holds: 500 orders with 50 full notices each are about 10 MB.

## Test Strategy

All in oms-streaming-service.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit, whole way | `SnapshotFieldsTest#aRejectedOrderHasItsReason` | the reason in the `SNAPSHOT` event |
| AC-2 | unit, whole way | `SnapshotFieldsTest#theNoticesEqualThoseOfALiveEvent` | two notices, oldest first; equal to what `OrderMessageMapper` makes of the same order; stored time with microseconds |
| AC-3 | unit, whole way | `SnapshotFieldsTest#anOrderWithoutThemHasNone` | no reason and an empty list, for an empty and for a missing list |
| AC-4 | unit, whole way | `SnapshotFieldsTest#aNoticeThatCannotBeReadFullyKeepsItsText` | unknown severity; missing time; `SNAPSHOT_END` arrives |
| AC-5 | unit, whole way | `SnapshotFieldsTest#everyListedOrderFieldHasTheResponsesValue`, `#everyListedExecutionFieldHasTheResponsesValue` | each field of `streamedFields.json` |

The two tests with a mocked client stay: they cover the second step alone.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No contract or model changes |
| P-03 | Never edit generated code | n/a | No generated file is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No order state changes |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No update or idempotency rule changes |
| P-09 | Commands and queries stay separate | n/a | No command or query changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No state transition changes |
| P-11 | Layering and conventions | comply | The client reads, the provider maps, as before |
| P-12 | Jackson 3 only | comply | The new test uses `tools.jackson`; the client keeps the tree reader it has |
| P-13 | Errors and validation follow the framework specs | n/a | No error response changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; each test is written first and fails for the reported fault |
| P-15 | Observability | n/a | No new processing step |
| P-16 | Security | comply | The reason and the notices belong to an order the subscriber is entitled to; oms-core filters the search |
| P-17 | Simplicity and dependencies | comply | No library and no build change |
| P-18 | Modules build standalone | comply | Only oms-streaming-service; the test reads the list of oms-ui from the checkout, as `StreamedFieldsTest` does |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `capabilities/real-time-streaming.md`: snapshot rows carry reason and notices since this ticket, not since SPEC-0114; how the test guards the
  list; notice times in milliseconds.
- `capabilities/functional-requirements/FR-012-expose-reject-reason.md`: the same correction.
- `log.md`: one entry.
