# Tasks — SPEC-0204: Handle reused order ids and registry outages correctly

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
> 7. Last task: `Run the policy check` with verify: `node specs/tools/spec.mjs check` exits 0. The
>    full `spec verify` run comes at the verify stage, after the reviews
>
> Format, which the gate parses:
>
> ```
> - [x] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Reproduce the reused order id: write the REST, Kafka and concurrent tests and see them fail for the reason in the design (AC-1, AC-2, AC-3, AC-5)
  - files: oms-core/src/test/java/org/omslab/core/integration/OrderIdReuseIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.OrderIdReuseIntegrationTest'` fails in all three tests: a 409 over REST, `FAILED` rows over Kafka, no refusal of the concurrent create
- [x] **T-2** Reproduce the registry outage: run the real deserializer against an HTTP stub, and a listener against it (AC-7, AC-8, AC-9)
  - files: oms-core/src/test/java/org/omslab/core/config/CommandDecoderTest.java, oms-core/src/test/java/org/omslab/core/integration/RegistryOutageIntegrationTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.config.CommandDecoderTest'` and `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.RegistryOutageIntegrationTest'` fail for the refused connection (dead-lettered after one attempt); the decoder's 503 and bad-record cases pass
- [x] **T-3** Add changelog 040: the table of archived ids and the unique index on `orders.order_id` in place of the plain one, with its constraint on `Order` (AC-5)
  - files: oms-core/src/main/resources/db/changelog/040-order-id-used-once.yaml, db.changelog-master.yaml, oms-core/src/main/java/org/omslab/common/model/Order.java, oms-core/src/test/java/org/omslab/core/integration/OrderIdUniqueMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.OrderIdUniqueMigrationIntegrationTest' --tests 'org.omslab.core.integration.LiquibaseMigrationIntegrationTest'` passes
- [x] **T-4** Refuse a create whose `orderId` is used, by lookup and by the unique index (AC-1, AC-2, AC-3, AC-5, AC-6)
  - files: oms-core/src/main/java/org/omslab/core/service/command/UsedOrderIds.java, oms-core/src/main/java/org/omslab/core/service/command/tasks/PersistOrderTask.java, oms-core/src/test/java/org/omslab/core/service/command/tasks/PersistOrderTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.*'` and `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.OrderIdReuseIntegrationTest' --tests 'org.omslab.core.integration.OrderIdFormatIntegrationTest'` pass
- [x] **T-5** Record the id of an archived order in the transaction that deletes it, and refuse it while the replica is away: failing test first (AC-4)
  - files: oms-core/src/main/java/org/omslab/core/archive/RetentionJob.java, oms-core/src/test/java/org/omslab/core/integration/ArchivedOrderIdIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.ArchivedOrderIdIntegrationTest' --tests 'org.omslab.core.integration.RetentionJobIntegrationTest'` passes
- [x] **T-6** Let an unreachable registry through the decoder to the error policy, and count its attempts (AC-7, AC-8, AC-9)
  - files: oms-core/src/main/java/org/omslab/core/config/CommandDecoder.java, oms-core/src/main/java/org/omslab/core/config/CommandListener.java, oms-core/src/test/java/org/omslab/core/config/CommandListenerTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.config.CommandDecoderTest' --tests 'org.omslab.core.config.CommandListenerTest'` and `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.RegistryOutageIntegrationTest' --tests 'org.omslab.core.integration.CommandDeadLetterIntegrationTest'` pass
- [x] **T-7** Update the knowledge base and the comment in the cleanup script (AC-1, AC-4, AC-7)
  - files: the pages in design.md → Knowledge Base Updates, oms-core/scripts/db-cleanup.ps1
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base && node tools/docs-check/docs-check.mjs` exits 0
- [x] **T-8** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-1 and T-2 only reproduce the defects: their check is that the tests fail for the expected reason. T-4 and T-6 make them pass.
- T-2: the 503 case of `RegistryOutageIntegrationTest` also fails before T-6, because the listener does not count that attempt yet. The retry itself works today.
- The whole `integrationTest` suite and the stack scenarios run in `spec verify`.
- Changed at the verify stage, after the acceptance review: `OrderVersionNamesMigrationIntegrationTest` stops before changelog 040, and
  `EventLogCoverageCheck` and its test no longer handle two `orders` rows with one id, which the unique index rules out.
