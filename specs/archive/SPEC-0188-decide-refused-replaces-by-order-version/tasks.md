# Tasks — SPEC-0188: Decide refused replaces by order version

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

- [x] **T-1** Decide the client order's replace by the version of its own events, proven with two instances (AC-1, AC-2)
  - files: oms-core `ClientReplaceTwoInstanceIntegrationTest` (new, first), `PendingRequestResolverTest`,
    `OrderRepository`, `PendingRequestResolver`
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.ClientReplaceTwoInstanceIntegrationTest'`
    failed on the old query for AC-1 and passes now;
    `./gradlew test --tests 'org.omslab.core.service.tree.PendingRequestResolverTest'` passes
- [x] **T-2** Cover the decisions that must not change: refusal before a confirmation, refusal of an order filled meanwhile, earlier refusal (AC-3, AC-4, AC-5)
  - files: oms-core `ClientReplaceIntegrationTest`
  - verify: `cd oms-core && ./gradlew integrationTest --tests 'org.omslab.core.integration.ClientReplaceIntegrationTest'` passes
- [x] **T-3** Fail the build when a repository query compares or orders by the id of an order event, and remove the unused query (AC-6)
  - files: oms-core `EventOrderArchitectureTest` (new, first), `ArchitectureRules`, fixtures in
    `org.omslab.archfixtures.repository`, `OrderEventRepository`, `PendingRequestResolverTest`
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.architecture.EventOrderArchitectureTest'` failed
    while the unused query existed and passes now; `./gradlew test` passes
- [x] **T-4** Update the order tree page, NFR-011 and the check line of P-08
  - files: `oms-knowledge-base/domain/concepts/order-tree.md`,
    `oms-knowledge-base/capabilities/non-functional-requirements/NFR-011-…`, `specs/policies/architecture-policies.md`
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no error
- [x] **T-5** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
