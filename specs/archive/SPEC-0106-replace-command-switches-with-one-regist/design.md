# Design — SPEC-0106: Replace command switches with one registry

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

oms-core knows its 15 command types in five hand-written lists (all paths under
`oms-core/src/main/java/org/example/oms/`):

| Where | What it lists |
|---|---|
| `config/CommandListener.java` `toCommand` | 15-case `switch` over Avro records (`org.example.common.model.msg.*Cmd`) → command-API model (`org.example.common.model.cmd.*Cmd`), then `CommandHeaderMapper.apply(header, model)`; `default` throws `IllegalArgumentException("Unsupported command type: " + FQN)` so the record dead-letters |
| `service/command/CommandDispatcher.java` `route` | `instanceof` chain: `OrderCreateCmd` → `OrderCreateCommandProcessor`, `ExecutionCreateCmd` → `ExecutionCommandProcessor` (via `OrderMapper.toExecution`), `OrderPlaceCmd` → `OrderPlaceCommandProcessor`, `ExecutionLifecycleCommandProcessor.supports` → that processor, `OrderLifecycleCommandProcessor.supports` → that processor; otherwise `CommandDispatch.Unsupported` |
| `service/command/CommandDispatcher.java` `orderIdOf` | 14-case `switch` for the `command_log` FAILED/Unsupported row |
| `service/execution/ExecutionLifecycleCommandProcessor.java` | static `supports` (bust/whack/correct) and static `orderIdOf` (also used inside `process`, line ~98) |
| `service/lifecycle/OrderLifecycleCommandProcessor.java` | static `supports` (9 lifecycle types) |
| `api/CommandController.java` `executeCommand` | `command instanceof OrderPlaceCmd` → `urn:oms:error:placement-refused`; `ExecutionLifecycleCommandProcessor.supports(command)` → `urn:oms:error:execution-refused` |

Inline fully qualified names appear in all three entry classes because the `cmd` and `msg`
packages share simple names.

Each `route` branch also adapts its processor's own result class (`OrderCreateResult`,
`ExecutionProcessingResult`, `OrderPlaceResult`, `ExecutionLifecycleResult`,
`OrderLifecycleResult`) into a `CommandDispatch` (`Applied` / `Refused` / `Unsupported`, in
`service/command/CommandDispatch.java`). The dispatcher's transaction and command-log handling
(`dispatchBound`) is independent of the type and stays.

Tests that construct these classes by hand: `config/CommandListenerTest`,
`service/command/CommandDispatcherTest`, `api/CommandControllerWebMvcTest` (all build the real
dispatcher over mocked processors), and
`service/lifecycle/OrderLifecycleCommandProcessorTest#expireAndClose_areLifecycleCommands` (calls
`supports`).

Knowledge base read: `architecture/patterns/kafka-messaging.md` (Consuming), 
`architecture/patterns/transaction-handling.md` (Where the boundary is),
`domain/model/command-log.md`, `architecture/context/c4-model.md` (commands section),
`specs/project.md` (tests). Closest existing example: the Spring-wired `CommandDispatcher` itself
and `OrderMapper`; there is no existing registry pattern in oms-core, so the design keeps it to one
small value class, one lookup class and one declaration class in the existing
`service.command` package.

**Assumptions about earlier tickets (implementation order 0107 → 0106 → 0108 → …):**

- **A1 — SPEC-0107** is done. It moves `ErrorClassifier` & co. into `org.example.kafka.errors` and
  leaves `CommandListener.consume`/`handle`, `CommandDecoder` and
  `KafkaConsumerConfig.commandErrorHandler` behaviourally as they are today. This ticket touches only
  the listener's mapping step (`toCommand`) and its constructor; whatever import changes 0107 made in
  the listener are kept.
- **A2 — SPEC-0108** comes *after* this ticket. The five per-processor result classes still exist
  when this is implemented; the registry's handlers read them. 0108 then rewrites only the five
  result adapters in `CommandRegistrations` (see Approach) to read its shared result type.
- **A3 — SPEC-0098** comes later and adds a per-type role to `CommandType` (see Extension points).
  This ticket adds no role.

## Approach

Three new classes in `org.example.oms.service.command`, and the five lists rewritten on top of them.

```mermaid
flowchart LR
  K[CommandListener] -- "registry.fromAvro(record)" --> R[CommandRegistry]
  K -- "headerMapper.apply" --> K
  K --> D[CommandDispatcher]
  C[CommandController] --> D
  J[EndOfDay / Expiry jobs] --> D
  D -- "registry.find(cmd) → type.handle(cmd, origin)" --> R
  D -- "registry.orderIdOf(cmd)" --> R
  C -- "registry.refusalProblemType(cmd)" --> R
  G[CommandRegistrations @Configuration] -- "15 CommandType entries" --> R
  R -. handler .-> P1[OrderCreateCommandProcessor]
  R -. handler .-> P2[ExecutionCommandProcessor]
  R -. handler .-> P3[OrderPlaceCommandProcessor]
  R -. handler .-> P4[ExecutionLifecycleCommandProcessor]
  R -. handler .-> P5[OrderLifecycleCommandProcessor]
```

### 1. `CommandType<C extends Command, R extends SpecificRecord>` — one entry

An immutable `final class` (not a record, so components can be added without touching existing
call sites) with a small hand-written fluent builder:

```java
public final class CommandType<C extends Command, R extends SpecificRecord> {
    private final Class<C> model;                 // e.g. OrderAcceptCmd.class (cmd package)
    private final Class<R> avro;                  // e.g. msg.OrderAcceptCmd.class
    private final Function<R, C> fromAvro;        // record → model, WITHOUT the header
    private final Function<C, String> orderId;    // the order the command names; may return null
    private final CommandHandler<C> handler;      // processor call + result → CommandDispatch
    private final URI refusalProblemType;         // null = refusal answered as a 400 CommandResult

    public static <C extends Command, R extends SpecificRecord> Builder<C, R> of(Class<C> model, Class<R> avro);
    // Builder: fromAvro(..), orderId(..), handler(..), refusalProblemType(..), build()
    // build() requires model, avro, fromAvro, orderId, handler (NullPointerException naming the
    // missing part and the type); refusalProblemType optional.

    public Class<C> model(); public Class<R> avro(); public URI refusalProblemType();
    public String name();                                   // model.getSimpleName()

    // Type-safe bridges used by the registry (cast via Class#cast, no unchecked casts):
    Command fromAvro(SpecificRecord record);                // fromAvro.apply(avro.cast(record))
    String orderIdOf(Command command);                       // orderId.apply(model.cast(command))
    CommandDispatch handle(Command command, CommandOrigin origin); // handler.handle(model.cast(command), origin)
}

@FunctionalInterface
public interface CommandHandler<C extends Command> {
    CommandDispatch handle(C command, CommandOrigin origin);
}
```

### 2. `CommandRegistry` — lookup and checks

A plain class (bean produced by `CommandRegistrations`), constructed from a
`List<CommandType<?, ?>>`:

- Constructor builds two `Map<Class<?>, CommandType<?, ?>>` indexes (by model class, by Avro class).
  A second entry for an already-indexed model **or** Avro class throws
  `IllegalStateException("Duplicate command registry entry for <SimpleName>")`. Because the
  registry is a bean, this fails application-context startup (AC-5).
- `Optional<CommandType<?, ?>> find(Command command)` — by `command.getClass()` (exact class;
  empty for `null` or an unregistered type).
- `Command fromAvro(SpecificRecord record)` — by `record.getClass()`; unregistered → throws
  `IllegalArgumentException("Unsupported command type: " + record.getClass().getName())`, the exact
  message today's `default` branch throws (AC-6).
- `String orderIdOf(Command command)` — `find(command).map(t -> t.orderIdOf(command)).orElse(null)`.
- `Optional<URI> refusalProblemType(Command command)`.
- `Collection<CommandType<?, ?>> types()` — unmodifiable, in declaration order (for tests and for
  SPEC-0098).

### 3. `CommandRegistrations` — the one declaration

`@Configuration(proxyBeanMethods = false)` in `service.command`, no profile (the dispatcher exists in
every profile, so the registry must too):

```java
@Bean
CommandRegistry commandRegistry(OrderCreateCommandProcessor create, ExecutionCommandProcessor fill,
        OrderPlaceCommandProcessor place, OrderLifecycleCommandProcessor lifecycle,
        ExecutionLifecycleCommandProcessor executionLifecycle, OrderMapper orderMapper) {
    return new CommandRegistry(types(create, fill, place, lifecycle, executionLifecycle, orderMapper));
}

/** Every command type oms-core handles, once. Public so tests can build a real registry over mocks. */
public static List<CommandType<?, ?>> types(...same params...) { return List.of( ...15 entries... ); }
```

It imports the `cmd` models; the Avro class is written fully qualified, in this file only, next to
its model (unavoidable: same simple names; this is the single place both packages meet). The
15 entries, in the discriminator order:

| Model (`cmd`) | `fromAvro` (moved verbatim from `toCommand`) | `orderId` | handler | `refusalProblemType` |
|---|---|---|---|---|
| OrderCreateCmd | `new OrderCreateCmd().order(orderMapper.toCmdOrder(m.getOrder()))` | `c -> null` | `created(create, …)` | — |
| OrderAcceptCmd | `.orderId` | `getOrderId` | `lifecycle(…)` | — |
| ExecutionCreateCmd | `.execution(orderMapper.toCmdExecution(m.getExecution()))` | `execution != null ? execution.orderId : null` | `filled(fill, orderMapper, …)` | — |
| OrderRejectCmd | `.orderId .text` | `getOrderId` | `lifecycle` | — |
| OrderCancelCmd | `.orderId .text` | `getOrderId` | `lifecycle` | — |
| OrderCancelRequestCmd | `.orderId` | `getOrderId` | `lifecycle` | — |
| OrderCancelRejectCmd | `.orderId .text` | `getOrderId` | `lifecycle` | — |
| OrderExpireCmd | `.orderId .text` | `getOrderId` | `lifecycle` | — |
| OrderCloseCmd | `.orderId .text` | `getOrderId` | `lifecycle` | — |
| OrderPlaceCmd | `.orderId .orderQty .ordType(enum by name) .price .timeInForce(enum by name) .exDestination` | `getOrderId` | `placed(place, …)` | `urn:oms:error:placement-refused` |
| OrderReplaceRequestCmd | `.orderId .orderQty .price` | `getOrderId` | `lifecycle` | — |
| OrderReplaceCmd | `.orderId .text` | `getOrderId` | `lifecycle` | — |
| ExecutionBustCmd | `.orderId .executionId` | `getOrderId` | `executionLifecycle(…)` | `urn:oms:error:execution-refused` |
| ExecutionWhackCmd | `.orderId .executionId` | `getOrderId` | `executionLifecycle` | `urn:oms:error:execution-refused` |
| ExecutionCorrectCmd | `.orderId .execRefId .execId .lastQty .lastPx .transactTime(Instant → OffsetDateTime UTC, null-safe)` | `getOrderId` | `executionLifecycle` | `urn:oms:error:execution-refused` |

The five **result adapters** are private static methods in `CommandRegistrations`, each the body of
today's `route` branch moved verbatim (same messages, same `created` flags, same
`OrderEventAppender.commandIdOf` for the refused command id, same `firstFailure` fallback and
"Execution processing failed" prefix logic, same `notFound` on placement). Together with the two
problem-type `URI` constants and the enum/time helpers, they and the 15 entries are the whole file.
`refused(...)` and `firstFailure(...)` move here from the dispatcher.

### 4. The rewritten entry classes

- **`CommandListener`**: constructor drops `OrderMapper`, adds `CommandRegistry`. `toCommand` becomes
  `commandHeaderMapper.apply(header, commandRegistry.fromAvro(command))`. Ordering is preserved:
  an unregistered record throws before the header is touched, inside the existing `try`, so it is
  counted `failed` and rethrown to the error handler exactly as today. MDC, metric tags
  (`type = record simple name`) and outcome counting are untouched.
- **`CommandDispatcher`**: constructor becomes `(CommandRegistry, CommandLogWriter, EntityManager)`
  — the five processors and `OrderMapper` move to `CommandRegistrations`. `route` becomes
  `registry.find(command).map(t -> t.handle(command, origin)).orElseGet(() -> unsupported(command))`,
  where `unsupported` is today's tail (WARN log, `CommandDispatch.Unsupported(orderIdOf, type,
  "Command type not yet implemented: " + type)`). `orderIdOf(command)` delegates to
  `registry.orderIdOf`. `dispatch`/`dispatchBound`/`reasonOf`/`markRollbackOnly` are unchanged.
- **`CommandController`**: adds `CommandRegistry` to its constructor. The two type-specific
  `Refused` cases collapse into one, placed after the `duplicate` and `notFound` cases (order kept):

  ```java
  case CommandDispatch.Refused refused when commandRegistry.refusalProblemType(command).isPresent() -> {
      log.warn("Command refused: {}", refused.reason());
      throw new CommandRefusedException(HttpStatus.BAD_REQUEST,
              commandRegistry.refusalProblemType(command).get(), refused.reason());
  }
  ```

  `java.net.URI` is imported instead of written inline.
- **`ExecutionLifecycleCommandProcessor`**: static `supports` and `orderIdOf` removed. `process`
  reads the order id inside its existing per-type `switch` (`orderId = cmd.getOrderId()` in each of
  the three arms) — the switch stays, as the proposal scopes. Its `default` arm still throws.
- **`OrderLifecycleCommandProcessor`**: static `supports` removed; `process` unchanged.

Mapping of the proposal's *What Changes*:

| Proposal bullet | Where |
|---|---|
| one registry, one entry per type, declaring model, Avro + mapping, order id, processor + result → `CommandDispatch`, refusal problem type | `CommandType`, `CommandRegistry`, `CommandRegistrations` |
| listener, dispatcher, controller ask the registry | §4 |
| static `supports()`/`orderIdOf()` and inline FQNs go away | §4; FQNs of Avro classes remain only in `CommandRegistrations` |
| no behaviour change | adapters and mappings moved verbatim; existing tests' assertions untouched |

### Extension points for later tickets

- **SPEC-0098 (role per type):** add one field to `CommandType` (e.g. `Set<String> roles`, or an
  enum) with a builder method `.roles(...)`, defaulting to the empty set (= deny by default, as 0098
  requires), plus `CommandRegistry.rolesOf(Command)`. Existing `CommandType.of(...)...build()` call
  sites compile unchanged; 0098 then adds `.roles(...)` to the entries in `CommandRegistrations`.
  If 0098 keeps its mapping in configuration, it can bind that config onto the registry by type
  name (`CommandType.name()`), still with the registry as the single list of types.
- **SPEC-0108 (shared result type):** only the five result adapters in `CommandRegistrations` read
  processor results; 0108 rewrites those, nothing else in routing.
- **SPEC-0109:** the AC-7 structural test can become an ArchUnit rule.

## Contract Changes

None — no OpenAPI, Avro, topic or header changes. The registry reads the existing generated
classes. The completeness test (AC-4) reads the generated `Command` class's `@JsonSubTypes`, which
comes from the `oms-cmd-api` discriminator mapping.

## Data & Persistence

None — no entity, table or changelog changes. `command_log` rows are written by the unchanged
`CommandLogWriter` calls in the dispatcher, with the same order id (now from
`CommandRegistry.orderIdOf`).

## Events & Messaging

None changed. Consumption of `commands` is the same: decode in `CommandDecoder`, map, dispatch.
An unregistered record (`QuoteCreateCmd`, `QuoteRequestCreateCmd`) still throws
`IllegalArgumentException` with the same message, is counted
`oms.commands.consumed{type,outcome=failed}` and is classified non-retryable by the (SPEC-0107)
error policy, so it reaches `commands.oms-core.DLT` with its original bytes. No `order_events`,
outbox or idempotency changes: duplicate detection stays in the processors' pipelines.

## Domain, State & Orchestration

None changed. No state-machine transitions, pipeline tasks or validation rules change. Each
processor is called with the same arguments (`process(cmd, origin.receivedAt())`;
`ExecutionCommandProcessor.process(orderMapper.toExecution(cmd.getExecution()), cmd)`). Error
responses are unchanged:

| Outcome | Answer |
|---|---|
| Applied | 201 (create, execution create, place — `created=true`), 200 otherwise |
| Refused, duplicate | 409 `urn:oms:error:duplicate-command` |
| Refused, not found (placement) | 404 `urn:oms:error:not-found` |
| Refused, entry has `refusalProblemType` | 400 with that problem type (place, bust/whack/correct) |
| Refused, otherwise | 400 `CommandResult` FAILED |
| Unregistered type | 501 "Command type not yet implemented", REFUSED `command_log` row |
| Exception | unchanged `GlobalExceptionHandler` mapping; FAILED row with `registry.orderIdOf` |

## Alternatives & Decisions

- **D1 — One `@Configuration` declaring all 15 entries as data (`CommandType` values), with handlers
  as lambdas over the processors.** *Rejected:* (a) an `enum CommandKind` — enum constants cannot
  hold Spring beans (processors), so routing would need a second lookup from enum to bean, i.e. a
  second list; (b) each processor declaring the types it handles (e.g. a `CommandProcessor`
  interface with `handledTypes()` and Spring collecting them) — spreads the declaration over five
  classes, keeps the Avro mapping and refusal type elsewhere, and is exactly the `supports()` pattern
  the ticket removes; (c) one `@Bean` per entry collected as `List<CommandType>` — 15 bean methods
  instead of one readable list, with no gain. The chosen form gives one file to read for "which
  commands exist and what happens to each".
- **D2 — `CommandType` is a final class with a hand-written builder, not a record or Lombok
  `@Builder`.** A record's canonical constructor breaks every call site when SPEC-0098 adds a
  component; Lombok's builder on a generic type needs explicit type witnesses
  (`CommandType.<A, B>builder()`). `CommandType.of(Model.class, Avro.class)` infers both type
  parameters from the class literals, so the `fromAvro`/`orderId`/`handler` lambdas are typed.
- **D3 — Avro → model mapping stays hand-written, moved verbatim into the entries**, not converted
  to MapStruct. The existing code maps explicitly on purpose (Jackson's `convertValue` fails on Avro
  records; enum-by-name and `Instant → OffsetDateTime` conversions). Rewriting it in MapStruct would
  add risk to a behaviour-neutral refactor; `OrderMapper` (MapStruct) is still used for the nested
  `Order`/`Execution`, as today.
- **D4 — Header mapping stays in the listener** (`CommandHeaderMapper.apply` after
  `registry.fromAvro`), so the registry has no Kafka/header concern and the "unsupported throws
  first" order is unchanged.
- **D5 — Lookup by exact runtime class.** Generated models and Avro classes are leaf classes; an
  exact-class map is O(1) and cannot silently match a supertype. A subclass (never produced by the
  generators or Jackson) would be treated as unregistered — 501/DLT, i.e. fail closed.
- **D6 — Completeness test enumerates Avro classes with Spring's
  `ClassPathScanningCandidateComponentProvider` + `AssignableTypeFilter(SpecificRecordBase.class)`**
  over `org.example.common.model.msg`, and model classes from `Command`'s `@JsonSubTypes`. No new
  dependency (spring-context and Avro are already on the test classpath). Rejected: hard-coding the
  15 names in the test (would not catch a new contract type) and adding ArchUnit/ClassGraph now
  (SPEC-0109's call).
- **D7 — AC-7 proven by a plain JUnit source-text test** (as the proposal fixes) plus reflection on
  the two processors.

No new dependency, no build or config change (P-17).

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A mapping or adapter changes behaviour while being moved | Moved verbatim; existing `CommandListenerTest`, `CommandDispatcherTest`, `CommandControllerWebMvcTest` and all command integration tests run with unchanged assertions; new parameterised tests cover all 15 types (AC-1..AC-3) |
| Bean cycle (registry ↔ processors ↔ dispatcher) | Processors do not depend on the dispatcher or registry (checked: they inject tasks/orchestrator only); `EndOfDayService`/`OrderExpiryService` depend on the dispatcher only. The graph is processors → registry → dispatcher → controller/listener/jobs |
| `query` profile context missing a processor bean the registry needs | Registry has the same dependencies the dispatcher has today and no profile, so it is created exactly where the dispatcher already is; `QueryProfileGuardTest` and the query-profile integration tests catch a regression |
| Test fixtures must change constructors | Only `setUp` fixtures change (`new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(mocks…)), log, em)`), not assertions — consistent with AC-2's "without changes to their assertions" |
| Classpath scanning misses Avro classes when oms-contracts is a jar | Spring scanning reads jars and directories alike; the test additionally asserts it found ≥ 17 command records (15 + 2 quotes), so an empty scan fails loudly instead of passing vacuously |
| Removing `supports` breaks `OrderLifecycleCommandProcessorTest#expireAndClose_areLifecycleCommands` | That test is replaced by `CommandRegistryTest#eachTypeRoutesToItsProcessor`, which asserts expire and close (and the other 13) route to their processor |

## Test Strategy

All new tests are unit tests in `oms-core/src/test/java` (JUnit 5, Mockito, no Docker); the
existing integration tests are the behaviour baseline.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | `org.example.oms.config.CommandListenerTest` (all existing methods, unchanged assertions; `setUp` builds the dispatcher from `CommandRegistrations.types(mocks)`) | per-type field and header mapping, counting, MDC as before |
| AC-1 | unit | `CommandListenerTest#eachRegisteredType_isMappedWithItsHeaderAndCounted` (new, `@ParameterizedTest` over one sample Avro record per 15 types, listener over a mocked `CommandDispatcher`) | dispatcher receives a model whose class simple name equals the record's, with `type`, `version`, `commandId`, `correlationId`, `causationId`, `sentAt` from the header and the record's fields; `oms.commands.consumed{type=<name>,outcome=applied}` = 1, and `refused` when the mock returns `Refused` |
| AC-2 | unit | `org.example.oms.service.command.CommandRegistryTest#eachTypeRoutesToItsProcessor` (new, parameterised over 15 model types, mocked processors) | `type.handle` calls exactly the expected processor (create/fill/place/order lifecycle/execution lifecycle) and no other; `Applied.created` true only for create, execution create, place |
| AC-2 | unit | `CommandRegistryTest#refusalProblemTypes` (new) | place → `urn:oms:error:placement-refused`; bust/whack/correct → `urn:oms:error:execution-refused`; the other 11 → empty |
| AC-2 | unit / web-mvc | `CommandDispatcherTest` (existing 7 methods), `org.example.oms.api.CommandControllerWebMvcTest` (existing 8 methods) — unchanged assertions, only fixtures | statuses, bodies, problem types, duplicate 409, command-log calls |
| AC-2 | web-mvc | `CommandControllerWebMvcTest#placementRefusal_isPlacementRefusedProblem`, `#executionLifecycleRefusal_isExecutionRefusedProblem`, `#placementNotFound_is404` (new) | 400 with the respective problem type; 404 `urn:oms:error:not-found` for a not-found placement |
| AC-2 | integration | existing `OrderLifecycleIntegrationTest`, `OrderPlaceIntegrationTest`, `ExecutionBustIntegrationTest`, `ExecutionCorrectionIntegrationTest`, `ExecutionLifecycleIntegrationTest`, `CommandLogIntegrationTest`, `CommandListenerKafkaIntegrationTest`, `DuplicateCommandIntegrationTest` — unchanged | end-to-end statuses, problem types, `command_log` rows over REST and Kafka |
| AC-3 | unit | `CommandDispatcherTest#failureLogsTheOrderIdOfEveryRegisteredType` (new, parameterised over 15 types; the routed processor mock throws) | `commandLog.failed(cmd, origin, expectedOrderId, reason)` with the command's `orderId`; `execution.orderId` for `ExecutionCreateCmd`; `null` for `OrderCreateCmd`; exception rethrown |
| AC-4 | unit | `org.example.oms.service.command.CommandRegistryCompletenessTest#everyDiscriminatorSubtypeHasAnEntry`, `#everyAvroCommandRecordHasAnEntryExceptQuotes`, `#everyEntryHasAModelAndAnAvroClass` (new) | sets equal in both directions; the failure message names each missing or extra type; the Avro scan found ≥ 17 records whose `header` field schema is `org.example.common.model.msg.CommandHeader`; unhandled list is exactly `QuoteCreateCmd`, `QuoteRequestCreateCmd` |
| AC-5 | unit | `CommandRegistryTest#duplicateModelClass_isRejectedNamingTheType`, `#duplicateAvroClass_isRejectedNamingTheType` (new) | `IllegalStateException` whose message contains the simple name |
| AC-5 | unit (context) | `CommandRegistryStartupTest#duplicateEntryFailsStartup` (new, `ApplicationContextRunner` with a user configuration that provides a `CommandRegistry` built from `types(mocks)` plus a duplicate `OrderAcceptCmd` entry) | `context.getStartupFailure()` is non-null and its root-cause message names `OrderAcceptCmd`; the same runner with the plain list starts |
| AC-6 | unit | `CommandListenerTest#unhandledCommandType_throwsSoItReachesTheDlt`, `#countsAppliedRefusedFailed` (existing, unchanged) | `QuoteCreateCmd` throws, nothing dispatched, `{type=QuoteCreateCmd,outcome=failed}` = 1 |
| AC-6 | integration | `CommandDeadLetterIntegrationTest#unhandledUndecodableAndGarbageKeepTheirBytes` (existing, unchanged) | the `QuoteCreateCmd` record reaches `commands.oms-core.DLT` with its original bytes |
| AC-6 | unit | `CommandDispatcherTest#unregisteredType_isUnsupportedAndLoggedRefused` (new; registry built from `types(...)` without `OrderCloseCmd`) | outcome `Unsupported` with message "Command type not yet implemented: OrderCloseCmd"; `commandLog.refused(...)` called; no processor called |
| AC-6 | web-mvc | `CommandControllerWebMvcTest#unregisteredType_returns501` (new; same partial registry) | 501, body `CommandResult` FAILED "Command type not yet implemented" |
| AC-7 | unit | `org.example.oms.service.command.CommandRoutingStructureTest#entryClassesHaveNoTypeSwitchesOrQualifiedNames`, `#lifecycleProcessorsHaveNoStaticSupportsOrOrderIdOf` (new) | reads `src/main/java/.../CommandListener.java`, `CommandDispatcher.java`, `CommandController.java` with comments stripped and outside `package`/`import` lines finds no `case <Name>Cmd`, no `instanceof <Name>Cmd`, no `org.example.common.model.` or `org.example.oms.`; reflection finds no static method named `supports` or `orderIdOf` on `OrderLifecycleCommandProcessor` and `ExecutionLifecycleCommandProcessor` |

`OrderLifecycleCommandProcessorTest#expireAndClose_areLifecycleCommands` is deleted; its claim is
covered by `CommandRegistryTest#eachTypeRoutesToItsProcessor`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract files touched |
| P-02 | Specification before code, generated models only | comply | Registry uses the generated `cmd` and `msg` classes; no hand-written models; completeness is checked against the generated discriminator and Avro classes |
| P-03 | Never edit generated code | comply | Nothing under `build/generated*` changes |
| P-04 | Contracts evolve compatibly | n/a | No contract change |
| P-05 | Every state change is recorded in the event log | comply | Processors and their pipelines (which append through `OrderEventAppender`) are called exactly as before; no new state change |
| P-06 | Kafka only through the transactional outbox | comply | No Kafka producer use added; outbox staging unchanged |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | Dedup and optimistic locking stay in the processors' pipelines; dispatch transaction unchanged; existing duplicate tests run unchanged |
| P-09 | Commands and queries stay separate | comply | Registry covers command types only, in the command path |
| P-10 | State transitions go through the state machine and task pipeline | comply | Routing only; transitions still go through each processor's pipeline and state machine |
| P-11 | Layering and conventions | comply | New classes in `org.example.oms.service.command`; constructor injection; controller stays thin (asks the registry for the problem type); mapping kept hand-written as today (D3) |
| P-12 | Jackson 3 only | comply | Only `com.fasterxml.jackson.annotation.JsonSubTypes` is read, in a test (allowed annotation package) |
| P-13 | Errors and validation follow the framework specs | comply | Same RFC 7807 problem types and statuses; no exception swallowed (unregistered Kafka record still throws) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC mapped above to existing and new tests, written before the rewrite |
| P-15 | Observability | comply | `oms.commands.consumed` tags, MDC ids and log lines unchanged; WARN for unsupported type kept |
| P-16 | Security | comply | No secrets or input boundary change; unregistered types fail closed (501/DLT); prepares SPEC-0098's per-type role |
| P-17 | Simplicity and dependencies | comply | No new dependency or build change; three small classes replace five lists (D1–D6) |
| P-18 | Modules build standalone | comply | oms-core only; `cd oms-core && ./gradlew check` |
| P-19 | Documentation follows behaviour | comply | Pages below describe routing via the registry and how to add a command type |

## Knowledge Base Updates

- `architecture/patterns/kafka-messaging.md` — Consuming step 1/3: decode → `CommandRegistry`
  maps the record (unregistered type → DLT) → dispatch; add a short "Adding a command type" note:
  contract in oms-contracts, one `CommandType` entry in `CommandRegistrations`, the completeness
  test fails until it exists.
- `architecture/patterns/transaction-handling.md` — "Where the boundary is": the dispatcher routes
  through `CommandRegistry` to the processor named by the type's entry (list all five processors).
- `domain/model/command-log.md` — the order id of a FAILED/unsupported row comes from the type's
  registry entry (one sentence).
- `architecture/context/c4-model.md` — commands section: mention the registry between entry points
  and processors (one line).
- Generated `openwiki/` pages are regenerated, not hand-edited.
