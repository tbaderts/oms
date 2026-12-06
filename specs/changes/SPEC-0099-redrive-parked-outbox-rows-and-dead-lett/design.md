# Design — SPEC-0099: Redrive parked outbox rows and dead letters

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Order of work.** This ticket follows SPEC-0107 → 0106 → 0108 → 0109 → 0111 → 0102 → 0103 →
0104 → 0097 → 0098 in oms-core (batch brief, 2026-12-05). It is designed against the code as it
will be once those are done. Where it relies on their outcome, the dependency is listed under
**Assumptions about earlier tickets** at the end of this section.

**Outbox parking today (SPEC-0077).**
- `oms-core/.../service/OutboxRelay.java` drains the outbox. A non-retryable failure, or a
  retryable one past `kafka.error-policy.retry-for`, goes to `OutboxDeadLetterPublisher`, which
  writes `<topic>.oms-core.DLT`. Then `OutboxMessage.park(topic, error, now)` sets `parked_at` and
  `dead_letter_topic` and clears `next_attempt_at`. If the dead-letter topic refuses the record, it
  parks with `dead_letter_topic = null`.
- `OutboxRepository.claimPending` never claims a row whose aggregate (same `topic` and
  `aggregate_id`) has a parked row or a row in back-off. So a parked row is never claimed or locked
  by the relay, and the rows behind it stay held.
- Changelog `020-outbox-dead-letter.yaml` parked the rows that had `attempts >= 10` before
  SPEC-0077. Those rows have no dead letter.
- `OutboxNudge.afterCommit()` asks the relay to drain once the current transaction commits. On a
  non-leader instance the nudge does nothing, and the leader's 200 ms poll picks the row up.

**Command dead letters today.**
- `config/KafkaConsumerConfig.commandErrorHandler` uses a `DeadLetterPublishingRecoverer` on the
  `deadLetterTemplate` (`KafkaTemplate<String, byte[]>`: String key, raw value bytes). It routes a
  failed command record to `commands.oms-core.DLT` (`DeadLetters.topicFor`) on the same partition,
  with the original bytes and the `kafka_dlt-*` headers, plus `dlt-source` and `dlt-service`.
- `config/CommandListener` decodes the record and dispatches it. Duplicates are refused and
  acknowledged:
  - lifecycle commands and fills by `commandId` (FR-010);
  - creates by `(sessionId, clOrdId)`.
  Each attempt is written to `command_log` as `APPLIED`, `REFUSED` or `FAILED`.

**Operator API today (SPEC-0075).**
- `api/AdminController` (tag Admin of `oms-query-api.yml`, `/api/query/admin/**`,
  `@Profile("!query")`) is read-only. It uses:
  - `admin/OutboxInspector`, which derives STUCK / HELD / PENDING from `parked_at`;
  - `admin/DeadLetterReader`, which reads DLT topics with a group-less, bounded consumer, under an
    8 s `DEADLINE`.
- Errors are problem details from `api/GlobalExceptionHandler`:
  - `AdminNotFoundException` → 404 `urn:oms:error:not-found`;
  - `DeadLetterUnavailableException` → 503 `urn:oms:error:kafka-unavailable`;
  - `IllegalArgumentException` → 400.
- oms-ui shows these in `components/OutboxView.tsx` and `components/DeadLetterView.tsx`, with
  their `*.test.tsx`. The calls are in `services/OMSApiService.ts`.

**Closest examples followed.**
- The controller: `AdminController` and `CommandController` (thin, `@Profile("!query")`).
- The DLT read: `DeadLetterReader` (bounded, group-less).
- The send: `OutboxDeadLetterPublisher` → `DeadLetterSender` → `MessagePublisher`. A component
  outside the relay sends raw bytes through an interface that `MessagePublisher` implements, so it
  never touches `KafkaTemplate` itself.
- The tests:
  - `OutboxDeadLetterIntegrationTest`, which parks a row by making `MessagePublisher.publishAsync`
    fail for one order;
  - `CommandDeadLetterIntegrationTest`;
  - `DuplicateCommandIntegrationTest`;
  - `QueryProfileIntegrationTest`;
  - `AdminControllerWebMvcTest`.

**KB read:**
- `capabilities/event-publication.md`
- `FR-024-retry-failed-publication.md`
- `NFR-005-dead-letter-failed-commands.md`
- `domain/model/outbox-message.md`
- `architecture/patterns/kafka-messaging.md`
- `ui/admin-ui.md` §9
- `framework/exception-handling.md`

**Assumptions about earlier tickets** (stated so the plan and verify can check them):
- **A1 — SPEC-0097:**
  - oms-core is an OAuth2 resource server, and every `/api/command/**` request without a valid
    bearer token is answered 401 by the security filter chain before any controller runs.
  - The principal name written to `command_log.principal` is available to a controller from the
    `Authentication` / `Jwt`. This design uses SPEC-0097's helper for that and calls it
    `CurrentPrincipal`. If 0097 names it differently, its name is used.
  - The tests have a way to send a valid token: spring-security-test `jwt()` for MockMvc, and a
    test issuer or token helper for the integration tests.
- **A2 — SPEC-0098:**
  - Authorization of the Admin operations is a rule in oms-core's security configuration that
    requires role `oms-ops` and answers 403 `urn:oms:error:forbidden`.
  - The brief says 0099 should assume that 0098's role rules exist. This ticket therefore **adds
    its two paths to that rule**: one matcher line, `/api/command/admin/**` → `oms-ops`.
  - The test class 0098 created for the Admin rule gets cases for the redrive paths. 0098's AC-5
    already says the redrive operations are "covered the same way" if they exist.
- **A3 — SPEC-0107:**
  - `DeadLetters`, `DeadLetterMetrics` and `ErrorClassifier` live in the library package
    `org.example.kafka.errors`.
  - The per-service wiring stays in oms-core and keeps its names: `KafkaConsumerConfig`
    (`deadLetterTemplate`), `DeadLetterSender` and `OutboxDeadLetterPublisher`.
  - This design imports `DeadLetters` from wherever 0107 put it.
- **A4 — SPEC-0109:**
  - An ArchUnit P-06 test allows `KafkaTemplate` / `MessagePublisher` only in `OutboxRelay`,
    `MessagePublisher`, the Kafka configuration and the Kafka error-policy classes.
  - A P-09 test forbids the command controller from depending on query models, and the query side
    from depending on command machinery.
  - A P-11 test forbids controllers from depending on repositories.
  - This design keeps all of them green without changing their allowed sets. See P-06 below for
    why that is still declared an exception.
- **A5 — SPEC-0106 / 0108:**
  - Their registry covers the command types of `POST /api/command/execute`. The redrive endpoints
    are not command types and do not go through the registry.
  - A redriven command is consumed by the normal `CommandListener`, which by then dispatches
    through the registry.
  - Nothing in this ticket depends on the registry's API.
- **A6 — SPEC-0102 / 0103 / 0104:**
  - A redriven command is validated, limit-checked and session-checked like any command.
  - It may therefore be refused now, for example because its venue's session is closed. That is
    the normal outcome for a refused command, recorded as `REFUSED` in `command_log`.
  - The AC-4 / AC-5 test uses a fill for a live order, which those tickets do not gate.

## Approach

Two independent admin actions go in a new controller in the **command** API. Both are audited by
one small component.

```mermaid
sequenceDiagram
    participant UI as oms-ui (Outbox / Dead letters tab)
    participant RC as RedriveController (/api/command/admin, !query)
    participant OS as OutboxRedriveService
    participant CS as CommandRedriveService
    participant AU as RedriveAudit
    participant DB as outbox table
    participant R as OutboxRelay
    participant DLR as DeadLetterReader
    participant MP as MessagePublisher (as CommandRedriveSender)
    participant K as Kafka

    UI->>RC: POST /outbox/messages/{id}/redrive (Bearer, oms-ops)
    RC->>OS: redrive(id, principal)
    OS->>DB: UPDATE … SET attempts=0, first_failed_at/next_attempt_at/parked_at/dead_letter_topic=NULL WHERE id=? AND parked_at IS NOT NULL
    OS-->>AU: outcome (REDRIVEN / NOT_FOUND / NOT_PARKED)
    OS->>R: OutboxNudge.afterCommit() → drain
    R->>K: publish row, then held rows, in order (normal error policy)

    UI->>RC: POST /dead-letters/{topic}/records/{partition}/{offset}/redrive
    RC->>CS: redrive(topic, partition, offset, principal)
    CS->>DLR: rawRecord(topic, partition, offset)  (bounded, group-less)
    CS->>MP: send(ProducerRecord(commands, key, value, headers'))
    MP->>K: deadLetterTemplate.send → RecordMetadata
    CS-->>AU: outcome
    K-->>RC: CommandListener consumes it as any command (APPLIED / REFUSED / FAILED)
```

### Mapping of the proposal's What-Changes bullets

| What changes | Where |
|---|---|
| Redrive a parked outbox message | `oms-core/.../admin/OutboxRedriveService` (new) and `OutboxRepository.unpark(id)` (new `@Modifying` query); publication stays in `OutboxRelay` |
| Redrive a dead-lettered command | `oms-core/.../admin/CommandRedriveService` (new), `DeadLetterReader.rawRecord(...)` (new method), `CommandRedriveSender` (new interface in `org.example.oms.kafka`), implemented by `MessagePublisher` |
| Two mutating endpoints in the contract, command service only | `oms-contracts/src/main/openapi/oms-cmd-api.yml`: two paths, tag `Redrive`, under the command API's `/api/command` base. The generated interface is `org.example.common.api.RedriveApi`. `oms-core/.../api/RedriveController` (new, `@Profile("!query")`, `@RequestMapping("/api/command")`) |
| Audit: log line and counter | `oms-core/.../admin/RedriveAudit` (new): one INFO line per call, and counter `oms.admin.redrive{kind,outcome}` |
| Role restriction | the SPEC-0098 security rule gains the matcher `/api/command/admin/**` → `oms-ops` (A2) |
| oms-ui Redrive buttons | `OMSApiService.redriveOutboxMessage` / `redriveDeadLetter`, `OutboxView` (STUCK detail), `DeadLetterView` (detail of a `commands.oms-core.DLT` record), `types.ts` |
| KB wording | see Knowledge Base Updates |

### Outbox redrive, step by step (`OutboxRedriveService.redrive(long id, String principal)`, `@Transactional`)

1. `int changed = outboxRepository.unpark(id)`. One conditional update, atomic in the database:

   ```java
   @Modifying
   @Query("""
       UPDATE OutboxMessage o
          SET o.attempts = 0, o.firstFailedAt = NULL, o.nextAttemptAt = NULL,
              o.parkedAt = NULL, o.deadLetterTopic = NULL
        WHERE o.id = :id AND o.parkedAt IS NOT NULL""")
   int unpark(@Param("id") long id);
   ```

   - `last_error` is kept: the detail view still shows why the row was parked until it is
     published.
   - The previous `dead_letter_topic` and `parked_at` are read first (`findById`) and go into the
     audit line, so the history lives in the logs. The outbox has no history columns.
2. If `changed == 1`:
   - register `outboxNudge.afterCommit()`;
   - return `OutboxRedriveResult` with `outboxId`, `topic`, `key` (aggregate id), `aggregateVersion`
     and `heldBehind`. `heldBehind` is the number of rows of the same topic and key with a higher id
     that are not parked, counted in the same transaction. It is informational, for the UI message.
3. If `changed == 0`:
   - when `outboxRepository.existsById(id)`, throw `OutboxNotParkedException` (409);
   - otherwise throw `AdminNotFoundException` (404, "No outbox message {id} (it may have been
     published)").
   Nothing was written in either case (AC-2).
4. The relay leader claims the row on its next drain, which is the nudge or the poll within
   200 ms:
   - The row is the earliest of its aggregate, so `claimPending` returns it and the held rows
     behind it, in id (and version) order.
   - `chain()` sends them one after another under the normal error policy.
   - If the cause persists (AC-3), `recordFailure` dead-letters and parks the row again, with a new
     DLT record and a new `parked_at`. The rows behind it stay held, because the chain stops at the
     first failure.

**Why the update is race-free:** the relay never claims or locks a parked row (`claimPending`
excludes the whole aggregate). Two concurrent redrives of one id serialize on the row lock of the
`UPDATE`. The second one finds `parked_at IS NULL` and gets 409.

**Several parked rows in one aggregate.** Changelog 020's backfill can leave several parked rows in
one aggregate. Redriving any one of them is allowed. The aggregate stays held until every parked
row in it has been redriven. Order is never broken, because `claimPending` still excludes the
aggregate. The admin UI lists the parked rows oldest first, so operators redrive the earliest one
first.

### Command redrive, step by step (`CommandRedriveService.redrive(String topic, int partition, long offset, String principal)`)

1. **Topic check (422).** `topic` must equal `deadLetters.topicFor(commandTopic)`, which is
   `commands.oms-core.DLT` with `kafka.command-topic=commands`. Otherwise throw
   `NotRedrivableException("Only records of commands.oms-core.DLT can be redriven")`. This check
   comes before any Kafka call, so a wrong topic is 422 even when Kafka is down.
2. **Kafka enabled check (503).** If `kafka.enabled=false`, throw `DeadLetterUnavailableException`.
3. **Read the record (404 / 503).**
   - `deadLetterReader.rawRecord(topic, partition, offset)` returns `ConsumerRecord<byte[], byte[]>`.
   - It is a new method in `DeadLetterReader`, built from the same pieces as `records()`: a
     group-less consumer, the bounded `DEADLINE`, and `admin.describeTopics` / `listOffsets`.
   - Topic or partition not found, or `offset` outside `[earliest, latest)` → `AdminNotFoundException`.
   - Broker unreachable or deadline spent → `DeadLetterUnavailableException`.
4. **Header check (422).**
   - The record must carry `kafka_dlt-original-topic` (`KafkaHeaders.DLT_ORIGINAL_TOPIC`), and its
     value must equal `commandTopic`.
   - A missing header → `NotRedrivableException("Record has no kafka_dlt-original-topic header")`.
   - A different value → `NotRedrivableException("Original topic X is not the command topic")`.
   - The record's value must not be null.
5. **Build the record.** `ProducerRecord<String, byte[]>(originalTopic, null /* partition: by key */,
   keyAsUtf8String, valueBytes, headers')`:
   - The key bytes are decoded as UTF-8, because the command topic uses `StringSerializer` /
     `StringDeserializer` keys. The key decides the partition, so per-order ordering on `commands`
     is preserved.
   - `headers'` are the original headers minus every `kafka_dlt-*` header and minus
     `dlt-source` / `dlt-service` (`DeadLetters.HEADER_SOURCE` / `HEADER_SERVICE`). Everything else
     is kept as it was, including any trace headers.
   - One header is added: `oms-redrive-of` = `<dlt topic>/<partition>/<offset>`, as UTF-8.
6. **Send (503).**
   - `commandRedriveSender.send(record)` returns a `CompletableFuture<RecordMetadata>`. The service
     waits for it for at most `DeadLetterReader.DEADLINE`.
   - The producer is the existing `deadLetterTemplate`, whose producer timeouts come from the error
     policy.
   - On a failure or a timeout, throw `DeadLetterUnavailableException("Could not write to commands:
     …")` → 503.
7. **Answer.** Return `CommandRedriveResult`:
   - the dead-letter coordinates: `deadLetterTopic`, `deadLetterPartition`, `deadLetterOffset`;
   - where the record was written: `topic`, `partition`, `offset`;
   - the `key`.
8. **Consumption.** `CommandListener` consumes the record like any command. A fill for a live
   order:
   - the first time, is applied and logged `APPLIED` (AC-4);
   - the second time, has the same `commandId` (the Avro value is unchanged), so it is refused as a
     duplicate and logged `REFUSED`, with the event log unchanged (AC-5).

   The command log's principal is the command's own `producer` header, as for every Kafka command.
   The operator who redrove it is in the audit line.

**Why the command is produced to the topic rather than applied in-process:** the proposal decided
that a redriven command is consumed like any command. The answer needs the partition and offset it
was written to (AC-4). Applying it in-process would also bypass per-partition ordering against the
order's other commands.

### Audit (`RedriveAudit`, AC-7)

```java
public enum Kind { OUTBOX, COMMAND }
public enum Outcome { REDRIVEN, NOT_FOUND, NOT_PARKED, NOT_REDRIVABLE, UNAVAILABLE, ERROR }
void record(Kind kind, String target, Outcome outcome, String principal, String detail)
```

- **Log line.** `log.info("[redrive] kind={} target={} outcome={} principal={} {}", …)`, at INFO for
  `REDRIVEN` and WARN for everything else. One SLF4J line, with the structured fields also in the
  MDC (`redrive.kind`, `redrive.target`, `redrive.outcome`, `principal`) for the OTLP log export.
  For an outbox redrive, `detail` names `orderId`, the previous `dead_letter_topic` and
  `parked_at`.
- **Target.** For an outbox redrive it is `outbox/<id>`. For a command redrive it is
  `<dlt topic>/<partition>/<offset>`.
- **Counter.** `Counter.builder("oms.admin.redrive").tag("kind", …).tag("outcome", …)`, exported as
  `oms_admin_redrive_total{kind,outcome}`.
- **Where it is called.** Each service calls it exactly once per call, in a `try/finally` around
  the whole operation:
  - the outcome comes from the exception that leaves the service (mapping above), or `REDRIVEN`;
  - any other `RuntimeException` → `ERROR`, and it is rethrown (500 by the default handler; never
    swallowed).
  - Changed during implementation (review finding): a *successful* outbox redrive is audited after
    its transaction completes (`TransactionSynchronization.afterCompletion`): `REDRIVEN` on commit,
    `ERROR` ("not committed") on rollback, so the line never reports a reset that did not happen.
    Refusals change nothing and are audited at once. Still exactly one line per call.
- **Principal.** `RedriveController` gets it from `CurrentPrincipal` (A1) and passes it down. The
  services never read the security context, which keeps them unit-testable.
- **Calls that never reach the controller are not audited here.** A call rejected by the security
  chain (401 without a token, SPEC-0097; 403 without `oms-ops`, logged by SPEC-0098's WARN line)
  changes nothing. So does a call rejected by request binding or validation (400). AC-7's "any
  redrive call (success or refusal)" is read as: every call that reaches the redrive operation.
  AC-7's 401 clause is tested separately.

## Contract Changes

Additive, in `oms-contracts/src/main/openapi/oms-cmd-api.yml`:
- two paths, three schemas;
- `info.version` 3.7.0 → 3.8.0.

Its paths are relative to `/api/command`, as `/execute` is. The tag is **`Redrive`, not `Admin`**:
both API files generate into `org.example.common.api` in the same output directory, so a second
`Admin` tag would overwrite the query API's `AdminApi`. No Avro change.

```yaml
  /admin/outbox/messages/{id}/redrive:
    post:
      summary: Redrive a parked (stuck) outbox message
      description: >-
        Resets a parked outbox message's retry state (attempts 0; parked_at, first_failed_at,
        next_attempt_at and dead_letter_topic cleared) so the relay publishes it, then the messages
        held behind it, in order, under the normal error policy (SPEC-0099). If the cause persists it
        is dead-lettered and parked again. Requires role oms-ops (SPEC-0098). Not available on the
        read-only query service.
      operationId: redriveOutboxMessage
      tags: [Redrive]
      parameters:
        - name: id
          in: path
          required: true
          schema: { type: integer, format: int64, minimum: 1 }
      responses:
        '202':
          description: Un-parked; the relay publishes it shortly.
          content:
            application/json:
              schema: { $ref: '#/components/schemas/OutboxRedriveResult' }
        '400': { $ref: '#/components/responses/RedriveProblem' }
        '401': { $ref: '#/components/responses/RedriveProblem' }
        '403': { $ref: '#/components/responses/RedriveProblem' }
        '404':
          description: No outbox message with this id (it may have been published). urn:oms:error:not-found
          content: { application/problem+json: { schema: { type: object } } }
        '409':
          description: The message is not parked (pending or held). urn:oms:error:not-parked
          content: { application/problem+json: { schema: { type: object } } }

  /admin/dead-letters/{topic}/records/{partition}/{offset}/redrive:
    post:
      summary: Redrive a dead-lettered command back to its original topic
      description: >-
        Reads one record of commands.oms-core.DLT and writes its original key, value and non-DLT
        headers back to the topic named in its kafka_dlt-original-topic header (the command topic),
        with header oms-redrive-of = <topic>/<partition>/<offset>. oms-core then consumes it like
        any command; a repeated redrive is refused downstream as a duplicate (FR-010). The record
        stays on the dead-letter topic. Requires role oms-ops (SPEC-0098). Not available on the
        read-only query service.
      operationId: redriveDeadLetterCommand
      tags: [Redrive]
      parameters:
        - { name: topic, in: path, required: true, schema: { type: string, minLength: 1 } }
        - { name: partition, in: path, required: true, schema: { type: integer, format: int32, minimum: 0 } }
        - { name: offset, in: path, required: true, schema: { type: integer, format: int64, minimum: 0 } }
      responses:
        '200':
          description: Written to the original topic.
          content:
            application/json:
              schema: { $ref: '#/components/schemas/CommandRedriveResult' }
        '400': { $ref: '#/components/responses/RedriveProblem' }
        '401': { $ref: '#/components/responses/RedriveProblem' }
        '403': { $ref: '#/components/responses/RedriveProblem' }
        '404':
          description: No such topic, partition or offset. urn:oms:error:not-found
          content: { application/problem+json: { schema: { type: object } } }
        '422':
          description: >-
            Not redrivable: a topic other than commands.oms-core.DLT, or a record without a
            kafka_dlt-original-topic header naming the command topic. urn:oms:error:not-redrivable
          content: { application/problem+json: { schema: { type: object } } }
        '503':
          description: Kafka is unreachable or disabled; nothing was written. urn:oms:error:kafka-unavailable
          content: { application/problem+json: { schema: { type: object } } }

components:
  responses:
    RedriveProblem:
      description: Problem details (RFC 7807).
      content: { application/problem+json: { schema: { type: object } } }
  schemas:
    OutboxRedriveResult:
      type: object
      required: [outboxId, topic, key, aggregateVersion, heldBehind]
      properties:
        outboxId: { type: integer, format: int64 }
        topic: { type: string }
        key: { type: string, description: The Kafka key (aggregate id) }
        aggregateVersion: { type: integer, format: int64 }
        heldBehind: { type: integer, format: int32, description: Messages of the same topic and key queued behind it }
    CommandRedriveResult:
      type: object
      required: [deadLetterTopic, deadLetterPartition, deadLetterOffset, topic, partition, offset]
      properties:
        deadLetterTopic: { type: string }
        deadLetterPartition: { type: integer, format: int32 }
        deadLetterOffset: { type: integer, format: int64 }
        topic: { type: string, description: Where it was written (the command topic) }
        partition: { type: integer, format: int32 }
        offset: { type: integer, format: int64 }
        key: { type: string, nullable: true }
```

- **Generated code:** `org.example.common.api.RedriveApi` (oms-core, `openApiGenerateCmd`), and
  the models `org.example.common.model.cmd.OutboxRedriveResult` and `CommandRedriveResult`
  (oms-contracts).
- **Compatibility:** additive. `/execute` and the query API are unchanged, and no existing
  consumer breaks.
- **Security scheme:** the `bearerAuth` scheme that SPEC-0097 applies globally covers the new
  paths. The 403 entries follow SPEC-0098's documentation style.
- **Unaffected consumers:** oms-streaming-service, oms-exchange-simulator and oms-price-service
  compile against the new models but do not use them.

## Data & Persistence

None — no schema change and no changelog:
- The redrive writes only existing `outbox` columns (`attempts`, `first_failed_at`,
  `next_attempt_at`, `parked_at`, `dead_letter_topic`), through the conditional `UPDATE` above.
- No entity mapping changes. `OutboxRepository` gains `unpark(long)` (`@Modifying`) and uses the
  existing `existsById`, plus a count query for `heldBehind`:
  `countByTopicAndAggregateIdAndIdGreaterThanAndParkedAtIsNull`.
- There is no redrive history table, which the proposal excludes. The history is in the audit log
  line.
- Optimistic locking does not apply: `outbox` has no version column, and the conditional `WHERE
  parked_at IS NOT NULL` is the concurrency guard.

## Events & Messaging

- **`order_events`:** none. A redrive changes no order state. The fill that a redriven command
  applies is appended by the normal command path (P-05).
- **Outbox redrive:**
  - It publishes nothing itself. `OutboxRelay` publishes the row to its own topic (`orders`,
    `executions`, or the projection's topic) with its own key, as it always does.
  - Ordering: the relay still publishes the un-parked row before the rows held behind it, because
    `claimPending` orders by id and version and `chain()` stops at the first failure.
  - Downstream consumers receive the held events late but in order. They already tolerate late
    delivery.
  - The outbox's own `<topic>.oms-core.DLT` copy stays on that topic. If the row parks again, a
    second copy is written (AC-3).
- **Command redrive:**
  - It produces one record to `commands`, the topic in `kafka_dlt-original-topic`, with the
    original String key and raw value bytes (schema id included). Headers: the original non-DLT
    headers plus `oms-redrive-of`.
  - It is produced with the existing `deadLetterTemplate` producer, reached through the new
    interface `org.example.oms.kafka.CommandRedriveSender`, implemented by `MessagePublisher`:

    ```java
    public interface CommandRedriveSender {
        /** Writes a redriven command record (raw bytes) to its original topic; completes with where it landed. */
        CompletableFuture<RecordMetadata> send(ProducerRecord<String, byte[]> record);
    }
    // MessagePublisher:
    @Override public CompletableFuture<RecordMetadata> send(ProducerRecord<String, byte[]> record) {
        return deadLetterTemplate.send(record).thenApply(SendResult::getRecordMetadata);
    }
    ```
  - Trace context: the template has observation enabled. The admin request's span is the parent,
    and the original `traceparent` header is kept as it was.
- **Consumer idempotency (P-08):**
  - lifecycle commands and fills are deduplicated by `commandId` (FR-010), and fills also by the
    unique `(order_id, exec_id)`;
  - creates are deduplicated by `(sessionId, clOrdId)`.

  A repeated redrive of the same dead letter is therefore refused and acknowledged (AC-5). There is
  no "already redriven" marker: the DLT is append-only and the proposal excludes one.
- **Partitioning:** the partition is chosen by key, as for the original. Per-order ordering on
  `commands` is the order of arrival, and the redriven command arrives after the commands that
  followed it originally. That is the intended semantics of a late replay. The order's state
  machine refuses what no longer applies.

## Domain, State & Orchestration

None — no state transitions or pipeline steps are added or changed:
- **Outbox redrive.** This is outbox infrastructure state. It is not order state, so it does not
  go through the state machine or task pipeline (P-10 n/a). The row's lifecycle stays as in
  `domain/model/outbox-message.md`: PENDING → (fail) → STUCK. The redrive adds STUCK → PENDING,
  which the KB page documents.
- **Command redrive.** The command goes through the ordinary consumer → registry → processor →
  pipeline path (A5, A6).

Validation and error responses. All are problem details. The handlers are added to
`GlobalExceptionHandler` beside the SPEC-0075 ones.

| Condition | Exception | HTTP | `type` | Audit outcome |
|---|---|---|---|---|
| no or invalid token | (security chain, SPEC-0097) | 401 | — | not audited (never reaches the operation) |
| token without `oms-ops` | (security chain, SPEC-0098) | 403 | `urn:oms:error:forbidden` | not audited here (0098's WARN line) |
| `id < 1`, `partition < 0`, `offset < 0` | `ConstraintViolationException` (existing) | 400 | `urn:oms:error:validation-failed` | not audited (binding) |
| outbox id unknown | `AdminNotFoundException` (existing) | 404 | `urn:oms:error:not-found` | `NOT_FOUND` |
| outbox row not parked | `OutboxNotParkedException` (new, `org.example.oms.admin`) | 409 | `urn:oms:error:not-parked`, title "Not Parked" | `NOT_PARKED` |
| DLT topic ≠ `commands.oms-core.DLT`; header missing or not the command topic; null value | `NotRedrivableException` (new, `org.example.oms.admin`) | 422 | `urn:oms:error:not-redrivable`, title "Not Redrivable" | `NOT_REDRIVABLE` |
| DLT topic/partition/offset holds no record | `AdminNotFoundException` | 404 | `urn:oms:error:not-found` | `NOT_FOUND` |
| Kafka disabled, unreachable, read or send failed or timed out | `DeadLetterUnavailableException` (existing) | 503 | `urn:oms:error:kafka-unavailable` | `UNAVAILABLE` |
| anything else | rethrown | 500 | default | `ERROR` |

**409 versus 422 for the outbox:** 409 means the request is valid but conflicts with the row's
current state, which can change. 422 means the dead letter can never be redriven.

**Query profile (AC-8):** `RedriveController` is `@Profile("!query")`. The query service has no
handler for `/api/command/admin/**`, so an authenticated call answers 404.

**oms-ui:**
- **Services.** `OMSApiService` gains two methods:
  - `redriveOutboxMessage(id): Promise<OutboxRedriveResult>`, which POSTs
    `/api/command/admin/outbox/messages/{id}/redrive`;
  - `redriveDeadLetter(topic, partition, offset): Promise<CommandRedriveResult>`, which POSTs
    `/api/command/admin/dead-letters/{encodeURIComponent(topic)}/records/{partition}/{offset}/redrive`.

  Both use the authenticated client from SPEC-0097, and both reject with the axios error.
- **`OutboxView` → `MessageDetail`:**
  - When `detail.message.state === 'STUCK'`, a **Redrive** button appears.
  - Clicking it shows an inline confirmation in the detail panel: "Redrive message {id}? It and the
    messages held behind it will be published." with **Confirm** and **Cancel**. No `window.confirm`,
    so it is testable and accessible.
  - **Confirm** calls `redriveOutboxMessage(id)` exactly once, with the button disabled while the
    call runs.
  - On success it shows a status line "Message {id} redriven; {heldBehind} held message(s) will
    follow", closes the detail and calls `reload()`, which reloads the summary and the table.
  - On an error it shows `role="alert"` with the problem detail's `title`
    (`error.response.data.title`), falling back to the message. The table, the summary and the open
    detail are left as they were.
- **`DeadLetterView` → `RecordDetail`:**
  - A **Redrive** button appears only when `record.topic === REDRIVABLE_DLT`
    (`'commands.oms-core.DLT'`, a constant next to the component). The server enforces the same
    rule (422).
  - It has the same inline confirmation.
  - **Confirm** calls `redriveDeadLetter(record.topic, record.partition, record.offset)` once.
  - On success it shows "Written to {topic}-{partition} at offset {offset}" and calls `reload()`.
    The record stays on the DLT, which is expected.
  - On an error it shows the problem detail's `title`, and nothing else changes.
- **`types.ts`.** Gains `OutboxRedriveResult` and `CommandRedriveResult`. These are UI types,
  hand-written like the existing admin types.

## Alternatives & Decisions

**D-1 (main) — The command redrive writes to Kafka synchronously from an admin service, through
`CommandRedriveSender` implemented by `MessagePublisher`. It does not stage an outbox row.**
- **Rejected: staging the redrive in the outbox.** This would mean a new aggregate type `REDRIVE`
  carrying raw bytes, published by `OutboxRelay`. Three reasons:
  1. The call could not answer with the partition and offset it was written to (AC-4), because
     publication would happen later on the leader.
  2. A Kafka outage would be accepted and queued instead of answering 503 with nothing written
     (AC-6).
  3. It needs a new aggregate type in the relay, the payload resolver, the inspector and the UI,
     for a message that has no database state to keep consistent with Kafka.
  P-06 exists so that the database and Kafka cannot disagree after a failure. A redrive writes
  nothing to the database, so there is nothing for them to disagree about. The letter of P-06 is
  still broken ("only `OutboxRelay` publishes to Kafka"), so it is declared an **exception** (see
  Policy Compliance).
- **Rejected: a separate `KafkaTemplate` or a new `KafkaRedriveConfig` producer.** That adds a
  second producer and widens the R04 / SPEC-0109 allowed set. Reusing `deadLetterTemplate` (String
  key, raw bytes, error-policy timeouts) through an interface follows the existing
  `DeadLetterSender` precedent. `KafkaTemplate` stays confined to the classes that already hold it.
- **Rejected: reusing `DeadLetterSender.sendBytes` unchanged.** Its name and contract mean "a dead
  letter of the outbox", and it returns an untyped future. A dedicated interface makes the second
  sanctioned use visible, both to reviewers and to SPEC-0109's test.

**D-2 — The endpoints go in the command API (`oms-cmd-api.yml`, `/api/command/admin/...`, tag
`Redrive`). They do not go in the query API's Admin section.**
- **Rejected: `/api/query/admin/.../redrive`.** That would put mutating operations in the read-only
  query API, against P-09 and SPEC-0109's P-09 test, even though SPEC-0098's existing path rule
  would have covered them for free.
- **Cost:** one extra matcher line in SPEC-0098's security rule (A2), and a tag other than `Admin`
  to avoid overwriting the generated `AdminApi`.

**D-3 — The endpoints are not command types on `/execute`.** For example, an `OutboxRedriveCmd` in
the `Command` discriminator was rejected because:
- the redrive is not an order command: there is no order id, no `command_log` row and no pipeline;
- it would have to pass through the SPEC-0106 registry and the `command_log`, and return a
  `CommandResult` that cannot carry topic, partition and offset.

**D-4 — The outbox redrive resets `dead_letter_topic` to null and keeps `last_error`.**
- After the reset, a row is indistinguishable from a pending row that once failed, so a re-park
  writes fresh values.
- The previous values go into the audit line.
- Rejected: keeping `dead_letter_topic` as history. It would be stale and misleading on a pending
  row, and the inspector does not show it anyway.

**D-5 — The redrive nudges the relay; it does not publish in-process.** The relay's single-drainer
guarantee (SPEC-0048 leadership, one drain at a time) is what keeps ordering. Publishing from the
request thread could overlap a drain.

**D-6 — The UI confirmation is inline.** It uses two buttons in the detail panel rather than
`window.confirm` or a modal library. That needs no new dependency and is easy to drive in
component tests.

**Changed during implementation (T-2) — oms-core generates the command API by tag.** oms-core's
generator config has no `useTags`, so the spring generator grouped operations by their first path
segment: the two `/admin/...` operations generated an `AdminApi` that the query task then
overwrote. The tag `Redrive` alone did not avoid it (the Risks row on name clashes). Fix:
`openApiGenerateCmd` sets `useTags: "true"` (oms-core/build.gradle, the cmd task only), and
`/execute` gets the tag `Execute` so its interface keeps the name `ExecuteApi`. Adding a tag is
documentation-only and compatible (P-04); the query API generation is unchanged.

**Changed during implementation (T-7) — `CommandRedriveResult.key` is not `nullable`.** With
`nullable: true` the generator types the field `JsonNullable<String>`, which no other contract in the
repo uses and which oms-core's Jackson 3 setup does not register. The field stays optional (not in
`required`), so a key-less dead letter answers without `key`. Additive either way (P-04).

**Changed during implementation (T-10) — the P-06 exception is enforced, not only listed.** As planned,
`CommandRedriveService` is one `KAFKA_ALLOWED_CLASSES` entry with the reason. Because the service
reaches Kafka only through `CommandRedriveSender`, the rule would have passed without it, and any
other class could have used the port unnoticed. So the rule's target set also gains
`CommandRedriveSender` (as 0109 did for `DeadLetterSender`), with a fixture test
(`KafkaOutboxArchitectureTest#reportsCommandRedriveSenderOutsideAllowedSet`). This only narrows the
rule: no pattern or other allowed entry changes. `RedriveApi` is added to the P-09 rule's
`COMMAND_API_INTERFACES`, as that list's comment asks for a new command API interface.

**Dependencies and build:** no new library, no `build.gradle` change other than the one above, `settings.gradle` or `package.json`
change, and no `specs/config.json` change. The modules are already listed on the ticket.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A redriven row whose cause is permanent parks again and again | Expected (AC-3). Each attempt is one audit line and one counter increment. Discard is the deferred open question, and the KB page says so |
| A command send times out but actually landed (ambiguous ack); the operator retries | The command path is idempotent (FR-010, `(sessionId, clOrdId)`, unique `(order_id, exec_id)`). The second copy is `REFUSED` (AC-5). The 503 detail says the write may have happened and that a retry is safe |
| A late command applied out of its original order (e.g. a fill after a cancel) | The normal state machine and validation refuse what no longer applies (`REFUSED` in the command log). The operator sees that in the order's command log. Documented in the KB |
| Redriving a non-earliest parked row of a backfilled aggregate releases nothing | Order is preserved. The UI lists the oldest first. The KB says to redrive the earliest |
| The redrive runs on a non-leader instance | The nudge does nothing there. The leader's poll (200 ms) publishes the row, well inside AC-1's 10 s |
| Reading a single offset on a compacted or deleted segment | An offset outside `[earliest, latest)`, or no record returned before the deadline at that offset, gives 404 (or 503 if Kafka is slow). The read is bounded by `DEADLINE` |
| The generated `RedriveApi` clashes with an existing name | Tag `Redrive` is unused today (`AdminApi`, `ExecuteApi`, `SearchApi`, …). The plan checks the generated files |
| SPEC-0098's rule is path-based on `/api/query/admin/**` only, so the redrive is open to every authenticated user | This ticket adds `/api/command/admin/**` to the `oms-ops` rule and tests 403 for a non-ops token (A2) |
| Load suite, smoke scripts and the SPEC-0110 e2e journey | Unaffected: they do not call the new endpoints, and nothing on their paths changes |

## Test Strategy

oms-core integration tests extend `AbstractFillFlowIntegrationTest`, as
`OutboxDeadLetterIntegrationTest` does, so they are tagged `integration`. They call the endpoint
over MockMvc with a JWT holding `oms-ops`, using SPEC-0097's test token support (A1).

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `OutboxRedriveIntegrationTest#redriveReleasesParkedRowAndHeldRowsInOrder` (new) | Park the accept of an order (spy `publishAsync` → `SerializationException`, as in `OutboxDeadLetterIntegrationTest`). Post a fill, which is held. Stop failing. POST redrive → 202 with `heldBehind ≥ 1`. Within 10 s, `orders` carries eventId 2 then 3 for the key, in that order. `GET /api/query/admin/outbox/messages` lists no row of that aggregate, and the summary shows stuck 0 and held 0 for it |
| AC-2 | unit + integration | `OutboxRedriveServiceTest#unknownIdIsNotFound`, `#pendingRowIsConflictAndUnchanged` (new, Mockito); `OutboxRedriveIntegrationTest#redriveOfPendingOrUnknownChangesNothing` (new) | 404 and 409 problem types. For a pending row and for a held row, `attempts`, `parked_at`, `first_failed_at` and `next_attempt_at` are equal before and after |
| AC-3 | integration | `OutboxRedriveIntegrationTest#persistentCauseParksAgainAndKeepsHold` (new) | Keep failing with `SerializationException`, then redrive. A second record appears on `orders.oms-core.DLT` for the key, `parked_at` is set again (newer than before), the held fill row is still held with `attempts == 0`, and no `orders` message with eventId ≥ 2 appears in `TestWindows.QUIET` |
| AC-4 | integration | `CommandRedriveIntegrationTest#redrivenFillIsAppliedOnce` (new) | A LIVE order. An `ExecutionCreateCmd` record is written to `commands.oms-core.DLT`, with the headers Spring's recoverer writes (`kafka_dlt-original-topic=commands`, partition, offset, exception class, `dlt-source=consumer`). POST redrive by partition and offset → 200 with `topic=commands` and a partition and offset at which the test reads the same value bytes and the `oms-redrive-of` header. Within 10 s, `order_events` gains exactly one row, and `command_log` has an `APPLIED` entry for the command's `commandId` |
| AC-5 | integration | `CommandRedriveIntegrationTest#secondRedriveIsRefusedAsDuplicate` (new) | After AC-4's apply, redrive the same record again → 200. The `order_events` count is unchanged after `TestWindows.QUIET`, the executions count is unchanged, and the last `command_log` entry for the `commandId` is `REFUSED` |
| AC-6 | unit + integration | `CommandRedriveServiceTest#otherTopicIs422WithoutKafka`, `#missingOriginalTopicHeaderIs422`, `#originalTopicNotCommandTopicIs422`, `#unreachableKafkaIs503AndNothingSent` (new, Mockito: reader and sender mocked; the sender is verified never called); `CommandRedriveIntegrationTest#unknownOffsetIs404`, `#recordWithoutHeaderIs422AndNothingWritten` (new); `RedriveControllerWebMvcTest#problemTypesForEachRefusal` (new) | 422, 404 and 503 problem details. In every refusal case, `CommandRedriveSender.send` is never invoked (unit), and the end offsets of `commands` are unchanged (integration) |
| AC-7 | unit + web-mvc | `RedriveAuditTest#logsPrincipalKindTargetOutcomeAndCounts` (new: captured log appender and `SimpleMeterRegistry`); `OutboxRedriveServiceTest#auditedOncePerOutcome`, `CommandRedriveServiceTest#auditedOncePerOutcome` (new); `RedriveControllerWebMvcTest#unauthenticatedIs401AndServiceNotCalled`, `#principalFromTokenIsPassedToService` (new) | Exactly one log line with the principal, `OUTBOX`/`COMMAND`, the target and the outcome. `oms.admin.redrive{kind,outcome}` +1 for success and for each refusal. No token → 401, and the services are never invoked. The principal is taken from the JWT |
| AC-7 (role, A2) | web-mvc | the SPEC-0098 Admin authorization test (e.g. `AdminAuthorizationWebMvcTest`), new cases `#redriveNeedsOpsRole` | `oms-client` and `oms-venue` tokens → 403 `urn:oms:error:forbidden` on both redrive paths; `oms-ops` → reaches the controller |
| AC-8 | integration | `QueryProfileIntegrationTest#redriveEndpointsDoNotExist` (existing class, new method) | On the `query` instance, with a valid token, both POST paths answer 404 |
| AC-9 | component (oms-ui) | `OutboxView.test.tsx`: `redrives a stuck message after confirmation and reloads`, `shows the problem title and keeps the view on error`, `offers no redrive for pending or held messages`; `DeadLetterView.test.tsx`: `offers redrive only for commands.oms-core.DLT records`, `redrives with the record's partition and offset after confirmation`; `OMSApiService.test.ts`: `posts the redrive endpoints` (new cases) | The API is called exactly once, and only after Confirm (Cancel calls nothing). The summary and table are reloaded on success. On a rejected call the problem's `title` is shown in `role="alert"` and the loaded data is unchanged. No button on other DLT topics. The DLT call carries topic, partition and offset |

The proposal's open questions add nothing to test. Discard is out of scope, and the role restriction
is covered by the SPEC-0098 cases above.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The two paths and three schemas are added to `oms-contracts/src/main/openapi/oms-cmd-api.yml` only |
| P-02 | Specification before code, generated models only | comply | The plan puts the contract change first. `OutboxRedriveResult`, `CommandRedriveResult` and `RedriveApi` are generated, not hand-written |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` is touched. The `Redrive` tag avoids overwriting `AdminApi` instead of patching it |
| P-04 | Contracts evolve compatibly | comply | Additive paths and schemas, `info.version` 3.7.0 → 3.8.0, no Avro change, nothing BREAKING |
| P-05 | Every state change is recorded in the event log | n/a | A redrive changes no order state. A redriven command's effects are appended by the normal command path through `OrderEventAppender` |
| P-06 | Kafka only through the transactional outbox | **exception** | The outbox redrive complies: it only resets the row, and `OutboxRelay` publishes. The **command redrive** writes one record to `commands` synchronously from `CommandRedriveService`, through `CommandRedriveSender` implemented by `MessagePublisher` (the existing `deadLetterTemplate`), not through the outbox. It is needed because AC-4 requires the written partition and offset in the answer, and AC-6 requires 503 with nothing written when Kafka is down. Neither is possible through the asynchronous outbox. The policy's risk (database and Kafka disagreeing) does not arise: the redrive writes nothing to the database, and duplicates are absorbed by command idempotency (P-08). `KafkaTemplate` stays only in the classes R04 and SPEC-0109 already allow. The interface makes the second sanctioned use explicit, and `kafka-messaging.md` documents it |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change. Only existing `outbox` columns are updated, by a query |
| P-08 | Concurrency and idempotency are explicit | comply | Outbox: a conditional `UPDATE … WHERE parked_at IS NOT NULL` is atomic, a concurrent second redrive gets 409, and the relay never locks parked rows. Commands: a repeated redrive is refused by `commandId` / `(sessionId, clOrdId)` / `(order_id, exec_id)`, proven by AC-5 |
| P-09 | Commands and queries stay separate | comply | The mutating operations are in the command API (`/api/command/admin`) and `RedriveController`, which uses only cmd models. The query API and `AdminController` stay read-only |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state is changed by the redrive. The redriven command goes through the normal consumer → registry → processor → pipeline path |
| P-11 | Layering and conventions | comply | Thin `RedriveController` → `OutboxRedriveService` / `CommandRedriveService` (package `org.example.oms.admin`, next to `OutboxInspector`) → `OutboxRepository` / `DeadLetterReader`. Constructor injection and Lombok. The DTOs are built with the generated builders: two flat records, so no MapStruct mapper is needed, as `AdminController` builds `PageMetadata` |
| P-12 | Jackson 3 only | comply | No new JSON binding code. Any Jackson use is `tools.jackson.*` |
| P-13 | Errors and validation follow the framework specs | comply | RFC 7807 problem details for 400/404/409/422/503, with new types `urn:oms:error:not-parked` and `urn:oms:error:not-redrivable` added to `GlobalExceptionHandler` and to `framework/exception-handling.md`. Path parameters are validated by the contract (`minimum`). Nothing is swallowed: unknown exceptions are audited `ERROR` and rethrown |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC is mapped above to unit, web-mvc, integration (Testcontainers) or component tests, written before the implementation tasks. Tests are added in oms-core and oms-ui |
| P-15 | Observability | comply | One structured SLF4J audit line per redrive (principal, kind, target, outcome, `orderId` for the outbox), MDC fields, the counter `oms.admin.redrive{kind,outcome}`, and the producer observation on the redrive send. The original trace headers are kept |
| P-16 | Security | comply | Requires authentication (SPEC-0097) and the `oms-ops` role (SPEC-0098 rule extended to `/api/command/admin/**`). Input is validated: the DLT topic is allow-listed to `commands.oms-core.DLT`, the original topic must be the configured command topic, and partition and offset have bounds. No secrets |
| P-17 | Simplicity and dependencies | comply | No new library or infrastructure. The existing producer, reader and relay are reused. Single target per call, no history table, no discard (all out of scope). Decisions D-1 to D-6 recorded |
| P-18 | Modules build standalone | comply | oms-contracts change → `spec verify` runs oms-core, oms-streaming-service, oms-exchange-simulator and oms-price-service (`impacts`). Only oms-core uses the new models. oms-ui is verified by its own command (`npm test` after SPEC-0110) |
| P-19 | Documentation follows behaviour | comply | The KB pages listed below are updated in this ticket |

## Knowledge Base Updates

- `capabilities/event-publication.md`:
  - replace "replaying or removing one is still a manual step, left to a follow-up ticket" with the
    redrive procedure (endpoint, what is reset, re-park behaviour, redrive the earliest row of a
    backfilled aggregate);
  - remove the hand-written SQL reset.
- `capabilities/functional-requirements/FR-024-retry-failed-publication.md`: an operator releases a
  parked row by redrive. It is audited and needs `oms-ops`.
- `capabilities/non-functional-requirements/NFR-005-dead-letter-failed-commands.md`: dead-lettered
  commands can be redriven to `commands`, and duplicates are refused (FR-010).
- `domain/model/outbox-message.md`: the STUCK → PENDING transition by redrive. Which columns are
  reset (`dead_letter_topic` cleared, `last_error` kept).
- `domain/interfaces/command-api.md`:
  - the two Redrive operations, their answers and problem types;
  - the `oms-ops` requirement;
  - not available on the query service.
- `domain/interfaces/query-api.md`: the Admin section points to the redrive operations in the
  command API. The admin views stay read-only.
- `architecture/patterns/kafka-messaging.md`:
  - the command redrive is the one sanctioned direct write outside `OutboxRelay`, via
    `CommandRedriveSender` (the P-06 exception and why);
  - the `oms-redrive-of` header.
- `framework/exception-handling.md`: the new problem types `urn:oms:error:not-parked` (409) and
  `urn:oms:error:not-redrivable` (422).
- `infrastructure/observability.md`: the `oms_admin_redrive_total{kind,outcome}` counter and the
  `[redrive]` audit log line.
- `ui/admin-ui.md` §9: replace "Both are read-only: replaying … follow-up ticket" with the two
  Redrive buttons, the confirmation, and the result and error display.
