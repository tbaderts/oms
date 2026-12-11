# Tasks — SPEC-0120: Remove the architecture review leftovers (TD-17)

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

- [x] **T-1** Add verifyBuildHygiene to oms-contracts (wired into check) and run it red on the current tree (AC-1, AC-3)
  - files: oms-contracts/build.gradle
  - verify: `./gradlew verifyBuildHygiene` in oms-contracts fails and lists the four useSpringBoot3 files, oms-core and oms-ui buildDir, and the two test files
- [x] **T-2** Write StaticTestPageGoneTest and see it red while static/test.html exists (AC-4)
  - files: oms-streaming-service/src/test/java/org/example/streaming/controller/StaticTestPageGoneTest.java
  - verify: `./gradlew test --tests '*StaticTestPageGoneTest'` in oms-streaming-service fails on the 200
- [x] **T-3** Delete oms-core/src/main/resources/test.txt and oms-streaming-service/src/main/resources/static/test.html (AC-3, AC-4)
  - files: oms-core/src/main/resources/test.txt, oms-streaming-service/src/main/resources/static/test.html
  - verify: `./gradlew test --tests '*StaticTestPageGoneTest'` in oms-streaming-service passes
- [x] **T-4** Switch useSpringBoot3 to useSpringBoot4 in oms-contracts, oms-core, oms-price-service and oms-ui (AC-1, AC-2)
  - files: oms-contracts/build.gradle, oms-core/build.gradle, oms-price-service/build.gradle, oms-ui/build.gradle
  - verify: `./gradlew build -x test` passes in oms-contracts, oms-core and oms-price-service, and the regenerated sources differ from the Boot 3 ones only in the @Generated line
- [x] **T-5** Replace buildDir with layout.buildDirectory in oms-core and oms-ui (AC-1)
  - files: oms-core/build.gradle, oms-ui/build.gradle
  - verify: `./gradlew verifyBuildHygiene` in oms-contracts passes, and `./gradlew compileJava --warning-mode all` in oms-core prints no buildDir deprecation
- [x] **T-6** Resolve TD-17 in the technical-debt register and add a log.md entry (AC-5)
  - files: oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and `grep -c "^| TD-17 |"` on the register gives 0
- [x] **T-7** Run spec verify: check in every module, oms-ui included (AC-1, AC-2, AC-3, AC-4, AC-5)
  - verify: `node specs/tools/spec.mjs verify SPEC-0120` exits 0

## Notes

- T-1 and T-2 are the red steps; T-3 to T-5 turn them green.
