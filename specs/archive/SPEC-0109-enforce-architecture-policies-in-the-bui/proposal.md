# Proposal — SPEC-0109: Enforce architecture policies in the build

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Most of the architecture policies that guard oms-core (`specs/policies/architecture-policies.md`)
are enforced by reading the code. P-09 (commands and queries stay separate), P-10 (state changes only
through the state machine and the task pipeline) and P-11 (layering and conventions) say
**Check: review**. P-06 (Kafka only through the outbox) has `R04`, a text pattern in `spec check`.
It runs only in the spec workflow, matches type names in source text, and is not part of
`./gradlew check`. It is also not part of the CI workflow from SPEC-0096. A change made outside a
spec ticket can break any of these four policies, and the build stays green. The review of
2026-12-04 recorded this as finding C-8, and this ticket's goal is to close it.

Today the rules hold, so tests can pin them. Only `OutboxRelay`, `MessagePublisher` and the Kafka
config classes use `KafkaTemplate`. Controllers in `org.example.oms.api` depend on services, never
on repositories. Injection is by constructor everywhere. Order state is set through the `Order`
builder in pipeline tasks (`SetOrderStateTask`, `UpdateOrderTask`, `ApplyLifecycleActionTask`,
`ApplyExecutionLifecycleTask`, `RippleToParentTask`), with one known exception outside a task
(`PendingRequestResolver`). That is the cheapest moment to pin the rules: no existing violation has
to be fixed first, and regressions can be caught from now on.

Two smaller gaps belong to the same "the build should say so" theme:

- oms-core has no coverage report at all. `delivery/testing.md` documents
  `./gradlew test jacocoTestReport`, but no such task exists. No one can say what the 90+ unit and
  integration test classes cover.
- `JsonHelper` (oms-core, `org.example.common.util`) is the last `com.fasterxml.jackson.databind`
  import in the service modules. It is listed as the "known legacy" exception to P-12/`R03` and as
  TD-1 in the technical debt register. It has no callers today.

If nothing is done, these policies keep depending on reviewers noticing violations. Agent-written
changes outside the spec workflow are where that is least likely.

## What Changes

- oms-core's `test` task (and so `check`, `buildAll` and the CI build) runs architecture tests for
  P-06, P-09, P-10 and P-11. A violation fails the build with a message naming the policy and the
  offending class.
- The test dependencies get one new library for the architecture rules. ArchUnit is the expected
  choice; the design records the decision (P-17).
- oms-core produces a JaCoCo coverage report (XML and HTML) from the unit and integration test runs.
  It is a report only, with no threshold.
- `JsonHelper` uses Jackson 3 (`tools.jackson.databind`). oms-core then has no Jackson 2 data-binding
  import left.
- Documentation: in `architecture-policies.md`, the **Check** lines of P-06, P-09, P-10 and P-11
  name the architecture tests, and P-12's "known legacy: `JsonHelper`" note is removed. The TD-1 row
  leaves the technical debt register. `delivery/testing.md` documents the real coverage command and
  report path, plus the architecture tests.
- No API, message, schema or runtime behaviour changes.

## Scope

### In scope

- Architecture tests in oms-core for P-06, P-09, P-10 and P-11. They check the rules in
  "Acceptance Criteria", against the production classes of oms-core. Each rule has a test that shows
  it catches a violation.
- A JaCoCo report task for oms-core, with execution data from `test` and `integrationTest`.
- Porting `JsonHelper` to Jackson 3, with a unit test.
- Knowledge base and policy-file updates listed in "What Changes".

### Out of scope

- A coverage **threshold** or gate. We first need a baseline, then a decision on a number.
- Coverage or architecture tests in other modules (oms-streaming-service, oms-exchange-simulator,
  oms-price-service, oms-ui).
- Making other policies (P-05, P-13, P-15, …) into architecture tests.
- Removing `R04` from `rules.json`. It stays as the spec-time check next to the build-time test.
- Fixing the `PendingRequestResolver` state write. It goes on the documented exception list. Moving
  it into a task is a separate refactor.
- Reworking the command switches (SPEC-0106), the Kafka error policy (SPEC-0107) and the pipeline
  task order (SPEC-0108). This ticket writes its rules against the code as those tickets leave it.
- Authentication, roles and entitlements (SPEC-0097, SPEC-0098, SPEC-0105).
- Publishing coverage in the CI workflow, for example as an artifact or a PR comment.

## Acceptance Criteria

- **AC-1** — Given the production classes of oms-core, when the P-06 architecture test runs in
  `./gradlew test`, then it passes. It also asserts that a test fixture class outside the allowed
  set (`OutboxRelay`, `MessagePublisher`, the Kafka configuration and the Kafka error-policy classes)
  that depends on `KafkaTemplate` or `MessagePublisher` is reported as a violation of P-06 naming
  that class.
- **AC-2** — Given the production classes of oms-core, when the P-09 architecture test runs, then it
  passes. It asserts two things. Query-side classes (the query controllers and the query and read
  services they call) depend on none of the following: command processors, pipeline `Task`s,
  `OrderEventAppender`, outbox staging, or the command models (`org.example.common.model.cmd`). The
  command controller does not depend on the query models (`org.example.common.model.query`). A
  fixture that breaks either direction is reported as a P-09 violation naming the class.
- **AC-3** — Given the production classes of oms-core, when the P-10 architecture test runs, then it
  passes. It asserts that `Order` state and cancel state are set (builder `state`/`cancelState` or
  setters) only by classes that implement the pipeline `Task` interface, or by classes on an
  explicit exception list held in the test, each with a reason. Today that list is only
  `PendingRequestResolver`. A fixture class that sets `Order` state outside both is reported as a
  P-10 violation naming the class.
- **AC-4** — Given the production classes of oms-core, when the P-11 architecture test runs, then it
  passes. It asserts four rules:
  - classes in `..api..` annotated `@RestController` or `@Controller` do not depend on repositories,
    `JdbcTemplate` or `EntityManager`;
  - repositories do not depend on services or controllers;
  - no field or setter injection (`@Autowired` / `@Inject` on fields or methods);
  - every production class is in `org.example.oms..` or `org.example.common..`.

  A fixture for each rule is reported as a P-11 violation naming the class.
- **AC-5** — Given a violation of any of the four rules in oms-core production code, when
  `./gradlew test` runs, then the task fails. The failure message names the policy id (`P-06`,
  `P-09`, `P-10` or `P-11`) and the violating class. The architecture test classes are untagged, so
  they run in `test` without Docker (`TestTierGuard` passes).
- **AC-6** — Given oms-core, when `./gradlew check` completes, then
  `build/reports/jacoco/` contains an XML and an HTML coverage report. The XML report shows a
  covered-line count above zero for at least one class exercised only by an integration test (named
  in the design), which proves that `integrationTest` execution data is included. `./gradlew check`
  does not fail on any coverage value.
- **AC-7** — Given oms-core sources, when `spec check` and a grep for
  `import com.fasterxml.jackson.(databind|core|datatype)` run, then neither reports a match.
  `JsonHelper.toJson` is covered by a unit test: it serializes an object with a nested field and an
  `Instant` to the same JSON that the application's Jackson 3 mapper produces, and a
  non-serializable value raises an unchecked exception.
- **AC-8** — Given the knowledge base and policy file after the change, when
  `node tools/okf-check/okf-check.mjs oms-knowledge-base` runs, then it reports 0 errors. Three text
  checks also hold:
  - the debt register has no `| TD-1 |` row;
  - `architecture-policies.md` names the architecture test in the **Check** line of P-06, P-09,
    P-10 and P-11, and no longer names `JsonHelper` as legacy;
  - `delivery/testing.md` names the JaCoCo task and the report path that AC-6 produces.
- **AC-9** (non-functional) — Given a warm Gradle daemon, when `./gradlew test --tests '<architecture
  test classes>'` runs in oms-core, then the architecture tests themselves take under 15 s in total,
  as reported in their `TEST-*.xml` `time` attributes.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (tests, build script, `JsonHelper`); oms-knowledge-base (`delivery/testing.md`, technical debt register). `specs/policies/architecture-policies.md` text |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. `JsonHelper` has no callers. New test-only dependency (ArchUnit) and the JaCoCo plugin in oms-core's build |
| Knowledge base | `architecture/technical-debt/technical-debt-register.md` (TD-1 removed), `delivery/testing.md` (coverage, architecture tests), `specs/policies/architecture-policies.md` (Check lines, P-12 note) |

## Open Questions

- [resolved] Should coverage fail the build below a threshold? → assumption: no. This ticket adds
  the report only, and a threshold is a follow-up once a baseline exists. That is cheap to add later.
- [resolved] Which tool for the architecture rules? → assumption: ArchUnit (JUnit 5), as a test-only
  dependency. The design records the alternatives, as P-17 requires: plain reflection or `R04`-style
  text patterns.
- [resolved] Known exceptions that exist today, such as `PendingRequestResolver` writing `Order`
  state outside a task. → assumption: an explicit exception list in the test, each entry with a
  reason. The list may only shrink; it is not a "freeze" store that silently accepts new violations.
- [resolved] `JsonHelper` has no callers. Port it or delete it? → assumption: port it, as the goal
  says, so the utility stays available and TD-1 closes either way. If the design shows deleting is
  clearly simpler, the outcome is the same for AC-7 and the reviewer can accept it.
- [resolved] Ordering with siblings. → assumption: SPEC-0107, SPEC-0106 and SPEC-0108 are done
  before this ticket, as planned. Their changes alter the Kafka error-policy classes, the command
  dispatch and the task classes these rules name, so the rules (and the P-06 allowed set) are
  written against the code they leave. If this ticket ran first, those tickets would have to update
  the architecture tests.
- [resolved] Should the coverage report include the integration tests? → assumption: yes. Both
  `test` and `integrationTest` feed the report produced after `check`, and `buildAll` (unit tests
  only) is not required to produce it.
- [resolved] C-8 is not written down in the repository. → assumption: it is the 2026-12-04 review's
  finding that architecture policies are enforced by review only, as this ticket's goal states.
