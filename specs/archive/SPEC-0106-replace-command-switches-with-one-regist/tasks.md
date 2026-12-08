# Tasks — SPEC-0106: Replace command switches with one registry

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

Main sources are under `oms-core/src/main/java/org/example/oms/`, tests under
`oms-core/src/test/java/org/example/oms/`; the `files:` lines below are relative to those roots
unless they start with a module or repository folder.

- [x] **T-1** Write `CommandRegistryTest#duplicateModelClass_isRejectedNamingTheType` and `#duplicateAvroClass_isRejectedNamingTheType` (failing), then add `CommandType` (final class, fluent builder `of(model, avro)…build()` with required-part checks naming the missing part, `name()`, type-safe `fromAvro`/`orderIdOf`/`handle` bridges via `Class#cast`), the `CommandHandler` functional interface and `CommandRegistry` (two exact-class indexes; duplicate → `IllegalStateException("Duplicate command registry entry for <SimpleName>")`; `find`, `fromAvro` with the unchanged "Unsupported command type: <FQN>" message, `orderIdOf`, `refusalProblemType`, `types()`) as in design §1–§2 (AC-5)
  - files: main service/command/CommandType.java, main service/command/CommandHandler.java, main service/command/CommandRegistry.java, test service/command/CommandRegistryTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandRegistryTest'` passes
- [x] **T-2** Write `CommandRegistryTest#eachTypeRoutesToItsProcessor` (parameterised over the 15 model types, mocked processors; exactly the expected processor is called; `Applied.created` true only for create, execution create and place) and `#refusalProblemTypes` (failing), then add `CommandRegistrations` (`@Configuration(proxyBeanMethods = false)`, no profile) with the `commandRegistry` bean and public static `types(create, fill, place, lifecycle, executionLifecycle, orderMapper)` declaring the 15 entries of the design table: `fromAvro` lambdas copied verbatim from `CommandListener.toCommand`, `orderId` lambdas from `CommandDispatcher.orderIdOf`, the five result adapters plus `refused`/`firstFailure` copied verbatim from `CommandDispatcher.route`, and the two problem-type `URI` constants. The entry classes are not changed yet (AC-2, AC-3)
  - files: main service/command/CommandRegistrations.java, test service/command/CommandRegistryTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandRegistryTest'` passes
- [x] **T-3** Write `CommandRegistryCompletenessTest` with `#everyDiscriminatorSubtypeHasAnEntry` (subtypes from `Command`'s `@JsonSubTypes`), `#everyAvroCommandRecordHasAnEntryExceptQuotes` (Spring `ClassPathScanningCandidateComponentProvider` + `AssignableTypeFilter(SpecificRecordBase.class)` over `org.example.common.model.msg`, records whose `header` field schema is `CommandHeader`, at least 17 found, unhandled exactly `QuoteCreateCmd` and `QuoteRequestCreateCmd`) and `#everyEntryHasAModelAndAnAvroClass`; failure messages name each missing or extra type (AC-4)
  - files: test service/command/CommandRegistryCompletenessTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandRegistryCompletenessTest'` passes with all 15 entries, and fails naming `OrderCloseCmd` when that entry is temporarily commented out (restore it afterwards)
- [x] **T-4** Write `CommandDispatcherTest#failureLogsTheOrderIdOfEveryRegisteredType` (parameterised over 15 types; the routed processor mock throws; `commandLog.failed` gets the order id, `execution.orderId` for `ExecutionCreateCmd`, `null` for `OrderCreateCmd`; exception rethrown) and `#unregisteredType_isUnsupportedAndLoggedRefused` (registry from `types(...)` without `OrderCloseCmd`); change only the existing `setUp` to `new CommandDispatcher(new CommandRegistry(CommandRegistrations.types(mocks…)), commandLog, em)`. Then rewrite `CommandDispatcher`: constructor `(CommandRegistry, CommandLogWriter, EntityManager)`; `route` = `registry.find(command).map(t -> t.handle(command, origin)).orElseGet(() -> unsupported(command))` keeping the WARN and "Command type not yet implemented: <type>"; `orderIdOf` delegates to the registry; remove the `instanceof` chain, the 14-case switch, the moved adapters and inline FQNs; `dispatch`/`dispatchBound`/`reasonOf`/`markRollbackOnly` unchanged (AC-2, AC-3, AC-6)
  - files: main service/command/CommandDispatcher.java, test service/command/CommandDispatcherTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandDispatcherTest'` passes, the existing 7 methods with unchanged assertions
- [x] **T-5** Write `CommandListenerTest#eachRegisteredType_isMappedWithItsHeaderAndCounted` (parameterised, one sample Avro record per 15 types, mocked `CommandDispatcher`; model class, header ids `type`/`version`/`commandId`/`correlationId`/`causationId`/`sentAt`, record fields, `oms.commands.consumed{type=<name>,outcome=applied}` = 1 and `refused` when the mock returns `Refused`); change only the `setUp` fixture. Then rewrite `CommandListener`: constructor drops `OrderMapper` and takes `CommandRegistry`; `toCommand` = `commandHeaderMapper.apply(header, commandRegistry.fromAvro(command))`, keeping SPEC-0107's imports, MDC, metric tags and outcome counting; remove the 15-case switch and inline FQNs (AC-1, AC-6)
  - files: main config/CommandListener.java, test config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.config.CommandListenerTest'` passes, including the unchanged `#unhandledCommandType_throwsSoItReachesTheDlt` and `#countsAppliedRefusedFailed`
- [x] **T-6** Write `CommandControllerWebMvcTest#placementRefusal_isPlacementRefusedProblem`, `#executionLifecycleRefusal_isExecutionRefusedProblem`, `#placementNotFound_is404` and `#unregisteredType_returns501` (partial registry without `OrderCloseCmd`; 501 with `CommandResult` FAILED "Command type not yet implemented"); change only the fixture (registry built from `types(mocks)`). Then add `CommandRegistry` to `CommandController` and collapse the two type-specific `Refused` cases into one `case CommandDispatch.Refused refused when commandRegistry.refusalProblemType(command).isPresent()` placed after the duplicate and not-found cases; import `java.net.URI` instead of inline FQNs (AC-2, AC-6)
  - files: main api/CommandController.java, test api/CommandControllerWebMvcTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.CommandControllerWebMvcTest'` passes, the existing 8 methods with unchanged assertions
- [x] **T-7** Write `CommandRoutingStructureTest#entryClassesHaveNoTypeSwitchesOrQualifiedNames` (source text of `CommandListener`, `CommandDispatcher`, `CommandController`, comments stripped, outside `package`/`import` lines: no `case <Name>Cmd`, no `instanceof <Name>Cmd`, no `org.example.common.model.` or `org.example.oms.`) and `#lifecycleProcessorsHaveNoStaticSupportsOrOrderIdOf` (reflection). Then remove static `supports`/`orderIdOf` from `ExecutionLifecycleCommandProcessor` (order id read via `cmd.getOrderId()` in each arm of the existing switch in `process`) and static `supports` from `OrderLifecycleCommandProcessor`; delete `OrderLifecycleCommandProcessorTest#expireAndClose_areLifecycleCommands`, which `CommandRegistryTest#eachTypeRoutesToItsProcessor` covers (AC-7)
  - files: main service/execution/ExecutionLifecycleCommandProcessor.java, main service/lifecycle/OrderLifecycleCommandProcessor.java, test service/lifecycle/OrderLifecycleCommandProcessorTest.java, test service/command/CommandRoutingStructureTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandRoutingStructureTest' --tests 'org.example.oms.service.lifecycle.OrderLifecycleCommandProcessorTest'` passes
- [x] **T-8** Write `CommandRegistryStartupTest#duplicateEntryFailsStartup` with `ApplicationContextRunner`: a user configuration providing a `CommandRegistry` from `types(mocks)` plus a duplicate `OrderAcceptCmd` entry fails startup (`getStartupFailure()` non-null, root-cause message names `OrderAcceptCmd`); the same runner with the plain list starts (AC-5)
  - files: test service/command/CommandRegistryStartupTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.service.command.CommandRegistryStartupTest'` passes
- [x] **T-9** Run the whole oms-core unit suite to catch any other construction site of `CommandDispatcher` or `CommandListener` and the query-profile context (`QueryProfileGuardTest`); fix fixtures only, never assertions (AC-1, AC-2)
  - files: oms-core/src/test/java (fixtures only, if any)
  - verify: `cd oms-core && ./gradlew test` passes
- [x] **T-10** Run the existing command integration tests, unchanged, as the REST and Kafka behaviour baseline, including the dead-letter path (AC-2, AC-3, AC-6)
  - files: none (no change expected)
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.OrderLifecycleIntegrationTest' --tests 'org.example.oms.integration.OrderPlaceIntegrationTest' --tests 'org.example.oms.integration.ExecutionBustIntegrationTest' --tests 'org.example.oms.integration.ExecutionCorrectionIntegrationTest' --tests 'org.example.oms.integration.ExecutionLifecycleIntegrationTest' --tests 'org.example.oms.integration.CommandLogIntegrationTest' --tests 'org.example.oms.integration.CommandListenerKafkaIntegrationTest' --tests 'org.example.oms.integration.DuplicateCommandIntegrationTest' --tests 'org.example.oms.integration.CommandDeadLetterIntegrationTest'` passes
- [x] **T-11** Update the knowledge base: `architecture/patterns/kafka-messaging.md` (Consuming: decode → `CommandRegistry` maps → dispatch; unregistered type → DLT; a short "Adding a command type" note: contract in oms-contracts, one `CommandType` entry in `CommandRegistrations`, the completeness test fails until it exists), `architecture/patterns/transaction-handling.md` ("Where the boundary is": routing through the registry to the five processors), `domain/model/command-log.md` (the order id of FAILED/unsupported rows comes from the type's registry entry), `architecture/context/c4-model.md` (registry between entry points and processors). Do not hand-edit `openwiki/`
  - files: oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/architecture/patterns/transaction-handling.md, oms-knowledge-base/domain/model/command-log.md, oms-knowledge-base/architecture/context/c4-model.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0 and `grep -l CommandRegistry` lists all four pages
- [x] **T-12** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0106` exits 0

## Notes

- Implementation order 0107 → 0106 → 0108: this ticket assumes SPEC-0107 is done and keeps its
  changes to `CommandListener`. SPEC-0108 later rewrites only the five result adapters in
  `CommandRegistrations`; SPEC-0098 adds the per-type role set to `CommandType` (an empty role set
  means 403 over REST, as the requester decided).
- T-1 to T-3 add the registry beside the old switches; the entry classes move over in T-4 to T-6,
  so the build stays green at every step.
- No contract, migration, config or build change (design: Contract Changes, Data & Persistence,
  P-17). No task needs a human; the agent does not commit (`git.commitPerTask: false`).
- Changed during implementation: `CommandRegistryStartupTest`'s two configurations are plain classes,
  not `@Configuration`. As `@Configuration` they sat under `org.example.oms`, were picked up by the
  application's component scan and overrode the real `commandRegistry` bean, which failed every
  `@SpringBootTest` context. T-10's integration run caught it; T-9's unit suite could not.
- `CommandSamples` (test helper, one sample command per registered type) was added for the
  parameterised T-2 and T-4 tests.
