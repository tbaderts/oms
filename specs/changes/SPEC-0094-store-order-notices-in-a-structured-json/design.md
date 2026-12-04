# Design — SPEC-0094: Store order notices in a structured jsonb field

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

The closest existing example is **SPEC-0003** (`specs/archive/SPEC-0003-store-venue-reject-reason-on-the-order/`),
which added `rejectReason` end to end. This design is that change's sibling, with a list instead of
a string.

**The order and its persistence.**
- `oms-core/src/main/java/org/example/common/model/Order.java` is the hand-written JPA entity
  (`@SuperBuilder(toBuilder = true)`, `@Jacksonized`). Its enums (`State`, `TimeInForce`, …) are also
  hand-written in that package; only `org.example.common.model.{cmd,query,msg}` are generated (P-02).
- `rejectReason` is a plain `String` column (changeset `005-order-reject-reason.yaml`).
- JSON columns already exist: `OrderEvent.transaction`, `OrderEvent.orderSnapshot`,
  `OrderEvent.changes` and `OutboxMessage.order_payload` use `@JdbcTypeCode(SqlTypes.JSON)` with
  `columnDefinition = "jsonb"`.
- The order snapshot and outbox payload are the `Order` serialized by Hibernate's JSON mapper, so a
  new entity field appears in them without further code.
- Event schema version: `OrderEventSchemaVersion.CURRENT = 1`. Additive fields so far (for example
  `pendingOrderQty`/`pendingPrice` in 024) were added without a bump, since an old snapshot simply
  lacks the field (`architecture/concepts/state-store.md`).
- Latest changeset: `025-drop-tif-timestamp.yaml`; the new one is **026**. Changesets carry no
  context, so the replica is migrated too (SPEC-0052).

**Who writes refusals today.**
- `service/lifecycle/LifecycleAction.java`: each action has a `ReasonEffect` (`SET` for REJECT,
  CANCEL_REJECT, REPLACE_REJECT; `CLEAR` for CANCEL_REQUEST, CANCEL_CLIENT, REPLACE_REQUEST; `NONE`
  otherwise, including EXPIRE).
- `service/lifecycle/tasks/ApplyLifecycleActionTask.java` applies it: `SET` writes the command's
  reason (context key `REASON`, put by `OrderLifecycleCommandProcessor:157` from the command's
  `text`), truncated to 255 (`MAX_REASON_LENGTH`).
- `service/tree/PendingRequestResolver.java` resolves a client order's pending cancel or replace once
  its market orders have answered. It writes `rejectReason` itself: "Market orders still open: …",
  "Nothing left to cancel" (CXL_REJ), "A market order refused the replace" (REPLACE_REJ), and clears
  it on a resolved cancel.
- `service/tree/FanOutToChildrenTask.java` clears a market order's `rejectReason` when it fans a
  request out to it.
- Expiry (`service/endofday/OrderExpiryService`) dispatches `OrderExpireCmd` with the SPEC-0093
  reason as `text`; it runs through the lifecycle pipeline as `EXPIRE`, so the reason reaches the
  context under `REASON` and is dropped there (`NONE`).

**Outbound.**
- `mapper/OrderMessageMapper.java` (oms-core) builds the Avro `OrderMessage` field by field.
- `mapper/QueryOrderDtoMapper.java` (MapStruct, `unmappedTargetPolicy = IGNORE`) builds the query
  `OrderDto` (`oms-query-api.yml`, schema `OrderDto`, around line 1158).
- `mapper/OrderMapper.java` maps the command `Order` to the entity and lists every OMS-owned target
  as ignored.
- `service/MetamodelService.java` lists the order's fields to oms-ui by reflection over `Order`.
- oms-streaming-service maps `OrderMessage` (`mapper/OrderMessageMapper.java`) and the query
  `OrderDto` (`KafkaEventStreamProvider#convertQueryDtoToOrderDto`) into its own
  `model/OrderDto.java`. It lists fields in `service/MetadataService.java`; `StreamedFieldsTest`
  keeps `OrderDto` in step with `oms-ui/frontend/src/config/streamedFields.json`.
- oms-ui:
  - `types/streaming.ts` (order type);
  - `services/ColumnConfigService.ts` (column definitions by field type and name);
  - `components/DetailPanel.tsx` (field groups) and `components/FieldValue.tsx` (`formatFieldValue`).

Knowledge base read:
- `domain/model/order.md`, `domain/model/domain-model.md`;
- `domain/concepts/order-lifecycle.md`;
- `capabilities/order-expiry-and-close.md`, `capabilities/functional-requirements/FR-012-expose-reject-reason.md`;
- `architecture/concepts/state-store.md`.

## Approach

**One value type, one helper, one column.**
- `org.example.common.model.OrderNotice` (oms-core, hand-written, beside `Order`):
  `public record OrderNotice(String type, NoticeSeverity severity, String text, Instant time)`.
- `org.example.common.model.NoticeSeverity`: `INFO, WARNING, ERROR`.
- `Order` gains:
  ```java
  /** What the OMS has to say about the order, oldest first (SPEC-0094). Never the client's text. */
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(columnDefinition = "jsonb")
  private List<OrderNotice> notices;
  ```
  null and empty both mean no notices; nothing writes an empty list to the database.
- `org.example.oms.service.notice.OrderNotices`, a small static helper:
  - type constants `EXPIRY`, `VENUE_REJECT`, `CANCEL_REJECT`, `REPLACE_REJECT`;
  - `MAX_NOTICES = 50` and `MAX_TEXT_LENGTH = 255`;
  - `static List<OrderNotice> append(List<OrderNotice> current, String type, NoticeSeverity severity, String text, Instant time)`.
    It returns a new list (never mutates the entity's), truncates the text to 255, and drops the
    oldest when over 50;
  - `static List<OrderNotice> orEmpty(List<OrderNotice>)` for the mappers.

**Writers.**
- `LifecycleAction` gains a nullable `NoticeKind notice` (a nested record: `type`, `severity`,
  `defaultText`):

  | Action | type | severity | default text (reason blank) |
  |---|---|---|---|
  | REJECT | `VENUE_REJECT` | `ERROR` | "Order rejected" |
  | CANCEL_REJECT | `CANCEL_REJECT` | `WARNING` | "Cancel rejected" |
  | REPLACE_REJECT | `REPLACE_REJECT` | `WARNING` | "Replace rejected" |
  | EXPIRE | `EXPIRY` | `INFO` | "Order expired" |
  | all others | none | | |

- `ApplyLifecycleActionTask`, after the `ReasonEffect` switch: if `action.getNotice() != null`, it
  appends a notice with the context's `REASON` (or the default text when blank), timed at the same
  `Instant` it stamps as `transactTime`.
  - This also covers EXPIRE from the venue (ExecType=C) and from the OMS expiry. The OMS expiry text
    is SPEC-0093's reason, which gives AC-1 and AC-2 with no change to `OrderExpiryService`.
  - `transactTime` currently uses `Instant.now()`; the notice reuses that one value.
- `PendingRequestResolver`: at each of its three `rejectReason(...)` writes it also sets
  `notices(OrderNotices.append(client.getNotices(), CANCEL_REJECT | REPLACE_REJECT, WARNING, <same text>, now))`.
  `now` is the instant it already stamps on the resolved order.
- `CLEAR` effects and `FanOutToChildrenTask` do not touch notices (AC-4: history is kept).

**Outbound mapping.**
- oms-core `OrderMessageMapper`:
  `.setNotices(orEmpty(order.getNotices()).stream().map(n -> new org.example.common.model.msg.OrderNotice(n.type(), NoticeSeverity.valueOf(n.severity().name()), n.text(), n.time())).toList())`.
  It always sets a list, empty when there are none (AC-6).
- `QueryOrderDtoMapper`: an explicit `default List<org.example.common.model.query.OrderNotice> mapNotices(List<OrderNotice>)`
  plus `@Mapping(target = "notices", source = "notices", qualifiedByName = "notices")`. It returns
  an empty list for null, and maps `Instant` to `OffsetDateTime` UTC like the other times.
- `OrderMapper.toOrder`: `@Mapping(target = "notices", ignore = true)` (a client cannot send notices).
- `MetamodelService`: `notices` is reported with type `"notices"`, `sortable = false`, no filter
  operations. It is a collection, so neither sorting nor `OrderSpecifications` can use it.
- oms-streaming-service:
  - `OrderDto` gains `List<Notice> notices`, with the nested `record Notice(String type, String severity, String text, Instant time)`;
  - both mappers fill it, empty when none;
  - `MetadataService` lists `field("notices", "Notices", "What the OMS recorded about the order: expiry, refusals", false, false)`;
  - `streamedFields.json` gains `"notices"`.
- oms-ui:
  - `types/streaming.ts`: `export interface OrderNotice { type: string; severity: 'INFO' | 'WARNING' | 'ERROR'; text: string; time: string }`,
    and `notices?: OrderNotice[] | null` on the order;
  - `ColumnConfigService`: for `field.name === 'notices'`, header "Notices", a `valueFormatter`
    giving the latest notice's text (`''` when none), and `sortable: false`, `filter: false`;
  - `FieldValue.tsx` (`formatFieldValue`): `notices` renders a list, one row per notice: local time,
    a severity badge (class `notice-INFO|WARNING|ERROR`), type, text. "None" when empty;
  - `DetailPanel.tsx`: a new group `notices: { title: 'Notices', icon: <an existing icon>, fields: ['notices'] }`
    after Status, and the label `notices: 'Notices'`.

**Contract description fixes (AC-9):** see Contract Changes.

```mermaid
sequenceDiagram
  participant Src as Venue / OrderExpiryService / PendingRequestResolver
  participant P as Lifecycle pipeline
  participant A as ApplyLifecycleActionTask
  participant E as OrderEventAppender
  participant O as Outbox → orders topic
  Src->>P: OrderRejectCmd / OrderCancelRejectCmd / OrderExpireCmd (text)
  P->>A: action + REASON
  A->>A: rejectReason per ReasonEffect; notices += NoticeKind(reason)
  A->>E: order (with notices) → event + snapshot
  E->>O: OrderMessage(notices)
```

## Contract Changes

All additive (P-04).

**Avro, new file `oms-contracts/src/main/avro/NoticeSeverity.avsc`:**
```json
{
  "namespace": "org.example.common.model.msg",
  "type": "enum",
  "name": "NoticeSeverity",
  "doc": "How serious an order notice is (SPEC-0094).",
  "symbols": ["INFO", "WARNING", "ERROR"]
}
```

**Avro, new file `oms-contracts/src/main/avro/OrderNotice.avsc`:**
```json
{
  "namespace": "org.example.common.model.msg",
  "type": "record",
  "name": "OrderNotice",
  "doc": "Something the OMS recorded about an order (SPEC-0094): an expiry, a refusal. Never the client's text.",
  "fields": [
    {"name": "type", "type": "string", "doc": "What it is about, e.g. EXPIRY, VENUE_REJECT, CANCEL_REJECT, REPLACE_REJECT. A free code: new kinds need no schema change."},
    {"name": "severity", "type": "org.example.common.model.msg.NoticeSeverity"},
    {"name": "text", "type": "string", "doc": "Human-readable message, at most 255 characters."},
    {"name": "time", "type": {"type": "long", "logicalType": "timestamp-millis"}, "doc": "When the OMS recorded it."}
  ]
}
```

**Avro, `OrderMessage.avsc`, a new last field:**
```json
{
  "doc": "What the OMS recorded about the order, oldest first, at most 50 (SPEC-0094). Empty when there is nothing; null from producers before SPEC-0094.",
  "name": "notices",
  "type": ["null", {"type": "array", "items": "org.example.common.model.msg.OrderNotice"}],
  "default": null
}
```
- Backward and forward compatible: it's an optional union with a null default, and the new types
  are only reachable from it. `OrderMessageCompatibilityTest` checks it against its baseline.
- The new `.avsc` files must be compiled before `OrderMessage.avsc`. The Avro plugin resolves named
  types across the source directory, as it already does for `CancelState` and the other referenced
  enums. Clean-build oms-contracts after the change (memory: embedded schemas go stale
  incrementally).
- Schema registration: `OrderMessage`'s subject gets a compatible new version. `registerSchemas`
  checks compatibility before registering.

**OpenAPI, `oms-query-api.yml`:**
- New schemas under `components.schemas`:
  ```yaml
  NoticeSeverity:
    type: string
    enum: [INFO, WARNING, ERROR]
    description: How serious an order notice is (SPEC-0094).
  OrderNotice:
    type: object
    description: Something the OMS recorded about an order (SPEC-0094), such as an expiry or a refusal. Never the client's text.
    required: [type, severity, text, time]
    properties:
      type:
        type: string
        description: What it is about, e.g. EXPIRY, VENUE_REJECT, CANCEL_REJECT, REPLACE_REJECT. A free code; new kinds need no contract change.
      severity:
        $ref: '#/components/schemas/NoticeSeverity'
      text:
        type: string
        maxLength: 255
      time:
        type: string
        format: date-time
  ```
- On `OrderDto`, after `rejectReason`:
  ```yaml
  notices:
    type: array
    description: What the OMS recorded about the order, oldest first, at most 50 (SPEC-0094). Empty when there is nothing. Returned, not searchable.
    items:
      $ref: '#/components/schemas/OrderNotice'
  ```
- Description fixes (AC-9), with no schema change:
  - `OrderDto.expireTime` becomes "When the order may be expired, set on every order from its time
    in force (SPEC-0089): the next end-of-day cutoff for DAY, the client's expireTime for
    GOOD_TILL_DATE, the receipt time for IOC and FOK. GOOD_TILL_CANCEL is refused (SPEC-0093)."
    This removes "oms.expiry.gtc-max-days";
  - `oms-cmd-api.yml`: both `timeInForce` properties wrap `schema.yml#/components/schemas/TimeInForce`
    in `allOf` with their own description. The order's (line ~524, "Time in force") becomes "Time
    in force. GOOD_TILL_CANCEL is refused (SPEC-0093): use GOOD_TILL_DATE with an expireTime." The
    placement's (line ~278) appends the same sentence. The enum in `schema.yml` keeps its values.

Generated classes that change:
- `org.example.common.model.msg.{OrderMessage, OrderNotice, NoticeSeverity}`;
- `org.example.common.model.query.{OrderDto, OrderNotice, NoticeSeverity}`.

The command models are unchanged.

## Data & Persistence

New changelog `oms-core/src/main/resources/db/changelog/026-order-notices.yaml`, included from
`db.changelog-master.yaml` after 025:
```yaml
databaseChangeLog:
  # SPEC-0094: what the OMS records about an order (expiry, refusals) as a jsonb list.
  # Nullable, no backfill: existing orders have no notices. No context: the replica is migrated too.
  - changeSet:
      id: 026-tag-before-order-notices
      author: oms
      changes:
        - tagDatabase:
            tag: before-026-order-notices
  - changeSet:
      id: 026-orders-notices
      author: oms
      changes:
        - addColumn:
            tableName: orders
            columns:
              - column:
                  name: notices
                  type: jsonb
      rollback:
        - dropColumn:
            tableName: orders
            columnName: notices
```
- No index: the column is returned, not searched. No backfill.
- `ddl-auto: validate` passes because the entity's `columnDefinition = "jsonb"` matches.
- Snapshots: `order_events.order_snapshot` and `outbox_message.order_payload` carry `notices`
  automatically. Old snapshots lack it and decode to null. That is an additive JSON change, so
  `OrderEventSchemaVersion` stays 1, as for 024. The golden-fixture test (`StoredEventDecoder`)
  keeps passing, because the old fixtures have no field and `@JsonIgnoreProperties(ignoreUnknown)`
  is already on `Order`.
- Concurrency: notices are part of the order row, written in the same transaction as the event. The
  `(order_id, version)` optimistic lock (P-08) covers them; a lost append is impossible because a
  concurrent writer's version conflict fails the whole write.

## Events & Messaging

- No new event types. The notice is written by the same event that writes the refusal or expiry
  (REJ, CXL_REJ, REPLACE_REJ, EXP). That event's `changes` JSON lists `notices` from/to, because the
  diff covers every entity field.
- `OrderMessage` on the orders topic carries `notices` on every publish: the full list, as it does
  for every other field (a state snapshot, not a delta). It goes through the outbox, unchanged.
- Idempotency: a duplicate command (same `commandId`) is deduplicated before the pipeline, so it
  cannot append a second notice. Consumers already treat `OrderMessage` as a state snapshot keyed by
  `eventId`, so a redelivery replaces the row with an identical one.
- mission-control and oms-exchange-simulator consume `OrderMessage`. The registry resolves the
  writer schema and their reader schemas ignore the new field (no code change; exchange-simulator
  rebuilds against the contracts jar).

## Domain, State & Orchestration

- No state machine change, no new transitions, no new validation, no new error responses.
- Task pipeline: the change sits in `ApplyLifecycleActionTask` (order 300), which already applies
  the action. No new task.
- `PendingRequestResolver` keeps its decisions; it only adds the notice next to each refusal it
  already writes.
- `LifecycleAction` gains a fifth constructor argument (`NoticeKind`, nullable), per the table in
  Approach.

## Alternatives & Decisions

- **Decision: a jsonb list on `orders`, not a child table.** A separate `order_notices` table was
  considered and rejected:
  - it would need its own entity, repository, fetch strategy, and a join or second query on every
    read path (query API, snapshot, outbox);
  - the event snapshot would no longer be the whole order.

  The requester asked for jsonb. Notices are read only with their order and never searched (out of
  scope), which is exactly when a jsonb column is the simpler choice.
- **Decision: `type` is a string, `severity` an enum** (proposal open question, approved).
- **Decision: the entity's notice type is hand-written** (`org.example.common.model.OrderNotice`),
  as all entity-side types are (`State`, `TimeInForce`, `Order`). Using the generated
  `query.OrderNotice` or `msg.OrderNotice` in the entity was rejected: it would tie the database JSON
  shape to an API's generated class (Avro records also do not serialize cleanly with Jackson).
- **Decision: notices come from `LifecycleAction` metadata, not from each processor.** This is the
  same pattern as `ReasonEffect`: one table says what each action does, and one task applies it. The
  alternative, a notice task per processor or in `OrderExpiryService`, would scatter the rule.
  Expiry would then also miss venue-reported expiries.
- **Decision: a notice is written even when the reason is blank**, with a default text. A refusal
  without words is still a refusal worth recording, whereas `rejectReason` stays null in that case
  (unchanged).
- **Decision: the cap is 50, dropping the oldest, and texts are cut at 255** (proposal, approved).
- **Decision: no event schema version bump.** It's an additive JSON field, the same as earlier
  additive fields; see Data & Persistence.
- No new dependency and no build change (P-17). Hibernate's JSON mapping and the Avro and OpenAPI
  generators are already in use.

## Risks & Mitigations

- **The Avro plugin compile order for the new named types.** If `OrderMessage.avsc` is parsed before
  `OrderNotice.avsc`, generation fails loudly at build time, never at runtime. The fix is to inline
  the record and enum definitions in `OrderMessage`'s field instead. A clean oms-contracts build
  proves it either way.
- **Hibernate JSON mapping of `List<OrderNotice>` with records.** Hibernate's Jackson-based format
  mapper handles records and `Instant`, as the snapshot already shows for `Order`. An integration
  test reads a notice back from the database (AC-1).
- **Mutating a shared list.** `OrderNotices.append` always copies, so `LoadedOrders` and the
  `toBuilder` copies never share a mutated list.
- **oms-ui showing `[object Object]`.** `notices` is handled by name in both the column config and
  `formatFieldValue`, and each has a test (AC-8). `DetailPanel.gridParity.test.tsx` is rerun.
- **Payload size.** At most 50 × about 300 bytes per order, about 15 KB worst case per message. A
  typical order has 0–3 notices.
- **The query blotter offering a sort or filter on `notices`.** The metamodel marks it neither
  sortable nor filterable, and `MetamodelServiceTest` asserts it.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `EndOfDayIntegrationTest#pollExpiryWritesNotice` | A GTD order past its expire time, expired by `expireDue`. The persisted order, the query API (`GET /api/query/orders/{id}`), and the `OrderMessage` consumed from the orders topic with that EXP event's `eventId` each have exactly one notice: `EXPIRY` / `INFO`, text equal to the EXP event's `OrderExpireCmd.text`, time not null. `text` is unchanged. |
| AC-1 | unit | `ApplyLifecycleActionTaskTest#expireAppendsExpiryNotice` (new) | EXPIRE with a reason gives one `EXPIRY`/`INFO` notice with that text, and `rejectReason` is untouched. |
| AC-2 | integration | `EndOfDayIntegrationTest#endOfDayExpiryWritesNotice` | A LIVE DAY order expired by `EndOfDayService.run(cutoff)` has an `EXPIRY`/`INFO` notice with "DAY order expired at end of day". An order whose expire_time was set null via JDBC, expired by the poll, has "… no expire time". |
| AC-3 | integration | `ExchangeWorkflowIntegrationTest#rejectWritesVenueRejectNotice` | An unknown-symbol order rejected by the simulator has `rejectReason` "Unknown symbol …" and one `VENUE_REJECT`/`ERROR` notice with the same text. Client `text` unchanged. |
| AC-3 | unit | `ApplyLifecycleActionTaskTest#rejectAppendsVenueRejectNotice` | REJECT with "Unknown symbol ZZZZ": rejectReason and notice set, `text` kept. Blank reason: notice "Order rejected", rejectReason null. |
| AC-4 | unit | `OrderLifecycleCommandProcessorTest#cancelRejectsKeepNoticeHistory` | Cancel reject "Too late to cancel", then a cancel request, then a cancel reject "Still too late": rejectReason "Still too late", two `CANCEL_REJECT`/`WARNING` notices in order, and the cancel request in between removed none. |
| AC-4 | integration | `OrderLifecycleIntegrationTest#cancelRejectsKeepNoticeHistory` | The same sequence through the command API and the database. |
| AC-5 | unit | `PendingRequestResolverTest#refusedReplaceWritesNotice`, `#refusedCancelWritesNotice` | The resolved client order has a `REPLACE_REJECT` / `CANCEL_REJECT` `WARNING` notice equal to its `rejectReason`. A resolved cancel (CXL) adds none. |
| AC-5 | integration | `ClientReplaceIntegrationTest#refusedReplaceWritesNoticeOnClientOrder` | A market order refuses the replace; the client order has the `REPLACE_REJECT` notice. |
| AC-6 | unit | `OrderMessageMapperTest#noticesEmptyWhenNone`, `#noticesMapped` (oms-core, new or existing class) | A null entity list gives an empty Avro list; a notice maps field by field. |
| AC-6 | unit | `QueryOrderDtoMapperTest#noticesEmptyWhenNone`, `#noticesMapped` (new) | Same for the query DTO, with time as UTC `OffsetDateTime`. |
| AC-6 | contract | `OrderMessageCompatibilityTest` (existing) | The new `OrderMessage` is backward compatible with the baseline. |
| AC-6 | build | `spec verify` (`./gradlew check` in oms-contracts and every impacted module) | All consumers build and pass. |
| AC-6 | unit | `MetamodelServiceTest#noticesNotSortableOrFilterable` | The metamodel lists `notices`, not sortable, with no filter operations. |
| AC-7 | unit | `ApplyLifecycleActionTaskTest#longReasonTruncatedInNotice`; `OrderNoticesTest#capsAtFiftyDroppingOldest`, `#truncatesTo255`, `#appendCopies` | A 300-character reason gives a 255-character notice text and the reject applies. Fifty-one appends keep the latest 50. The input list is not mutated. |
| AC-8 | unit (oms-ui) | `ColumnConfigService.test.ts` › "notices column shows the latest notice text" | Header "Notices", the latest text shown, '' when none or null, not sortable or filterable. |
| AC-8 | unit (oms-ui) | `DetailPanel.test.tsx` › "lists every notice", "shows none without notices" | Each notice's time, severity, type and text are rendered; no error and "None" when empty or missing. |
| AC-8 | unit (streaming) | `OrderMessageMapperTest#mapsNotices` (oms-streaming-service), `KafkaEventStreamProviderTest#convertsQueryNotices`, `StreamedFieldsTest` (existing), `MetadataServiceTest#listsNotices` | The streaming DTO carries notices from both sources (empty when none), streamedFields.json and OrderDto agree, and the metadata lists the field. |
| AC-9 | contract | `ContractDescriptionsTest#expireTimeDescriptionHasNoGtcMaxDays`, `#timeInForceSaysGoodTillCancelRefused` (new, oms-contracts) | It reads the YAML: `OrderDto.expireTime.description` doesn't contain "gtc-max-days"; the command API's TimeInForce description contains "GOOD_TILL_CANCEL is refused". |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | New .avsc files and OpenAPI schemas only under oms-contracts/src/main |
| P-02 | Specification before code, generated models only | comply | Contracts change first (plan T-1), then regenerate. Only entity-side types (`OrderNotice`, `NoticeSeverity` in org.example.common.model) are hand-written, like `State` and `Order` |
| P-03 | Never edit generated code | comply | Nothing under build/generated is touched |
| P-04 | Contracts evolve compatibly | comply | Additive optional Avro field with a null default and new named types; additive OpenAPI property and schemas; description-only edits. OrderMessageCompatibilityTest guards it |
| P-05 | Every state change is recorded in the event log | comply | Notices change only within an existing lifecycle or resolver event (REJ, CXL_REJ, REPLACE_REJ, EXP), whose snapshot and `changes` include them |
| P-06 | Kafka only through the transactional outbox | comply | OrderMessage still published only through the outbox; no new producer |
| P-07 | Schema changes through new Liquibase changesets | comply | New 026-order-notices.yaml; no applied changeset edited |
| P-08 | Concurrency and idempotency are explicit | comply | Notices are written under the order's (order_id, version) optimistic lock in the same transaction; duplicate commands are deduped by commandId before they can append |
| P-09 | Commands and queries stay separate | comply | The command path writes notices; the query API only returns them through QueryOrderDtoMapper; no shared new model |
| P-10 | State transitions go through the state machine and task pipeline | comply | Written in ApplyLifecycleActionTask (pipeline) and PendingRequestResolver (already in the tree pipeline); no transitions added |
| P-11 | Layering and conventions | comply | Value type beside the entity, helper in service.notice, mappers in mapper/; Lombok/MapStruct as elsewhere |
| P-12 | Jackson 3 only | comply | No com.fasterxml.jackson.databind import added; the record needs no annotations; Hibernate's JSON mapping as for snapshots |
| P-13 | Errors and validation follow the framework specs | n/a | No new validation or error response |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a named test in the Test Strategy table; each is written failing first |
| P-15 | Observability | comply | ApplyLifecycleActionTask's existing INFO line gains the appended notice type; no new metric needed |
| P-16 | Security | comply | Notices are OMS-written only (OrderMapper ignores them on create, so a client cannot inject one); UI renders text as text (React escaping) |
| P-17 | Simplicity and dependencies | comply | One column, one record, one helper; no new dependency or build change |
| P-18 | Modules build standalone | comply | Each module consumes oms-contracts as before; spec verify runs every impacted module's check |
| P-19 | Documentation follows behaviour | comply | KB pages listed below updated in this ticket |

## Knowledge Base Updates

- `domain/model/order.md`: the `notices` field (shape, types, severities, cap, who writes it),
  next to `rejectReason`.
- `domain/model/domain-model.md`: the Order entity's field list gains `notices` (jsonb).
- `domain/concepts/order-lifecycle.md`:
  - refusals (§4.5, cancel/replace rejects): each also appends a notice;
  - expiry (§4.10): writes an `EXPIRY` notice.
- `capabilities/order-expiry-and-close.md`: the expiry reason is now visible on the order as a
  notice. This replaces "only on the EXP event".
- `capabilities/functional-requirements/FR-012-expose-reject-reason.md`: notices keep the refusal
  history; `rejectReason` stays the latest.
- `ui/` order detail and blotter page (the one documenting DetailPanel groups and columns): the
  Notices section and column.
