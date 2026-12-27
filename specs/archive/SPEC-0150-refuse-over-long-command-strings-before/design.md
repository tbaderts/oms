# Design — SPEC-0150: Refuse over-long command strings before the database

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The contract.** `oms-contracts/src/main/openapi/oms-cmd-api.yml` has 15 command types under
  `Command`. Of their plain strings (not enums, not dates), nine have a `maxLength`: `commandId`
  (64), `correlationId` and `causationId` (255), and `text` of the reject, cancel, cancel-reject,
  expire, close and replace commands (255). The others have none; the full list is in Contract
  Changes.
- **Generated models.** The generator writes `@Size(max = n)` on the getter of a string with a
  `maxLength`, and `@Valid` on nested models, into `org.example.common.model.cmd`.
- **REST.** `CommandController#executeCommand(@Valid Command command)` validates the body.
  `GlobalExceptionHandler#handleMethodArgumentNotValid` answers `400`, type
  `urn:oms:error:validation-failed`, code `OMS-VAL-002`, with `errors` keyed by field path
  (`order.clOrdId`) and the constraint's message (`size must be between 0 and 255`).
- **Kafka.** `CommandListener` decodes the Avro record, converts it to the command API's model
  (`commandRegistry.fromAvro`, `CommandHeaderMapper`) and calls `CommandDispatcher.dispatch`. No
  bean validation runs on this path.
  - A `CommandDispatch.Refused` is logged as REFUSED in the command log by the dispatcher and
    acknowledged by the listener.
  - For a type whose refusal is kept (`commandRegistry.keepsRefusal`, the venue's facts,
    SPEC-0135) the listener throws `VenueFactRefusedException`, and the error handler writes the
    record to the dead-letter topic at once.
- **The command log.** `CommandLogWriter.entry(...)` cuts the reason to 1000 characters and
  nothing else. A row whose insert fails is counted in the write-failure counter and not written.
- **The columns** (read from the migrated database, changelog 029): every string a command
  carries is stored in `VARCHAR(255)` columns of `orders`, `executions`, `order_events`,
  `order_event_keys`, `outbox`, `order_execution_projection` and `command_log`, with one
  exception: `command_log.type` is `VARCHAR(64)`.
- **The error policy.** `ErrorClassifier` in oms-kafka-errors decides what is retried. Of the
  database's errors only SQLState `42501` is not retryable today; `ErrorClassifierTest` pins the
  table.
- Existing tests: `CommandControllerWebMvcTest` (validation answers), `CommandListenerTest`,
  `VenueFactRefusalIntegrationTest`, `DecimalPrecisionContractTest` (reflects on the generated
  models).

Closest example: SPEC-0135's refusal of venue facts, and the `@Digits` limits with their contract
test.

## Approach

### 1. Limits in the contract

Every plain string of every command gets a `maxLength` (Contract Changes). The generated models
then carry `@Size(max = …)`, and REST refuses a longer value with the existing `400` answer with
no code change (AC-1 to AC-3).

### 2. The same limits on the Kafka path

New class `org.example.oms.service.command.CommandStringLimits` (a `@Component` with the
`jakarta.validation.Validator` bean):

```java
/** The over-long strings of a command, as "path: message" joined by "; ", or empty. */
Optional<String> violations(Command command)
```

- It runs `validator.validate(command)` and keeps only the violations of `@Size` whose value is a
  string longer than the annotation's `max`. Path and message are the validator's own
  (`order.clOrdId`, `size must be between 0 and 255`), the ones REST reports (AC-10).
- **Only lengths are checked here.** Required fields, minimum lengths and number ranges of the
  REST contract are not applied to Kafka commands: the proposal limits this ticket to lengths,
  and Kafka commands that are applied today must not start to be refused for another reason.

`CommandDispatcher.dispatch` calls it first, before `beforeTransaction.prepare` and before any
transaction:

```java
Optional<String> tooLong = limits.violations(command);
if (tooLong.isPresent()) {
    String reason = "Validation failed: " + tooLong.get();
    CommandDispatch refused = new CommandDispatch.Refused(
            orderIdOf(command), reason, false, OrderEventAppender.commandIdOf(command), reason);
    logRefusal(command, origin, refused);       // the REFUSED row
    return refused;
}
```

- **A client's request** (create, cancel request, replace request): the listener logs the refusal
  and acknowledges the record on its first delivery (AC-4).
- **A venue fact** (accept, fill, reject, …): the listener's existing rule throws
  `VenueFactRefusedException`, and the record is on the dead-letter topic at once (AC-5).
- **REST** never reaches this with an over-long string; the check runs there too and finds
  nothing. It costs one validation of a small object.
- No order, event or outbox row is written: no transaction was opened.

### 3. The REFUSED row when an id is the over-long value

`CommandLogWriter.entry(...)` cuts `commandId`, `orderId` and `principal` to 255 and `type` to 64
characters, the lengths of their columns, with constants on `CommandLogEntry` next to
`MAX_REASON_LENGTH`. The reason names the field and its limit, so the row is written and says
what was cut.

### 4. The drift test

`CommandStringColumnsIntegrationTest` (oms-core, against the migrated PostgreSQL of the
integration tests):

- It lists every string property of every command model by reflection, starting from the
  subtypes of `Command` and following nested models.
- A table in the test, `COLUMNS`, names for each property path the columns it is stored in
  (`order.clOrdId → orders.cl_ord_id, order_execution_projection.cl_ord_id`), or `NOT_STORED`.
  A property that is missing from the table fails the test, so a new command string cannot be
  added without deciding where it goes.
- For each column it reads `character_maximum_length` from `information_schema.columns` and
  asserts that the property's `@Size.max` is not greater.
- The comparison is a static method, `drift(limits, columnLengths)`, so a unit test can give it
  a shortened column and see it fail (AC-7).

### 5. The net: database data exceptions

`ErrorClassifier.isNotRetryable` treats an `SQLException` whose SQLState starts with `22` as not
retryable, in the loop that already reads `42501`:

```java
String state = sql.getSQLState();
if (INSUFFICIENT_PRIVILEGE.equals(state) || (state != null && state.startsWith(DATA_EXCEPTION_CLASS))) {
    return true;
}
```

On Kafka the command's error handler then writes the record to the dead-letter topic on its
first failure (AC-8). Lock timeouts (`55P03`), deadlocks (`40P01`), serialization failures
(`40001`) and connection errors (class `08`) stay retryable (AC-9). REST is not changed by this:
a data exception that validation missed is still a `500` there.

Mapping of the proposal's What Changes: a maximum on every string → part 1; refused on both
paths → parts 1 and 2; one set of limits → part 2; the drift test → part 4; data exceptions →
part 5.

## Contract Changes

`oms-cmd-api.yml`, `maxLength` added. Not breaking: every limit is the length of the column, so
every value that can be stored today is accepted.

| Schema | Properties | `maxLength` |
|---|---|---|
| `Command` | `type` | 64 (`command_log.type`) |
| `Command` | `version` | 255 (not stored; the default) |
| `Order` (the create's payload) | `orderId`, `parentOrderId`, `rootOrderId`, `sessionId`, `clOrdId`, `account`, `origClOrdId`, `securityDesc`, `securityType`, `maturityMonthYear`, `underlyingSecurityType`, `securityId`, `symbol`, `exDestination`, `settlCurrency`, `securityExchange`, `text` | 255 |
| `Execution` (the fill's payload) | `execId`, `orderId`, `execType`, `execRefId`, `lastMkt`, `lastCapacity`, `symbol`, `securityId` | 255 |
| the thirteen commands with `orderId` | `orderId` | 255 |
| `OrderPlaceCmd` | `exDestination` | 255 |
| `ExecutionBustCmd`, `ExecutionWhackCmd` | `executionId` | 255 |
| `ExecutionCorrectCmd` | `execRefId`, `execId` | 255 |

Example:

```yaml
        clOrdId:
          type: string
          maxLength: 255
```

- Unchanged: `commandId` (64), `correlationId`, `causationId` and the six `text` properties
  (255), which have their limit already; enums; dates; numbers.
- Avro: none. A length cannot be stated there.
- The generated server interfaces of oms-core change only in the models' annotations.

## Data & Persistence

None — no table, column or migration changes. The limits follow the columns as they are.

## Events & Messaging

- No topic, schema or payload changes.
- **Consumer behaviour of the `commands` topic** for a record with an over-long string:
  - a client's request is refused and acknowledged on its first delivery, with a REFUSED row;
  - a venue fact goes to the dead-letter topic at once, with the refusal's reason in its
    headers, as every refused venue fact does;
  - a record that passes the check and still raises a data exception goes to the dead-letter
    topic on its first failure instead of after the retry window.
- A redelivered record is checked again and gets the same answer; nothing was written, so there
  is nothing to make idempotent.

## Domain, State & Orchestration

No state or transition changes. The check runs before the command's pipeline, so the validation
engine and the state machine are not involved.

| Path | Over-long string | Answer |
|---|---|---|
| REST | any command | `400`, `urn:oms:error:validation-failed`, `OMS-VAL-002`, `errors: { "<path>": ["size must be between 0 and <n>"] }` |
| Kafka, client request | create, cancel request, replace request | refused, `Validation failed: <path>: size must be between 0 and <n>`, acknowledged |
| Kafka, venue fact | every other type | the same refusal, kept as a dead letter |

## Alternatives & Decisions

- **D1 — The Kafka path uses the generated models' annotations through the validator.**
  Alternative: a hand-written table of limits. Rejected: a second list, which the proposal
  excludes.
- **D2 — Only `@Size` maxima count on Kafka.** Alternative: validate a Kafka command fully, as
  REST does. Rejected for this ticket: it would refuse commands for missing fields the Avro form
  does not carry or the processors tolerate, which is a wider change with its own risks.
- **D3 — The check is in the dispatcher, not in the listener.** The dispatcher writes the command
  log, and every entry path passes it.
- **D4 — A string that is not stored gets 255.** `version` is the only one. An unbounded string
  would fail AC-6, and 255 is the length every stored string has.
- **D5 — The drift test reads the database, not the entities.** The column is what refuses a
  value; `ddl-auto: validate` does not compare lengths.
- **D6 — Class 22 as a whole is not retryable.** Every code in it describes the value, not the
  moment: too long, out of range, wrong form.
- **D7 — The command log cuts ids to its columns.** Otherwise the refusal of an over-long
  `commandId` would be the one refusal without a row.
- No new dependency. Bean validation is already on the classpath for the REST path.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A client sends values over 255 today and gets `500` | It gets `400` with the field named; no stored value is affected |
| A value the OMS derives from command strings is longer than its column: a sender may supply an order id of up to 255 characters, and a causation id built from it (`orderId:eventId`) is then longer | The ids the OMS assigns are short. For a supplied long id the net of part 5 covers the Kafka path and REST answers `500` as today; a tighter limit on ids is the proposal's deferred question |
| The validator's message depends on the JVM's locale | Both paths use the same validator in the same process, so they agree (AC-10); tests compare path and number, not the sentence |
| A column is shortened later | The drift test fails |
| A data exception that would have passed on a retry | None exists in class 22; the dead letter can be redriven after a fix (SPEC-0099) |
| The classifier change reaches every Kafka service | They have no database on their consumer paths; `spec verify` runs them as impacted modules |
| The check adds time to every command | One reflection-cached validation of a small object, before the transaction |

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | web-mvc | `CommandControllerWebMvcTest#anOverLongClOrdIdIsRefusedWith400` | 256 characters: `400`, `OMS-VAL-002`, `errors` has the key `order.clOrdId` with a message containing `255`; the dispatcher is not called |
| AC-1 | integration | `CommandStringLimitsIntegrationTest#aRefusedCreateWritesNothing` | After the `400`: no order, event or outbox row for the `clOrdId` |
| AC-2 | integration | `CommandStringLimitsIntegrationTest#aClOrdIdAtTheLimitIsStoredUnchanged` | 255 characters: applied, and `orders.cl_ord_id` equals the value |
| AC-3 | web-mvc | `CommandControllerWebMvcTest#anOverLongFillStringIsRefusedWith400` (parameterised: `execution.execId`, `execution.lastMkt`, `execution.execRefId`) | `400` with that key in `errors` |
| AC-4 | integration | `CommandStringLimitsIntegrationTest#anOverLongClientRequestOverKafkaIsRefusedOnce` | A create with a 256-character `text`, then a valid create on the same key: one REFUSED row whose reason contains `order.text` and `255`; `oms.commands.consumed{outcome="refused"}` rises by 1 and `failed` by 0; the second create is applied within 5 seconds |
| AC-5 | integration | `CommandStringLimitsIntegrationTest#anOverLongFillOverKafkaIsDeadLetteredAtOnce` | A fill with a 256-character `execId`: on the dead-letter topic within 5 seconds, one delivery, the reason names `execution.execId` |
| AC-6 | unit (oms-contracts) | `StringLengthContractTest#everyCommandStringHasAMaxLength` | Every `String` property of every `Command` subtype and its nested models has `@Size` with a `max` below `Integer.MAX_VALUE` on its getter |
| AC-7 | integration | `CommandStringColumnsIntegrationTest#noLimitIsAboveItsColumn` | Every string property is in `COLUMNS`, and its limit is not above any of its columns' lengths in the migrated database |
| AC-7 | unit | `CommandStringColumnsTest#aShortenedColumnIsReported`, `#aPropertyWithoutColumnsIsReported` | `drift(...)` names the property when a column length is below its limit, and when a property is missing from the table |
| AC-8 | unit (oms-kafka-errors) | `ErrorClassifierTest#aDatabaseDataExceptionIsNotRetryable` | SQLStates `22001`, `22003`, `22007`, `22P02`, directly, as a cause and as a next exception: not retryable |
| AC-8 | integration | `CommandStringLimitsIntegrationTest#aDataExceptionIsDeadLetteredOnItsFirstFailure` | With a spied processor that throws `DataIntegrityViolationException` over an `SQLException` with state `22001`: one delivery, the record on the dead-letter topic within 5 seconds |
| AC-9 | unit (oms-kafka-errors) | `ErrorClassifierTest#transientDatabaseErrorsStayRetryable` | `55P03`, `40P01`, `40001`, `08006`, and an `SQLException` without a state: retryable |
| AC-10 | unit | `CommandStringLimitsTest#theKafkaReasonNamesTheFieldAndLimitRestReports` | For the same create, the path and message of `violations(...)` equal the field and message of the binding error the MVC validator produces |
| (lengths only) | unit | `CommandStringLimitsTest#otherConstraintsAreNotReported` | A command without a required field and with a too-short string gives no violation |
| (command log) | unit | `CommandLogWriterTest#overLongIdsAreCutToTheirColumns` | A 300-character `commandId` and `orderId` give an entry of 255 characters each, and a 100-character type one of 64 |
| (dispatcher) | unit | `CommandDispatcherTest#anOverLongStringIsRefusedBeforeTheTransaction` | Refused, one REFUSED row, no transaction begun, `BeforeTransaction` not called |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The limits are added to `oms-contracts/src/main/openapi/oms-cmd-api.yml` only |
| P-02 | Specification before code, generated models only | comply | The contract changes first; the `@Size` annotations are generated |
| P-03 | Never edit generated code | comply | Nothing under `build/generated` is edited |
| P-04 | Contracts evolve compatibly | comply | Each limit equals the column's length, so no value that is stored today is refused; Avro unchanged |
| P-05 | Every state change is recorded in the event log | n/a | A refused command changes no state; the refusal is in the command log |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published; the dead letter is the error handler's existing path |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | The check is stateless and gives a redelivered record the same answer |
| P-09 | Commands and queries stay separate | comply | Only the command API and its path change |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition; the check runs before the pipeline |
| P-11 | Layering and conventions | comply | A component in `service/command` used by the dispatcher |
| P-12 | Jackson 3 only | n/a | No JSON handling added |
| P-13 | Errors and validation follow the framework specs | comply | REST uses the existing validation-failed problem; Kafka refuses with the same field and message |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above |
| P-15 | Observability | comply | The REFUSED row, the existing refused counter and the dead-letter metrics show each case |
| P-16 | Security | comply | Input is bounded at the boundary; the reason holds the field's name and limit, never the value |
| P-17 | Simplicity and dependencies | comply | The validator and the annotations that exist; no dependency |
| P-18 | Modules build standalone | comply | oms-contracts, oms-kafka-errors and oms-core each build on their own; no class is copied |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/domain/interfaces/command-api.md` — every string has a limit; the table of
  limits; the answer on REST and on Kafka.
- `oms-knowledge-base/framework/validation-engine.md` — the length check before the pipeline, and
  that it is the only bean validation on the Kafka path.
- `oms-knowledge-base/architecture/patterns/kafka-messaging.md` — the error policy table: SQLState
  class 22 is not retryable.
- `oms-knowledge-base/domain/model/command-log.md` — ids are cut to their columns.
- `oms-knowledge-base/log.md` — the entry for this ticket.
