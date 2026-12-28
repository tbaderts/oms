# Tasks — SPEC-0183: Correct the leg and order lifecycle documentation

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

- [x] **T-1** Write the page test: diagram, matrix, other arrows, and the named differences; see the first three fail on today's page (AC-1, AC-2, AC-3)
  - files: oms-core/src/test/java/org/omslab/common/state/OrderLifecyclePageTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.common.state.OrderLifecyclePageTest'` fails on the three page methods, naming NEW → REJ among others, and passes `aRefusedOrMissingTransitionIsNamed`
- [x] **T-2** Rewrite the Order Lifecycle page to the state machine as the design's table says (AC-1, AC-3)
  - files: oms-knowledge-base/domain/concepts/order-lifecycle.md
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.common.state.OrderLifecyclePageTest'` passes
- [x] **T-3** Remove the lists of differences from the pages that kept them (AC-3)
  - files: oms-knowledge-base/domain/model/order-state.md, oms-knowledge-base/capabilities/order-capture.md, oms-knowledge-base/capabilities/execution-processing.md
  - verify: `grep -rn "Differences from" oms-knowledge-base/domain/model/order-state.md oms-knowledge-base/capabilities` finds no line about Order Lifecycle
- [x] **T-4** Pin the leg on the order and on the SLA timer with a test (AC-4)
  - files: oms-core/src/test/java/org/omslab/core/service/command/tasks/SetOrderStateTaskTest.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.command.tasks.SetOrderStateTaskTest'` passes
- [x] **T-5** Correct the comments about the leg and about the configuration per leg (AC-5, AC-6)
  - files: oms-core/src/main/java/org/omslab/core/service/sla/OrderSlaRecorder.java, oms-core/src/main/java/org/omslab/common/state/OrderStateMachineConfig.java, oms-core/src/test/java/org/omslab/core/service/sla/OrderSlaRecorderTest.java
  - verify: `git diff -U0 oms-core/src/main` shows comment lines only, and `cd oms-core && ./gradlew test --tests 'org.omslab.core.service.sla.OrderSlaRecorderTest'` passes
- [x] **T-6** Update the SLA page, the register and the log (AC-5)
  - files: oms-knowledge-base/capabilities/order-sla-monitoring.md, oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `node tools/okf-check/check-kb-refs.mjs .` and `node tools/docs-check/docs-check.mjs` pass, and the register has no `| TD-6 |` or `| TD-10 |` row
- [x] **T-7** Run the policy check (AC-6)
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

T-1 leaves the build red on purpose until T-2.

