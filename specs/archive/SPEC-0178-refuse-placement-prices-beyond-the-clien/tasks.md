# Tasks — SPEC-0178: Refuse placement prices beyond the client's limit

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
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Describe the two refusals in the command API, with a new minor version (AC-1, AC-4, AC-5)
  - files: oms-contracts/src/main/openapi/oms-cmd-api.yml
  - verify: `./gradlew check` in oms-contracts passes
- [x] **T-2** Write the rule: which prices and order types a client order's limit allows (AC-1, AC-2, AC-5)
  - files: oms-core/src/main/java/org/example/oms/service/tree/ClientLimit.java, oms-core/src/test/java/org/example/oms/service/tree/ClientLimitTest.java
  - verify: `./gradlew test --tests '*ClientLimitTest'` in oms-core passes; it failed before
- [x] **T-3** Refuse a placement beyond the limit or without one (AC-1, AC-2, AC-3, AC-5, AC-6, AC-8)
  - files: oms-core/src/main/java/org/example/oms/service/place/tasks/ValidatePlacementTask.java, oms-core/src/test/java/org/example/oms/service/place/tasks/ValidatePlacementTaskTest.java, oms-core/src/test/java/org/example/oms/integration/PlacementLimitIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/OrderPlaceIntegrationTest.java
  - verify: `ValidatePlacementTaskTest` (`./gradlew test`) and `PlacementLimitIntegrationTest`, `OrderPlaceIntegrationTest` (`./gradlew integrationTest`) in oms-core pass; the tests of the refusals failed before
- [x] **T-4** Refuse a replace that moves a placed market order's price beyond the limit (AC-4, AC-6)
  - files: oms-core/src/main/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTask.java, oms-core/src/test/java/org/example/oms/service/lifecycle/tasks/ValidateLifecycleActionTaskTest.java, oms-core/src/test/java/org/example/oms/integration/MarketOrderReplaceIntegrationTest.java, oms-core/src/test/java/org/example/oms/integration/ClientReplaceIntegrationTest.java
  - verify: `ValidateLifecycleActionTaskTest` (`./gradlew test`) and `MarketOrderReplaceIntegrationTest`, `ClientReplaceIntegrationTest` (`./gradlew integrationTest`) in oms-core pass; the tests of the refusal failed before
- [x] **T-5** Prove that the refusal is final on Kafka (AC-7)
  - files: oms-core/src/test/java/org/example/oms/integration/CommandLogKafkaIntegrationTest.java
  - verify: `CommandLogKafkaIntegrationTest.aPlacementBeyondTheLimitIsRefusedForGood` passes
- [x] **T-6** Update the knowledge base: the new requirement FR-059, both capabilities, the command API, the log
  - files: oms-knowledge-base/capabilities/functional-requirements/FR-059-respect-client-limit.md, oms-knowledge-base/capabilities/functional-requirements/FR-036-replace-orders.md, oms-knowledge-base/capabilities/functional-requirements/index.md, oms-knowledge-base/capabilities/use-cases/UC-017-replace-order.md, oms-knowledge-base/capabilities/functional-requirements/FR-002-validate-new-orders.md, oms-knowledge-base/capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md, oms-knowledge-base/capabilities/order-capture.md, oms-knowledge-base/capabilities/order-replace.md, oms-knowledge-base/domain/interfaces/command-api.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-7** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-1 also changes `CommandBaseContractTest`, which pins the version of the command API.
- T-3 breaks `ClientReplaceIntegrationTest#priceFanOutSkipsUnpricedMarketOrders` until T-4 changes it.
- T-5 has no code of its own, so its test was green at once. It also makes `HeldKeyIntegrationTest.committed` usable by other tests of the package.
- T-6 also changes UC-017: every requirement must be linked from a use case.
