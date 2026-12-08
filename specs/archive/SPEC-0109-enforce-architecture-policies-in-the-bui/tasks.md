# Tasks — SPEC-0109: Enforce architecture policies in the build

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

- [x] **T-1** Add ArchUnit core (newest 1.4.x that reads Java 25 class files, at least 1.4.1) as a pinned `testImplementation` dependency of oms-core, with a comment naming SPEC-0109 (AC-1, AC-2, AC-3, AC-4)
  - files: oms-core/build.gradle
  - verify: `cd oms-core && ./gradlew dependencies --configuration testRuntimeClasspath` lists `com.tngtech.archunit:archunit:1.4.x`, and `--configuration runtimeClasspath` does not

- [x] **T-2** Add the shared architecture test support: `OmsCoreClasses` (lazy, once-per-JVM import of exactly `OmsApplication`'s code-source directory, `build/classes/java/main`) and the `ArchitectureRules` holder with `assertViolation(rule, policyId, fixture)` (imports the single fixture class, asserts `check` throws an `AssertionError` containing the policy id and the fixture's fully qualified name) (AC-5)
  - files: oms-core/src/test/java/org/example/oms/architecture/OmsCoreClasses.java, oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java
  - verify: `cd oms-core && ./gradlew compileTestJava` passes; `OmsCoreClasses` imports only the main output directory (no package or classpath import in the file)

- [x] **T-3** P-06, test first: add fixtures `P06KafkaTemplateFixture` (field `KafkaTemplate<String, Object>`) and `P06MessagePublisherFixture` (field `MessagePublisher`) in `org.example.archfixtures`, and `KafkaOutboxArchitectureTest` with `productionClassesComply`, `reportsKafkaTemplateOutsideAllowedSet`, `reportsMessagePublisherOutsideAllowedSet`; see the fixture tests fail (rule absent), then add `KAFKA_ONLY_THROUGH_OUTBOX` and `KAFKA_ALLOWED` to `ArchitectureRules` as in the design's P-06 section (targets `KafkaOperations`, `Producer`, `MessagePublisher`; allowed `OutboxRelay`, `MessagePublisher`, `Kafka.*Config` in `org.example.oms.config`, `org.example.oms.kafka.errors..`, `CommandBackOffs`, `OutboxDeadLetterPublisher`; nested classes judged by their top-level class). `MessagePublisher` stays allowed. The `KAFKA_ALLOWED` Javadoc states how a later publishing path (for example a SPEC-0099 redrive class) is added: one entry with a reason naming its ticket, decided as that ticket's P-06 design decision. No redrive path is added now (AC-1, AC-5)
  - files: oms-core/src/test/java/org/example/archfixtures/P06KafkaTemplateFixture.java, oms-core/src/test/java/org/example/archfixtures/P06MessagePublisherFixture.java, oms-core/src/test/java/org/example/oms/architecture/KafkaOutboxArchitectureTest.java, oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.architecture.KafkaOutboxArchitectureTest'` passes (3 tests). If `productionClassesComply` fails on production code, stop and report (design Assumptions); do not widen `KAFKA_ALLOWED`

- [x] **T-4** P-09, test first: add fixtures `P09QueryControllerFixture` (abstract, `implements SearchApi`, field `OrderEventAppender`), `P09FixtureQueryService` (method taking an `OrderCreateCmd`) and `P09CommandControllerFixture` (abstract, `implements ExecuteApi`, method returning `OrderDto`), and `CommandQuerySeparationArchitectureTest` with `productionClassesComply`, `reportsQueryControllerReachingCommandPath`, `reportsQueryServiceUsingCommandModel`, `reportsCommandControllerUsingQueryModel`; see them fail, then add `QUERY_SIDE_IS_READ_ONLY` and `COMMAND_CONTROLLER_HAS_NO_QUERY_MODELS` (with `QUERY_API_INTERFACES = {SearchApi, OrdersApi, ExecutionsApi}`, `COMMAND_API_INTERFACES = {ExecuteApi}`, `OUTBOX_STAGING`, `COMMAND_PROCESSOR`) as in the design (AC-2, AC-5)
  - files: oms-core/src/test/java/org/example/archfixtures/P09QueryControllerFixture.java, oms-core/src/test/java/org/example/archfixtures/P09FixtureQueryService.java, oms-core/src/test/java/org/example/archfixtures/P09CommandControllerFixture.java, oms-core/src/test/java/org/example/oms/architecture/CommandQuerySeparationArchitectureTest.java, oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.architecture.CommandQuerySeparationArchitectureTest'` passes (4 tests)

- [x] **T-5** P-10, test first: add fixture `P10StateWriteFixture` (`order.toBuilder().state(State.FILLED).build()` in a plain method) and `StateTransitionArchitectureTest` with `productionClassesComply`, `reportsStateWriteOutsideTask`, `exceptionListHasNoStaleEntries`; see them fail, then add `ORDER_STATE_ONLY_IN_TASKS`, `ORDER_STATE_WRITE` (builder `state`/`cancelState`, `Order#setState`/`setCancelState`) and `STATE_WRITE_EXCEPTIONS` as a `Map<Class<?>, String>` holding only `PendingRequestResolver` with its reason (AC-3, AC-5)
  - files: oms-core/src/test/java/org/example/archfixtures/P10StateWriteFixture.java, oms-core/src/test/java/org/example/oms/architecture/StateTransitionArchitectureTest.java, oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.architecture.StateTransitionArchitectureTest'` passes (3 tests), and `STATE_WRITE_EXCEPTIONS` has exactly one entry

- [x] **T-6** P-11, test first: add fixtures `org.example.archfixtures.api.P11ControllerRepositoryFixture` (`@RestController`, field `OrderRepository`), `org.example.archfixtures.repository.P11RepositoryServiceFixture` (interface extending `JpaRepository<Order, Long>`, default method using `OrderQueryService`), `P11FieldInjectionFixture`, `P11SetterInjectionFixture` and `P11MisplacedFixture`, and `LayeringArchitectureTest` with `productionClassesComply` (all five rule constants), `reportsControllerUsingRepository`, `reportsRepositoryUsingService`, `reportsFieldInjection`, `reportsSetterInjection`, `reportsClassOutsideAllowedPackages`; see them fail, then add `CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE`, `REPOSITORIES_DO_NOT_DEPEND_UPWARDS`, `NO_FIELD_INJECTION`, `NO_SETTER_INJECTION`, `PRODUCTION_PACKAGES` as in the design (`jakarta.inject.Inject` by name) (AC-4, AC-5)
  - files: oms-core/src/test/java/org/example/archfixtures/api/P11ControllerRepositoryFixture.java, oms-core/src/test/java/org/example/archfixtures/repository/P11RepositoryServiceFixture.java, oms-core/src/test/java/org/example/archfixtures/P11FieldInjectionFixture.java, oms-core/src/test/java/org/example/archfixtures/P11SetterInjectionFixture.java, oms-core/src/test/java/org/example/archfixtures/P11MisplacedFixture.java, oms-core/src/test/java/org/example/oms/architecture/LayeringArchitectureTest.java, oms-core/src/test/java/org/example/oms/architecture/ArchitectureRules.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.oms.architecture.LayeringArchitectureTest'` passes (6 tests)

- [x] **T-7** Prove the architecture tests run in the unit tier and no fixture leaks into a Spring context: run the whole `test` task (AC-5)
  - files: none (check only)
  - verify: `cd oms-core && ./gradlew test` passes with `TestTierGuardTest` green; the four `TEST-org.example.oms.architecture.*.xml` are in `build/test-results/test/`; `grep -rn "@Tag" oms-core/src/test/java/org/example/oms/architecture` finds nothing

- [x] **T-8** Measure the architecture tests' run time on a warm daemon (AC-9)
  - files: none (check only)
  - verify: after a warm-up run, `cd oms-core && ./gradlew test --tests 'org.example.oms.architecture.*'` passes and the sum of the `time` attributes in `build/test-results/test/TEST-org.example.oms.architecture.*.xml` is under 15 s (record the number under Notes)

- [x] **T-9** `JsonHelper` on Jackson 3, test first: write `org.example.common.util.JsonHelperTest` (`serializesNestedObjectAndInstantLikeTheApplicationMapper`, compared with the `JsonMapper` from Boot's `JacksonAutoConfiguration` via `ApplicationContextRunner`; `throwsUncheckedForUnserializableValue`), see it fail, then port `JsonHelper` to `tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build()` without exception wrapping, adjusting the builder only if the test shows a difference from Boot's mapper (AC-7)
  - files: oms-core/src/test/java/org/example/common/util/JsonHelperTest.java, oms-core/src/main/java/org/example/common/util/JsonHelper.java
  - verify: `cd oms-core && ./gradlew test --tests 'org.example.common.util.JsonHelperTest'` passes; `grep -rE "import com.fasterxml.jackson.(databind|core|datatype)" oms-core/src` finds nothing; `node specs/tools/spec.mjs check SPEC-0109` reports no R03 finding

- [x] **T-10** Add the JaCoCo report: apply the `jacoco` plugin with `toolVersion = '0.8.14'` (or later, Java 25 support), configure `jacocoTestReport` to depend on `test` and `integrationTest`, read both `.exec` files and write XML and HTML, and make `check` depend on it; no `jacocoTestCoverageVerification` and no `violationRules` (AC-6)
  - files: oms-core/build.gradle
  - verify: `cd oms-core && ./gradlew help --task jacocoTestReport` succeeds; `grep -n "violationRules\|jacocoTestCoverageVerification" oms-core/build.gradle` finds nothing; `./gradlew buildAll` from the root runs no integration test and produces no jacoco report

- [x] **T-11** Write `oms-core/scripts/coverage-report-check.mjs` (Node, no dependencies): both report files exist under `build/reports/jacoco/test/`; `org/example/oms/service/OrderSpecifications` has a class-level LINE counter with `covered > 0`; prints module line totals; exits 0/1; never compares coverage to a threshold (AC-6)
  - files: oms-core/scripts/coverage-report-check.mjs
  - verify: `cd oms-core && ./gradlew check` passes, then `node oms-core/scripts/coverage-report-check.mjs` exits 0

- [x] **T-12** Update the policy file: the Check lines of P-06 (`auto R04; build: KafkaOutboxArchitectureTest …`), P-09, P-10 and P-11 name their architecture test classes; P-12 drops the "known legacy: `JsonHelper`" note (AC-8)
  - files: specs/policies/architecture-policies.md
  - verify: `grep -n "KafkaOutboxArchitectureTest\|CommandQuerySeparationArchitectureTest\|StateTransitionArchitectureTest\|LayeringArchitectureTest" specs/policies/architecture-policies.md` shows each in its policy's Check line, and `grep -n JsonHelper specs/policies/architecture-policies.md` finds nothing

- [x] **T-13** Update the knowledge base: remove the `| TD-1 |` row and its `JsonHelper.java` source from the debt register (bump `updated`); drop `JsonHelper` from service-template "Known deviations"; in `delivery/testing.md` document the architecture tests (package, policies, fixtures in `org.example.archfixtures`, reading a failure, the P-10 exception list needs a reason and only shrinks, how a new Kafka publisher is added to `KAFKA_ALLOWED`), replace `./gradlew test jacocoTestReport` with `./gradlew check` / `./gradlew jacocoTestReport`, give the report paths `build/reports/jacoco/test/jacocoTestReport.xml` and `build/reports/jacoco/test/html/index.html` and the check script, and state that coverage is reported, not enforced (AC-8)
  - files: oms-knowledge-base/architecture/technical-debt/technical-debt-register.md, oms-knowledge-base/architecture/patterns/service-template.md, oms-knowledge-base/delivery/testing.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors; `grep -n "| TD-1 |" oms-knowledge-base/architecture/technical-debt/technical-debt-register.md` finds nothing; `grep -n "jacocoTestReport.xml" oms-knowledge-base/delivery/testing.md` matches `build/reports/jacoco/test/jacocoTestReport.xml`

- [x] **T-14** Run spec verify (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9)
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0109` exits 0

## Notes

- Batch order: SPEC-0107, SPEC-0106 and SPEC-0108 are done before T-1. If a `productionClassesComply` test fails on production code (a Kafka use or a state write moved by those tickets), stop and report; the allowed and exception lists are not widened silently (design Assumptions).
- P-06 and SPEC-0099 (plan brief): `MessagePublisher` stays in `KAFKA_ALLOWED`. No SPEC-0099 redrive class is added now, because 0099 is not approved. T-3 (Javadoc) and T-13 (testing guide) say how such a path is added later: one entry with a reason naming its ticket.
- No `specs/config.json`, root build or CI workflow change: `check` already runs in `spec verify` and CI and now produces the report (design §2).
- No task needs a human step, and the plan contains no commit.
- Implementation (2026-12-05): ArchUnit pinned at 1.4.2, the newest 1.4.x (1.5.x exists; the plan asked for 1.4.x). All four `productionClassesComply` tests passed on the first run against the code SPEC-0106/0107/0108 left; no allowed or exception list was widened. Mutation check: removing `OutboxRelay` from `KAFKA_ALLOWED_CLASSES` and `PendingRequestResolver` from `STATE_WRITE_EXCEPTIONS` made `./gradlew test` fail with "Rule 'P-06 …'" naming `org.example.oms.service.OutboxRelay` and "Rule 'P-10 …'" naming `org.example.oms.service.tree.PendingRequestResolver` (and `exceptionListHasNoStaleEntries` failed); restored.
- T-8: warm daemon, `--rerun`, two runs: sum of the four suites' `time` = 4.93 s and 4.59 s (< 15 s).
- T-9 red: the Jackson 2 `JsonHelper` failed `serializesNestedObjectAndInstantLikeTheApplicationMapper` with `InvalidDefinitionException` (no java.time support); green with the Jackson 3 port, no builder adjustment needed.
- T-13 extra: `framework/state-machine.md` §9.3 also showed the non-existent `./gradlew test jacocoTestReport`; it now says `./gradlew jacocoTestReport` (P-19, one line). The register records TD-1's removal under "Resolved since the reviews", like TD-2 and TD-12.
- T-11: `./gradlew check` passed (12 min 47 s); `coverage-report-check.mjs` exit 0: `OrderSpecifications` 26 lines covered (only `OrderSpecificationsIntegrationTest` references it), module line coverage 5493/6472 (84.9 %).
- Verify-stage review (reopened to implement): P-06 rule now also targets `DeadLetterSender` and lists the error-policy classes by name (narrower, not wider); P-10 matches method references and has setter, `cancelState` and method-reference fixtures. Architecture tests: 4 + 4 + 6 + 6 = 20, all green; production unchanged and compliant. Design Alternatives & Decisions records the change.
