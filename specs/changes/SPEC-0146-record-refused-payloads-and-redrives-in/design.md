# Design — SPEC-0146: Record refused payloads and redrives in the command log

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **`command_log`** (changelog 013, entity `CommandLogEntry`): `command_id`, `type`
  (`VARCHAR(64)`, not null), `order_id`, `received_at`, `source` and `outcome` (`VARCHAR(16)`,
  stored by enum name, no check constraint), `principal`, `reason` (`VARCHAR(1000)`),
  `event_version`, `logged_at`. No payload.
  - `CommandSource` is `REST`, `KAFKA`, `SCHEDULER`; `CommandOutcome` is `APPLIED`, `REFUSED`,
    `FAILED`.
  - The table is in the publication `oms_history`, and `RetentionJob` deletes an archived order's
    rows by `order_id`.
- **`CommandLogWriter`** writes APPLIED rows in the command's transaction and REFUSED and FAILED
  rows through `writeOnItsOwn`: a transaction of its own (`REQUIRES_NEW`) that never throws and
  counts a failed write in the write-failure counter. `CommandDispatcher` calls it with the
  command in the command API's model, for REST and Kafka alike.
- **Authorization.** `CommandController` calls `commandAuthorizer.authorize(command, caller)`
  before it dispatches. A caller without a role for the type gets `CommandForbiddenException`
  (`403`), whose message names the required roles. Nothing is written to the command log.
- **Redrives.** `OutboxRedriveService` and `CommandRedriveService` both end in
  `RedriveAudit.record(kind, target, outcome, principal, detail)`, for every call and every
  outcome (`REDRIVEN`, `NOT_FOUND`, `NOT_PARKED`, `NOT_REDRIVABLE`, `UNAVAILABLE`, `ERROR`). It
  writes the `[redrive]` log line and the counter `oms.admin.redrive`. The outbox service records
  a successful redrive after its transaction has committed.
- **JSON columns.** `OrderEvent.changes` is a `String` mapped with
  `@JdbcTypeCode(SqlTypes.JSON)` to a `jsonb` column, and `OrderEventDtoMapper` turns it into the
  DTO's `object` property (`toChanges`). `CommandJsonConverter` writes a command as JSON.
- **Query API.** `GET /orders/{orderId}/commands` returns `CommandLogEntryDto`
  (`CommandLogEntryDtoMapper`), with the enums `CommandSource` and `CommandOutcome` of
  `oms-query-api.yml`.
- **oms-ui.** `OrderHistory.tsx` shows each command with its outcome and source as text. Outcomes
  have a class each (`ENTRY_CLASS`, `OUTCOME_CLASS`) with a fallback for unknown values.
- Existing tests: `CommandLogIntegrationTest`, `CommandAuthorizationIntegrationTest`,
  `RedriveAuditTest`, `CommandRedriveServiceTest`, `OutboxRedriveServiceTest`,
  `OrderCommandQueryIntegrationTest`, `LiquibaseMigrationIntegrationTest`, `OrderHistory.test.tsx`.

Closest example: SPEC-0046 (the command log) and SPEC-0099 (the redrive audit).

## Approach

### 1. The payload column

`CommandLogEntry` gets `payload`, a JSON string in a `jsonb` column, mapped like
`OrderEvent.changes`:

```java
@JdbcTypeCode(SqlTypes.JSON)
@Column(columnDefinition = "jsonb")
private String payload;
```

`CommandLogWriter.entry(...)` fills it:

| Row | Payload |
|---|---|
| APPLIED | empty: the command is in `order_events.transaction` |
| REFUSED, FAILED, FORBIDDEN | the command as JSON, written as `CommandJsonConverter` writes it, so it has the form the command API accepts |
| REDRIVE rows | a description of the redrive (part 3) |

- **A size limit.** A payload longer than 32,768 characters is not stored. The row is written
  with an empty payload, and its reason ends with ` (payload of <n> characters not stored)`. A
  Kafka command can carry strings of any length until SPEC-0150 lands, and the audit row must not
  be the place where such a command causes a second failure.
- A command that cannot be written as JSON gives an empty payload and the same kind of suffix;
  the row is still written.
- A retried Kafka command writes one FAILED row per attempt, each with the payload. A create is
  about 1.5 KB of JSON, so a command that fails through its whole retry window leaves some tens of
  kilobytes.

### 2. The FORBIDDEN row

`CommandOutcome` gains `FORBIDDEN`. `CommandLogWriter` gains

```java
/** Logs a command refused for a missing role, in a transaction of its own; never throws. */
public void forbidden(Command command, CommandOrigin origin, String orderId, String reason)
```

and `CommandController` calls it where the role is checked:

```java
CommandOrigin origin = CommandOrigin.rest(RestPrincipal.current(), receivedTime);
try {
    commandAuthorizer.authorize(command, SecurityContextHolder.getContext().getAuthentication());
} catch (CommandForbiddenException e) {
    commandLog.forbidden(command, origin, commandRegistry.orderIdOf(command), e.getMessage());
    throw e;
}
```

- The reason is the exception's message, which names the required roles. The answer stays `403`.
- The authorizer itself is not changed and still writes its WARN line.
- No event is written: the dispatcher is never reached.
- The row is written through `writeOnItsOwn`, so a failing write changes nothing for the caller
  and is counted (AC-9).

### 3. REDRIVE rows

`CommandSource` gains `REDRIVE`. `RedriveAudit.record(...)` gets one more argument, the order id
(null when unknown), and after its log line and counter calls

```java
commandLog.redrive(kind, target, outcome, principal, detail, orderId);
```

which writes one row:

| Column | Value |
|---|---|
| `source` | `REDRIVE` |
| `type` | `OutboxRedrive` or `CommandRedrive` |
| `principal` | the operator |
| `order_id` | the outbox row's order id when the row was found; null for a dead-letter redrive |
| `outcome` | `REDRIVEN` → `APPLIED`; `NOT_FOUND`, `NOT_PARKED`, `NOT_REDRIVABLE` → `REFUSED`; `UNAVAILABLE`, `ERROR` → `FAILED` |
| `reason` | `<redrive outcome> <target>`, then the detail when there is one |
| `payload` | `{"kind": "COMMAND", "target": "commands.oms-core.DLT/0/42", "result": "REDRIVEN", "detail": "written to commands/0/1234 key=…"}`; for an outbox redrive `kind` is `OUTBOX` and `target` is `outbox/<id>` |
| `received_at`, `logged_at` | now |
| `command_id`, `event_version` | null |

- The target of a dead-letter redrive is `topic/partition/offset`, as `CommandRedriveService`
  builds it today, so the three values of AC-6 are in `reason` and in the payload.
- `OutboxRedriveService` passes the order id of the row it read; `CommandRedriveService` passes
  null, because it handles the record as bytes and does not decode the command.
- Every call writes a row, the refused ones included (AC-7), because every call already ends in
  `RedriveAudit.record`.
- The row is written through `writeOnItsOwn`: after the outbox service's commit that is a new
  transaction, and a failing write neither changes the redrive's answer nor removes the log line.

### 4. The query API and the mapper

`CommandLogEntryDto` gains `payload`; the two enums gain their value (Contract Changes).
`CommandLogEntryDtoMapper` maps `payload` as `OrderEventDtoMapper` maps `changes` (the JSON
string becomes the DTO's object). The endpoint, its entitlement check and its order are unchanged:
a caller entitled to the order sees its rows, with payload.

### 5. oms-ui

- `OrderHistory.tsx`: `ENTRY_CLASS` and `OUTCOME_CLASS` gain `FORBIDDEN`
  (`history-entry--forbidden`, `history-outcome--forbidden`), styled in `OrderHistory.scss` with
  the design system's warning colour. The source is already shown as text, so a `REDRIVE` row
  reads `REDRIVE` with the operator; it gets the title "Redriven by an operator".
- The comment on `outcome` in `types.ts` lists the four values. Both fields stay strings, so an
  unknown value never breaks the screen.
- The payload is not shown in this ticket.

Mapping of the proposal's What Changes: the payload column → part 1; the FORBIDDEN row → part 2;
the REDRIVE row → part 3; the query API → part 4; oms-ui → part 5; unchanged log line, counter
and failure rule → parts 2 and 3.

## Contract Changes

`oms-query-api.yml`, additive:

```yaml
    CommandSource:
      type: string
      description: >-
        Where a command entered the OMS. REDRIVE marks an operator's redrive call (SPEC-0146):
        the row records the call, not a command.
      enum: [REST, KAFKA, SCHEDULER, REDRIVE]
    CommandOutcome:
      type: string
      description: >-
        What became of a command. FORBIDDEN: refused because the caller lacks the role its type
        needs. For a REDRIVE row: APPLIED when the redrive was carried out, REFUSED when there
        was nothing to redrive, FAILED when it could not be done.
      enum: [APPLIED, REFUSED, FAILED, FORBIDDEN]
```

and in `CommandLogEntryDto`:

```yaml
        payload:
          type: object
          description: >-
            What was sent, for a command that was not applied: the command as accepted by the
            command API (a `Command` from oms-cmd-api.yml). For a REDRIVE row: what was redriven
            and how the call ended. Absent for an applied command, whose command is the
            `transaction` of its event, and for rows written before SPEC-0146.
```

- A client with a closed enum must accept the new values. oms-ui treats both as strings.
- Avro: none. `oms-cmd-api.yml`: none.

## Data & Persistence

One new changelog `0NN-command-log-payload.yaml`, with the next free number when the ticket is
implemented, included in `db.changelog-master.yaml`, without a context: `command_log` is
published to the replica, which is migrated with the same changelog (as changelog 026 did for
`orders`).

```yaml
- changeSet:
    id: 0NN-tag-before-command-log-payload
    changes:
      - tagDatabase: { tag: before-0NN-command-log-payload }
- changeSet:
    id: 0NN-command-log-payload
    changes:
      - addColumn:
          tableName: command_log
          columns:
            - column: { name: payload, type: jsonb }
    rollback:
      - dropColumn: { tableName: command_log, columnName: payload }
```

- Nullable, no default, no backfill: existing rows keep an empty payload (AC-11).
- `source` and `outcome` are `VARCHAR(16)` without a check constraint; `REDRIVE` and `FORBIDDEN`
  fit, so those columns need no change.
- Rows without an order id (a forbidden create, a dead-letter redrive) are not removed by the
  retention job, which deletes by order. Their number follows operator actions and refused
  callers, not the order flow. A retention rule for them is noted as a follow-up in the knowledge
  base.

## Events & Messaging

None — no topic, schema or consumer changes. A redrive still writes the record it wrote before.

## Domain, State & Orchestration

No order state or transition changes. The command log's own values:

| Situation | `source` | `outcome` | Payload |
|---|---|---|---|
| Applied command | REST, KAFKA, SCHEDULER | APPLIED | empty |
| Refused command | as received | REFUSED | the command |
| Failed command, per attempt | as received | FAILED | the command |
| Caller lacks the role (REST) | REST | FORBIDDEN | the command |
| Redrive call | REDRIVE | APPLIED, REFUSED or FAILED | the redrive |

Error answers are unchanged: `403` for a missing role, and the redrive endpoints' problems.

## Alternatives & Decisions

- **D1 — One `payload` column for commands and redrives, stored as a JSON string.** Alternative:
  a typed `Command` column as `OrderEvent.transaction` has, plus separate columns for a redrive.
  Rejected: a redrive is not a command, and three columns used by one kind of row are harder to
  read than one JSON value.
- **D2 — A redrive row's `type` is the kind of redrive.** The proposal allows the redriven
  command's type "when it is known". The redrive service handles the dead letter as bytes;
  decoding it only for the audit row would add a way for the redrive to fail.
- **D3 — A redrive's result maps onto the existing outcomes**, with the redrive's own word in the
  reason and the payload. The proposal adds one outcome, `FORBIDDEN`, not six.
- **D4 — The FORBIDDEN row is written in the controller.** Alternative: in `CommandAuthorizer`.
  Rejected: the authorizer also answers which types a caller may send (`allowedTypes`) and
  should stay free of writes; the controller has the origin and the time of receipt.
- **D5 — A size limit on the payload** (part 1). Alternative: store whatever arrives. Rejected:
  the row is written on the failure path, where a second failure helps nobody.
- **D6 — oms-ui shows labels, not the payload.** The proposal's criterion is that the new values
  are shown and do not break the screen; a payload viewer belongs with the replay tool.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The payload holds order details | It is served by the endpoint that already serves the order's commands, under the order's entitlements; no new reader |
| A caller without roles floods the table with FORBIDDEN rows | One small row per request, behind authentication; the refused counter and the WARN line show it. A retention rule for rows without an order is the noted follow-up |
| Rows without an order id are never archived | As above; stated in the command-log page |
| The replica lags its migration at start-up | As for every column added to a published table: replication of the table waits, then catches up |
| A consumer with a closed enum fails on `FORBIDDEN` or `REDRIVE` | oms-ui uses strings; no other consumer of the query API's command log exists |
| `RedriveAudit` now writes to the database on every call | Through `writeOnItsOwn`, which never throws; `RedriveAuditTest` covers a failing write |
| SPEC-0145 and SPEC-0150 change the same controller | Small separate edits, implemented one after the other |

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `CommandLogIntegrationTest#aRefusedRestCommandKeepsItsPayload` | The REFUSED row's payload, read as JSON, equals the posted command field by field |
| AC-2 | integration | `CommandLogIntegrationTest#aRefusedKafkaCommandKeepsItsPayload` | Source `KAFKA`; the payload equals the command in the command API's form (type, ids of the header, order id) |
| AC-3 | integration | `CommandLogIntegrationTest#aFailedCommandKeepsItsPayload` | With a task that throws: a FAILED row with the payload, and no event |
| AC-4 | integration | `CommandLogIntegrationTest#anAppliedCommandHasNoPayload` | The APPLIED row's payload is null |
| AC-5 | integration | `CommandAuthorizationIntegrationTest#aForbiddenCommandLeavesOneRow` | `403`; one row with outcome `FORBIDDEN`, the type, the order id, the principal, the payload and a reason naming the role; no event for the order |
| AC-6 | unit | `RedriveAuditTest#aCommandRedriveWritesARow` | Source `REDRIVE`, type `CommandRedrive`, the principal, outcome `APPLIED`, the target `topic/partition/offset` in reason and payload |
| AC-6 | integration | `CommandLogIntegrationTest#aDeadLetterRedriveIsInTheCommandLog` | Through the redrive endpoint: the row exists after the call |
| AC-7 | unit | `RedriveAuditTest#aRefusedRedriveWritesARow` (parameterised over the six outcomes) | The mapped outcome, and the redrive's own outcome word in reason and payload |
| AC-8 | unit | `OutboxRedriveServiceTest#aRedrivenRowIsAuditedWithItsOrder` | `record` is called with the outbox row's order id after commit |
| AC-8 | integration | `CommandLogIntegrationTest#anOutboxRedriveIsInTheCommandLog` | One `REDRIVE` row with type `OutboxRedrive`, target `outbox/<id>`, the operator and the order id |
| AC-9 | integration | `CommandLogIntegrationTest#aFailingLogWriteDoesNotChangeARefusal` | With the command-log write refused: the same status and body as without, and the counter `oms.command_log.write_failures` rises by 1 (the series `oms_command_log_write_failures_total` of `/actuator/prometheus`). The same for a forbidden command |
| AC-10 | integration | `OrderCommandQueryIntegrationTest#refusedAndForbiddenCommandsAreReturnedWithTheirPayload` | Both rows with `payload`, outcomes `REFUSED` and `FORBIDDEN`; a caller not entitled to the order gets the existing refusal |
| AC-11 | integration | `LiquibaseMigrationIntegrationTest#commandLogRowsKeepTheirValuesAndGetAnEmptyPayload` | Rows inserted at the tag before the changelog are unchanged after it, with `payload` null |
| AC-12 | unit (oms-ui) | `OrderHistory.test.tsx` › `shows a forbidden command and a redrive row with their labels` | The FORBIDDEN entry has its classes and label; the REDRIVE row shows `REDRIVE` and the operator; an unknown outcome still renders |
| (limit) | unit | `CommandLogWriterTest#anOversizedPayloadIsNotStored` | A command of more than 32,768 characters of JSON: payload null, the reason's suffix names the size |
| (contract) | unit (oms-contracts) | `CommandLogContractTest#theCommandLogDtoCarriesThePayloadAndTheNewValues` | `payload` on the DTO; `FORBIDDEN` and `REDRIVE` in the enums |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | `oms-contracts/src/main/openapi/oms-query-api.yml` only |
| P-02 | Specification before code, generated models only | comply | The contract changes first; the DTO and enums are generated |
| P-03 | Never edit generated code | comply | No generated file is edited |
| P-04 | Contracts evolve compatibly | comply | One optional property and two enum values are added; the only consumer is changed here |
| P-05 | Every state change is recorded in the event log | n/a | None of the new rows records a state change; applied commands are in the event log as before |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published; redrives keep their approved path |
| P-07 | Schema changes through new Liquibase changesets | comply | A new changelog with a tag and a rollback |
| P-08 | Concurrency and idempotency are explicit | comply | Each row is one insert in its own transaction; a retried command writes a row per attempt, as today |
| P-09 | Commands and queries stay separate | comply | The command API is unchanged; the query API gains read-only fields |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition |
| P-11 | Layering and conventions | comply | The writer stays the one place that writes the command log; the DTO is mapped by its MapStruct mapper |
| P-12 | Jackson 3 only | comply | The payload is written and read with `tools.jackson` |
| P-13 | Errors and validation follow the framework specs | comply | `403` and the redrive problems are unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above |
| P-15 | Observability | comply | The log line, the counters and the write-failure counter stay; the audit facts become durable |
| P-16 | Security | comply | Refused access is now recorded with who and what; the payload is served under the order's entitlements only |
| P-17 | Simplicity and dependencies | comply | One column, two enum values, no dependency |
| P-18 | Modules build standalone | comply | oms-contracts, oms-core and oms-ui each build on their own |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/domain/model/command-log.md` — the payload and its size limit, FORBIDDEN,
  REDRIVE rows and their columns, rows without an order id and the open retention question.
- `oms-knowledge-base/domain/interfaces/query-api.md` — the new property and enum values.
- `oms-knowledge-base/infrastructure/observability.md` — the redrive runbook: the command log is
  the lasting record, the log line the quick one.
- `oms-knowledge-base/architecture/technical-debt/technical-debt-register.md` — a new entry:
  retention of command-log rows without an order.
- `oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md` and `log.md` —
  R-9 and R-11 closed.
- `oms-knowledge-base/ui/` — the order history page, if it lists the outcome labels.
