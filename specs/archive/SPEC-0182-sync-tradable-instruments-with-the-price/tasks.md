# Tasks — SPEC-0182: Sync tradable instruments with the price service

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

- [x] **T-1** Add the listing operation and `InstrumentListing` to the market data API (AC-1)
  - files: oms-contracts/src/main/openapi/oms-marketdata-api.yml
  - verify: `cd oms-contracts && ./gradlew build` passes, and `cd oms-ui && ./gradlew test --tests 'org.omslab.ui.marketdata.*'` passes with no change in oms-ui
- [x] **T-2** Give `InstrumentCatalog` a consistent `listing()`, empty for the seed (AC-1)
  - files: oms-price-service/src/main/java/org/omslab/price/reference/InstrumentCatalog.java, oms-price-service/src/test/java/org/omslab/price/reference/InstrumentCatalogTest.java
  - verify: `cd oms-price-service && ./gradlew test --tests 'org.omslab.price.reference.InstrumentCatalogTest'` passes
- [x] **T-3** Serve the listing over HTTP, 404 for the seed, without a provider request (AC-1)
  - files: oms-price-service/src/main/java/org/omslab/price/api/ReferenceDataController.java, oms-price-service/src/main/java/org/omslab/price/service/PriceService.java, oms-price-service/src/test/java/org/omslab/price/api/PriceServiceApiTest.java, oms-price-service/src/test/java/org/omslab/price/api/InstrumentListingSeedApiTest.java
  - verify: `cd oms-price-service && ./gradlew test --tests 'org.omslab.price.api.*'` passes
- [x] **T-4** Add changelog 036: origin columns with backfill, the emptied replica table, the publication (AC-5, AC-9)
  - files: oms-core/src/main/resources/db/changelog/036-instrument-sync.yaml, oms-core/src/main/resources/db/changelog/db.changelog-master.yaml, oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*InstrumentSyncMigrationIntegrationTest' --tests '*InstrumentListingMigrationIntegrationTest' --tests '*LiquibaseMigrationIntegrationTest'` passes
- [x] **T-5** Add the listing client with its own read timeout (AC-6)
  - files: oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentListingClient.java, oms-core/src/main/java/org/omslab/core/config/PriceServiceConfig.java, oms-core/src/test/java/org/omslab/core/service/instrument/InstrumentListingClientTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.instrument.InstrumentListingClientTest'` passes
- [x] **T-6** Add `InstrumentSync`: add, deactivate, reactivate, with the limit, the outcomes and the metrics (AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-10)
  - files: oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentSync.java, oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncIntegrationTest.java, oms-core/src/main/java/org/omslab/core/model/Instrument.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*InstrumentSyncIntegrationTest'` passes
- [x] **T-7** Schedule it on the leader only, with its settings; off in the query profile and the test base (AC-8)
  - files: oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentSync.java, oms-core/src/main/resources/application.yml, oms-core/src/main/resources/application-query.yml, oms-core/src/test/java/org/omslab/core/integration/AbstractKafkaPostgresIntegrationTest.java, oms-core/src/test/java/org/omslab/core/service/instrument/InstrumentSyncTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.instrument.*' --tests 'org.omslab.core.architecture.*'` passes
- [x] **T-8** Prove the replication for a new and an upgraded installation (AC-9)
  - files: oms-core/src/test/java/org/omslab/core/integration/InstrumentReplicationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*InstrumentReplicationIntegrationTest' --tests '*.ReplicaIntegrationTest' --tests '*InstrumentQueryIntegrationTest' --tests '*QueryProfileIntegrationTest'` passes
- [x] **T-9** Update the knowledge base and the oms-core README; resolve TD-18 (AC-11)
  - files: the pages in design.md → Knowledge Base Updates, oms-core/README.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` pass
- [x] **T-10** Show both metrics on OMS Overview and list the panels in the knowledge base (AC-12)
  - files: oms-core/grafana/dashboards/oms-overview.json, oms-knowledge-base/infrastructure/observability.md
  - verify: `cd oms-core && ./gradlew test --tests '*DashboardMetricCoverageTest'` and `./gradlew integrationTest --tests '*GrafanaDashboardsTest'` pass, and `node tools/docs-check/docs-check.mjs` passes
- [x] **T-11** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

- [x] **T-12** Refuse a listing older than the maximum age; skip unusable entries; report the age on the leader only (AC-13)
  - files: oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentSync.java, oms-core/src/main/resources/application.yml, oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncIntegrationTest.java, oms-core/src/test/java/org/omslab/core/service/instrument/InstrumentSyncTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.instrument.*'` and `./gradlew integrationTest --tests '*InstrumentSyncIntegrationTest'` pass
- [x] **T-13** Mark only listed symbols in 036, and reactivate on rollback (AC-14, AC-15)
  - files: oms-core/src/main/resources/db/changelog/036-instrument-sync.yaml, oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncMigrationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*InstrumentSyncMigrationIntegrationTest' --tests '*InstrumentListingMigrationIntegrationTest' --tests '*LiquibaseMigrationIntegrationTest'` passes
- [x] **T-14** Let `ReplicaSchema` empty the replica's copy when the subscription does not know the table (AC-9, AC-15)
  - files: oms-core/src/main/java/org/omslab/core/archive/ReplicaSchema.java, oms-core/src/main/resources/db/changelog/036-instrument-sync.yaml, oms-core/src/test/java/org/omslab/core/integration/InstrumentReplicationIntegrationTest.java
  - verify: `cd oms-core && ./gradlew integrationTest --tests '*InstrumentReplicationIntegrationTest' --tests '*.ReplicaIntegrationTest' --tests '*QueryProfileIntegrationTest'` passes
- [x] **T-15** Allow an empty listing age panel in the two monitoring scripts (AC-12)
  - files: oms-core/scripts/lgtm-smoke-test.ps1, oms-core/scripts/dashboard-panel-check.ps1
  - verify: both scripts name the panel or its metric in their list of what may be empty; they are not run, because `pwsh` and the running stack are missing
- [x] **T-16** Correct the knowledge base: the maximum age, the rollback, how to keep a delisted symbol tradable, and the pages that missed the job (AC-11)
  - files: the pages in design.md → Knowledge Base Updates, oms-core/README.md, the two architecture SVGs
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` pass
- [x] **T-17** Run the policy check again
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-12 to T-17 come from the code review and the acceptance review; see `verification.md`.

- T-10 was added during implementation: `DashboardMetricCoverageTest` fails when a registered metric is on
  no dashboard. The proposal had wrongly put the panels out of scope; it was reopened and corrected.
