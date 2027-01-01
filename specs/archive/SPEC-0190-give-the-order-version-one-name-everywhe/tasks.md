# Tasks — SPEC-0190: Give the order version one name everywhere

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
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Rename the fields in the OpenAPI specs and Avro schemas, add `eventId` and the execution versions, and write new compatibility baselines (AC-10)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml, oms-query-api.yml, src/main/avro/*.avsc, src/test/resources/compat/, VersionNamesContractTest.java (new, replaces SequenceFieldDocContractTest), the contract tests that name old fields
  - verify: `VersionNamesContractTest` fails on the old contracts; then `cd oms-contracts && ./gradlew build` passes
- [x] **T-2** Rename the fields in the oms-core classes and unit tests, remove the second copy of the version, and restart the snapshot schema version at 1 (AC-6, AC-10)
  - files: oms-core/src/main/java/org/omslab/{common/model,core}, oms-core/src/test/java (unit tests), test fixtures
  - verify: `cd oms-core && ./gradlew test` passes
- [x] **T-3** Add changelog 039: refuse existing orders, rename the columns, number events one at a time, drop the root index (AC-10, AC-11, AC-13)
  - files: oms-core/src/main/resources/db/changelog/039-order-version-names.yaml, db.changelog-master.yaml, OrderVersionNamesMigrationIntegrationTest.java (new), VersionNamesSchemaIntegrationTest.java (new), PartitionMaintenanceIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*OrderVersionNamesMigrationIntegrationTest' --tests '*VersionNamesSchemaIntegrationTest' --tests '*PartitionMaintenanceIntegrationTest'` passes
- [x] **T-4** Let the older migration tests stop at the tag before 039 (AC-11)
  - files: the integration tests in oms-core that insert rows into an older schema
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*Migration*' --tests '*ProjectionTableRemovalIntegrationTest'` passes
- [x] **T-5** Return `AppendedEvent` from the appender and carry `eventId` through the outbox to all three messages (AC-1, AC-2, AC-7)
  - files: AppendedEvent.java (new), OrderEventAppender.java, StagedMessage.java, OutboxPayloads.java, OrderExecutionMessageMapper.java, the tasks that read the version, PublishedEventSequenceIntegrationTest.java, OrderExecutionPublicationIntegrationTest.java
  - verify: the new assertions fail without the `eventId`; then `cd oms-core && ./gradlew integrationTest --tests '*PublishedEventSequenceIntegrationTest' --tests '*OrderExecutionPublicationIntegrationTest' --tests '*PointerOutboxIntegrationTest'` passes
- [x] **T-6** Draw event ids one at a time, in commit order within a tree (AC-3)
  - files: OrderEvent.java, OrderVersionTwoInstanceIntegrationTest.java, PooledSequenceIntegrationTest.java, FillWriteSetIntegrationTest.java, ClientReplaceTwoInstanceIntegrationTest.java
  - verify: `#eventIdsFollowCommitOrder` fails with `allocationSize = 50`; then `cd oms-core && ./gradlew integrationTest --tests` passes for the four classes
- [x] **T-7** Give `orderVersion` on an execution one meaning, and add the applied and reversed versions (AC-4, AC-5, AC-12)
  - files: Execution.java, ExecutionRepository.java, the query mapper and filters, ExecutionBustIntegrationTest.java, ExecutionCorrectionIntegrationTest.java
  - verify: the replay test fails with the old queries; then `cd oms-core && ./gradlew integrationTest --tests '*ExecutionBustIntegrationTest' --tests '*ExecutionCorrectionIntegrationTest' --tests '*ExecutionSearchIntegrationTest'` passes
- [x] **T-8** Refuse a stale `expectedOrderVersion` over REST and Kafka, and store `causationId` unchanged (AC-6, AC-8)
  - files: ExpectedVersionIntegrationTest.java, EventMetadataIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*ExpectedVersionIntegrationTest' --tests '*EventMetadataIntegrationTest'` passes
- [x] **T-9** Bring the remaining oms-core integration tests to the new names (AC-1, AC-10)
  - files: oms-core/src/test/java/org/omslab/core/integration/
  - verify: `cd oms-core && ./gradlew check` passes
- [x] **T-10** Use `version` and `orderVersion` in the streaming service and remove `sequenceNumber` (AC-9)
  - files: oms-streaming-service/src/
  - verify: `cd oms-streaming-service && ./gradlew build` passes
- [x] **T-11** Send the real `eventId` as `causationId` from the exchange simulator (AC-8)
  - files: oms-exchange-simulator/src/ (CommandHeadersTest, ExchangeSimulatorKafkaIntegrationTest)
  - verify: the new assertions fail on the old header; then `cd oms-exchange-simulator && ./gradlew build` passes
- [x] **T-12** Use the new names in oms-ui (AC-9)
  - files: oms-ui/frontend/src/
  - verify: `cd oms-ui/frontend && npm test && npm run lint && npm run build` passes
- [x] **T-13** Use the new names in mission-control, the scripts and the request templates (AC-10)
  - files: mission-control/src, mission-control/scripts/write-cost-db.mjs, oms-core/scripts/*.ps1, tools/api-templates/*.http
  - verify: the tests, type check and build of mission-control pass, and `grep` finds no command in the scripts and templates that sends `version`
- [x] **T-14** Add the check for old names over all modules (AC-10)
  - files: tools/okf-check/test/version-names.test.mjs (new), specs/config.json, specs/tools/spec.test.mjs (the list of inputs it expects)
  - verify: `node --test tools/okf-check/test/version-names.test.mjs` passes, and its planted old name is found
- [x] **T-15** Update the knowledge base, with ADR-009 and a log entry
  - files: the pages in design.md → Knowledge Base Updates
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` exit 0
- [x] **T-16** Update P-08, the project guide, the READMEs, the diagrams and the agent evals
  - files: specs/policies/architecture-policies.md, specs/project.md, oms-core/README.md, the READMEs of the simulator and the streaming service, oms-core/docs/images/*.svg, .github/readme/order-flow.svg, tools/agent-evals/oms-kb-agent-evals.yaml
  - verify: `node tools/docs-check/docs-check.mjs` exits 0 and a search for the old names finds none in these files
- [x] **T-17** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- oms-core does not compile between T-1 and T-2, and its integration tests do not run before T-3. The other consumers do
  not compile until T-10 and T-11.
- "Fails on the old code" is shown by putting the old behaviour back for one run, because the new tests name fields that
  the old code does not have.
