# Proposal — SPEC-0113: Stabilise and speed up oms-core integration tests

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

`./gradlew check` in oms-core is what `spec verify` runs for every oms-core ticket. Its integration
half has two problems that cost the maintainer and every agent session time on each ticket (ticket
Goal).

**It is not trusted under load.** During the SPEC-0097..0111 batch, five classes failed whenever
other builds or the compose stack ran at the same time. Each passed when re-run alone, so a red
integration run had to be repeated in isolation before anyone believed it:

- `OutboxNudgeIntegrationTest` and `ReplicaIntegrationTest`: "records were not seen within 5–15 s"
  while other builds ran in the shared tree (SPEC-0106 `verification.md`, first verify run).
- `PointerOutboxIntegrationTest` (3 tests) and `ProjectionIntegrationTest` (1 test): Kafka send
  timeouts in a full run (SPEC-0108 `verification.md`, Automated Evidence and Follow-ups).
- `TwoInstanceIntegrationTest#exactlyOneRelayLeaderAndTakeover`: "Nothing published … within PT10S",
  a relay-takeover timeout under machine load (SPEC-0108 `tasks.md` T-9 and `verification.md`).
- `TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered` depends on timing. It asserts
  that the two instances' pooled event-id blocks happened to interleave. It failed once in an
  isolated rerun (SPEC-0093 `verification.md`, Follow-ups).
- `TwoInstanceIntegrationTest#schedulersRunOnTheLeaderOnly` also failed once on a time-of-day
  assumption (SPEC-0093 `verification.md`), which has since been fixed.

Their waits explain why. Each has a fixed deadline that is generous on an idle machine and tight
under load:

- fixed sleeps: `ReplicaIntegrationTest` `Thread.sleep(2000)`; `TwoInstanceIntegrationTest`
  `Thread.sleep(1_000)` and two `Thread.sleep(TestWindows.QUIET)`; `PointerOutboxIntegrationTest`
  `Thread.sleep(TestWindows.QUIET)`;
- short positive deadlines: 5 s in `OutboxNudgeIntegrationTest` (the relay polls every 10 s
  there), 10 s for leader election and takeover in `TwoInstanceIntegrationTest`;
- a 10 s `send(...).get(10, SECONDS)` on the command producer in `AbstractFillFlowIntegrationTest`,
  which the Kafka send timeouts above hit;
- hand-written polling loops (`waitFor`, `awaitUntil`) with their own deadlines.

**It is slow, mostly because of context start-ups.** The last clean run (the SPEC-0100 verify,
2026-12-06) took 893 s for `check`. That is 133 unit classes (1046 tests) and 106 integration
classes (502 tests). `integrationTest` alone ran 845 s wall-clock in one fork. Its XML results
record **67 Spring application context starts, 319 s in total** (about 38 % of the run):

- **49 cached test contexts.** Each class that varies the configuration gets its own:
  46 classes declare a `@DynamicPropertySource`, 17 of them `isolate(...)` into a database of their
  own, 7 use `@MockitoSpyBean`, 4 `@TestPropertySource` and 2 `@Import`. Spring's default context
  cache holds 32 contexts, fewer than 49.
- **18 programmatic instances.** These are `SecondInstance` and `QueryInstance`; 7 of them are
  started by `TwoInstanceIntegrationTest`.

The class list is in `baseline-2026-12-06-context-starts.txt` and the 502 test cases in
`baseline-2026-12-06-integration-tests.tsv`, both in this folder. SPEC-0091 cut the waits, but its
verification found that "most of the remaining time is per-class Spring context and second-instance
startup". It named context reuse as the follow-up, and only the way to give its 750 s
`integrationTest` target a comfortable margin.

If nothing changes, every oms-core ticket keeps paying about 15 minutes per verify run. A red run
keeps costing another targeted rerun before it can be believed. A real regression in one of these
five classes would be dismissed as "flaky again".

## What Changes

There is no production behaviour change. Every change is in oms-core test sources, test resources,
test support and the test build configuration.

- The five named classes and the test-support helpers they use wait on conditions, not on the
  clock:
  - no fixed `Thread.sleep`;
  - positive waits poll until the condition holds, up to a load-tolerant deadline from
    `TestWindows`;
  - "nothing more happens" windows are watched through a `TestWindows` helper, not slept through.
- `contentionLeavesNothingDeadLettered` sets up the event-id interleaving it needs deterministically,
  instead of asserting that it happened by chance.
- Integration classes share Spring contexts. Classes that only vary a property, a spy bean or an
  isolated world are grouped onto shared configurations where their tests allow it, so fewer
  distinct contexts start. Programmatic second instances are not added.
- A repeatable background-load harness under `oms-core/scripts/` runs a chosen set of integration
  classes several times under defined CPU load and reports pass/fail per run.
- A measurement script reads `build/test-results/integrationTest/*.xml` and reports four things:
  - the wall time;
  - the count of cached-context and programmatic-instance starts;
  - whether every baseline test case ran.
- `oms-knowledge-base/delivery/testing.md` describes the context-sharing rules and the load harness
  next to the existing `TestWindows` rules.

## Scope

### In scope

- The five named classes:
  - `OutboxNudgeIntegrationTest`
  - `ReplicaIntegrationTest`
  - `TwoInstanceIntegrationTest`, including `#contentionLeavesNothingDeadLettered`
  - `PointerOutboxIntegrationTest`
  - `ProjectionIntegrationTest`
- The shared test support they depend on (`AbstractKafkaPostgresIntegrationTest`,
  `AbstractFillFlowIntegrationTest`, `AbstractArchiveIntegrationTest`, `TestWindows`,
  `SecondInstance`, `QueryInstance`).
- Context reuse across all oms-core integration classes: changing how a class configures its
  context, as long as its test cases and assertions keep their meaning.
- oms-core test build configuration (`integrationTest` task, test JVM and Spring test properties
  such as the context-cache size).
- A load harness and a measurement script under `oms-core/scripts/`.
- The testing page of the knowledge base.

### Out of scope

- Any change to oms-core production code (`src/main`), contracts, migrations or configuration.
  If a test turns out to expose a real race in production, that goes to a separate ticket (see
  Open Questions).
- Stabilising integration classes other than the five named ones, beyond what the shared support
  changes give them.
- Running integration tests in parallel forks or in parallel JUnit execution.
- Other modules' test suites (oms-streaming-service, oms-exchange-simulator, oms-price-service,
  oms-ui), CI workflows and the root `buildAll` / `checkAll`.
- Retrying failed tests automatically: Gradle test-retry, JUnit `@RetryingTest` or similar would
  hide the instability this ticket must remove.
- Deleting, skipping or weakening any test case to reach the targets.

## Acceptance Criteria

Unless an AC says otherwise:

- "**the named classes**" means the five classes listed under In scope.
- "**the baseline**" means the run recorded in `baseline-2026-12-06-integration-tests.tsv` and
  `baseline-2026-12-06-context-starts.txt`: 845 s wall time, 49 cached test-context starts and
  18 programmatic-instance starts.
- "**under load**" means the load harness runs 8 busy-spinning threads (on the reference laptop,
  8 of its 16 logical processors) for the whole run (requester decision, 2026-12-08).
- "**an idle machine**" means no other Gradle build and no compose stack is running.

- **AC-1** — Given the machine is under load, when the load harness runs the named classes
  together through `./gradlew integrationTest --tests …` five consecutive times, then all five
  runs pass, and their XML results show 0 failures, 0 errors and 0 skipped tests.
- **AC-2** — Given the machine is under load, when
  `TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered` is run alone ten consecutive
  times, then all ten runs pass. Its precondition that event ids are out of version order holds in
  every run because the test establishes it, not by chance.
- **AC-3** — Given the source of the named classes and the test-support classes they extend or call,
  when it is searched for `Thread.sleep(`, then the only match is the polling step inside a shared
  condition-wait helper. In the named classes, every wait deadline and quiet window is a named
  `TestWindows` constant, not a literal `Duration`. Poll timeouts passed to `consumer.poll(...)` are
  not wait deadlines.
- **AC-4** — Given a full `./gradlew integrationTest` on an idle machine, when the measurement
  script reads its XML results, then:
  - the count of cached test-context starts (`Started <TestClass> in … seconds`) is **at most 25**
    (baseline 49);
  - the count of programmatic-instance starts (`Started GradleWorkerMain in … seconds`) is **at
    most 18** (baseline 18).
- **AC-5** — Given the same run as AC-4, when the measurement script computes the wall time (the
  earliest suite start to the latest suite end), then it is **below the 845 s baseline**. Restated
  by the requester on 2026-12-08: the target was at most 720 s on an idle machine. The final code
  measured 743–790 s on a machine that was not idle, and the requester accepted that result. An
  idle-machine run against 720 s is a follow-up.
- **AC-6** — Given the same run as AC-4, when its test cases are compared with
  `baseline-2026-12-06-integration-tests.tsv`, then every baseline test case ran exactly once and
  none failed, errored or was skipped (test cases added by later tickets may appear in addition),
  and `oms-core/build.gradle` and the test sources contain no automatic test retry (no test-retry
  plugin, no `@RetryingTest`).
- **AC-7** — Given a test-support wait in the named classes runs past its deadline, when the test
  fails, then the failure message names the condition it waited for and the deadline. This is
  proven by a unit test of the wait helper that passes a condition that is never true.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core (test sources, test resources, `build.gradle` test configuration, `scripts/`); oms-knowledge-base (`delivery/testing.md`) |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none; tests may still create isolated test databases in the Testcontainers Postgres, as now |
| Events / Kafka topics | none in production; test-only topics and consumer groups may be renamed or shared |
| Consumers (oms-ui, downstream) | none |
| Knowledge base | `oms-knowledge-base/delivery/testing.md`: context-sharing rules, the condition-wait rule replacing the fixed "few more polls" sleep, the load harness and measurement script |

## Open Questions

- [resolved] What counts as "under load"? → requester decision, 2026-12-08: 8 busy-spinning
  threads (8 of the reference laptop's 16 logical processors), started by a harness script for the
  whole run. It reproduces the starved scheduling that caused the batch failures, without depending
  on another checkout or the compose stack being up. The first assumption, one spinner per logical
  processor (16), throttled the laptop until Testcontainers could not start a container in time
  (evidence `t18-aborted-16-spinners/`), so the requester set the load to 8.
- [resolved] How many consecutive runs prove stability? → assumption: 5 runs of the five classes
  together (AC-1) and 10 isolated runs of the contention test (AC-2). That is about 10 minutes and
  2–3 minutes of harness time. Each failed once in its batch, so this is enough to catch the
  observed failure rates without making verify impractical.
- [resolved] Speed targets? → assumption: at most 25 cached contexts (about half of 49) and at most
  720 s wall time.
  - At the measured average start-up of about 6.5 s per context, 24 fewer contexts save about
    155 s, which gives 690 s.
  - 720 s leaves room for the ±25 s run-to-run variation SPEC-0091 recorded.
  - Programmatic instances are capped at the baseline, not cut: they are the subject of the
    multi-instance tests.
  - Requester decision, 2026-12-08: AC-5 is accepted below the 845 s baseline. Final-code runs took
    743–790 s while the compose stack, the cockpit and Playwright were running. 720 s stays the
    goal for a later idle-machine run.
- [resolved] May a test wait's deadline be lengthened instead of removed? → assumption: yes for
  positive waits, since they return as soon as the condition holds. A longer deadline costs time
  only when the test fails. Negative windows keep the SPEC-0091 R2 rule (at least twice the
  slowest interval watched) but are watched, not slept.
- [resolved] How is `OutboxNudgeIntegrationTest`'s "published before the poll" property kept
  under load? → assumption: the test keeps proving that the nudge, not the poll, publishes. The
  design may lengthen the test's relay poll interval so that a load-tolerant deadline is still
  well below it. That is a test property, not a production change.
- [deferred] What if a named test exposes a real race in production code (for example in relay
  leadership takeover or pooled event-id allocation)? → safe to defer. Every failure so far
  passed on rerun, and the reasons are explained by test timing. If implementation finds a
  production race, the ticket blocks on it, the race is filed as its own fix ticket, and this
  ticket does not change `src/main`.
