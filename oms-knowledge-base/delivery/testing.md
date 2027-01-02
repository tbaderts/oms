---
aliases: [oms-framework/testing-patterns]
type: Specification
title: "Testing"
description: "How the OMS is tested: the unit and integration Gradle tasks, the tier guard, shared Testcontainers context worlds, waiting helpers, architecture tests, the event-log replay harness with golden fixtures, coverage, the Vitest and Playwright suites of the user interfaces, and the scenario suite on the running stack."
tags: [testing, junit, testcontainers, vitest, playwright, archunit, jacoco, replay]
status: stable
version: "2.0"
updated: "2027-01-02T11:31:28Z"
sources:
  - resource: "repo:oms-core/build.gradle"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/testsupport/TestTierGuard.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/AbstractKafkaPostgresIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TestWindows.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/TestCommands.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/architecture/ArchitectureRules.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/replay/ReplayHarness.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/model/OrderEventSchemaVersionTest.java"
  - resource: "repo:oms-core/scripts/integration-run-report.mjs"
  - resource: "repo:oms-ui/frontend/package.json"
  - resource: "repo:oms-ui/frontend/e2e/order-fill.spec.ts"
  - resource: "repo:mission-control/vitest.config.ts"
  - resource: "repo:mission-control/vitest.stack.config.ts"
  - resource: "repo:mission-control/test/stack/support/ScenarioRun.ts"
  - resource: "repo:mission-control/test/stack/support/preflight.ts"
---
# Testing

This page says which tests exist, how to run them and which support classes to use for a new one.
Every acceptance criterion of a spec ticket is proven by a named test (policy P-14 of
`specs/policies/architecture-policies.md`), and tests are written before the code.

## Which test to write

This table maps a change to the cheapest test that can prove it, with an existing class to copy.

| What changes | Test | Example |
|---|---|---|
| A rule, calculation, mapper or task | Plain JUnit 5 with AssertJ, Mockito for the collaborators | `StateMachineTest` |
| A command processor | Unit test that builds the processor with `MockedProcessors` | `CommandPipelineSequenceTest` |
| A REST endpoint's status codes and body | MockMvc, with the caller's roles set explicitly | `CommandIdRequiredIntegrationTest` |
| SQL, locking, Liquibase, transactions | Integration test on PostgreSQL | `LiquibaseMigrationIntegrationTest` |
| Kafka consumption, outbox, retry, dead letters | Integration test on PostgreSQL and Kafka | `CommandListenerKafkaIntegrationTest` |
| The shape of a stored event | Golden fixture and upcast test | `OrderEventSchemaVersionTest` |
| An OpenAPI or Avro contract | Compatibility test in `oms-contracts` | `CommandCompatibilityTest` |
| A React component or a UI service | Vitest with React Testing Library | `OrderHistory.test.tsx` |
| What passes between oms-core, Kafka and the venue | [Scenario](#scenario-suite-on-the-running-stack), on a running stack | `requests.scenario.ts` |
| The trader's journey through all services | Playwright, on a running stack | `order-fill.spec.ts` |

The codebase uses neither Awaitility nor Spring's test slices (web, JPA or JSON only).

## Unit and integration test tasks

oms-core splits its tests into two Gradle tasks over the one `src/test` source set. The tag
`integration` decides which task runs a class.

| Task | Runs | Docker | Results |
|---|---|---|---|
| `./gradlew test` | every class without `@Tag("integration")` | no | `build/test-results/test/` |
| `./gradlew integrationTest` | every class tagged `integration` | yes (Testcontainers) | `build/test-results/integrationTest/` |
| `./gradlew check` | both, the coverage report and `verifyNoPrometheus`; `spec verify` runs this | yes | both |

Both tasks run with a heap of 2 GB. The unit tests also read files that are not oms-core's Java code: its Grafana
dashboards, other services' sources, the root `docker-compose.yml`, the request templates in `tools/api-templates`, and the
[order lifecycle page](../domain/concepts/order-lifecycle.md), which `OrderLifecyclePageTest`
compares with the state machine. The tests of the alert rules in the integration run read `docker-compose.yml`,
`oms-core/mimir-config.yml` and the [Observability](../infrastructure/observability.md) page. A change to one of those can
therefore fail oms-core's tests.

Gradle does not know that the tests read `docker-compose.yml`, `mimir-config.yml` and the Observability page. After a
change to only those, add `--rerun` to the task, or Gradle may report it as up to date.

## Test commands

Run these from the repository root unless the line changes the folder.

```bash
./gradlew buildAll        # every Gradle module: compile, package, `test` (Docker, for two services)
./gradlew checkAll        # everything, oms-core integration tests included (Docker)

cd oms-core
./gradlew test --tests 'org.omslab.common.state.StateMachineTest'
./gradlew integrationTest --tests 'org.omslab.core.integration.CommandListenerKafkaIntegrationTest'
./gradlew jacocoTestReport                       # both tasks, then one coverage report

cd oms-ui/frontend && npm test && npm run lint   # Vitest and eslint
cd mission-control && npm run typecheck && npm test
```

An integration class is run with `integrationTest`; `test --tests` does not find it, because the
tag excludes it.

## Tagging a class that needs Docker

A test class that needs Docker carries `@Tag("integration")`. `AbstractKafkaPostgresIntegrationTest`
has the tag and JUnit inherits it, so its subclasses need nothing. A class that starts a container
itself, or loads the whole `OmsApplication` context, tags itself.

`TestTierGuard` (`org.omslab.core.testsupport`) enforces this in the `test` task. It fails an
untagged class that has `@Testcontainers`, a field of a container or other `Startable` type, or
`@SpringBootTest` on the whole application. A container held in a local variable is invisible to it.
`oms-core/scripts/test-split-check.ps1` covers that case by watching Docker's events; it runs only
on Windows.

## Integration test base class

`AbstractKafkaPostgresIntegrationTest` is the base of the integration tests that need PostgreSQL and
Kafka. It gives a subclass:

- one PostgreSQL 16 and one Kafka container per JVM, shared by all classes;
- the outbound topics with three partitions, and a mock schema registry (`mock://`) that starts
  empty, so schema auto-registration is on;
- short retry windows for the error policy, reconciliation off, and `StubReferencePrices` in place
  of the price service;
- tokens signed by `TestJwtIssuer`. MockMvc calls hold every role by default; a test of access
  control calls `noAmbientCaller()` to go through the real filter chain.

Fill flows extend `AbstractFillFlowIntegrationTest`, order trees `AbstractOrderTreeIntegrationTest`
and archive tests `AbstractArchiveIntegrationTest`.

## Sending commands in tests

`TestCommands` builds and sends commands the way the exchange simulator does: the bare command
record with a `CommandHeader`, under its own schema subject.

- `TestCommands.header()` builds the header.
- `TestCommands.commandTemplate(producerFactory)` returns the producer. There is one per
  configuration and JVM, with patient timeouts instead of the error policy's short ones.
- `TestCommands.avroValues()` is passed as consumer overrides when a test reads the event topics
  with oms-core's consumer factory, which otherwise delivers bytes.

Read the configured command topic (`${kafka.command-topic}`) instead of writing `commands`, because
the topic differs between worlds. `CommandListenerKafkaIntegrationTest` is the shortest example.

## Context worlds

A context world is a base class that fixes the database, command topic, consumer group, spies and
properties of a Spring test context. Each distinct configuration starts a context of its own, which
takes seconds, so the integration classes share these few.

| World (base class) | Database, topic | For |
|---|---|---|
| default (`AbstractKafkaPostgresIntegrationTest`, `AbstractFillFlowIntegrationTest`) | `oms`, `commands` | most Kafka classes |
| spied (`AbstractSpiedWorldIntegrationTest`) | `oms_spied`, `commands-spied` | spies on the dispatcher, the publishers or `StageOrderExecutionTask` |
| shared (`AbstractSharedWorldIntegrationTest`) | `oms_shared`, `commands-shared` | classes that must stay apart from the default world, without spies |
| archive (`AbstractSharedArchiveWorldIntegrationTest`) | `oms_archive` and a replica, `commands-archive` | archive and replica classes without properties of their own |
| Kafka-off (`AbstractKafkaOffIntegrationTest`) | `oms_kafka_off`, Kafka off | classes that need only the database |
| SQL-counting (`AbstractSqlCountingIntegrationTest`) | `oms_sqlcount`, Kafka off | statement and sequence-call counts |

The databases live in the one PostgreSQL container, except the archive replicas: they have a second one
(`ReplicaTestSupport`). Most migration tests take a fresh database in the first one
through `MigrationDatabase`.

### Rules for joining a world

These rules keep the number of contexts small and the classes independent of each other.

- **Join a world, don't shape one.** A class that declares its own `@DynamicPropertySource`,
  `@TestPropertySource`, spy, mock or `@Import` starts another context. That is right only for a
  class that needs a property or a second instance of its own.
- **Share safely.** Assert on your own order ids, or wipe what you assert on in `@BeforeEach`.
  Assert the change of a meter, not its value.
- **State the leadership you need.** Spring pauses cached contexts, which releases their leader
  locks. A class that needs the relay waits in `@BeforeEach` until its context holds
  `Role.OUTBOX_RELAY`.
- **No background schedules.** A resumed context runs overdue jobs at once. Every world sets
  `oms.reconciliation.enabled=false`, and the reconciler's own test calls it directly.
- **Order events by `(order_id, version)`.** Ids are drawn in blocks and are not commit order
  across instances.

The integration run report fails above 25 cached contexts or 18 instances started by tests.

## Waiting in integration tests

New integration tests wait through `Await` with the deadlines of `TestWindows`, not with
`Thread.sleep`. Many older classes still sleep or poll by themselves. `WaitDisciplineTest` fails the quick build when a sleep appears in the support
classes, in a base class (except `AbstractOrderTreeIntegrationTest`) or in five named test classes, or a literal
deadline in those five.

| Need | Use |
|---|---|
| Something must happen | `Await.until(what, PATIENT, condition)`; 60 s, returns as soon as it holds |
| Something must reach the archive replica | the same with `REPLICATION`; 120 s |
| Nothing may happen | `Await.holdsFor(what, QUIET, condition)`; 1 s, fails the moment it breaks |
| Records expected, no duplicates | wait for the records, then read `SETTLE` (500 ms) longer |

A quiet window is at least twice the slowest interval it watches. A test reads the shared outbound
topics from their end (`TestConsumers.atEnd`, opened before the action), so that it does not read
the backlog of other classes.

## Load harness for flaky integration tests

The load harness repeats integration tests while other processes keep the processors busy. Use it to
prove that a timing fix holds.

```bash
pwsh -File oms-core/scripts/integration-load-harness.ps1
pwsh -File oms-core/scripts/integration-load-harness.ps1 -Tests '<class>.<method>' -Runs 10
```

By default it runs five classes that depend on timing, 5 times, with 8 spinning processes
(`-Spinners`). A run passes only if Gradle succeeds, every requested test has a result, and nothing
failed or was skipped. Results go to `oms-core/build/load-harness/<stamp>/`. The script runs only on
Windows: it starts `gradlew.bat` through `cmd` and calls `kernel32.dll`.

## Integration run report

The run report reads the results of a finished `integrationTest` run and checks its cost.

```bash
node oms-core/scripts/integration-run-report.mjs [--baseline <tsv>] [--list-contexts]
```

It checks the number of cached contexts (25) and instances started by tests (18), the wall time
(720 s), that nothing failed or was skipped, and that no setting retries failed tests automatically.
With `--baseline` it also checks that every test of a saved run ran as often as before.
`oms-core/scripts/test-split-report.mjs` summarises both Gradle tasks: failures, skips and times.

## Architecture tests

Five architecture policies are ArchUnit rules that fail the build when code breaks them. They cover
oms-core's production classes, in `org.omslab.core.architecture`, and run in `./gradlew test`.

| Test | Policy | Rule |
|---|---|---|
| `KafkaOutboxArchitectureTest` | P-06 | Only the outbox relay, `MessagePublisher`, the Kafka configuration and the named error-policy and redrive classes may publish to Kafka |
| `EventOrderArchitectureTest` | P-08 | No repository query compares or orders by the id of an order event; it may only select it. Sorts passed at run time and SQL outside repositories are not checked |
| `CommandQuerySeparationArchitectureTest` | P-09 | Query controllers and services reach no command processor, task, event appender or outbox; the command controller uses no query model |
| `StateTransitionArchitectureTest` | P-10 | Only pipeline tasks set an order's state or cancel state |
| `LayeringArchitectureTest` | P-11 | Controllers use no repository or JDBC, repositories use no service or controller, injection is by constructor, and production classes live in `org.omslab.core` or `org.omslab.common` |

A failure contains `Rule 'P-NN …' was violated` and names the class, member and source line. Fix
the code instead of the rule. The allowed sets are in `ArchitectureRules`: an exception is decided
in a ticket's design and added there with its reason. The P-10 list holds only
`PendingRequestResolver` and may not grow. Each rule also has a deliberately bad class in
`org.omslab.archfixtures`, which proves that the rule reports it.

## Contract and Kafka error policy tests

These tests keep the modules compatible with each other.

- **Contracts.** `oms-contracts` compares the Avro schemas with the recorded baselines in
  `src/test/resources/compat` (`CommandCompatibilityTest`, `OrderMessageCompatibilityTest`), and
  checks lengths and precision of the OpenAPI fields.
- **Error policy.** `NoServiceCopiesTest` in `oms-kafka-errors` fails when a service copies a class
  of the library. `KafkaClientCoverageTest` and `ErrorPolicyYamlTest` in oms-core, the streaming
  service and the exchange simulator check that each service's Kafka clients follow the policy. See
  [Kafka messaging](../architecture/patterns/kafka-messaging.md).

The streaming service and the exchange simulator do not split their tests. Their Testcontainers
classes run in `./gradlew test`, so that task needs Docker there. The price service and oms-ui need
no Docker.

## Replay harness

The replay harness (`org.omslab.core.replay`) proves that today's code turns the recorded commands
into the recorded states. How events are stored and upcast is described in
[Event sourcing](../architecture/concepts/event-sourcing.md).

1. `ReplayTarget` starts a second application context on an empty database, with Kafka and the end
   of day switched off.
2. `ReplayHarness` reads every `order_events` row of the source database in `id` order, and holds an
   event back until the previous version of its order has been replayed.
3. It decodes each stored command with `StoredEventDecoder` and runs it through `CommandDispatcher`,
   the entry point of REST, Kafka and the scheduler. A command that is refused is reported.
4. `SnapshotDiff` compares every replayed snapshot with the recorded one of the same order and
   version. It ignores the row id and the clock instants listed in `SnapshotDiff.IGNORED`.
5. `ReplayResult.assertNoDifferences()` fails with the order, version and field of each difference.
   `legacyOrderIds()` lists orders whose rows have no `schema_version`.

`ReplayHarnessIntegrationTest` covers a clean replay, a tampered snapshot, legacy rows and ids out
of version order. To replay a dump, restore it into a PostgreSQL database and point a test's source
`DataSource` at it. Replay runs the current build; outbox rows written on the way are ignored.

## Golden event fixtures

Golden fixtures are stored `order_events` rows, kept as JSON in
`oms-core/src/test/resources/fixtures/order-events/`. They prove that old events stay readable.

| Fixture | Proves |
|---|---|
| `legacy-create-event.json`, `legacy-execution-event.json` | rows without `schema_version` read as version 1 |
| `legacy-hibernate-epoch-instants-event.json` | instants stored as epoch seconds keep their nanoseconds |
| `v1-fill-event.json` | a row of the current schema version 1 |

`OrderEventSchemaVersionTest` decodes each one with the production decoder and checks that no field
is lost and that a newer schema version is refused. `SnapshotUpcastRecipeTest` is the recipe for a
non-additive change: a test-only step renames one field and changes the type of another.

When a model change breaks an old shape, these tests fail first. Add an upcast step, a new fixture
and a test. Never edit an existing fixture.

## Coverage

JaCoCo records the coverage of both test tasks and writes one report from them, to
`oms-core/build/reports/jacoco/test/`. `./gradlew check` and `./gradlew jacocoTestReport` produce it;
`buildAll` does not. `node oms-core/scripts/coverage-report-check.mjs` checks that the report exists
and contains integration data, and prints the line coverage.

## UI unit tests

The oms-ui frontend and mission control test with Vitest.

| Module | Command | Runs |
|---|---|---|
| `oms-ui/frontend` | `npm test` | `src/**/*.test.*` and the tooling tests in `scripts/` and `e2e/`, in jsdom |
| `mission-control` | `npm test` | two projects: `ui` (`test/ui`, jsdom) and `node` (`test/server`, `test/repo`) |

Mocks use `vi.*` and are reset before each oms-ui test (`mockReset`). A mocked module with a default
export returns `{ default: … }`. A new test folder in mission control must be added to one of the
two projects in `vitest.config.ts`.

## Browser end-to-end test

`oms-ui/frontend/e2e/order-fill.spec.ts` plays the trader's main journey in Chromium against the
running compose stack, with nothing mocked. It signs in at Keycloak, enters a market buy, waits up
to 30 s for the order to show FILLED, and then checks the filled quantity, the user in the order's
history and the fill in the Executions blotter.

Run it with `npm run e2e`, after `npx playwright install chromium` once. These variables change the
target and the order:

| Variable | Default |
|---|---|
| `E2E_BASE_URL` | `http://localhost:8080` |
| `OMS_E2E_USER`, `OMS_E2E_PASSWORD` | user `trader-1` |
| `E2E_SYMBOL`, `E2E_ACCOUNT`, `E2E_QTY` | `AAPL`, `ACC-SMOKE`, `10` |

The run stops at once when nothing answers at the base URL. A failure names the step and keeps a
screenshot and a trace under `test-results/`.

## Scenario suite on the running stack

The scenarios in `mission-control/test/stack` send commands to the running stack and check what follows on Kafka
and in the query API, with the exchange simulator as venue. Nothing is mocked. They cover a fill, an
immediate-or-cancel order, a bust, a cancel, a replace, a venue reject and a repeated client order id. Four more tell
the venue what to do: reject with a given reason, fill a part, cancel the rest, and answer late. Eight more cause a
[fault](#faults). `mission-control/README.md` has an illustration.

```bash
cd mission-control
npm run test:stack                 # all; exits non-zero when one fails
npm run test:stack -- -t cancelled # those whose name contains the text
```

- **Services needed:** oms-core with PostgreSQL, the exchange simulator, the price service, Keycloak, the broker and the
  Schema Registry. Leave the observability stack, oms-ui, oms-query and the streaming service off when memory is short.
- **The first check** names every service that does not answer and sends no command then. It also refuses to start while
  Mission Control has an active load run, or while the [control API](../architecture/context/exchange-simulator.md#45-instructions-for-one-order)
  of the simulator is off. Compose turns it on. Do not start a load run while the suite runs; nothing prevents it.
- **Nobody else should use the stack meanwhile.** The suite stops the broker for about 15 s and locks an order.
- **Left behind:** each run leaves 43 finished orders of account `ACC-SMOKE`, and 4 dead letters in
  `commands.oms-core.DLT`.
- **Report:** `mission-control/test-results/stack-report.json`, with the order ids of each scenario.

`npm test` never starts a scenario, and CI does not run them.

### In `spec verify`

`spec verify` runs all scenarios, as the module `stack`, for every ticket that changes oms-contracts, oms-kafka-errors,
oms-core, oms-exchange-simulator, oms-price-service or mission-control. The ticket does not have to name it. It takes
about 4 minutes when nothing has to be compiled. By hand, the same is:

```bash
cd mission-control
npm run verify:stack
```

1. It builds the jars and images of the three services from the checkout, so the scenarios never test older code.
2. It starts the services that the scenarios need, without the observability stack. A running container with an older
   image is replaced.
3. It waits up to 5 minutes until all are ready, then runs the scenarios.
4. It stops the services it started and leaves the others running, also after a failure or Ctrl-C. It deletes no
   container and no volume.

It uses the local database: each run leaves its finished orders there, and oms-core applies the checkout's Liquibase
changelogs.

In a worktree it uses the containers of the main checkout, with the `.env` files and the Keycloak realm from there.

It fails, and sends no command, when a build fails, when a service does not become ready (it prints the last log lines),
while a load run is active, while `oms-core-2` runs, or while one of the services runs with other settings than
`docker-compose.yml` and `.env` give, such as `SIMULATOR_FILL_MODEL=fixed`. What to do:

- **A service does not answer in time:** memory is probably short. Stop the observability stack:
  `docker compose stop alloy tempo mimir loki grafana`.
- **oms-core ends because of a changed changelog:** [reset the database](../infrastructure/local-docker-stack.md#resetting-the-database).
- **It waits with "The stack is in use":** one run at a time uses the stack, and holds port 28198 on localhost for it. If no
  other verification runs, another program has that port: `ss -ltnp 'sport = :28198'` names it.
- **The next run begins while services still stop,** after a terminal was closed or a run was ended with `kill`: a timing test can
  then fail once. Run `spec verify` again.
- **Services still run after a run was killed:** the next run leaves them running. Stop them with
  `docker compose stop`.

`LoadGenerator.test.ts` of mission-control measures send times and can fail while the stack is running. `spec verify` runs
the two one after the other in one checkout; stop a stack that you started yourself before you verify a mission-control ticket.
Another worktree is not held back: oms-core's integration tests there share the memory with the stack, and either can time out.

### When to write a scenario

Write one when a change alters what passes between two services: a command, an event, or a step of an order's life at the
venue. A rule inside one service belongs in a test of that service, which is faster and says more exactly what broke.

### Adding a scenario

Add it to the file with its topic, or to a new `test/stack/<topic>.scenario.ts`.

```ts
scenario('a resting limit order is replaced', async (s) => {
  const order = await s.create({ ordType: 'LIMIT', price: s.restingPrice, orderQty: 100 });
  await order.reaches({ state: 'LIVE' });
  await order.send({ type: 'OrderReplaceRequestCmd', orderQty: 200, price: s.otherRestingPrice });
  await order.reaches({ state: 'LIVE', orderQty: 200, price: s.otherRestingPrice, leavesQty: 200 });
});
```

| Call | What it does |
|---|---|
| `s.create(fields)` | Creates a buy order for AAPL; `fields` add to the defaults or replace them |
| `s.create(fields, instruction)` | The same, and the venue answers the order as the instruction says: `rejectReason`, `fillQty`, `cancelRest`, `delayMs`, `fault`, `correctedQty` |
| `s.tryCreate(fields)` | Like `s.create`, but returns the answer, for a create that must be refused |
| `order.send(command, role)` | Sends a command for the order as `client` (default), `venue` or `ops` |
| `order.reaches(values)` | Waits up to 30 s for the next message of the order with these values, after the one found last |
| `order.trySend(command, role)` | Like `order.send`, but returns the answer, for a command that must be refused |
| `order.deadLetters(count)` | Waits until oms-core has given up this many commands for the order, and returns them |
| `order.redrive(deadLetter)` | Hands one back to oms-core, as an operator does |
| `order.executions(text, complete)` | Waits until `complete` accepts the order's executions; `text` says what is expected |
| `s.query(path)` | Reads the query API |
| `s.faults.brokerDown(body)` | Stops the broker while `body` runs |
| `s.faults.orderLocked(orderId, body)` | Locks the order in the database while `body` runs |
| `s.faults.releaseHold(orderId)` | Gives up the dead letters that hold an order, so that it takes commands again |

- **End with `reaches` for the end state.** The suite fails a scenario when a message follows the one found last.
- **Use the prices of `s`.** They are relative to the current quote; a fixed price fails when the quote moves.
- **Expect any number of fills.** The simulator splits an order at random, unless an instruction gives `fillQty`.
- **Do not race the venue.** For a partly filled or an unanswered order, use an instruction instead of sending the next
  command quickly.
- **No clean-up is needed.** The suite expires an order that is still working, also after a failure.

After each scenario the suite checks every order it created: the versions on Kafka have no gap, and the query API and the
event log agree with the last message. A dead letter that the scenario did not wait for with `deadLetters` fails it.

### Faults

| Fault | Caused by | What the scenarios prove |
|---|---|---|
| The venue repeats, loses, reorders, exceeds, busts or corrects an answer | `fault` in the [instruction](../architecture/context/exchange-simulator.md#45-instructions-for-one-order) | Nothing counts twice; a refused answer is kept for an operator and can be redriven |
| Broker outage | `s.faults.brokerDown` | Orders are taken during the outage and filled after it, no service needs a restart, and a load run completes |
| Locked order | `s.faults.orderLocked` | A request gets 409 after 3 s; the venue's answer is retried until it is applied |

- **A fault of the stack ends with the suite,** also after a failure, Ctrl-C or `kill`. A process of its own starts the broker
  again, and PostgreSQL drops the lock when the session ends, or after 60 s.
- **If the broker stays down,** for example after the computer was switched off: `docker compose start broker`.
- **Only on this repository's containers.** When the suite's settings name another broker or oms-core, these scenarios fail
  before they touch anything.
- **Keep an outage in one scenario.** It costs about a minute, and no other scenario can run meanwhile.

### Reading a failure

The text names the scenario, the expected and the last seen values, and every message of its orders. An order that stays
UNACK has no answer from the venue. "No message on Kafka" points at oms-core or its outbox.

## Load and performance tests

Throughput and latency are measured with load runs, not with timeouts in tests. The runs and their
tools are described in [Load testing](../capabilities/load-testing.md), and the recorded figures in
[Performance measurements](../architecture/performance-measurements.md).

## Known gaps

- Coverage is reported but not enforced; there is no threshold.
- The browser end-to-end test is not in CI, because CI does not start the compose stack
  ([CI and delivery](ci-cd.md)).

## Related

- [State machine](../framework/state-machine.md) and [Task orchestrator](../framework/task-orchestrator.md) — the framework most unit tests exercise
- [Contract-first code generation](../architecture/patterns/contract-first-codegen.md) — where the contracts under test come from
- [Spec-driven development](spec-driven-development.md) — how test evidence closes a ticket
