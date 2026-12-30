# Tasks — SPEC-0189: Index orders by parent order id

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

- [x] **T-1** Add changelog 037 with the partial index, built concurrently outside a transaction (AC-1, AC-4)
  - files: oms-core `ParentOrderIndexChangelogTest`, `ParentOrderIndexIntegrationTest` (both new, first),
    `037-orders-parent-order-id-index.yaml` (new), `db.changelog-master.yaml`
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.config.ParentOrderIndexChangelogTest'` and
    `./gradlew integrationTest --tests 'org.omslab.core.integration.ParentOrderIndexIntegrationTest.migratedDatabaseHasTheIndex'`
    failed without the changelog and pass now
- [x] **T-2** Prove the migration of a filled database, its rollback and the repair of an invalid index (AC-2, AC-5)
  - files: oms-core `ParentOrderIndexIntegrationTest`
  - verify: its methods `existingOrdersKeepTheirValuesAndRollbackDropsTheIndex` and `anInvalidIndexIsBuiltAgain`
    failed without the changelog and pass now
- [x] **T-3** Prove that every repository query by parent order uses the index (AC-3)
  - files: oms-core `ParentOrderIndexIntegrationTest`, `SqlCounter`
  - verify: its method `everyQueryByParentUsesTheIndex` failed without the changelog and passes now
- [x] **T-4** Describe the index and the longer lock limit in the knowledge base, and mark the finding as done in the review report
  - files: `oms-knowledge-base/domain/model/order.md`,
    `oms-knowledge-base/architecture/patterns/transaction-handling.md`,
    `specs/docs/oms-core-architecture-review-2026-12-30.md`
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no error
- [x] **T-5** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- The tests of T-1 to T-3 are written before the changelog and run once without it, so that each is seen to fail.
- Added during implementation: `theBuildOutwaitsAnOpenTransactionWithoutBlockingWrites` proves D2 on a real database.
  The three migration tests share one database, which saves about 20 s in every run.
