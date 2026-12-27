# Tasks — SPEC-0149: Hold a key's commands behind a dead letter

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

- [x] **T-1** Add the `key-held` case to the description of the `409` response of `POST /command/execute` in `oms-cmd-api.yml`, as in the design (AC-6)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes, and the `409` description names `urn:oms:error:key-held`
- [x] **T-2** Write `HeldKeysTest` failing (PostgreSQL by Testcontainers, tagged integration): `holdingTheSameRecordTwiceKeepsOneRow`, a hold resolves the root order id of a child order, `heldBehind` finds a hold by record key and by tree and returns the earliest, a record is not held by its own row or by a later record of its partition, `release` of a missing row does nothing, a key over 255 characters is cut. Then add the changelog with the next free number (the tag changeset, the table `held_command_keys` with its primary key and two indexes, the rollback), include it in `db.changelog-master.yaml`, and add the component `HeldKeys` (`JdbcTemplate`) with `hold`, `heldBehind`, `release`, `markRedriven`, `earlierOpenHold` and the statements of the design (AC-1, AC-9)
  - files: oms-core/src/main/resources/db/changelog/034-held-command-keys.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/main/java/org/example/oms/service/command/HeldKeys.java, oms-core/src/test/java/org/example/oms/service/command/HeldKeysTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.service.command.HeldKeysTest' --tests 'org.example.oms.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-3** Write `HeldKeyIntegrationTest#aDeadLetteredCommandHoldsItsKey` and `CommandListenerTest#aDuplicateAndAConcurrencyFailureHoldNothing` failing (the fault is a spied task that throws a not-retryable exception for one command id). Then call `HeldKeys.hold` in the recoverer's destination function in `KafkaConsumerConfig`, before the dead letter is sent, for every record with a key, with the root cause's simple name; a failing insert throws, so the record is redelivered. Add the gauge `oms.commands.held_keys`, refreshed after each hold and release and every 15 seconds on the scheduler leader (`oms.commands.held-keys.refresh` in `application.yml`) (AC-1, AC-10)
  - files: oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java, oms-core/src/main/java/org/example/oms/service/command/HeldKeys.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/example/oms/integration/HeldKeyIntegrationTest.java, oms-core/src/test/java/org/example/oms/config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.HeldKeyIntegrationTest'` and `./gradlew test --tests 'org.example.oms.config.CommandListenerTest'` pass
- [x] **T-4** Write `HeldKeyIntegrationTest#aLaterCommandOfTheKeyIsHeld`, `#anotherKeyOnThePartitionIsApplied`, `#aRedeliveredDeadLetterIsNotHeldByItsOwnRow` and `KafkaConsumerConfigTest#aHeldKeyIsNotRetried` failing. Then: give `CommandOrigin` the optional `KafkaRecord record` (topic, partition, offset, key, the hold a redriven record refers to) and pass it from `CommandListener`; add `KeyHeldException`; in `CommandDispatcher.runInTransaction` call `heldKeys.heldBehind` before `route` and throw it, writing the REFUSED command-log row with `Held behind <topic>/<partition>/<offset>`; `CommandBackOffs.backOffFor` gives it no retry; the recoverer adds the header `dlt-held-behind`, logs one WARN line and writes the held record's own hold; the listener counts the outcome `held` (AC-2, AC-3, AC-9, AC-10)
  - files: oms-core/src/main/java/org/example/oms/service/command/CommandOrigin.java, oms-core/src/main/java/org/example/oms/service/command/KeyHeldException.java, oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java, oms-core/src/main/java/org/example/oms/config/CommandBackOffs.java, oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java, oms-core/src/test/java/org/example/oms/integration/HeldKeyIntegrationTest.java, oms-core/src/test/java/org/example/oms/config/KafkaConsumerConfigTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.HeldKeyIntegrationTest'` and `./gradlew test --tests 'org.example.oms.config.*' --tests 'org.example.oms.service.command.CommandDispatcherTest'` pass
- [x] **T-5** Write `HeldKeyIntegrationTest#aRestCommandOfAHeldOrderAnswers409` (also for the parent of a held child order) and `GlobalExceptionHandlerTest#aHeldKeyIsAConflict` failing (create the test class unless an earlier ticket has). Then map `KeyHeldException` in `GlobalExceptionHandler` to `409`, type `urn:oms:error:key-held`, title "Order Held", with `orderId` and `heldBehind` (AC-6)
  - files: oms-core/src/main/java/org/example/oms/api/GlobalExceptionHandler.java, oms-core/src/test/java/org/example/oms/api/GlobalExceptionHandlerTest.java, oms-core/src/test/java/org/example/oms/integration/HeldKeyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.api.GlobalExceptionHandlerTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.HeldKeyIntegrationTest'` pass
- [x] **T-6** Write `HeldKeyIntegrationTest#expirySkipsAHeldOrderAndExpiresItAfterRelease` failing. Then make `OrderExpiryService` and `EndOfDayService` catch `KeyHeldException` per order, log it at INFO and count `oms.end-of-day.skipped{step, venue}` (AC-7)
  - files: oms-core/src/main/java/org/example/oms/service/endofday/OrderExpiryService.java, oms-core/src/main/java/org/example/oms/service/endofday/EndOfDayService.java, oms-core/src/test/java/org/example/oms/integration/HeldKeyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.HeldKeyIntegrationTest'` passes
- [x] **T-7** Write `CommandRedriveServiceTest#aRedriveOfAHeldRecordCarriesItsHoldAndDropsHeldBehind`, `HeldKeyIntegrationTest#redrivingInOrderRestoresTheSequence`, `#anOutOfOrderRedriveIsRefused` and `#aCommandBetweenTwoRedrivesIsHeld` failing. Then in `CommandRedriveService.doRedrive`: refuse with `NotRedrivableException` naming the earlier open hold of the tree; add the header `oms-redrive-hold`, drop `dlt-held-behind`, set `redriven_at` after the write is confirmed. In the consumer: a record with `oms-redrive-hold` is dispatched without the check; handled without an exception, the listener releases the row it refers to; dead-lettered again, the recoverer writes the new row and deletes the old one (AC-4, AC-5)
  - files: oms-core/src/main/java/org/example/oms/admin/CommandRedriveService.java, oms-core/src/main/java/org/example/oms/config/CommandListener.java, oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java, oms-core/src/main/java/org/example/oms/service/command/HeldKeys.java, oms-core/src/test/java/org/example/oms/admin/CommandRedriveServiceTest.java, oms-core/src/test/java/org/example/oms/integration/HeldKeyIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.admin.CommandRedriveServiceTest'` and `./gradlew integrationTest --tests 'org.example.oms.integration.HeldKeyIntegrationTest'` pass
- [x] **T-8** Add `TwoInstanceIntegrationTest#aHoldWrittenByOneInstanceHoldsOnTheOther` (a hold written through the first context; a command dispatched in the second is refused as held). It should pass on the code of T-4 (AC-8)
  - files: oms-core/src/test/java/org/example/oms/integration/TwoInstanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.TwoInstanceIntegrationTest'` passes
- [x] **T-9** Write `LateVersionFilterTest#dropsAtOrBelowTheLastVersion`, `#forgetsTheLeastRecentlyUsedOrder` and `KafkaEventStreamProviderTest#aLateVersionIsNotEmitted` failing in oms-streaming-service. Then add `LateVersionFilter` (a bounded map from order id to the highest `eventId` emitted; `streaming.late-version-filter.max-orders`, default 100,000) and ask it in `KafkaEventStreamProvider` before an order message is emitted to the shared sink, counting `streaming.order.events.dropped{reason="late-version"}` (AC-11)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/LateVersionFilter.java, oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java, oms-streaming-service/src/main/resources/application.yml, oms-streaming-service/src/test/java/org/example/streaming/service/LateVersionFilterTest.java, oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `cd oms-streaming-service && ./gradlew test --tests 'org.example.streaming.service.LateVersionFilterTest' --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` passes
- [x] **T-10** Add panel 34 "Held order trees" to the `oms-pipeline` dashboard, next to "Dead letters / s", with `max(oms_commands_held_keys{service_name="oms-core"})` (AC-1)
  - files: oms-core/grafana/dashboards/oms-pipeline.json
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.GrafanaDashboardsTest'` passes
- [x] **T-11** Update the knowledge base and CLAUDE.md: `architecture/patterns/kafka-messaging.md` (the consumer rule on versions; the hold behind a dead-lettered command; the headers `dlt-held-behind` and `oms-redrive-hold`, the second reserved for the redrive; command records are keyed by the order they address and a hold covers the tree), `infrastructure/observability.md` (the gauge, the skipped counter, the `held` outcome, the panel, and the runbook step "A held key" under `oms-dead-letters`: the query that lists a tree's holds in order, redriving one by one, what the `422` means, releasing without redriving), `domain/interfaces/command-api.md` (the `409` `key-held`), the redrive documentation under `domain/interfaces/` (the order rule and the release), `domain/interfaces/message-api.md` (a late version), `architecture-review-2026-12-16.md` and `log.md` (R-7 and R-8 closed), the dead-letter note in CLAUDE.md's Monitoring section (AC-12)
  - files: oms-knowledge-base/architecture/patterns/kafka-messaging.md, oms-knowledge-base/infrastructure/observability.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/domain/interfaces/message-api.md, oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md, oms-knowledge-base/log.md, CLAUDE.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` exit 0, and `cd oms-core && ./gradlew integrationTest --tests 'org.example.oms.integration.AlertRulesProvisioningTest'` passes
- [x] **T-12** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0149` exits 0

## Notes

- The changelog takes the next free number when T-2 is done; `034` is a placeholder for it. The
  file name, the changeset ids and the tag carry the same number.
- This ticket comes last in the oms-core lane. SPEC-0141 (the dispatcher's outcome line: add the
  held outcome at WARN), SPEC-0146 (REDRIVE rows written from the same redrive service) and
  SPEC-0145 change the same classes before it.
- T-3 and T-4 both change the recoverer in `KafkaConsumerConfig`: T-3 writes the hold for a failed
  command, T-4 adds the held command's header and its own hold.
- The changelog is `035-held-command-keys.yaml`; 034 went to SPEC-0148.
- **Stricter than the design: a redrive waits for the handling of the one before, not only for its
  redrive.** The design refuses a dead letter while an earlier one of its tree has `redriven_at`
  empty. A redriven command passes the hold unchecked, so if the earlier one failed again after the
  later one was written, the later one would be applied ahead of it, which is what this ticket is
  against. So any earlier row refuses the redrive, and `redriven_at` only decides what the `422` says.
- Every kept refusal holds, so a fill that outran its accept has the accept behind it: the fill is
  redriven, refused again and lined up behind the accept, then the accept and the fill go. The runbook
  and `VenueFactRefusalIntegrationTest#redriveAppliesOnceTheCauseIsGone` say so.
- `oms.end-of-day.skipped` is on the "End of day" panel of `oms-overview` too, as `DashboardMetricCoverageTest` asks.
- Existing tests that sent more commands under a dead-lettered order's key now use another order on
  the same partition.
- The unit tests of the listener, the dispatcher, the redrive and the REST problem were written with
  the code; `HeldKeysTest`, `HeldKeyIntegrationTest` and the streaming tests were seen failing first.
- **After the review: a redrive that fails again with a fault keeps its place** in the tree's order. The
  design's plain replacement gave the new row a new `held_at`, so the commands behind it had to be
  redriven first. A refused fact of the venue still goes to the end, for the case above.
- **After the review: a record that is applied when it is delivered again releases its own hold.** Its
  dead letter may never have been written, and then nobody could redrive it.
