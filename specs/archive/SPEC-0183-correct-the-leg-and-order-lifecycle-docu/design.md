# Design — SPEC-0183: Correct the leg and order lifecycle documentation

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

**Transitions.** `OrderStateMachineConfig.product()` (`oms-core/src/main/java/org/omslab/common/state/`)
holds the 14 transitions of a market order: NEW→UNACK; UNACK→LIVE, REJ, EXP; LIVE→FILLED, CXL, REJ,
EXP, CLOSED; FILLED→LIVE, CLOSED; CXL, REJ, EXP→CLOSED. `OrderStateMachineConfigTest` pins them.
`client()` is the client order's machine, chosen by `OrderStateMachines.forOrder`. Around the machine:

- a refused create stores nothing (`OrderCreateCommandProcessor` rolls back);
- `ValidateLifecycleActionTask` allows a cancel request only on a LIVE order, an accept only on an UNACK
  one, and refuses a repeated accept;
- `ValidateExecutionTask` refuses a fill unless the order is LIVE. Over Kafka the refused fill is
  dead-lettered and holds the later commands of the order (SPEC-0135, SPEC-0149);
- the exchange simulator accepts an IOC order first, then fills it or cancels it (`ExchangeEngine`), so
  an IOC order goes through LIVE.

`domain/model/order-state.md` already describes all of this correctly, and lists how
`domain/concepts/order-lifecycle.md` differs. Three pages keep such lists.

**Leg.** `SetOrderStateTask` sets `leg` (default `MKT`) and then calls `OrderSlaRecorder.stampReceived`,
`stampAcknowledged` and, for a market order, `stampReleased`. It runs in the create and in the
placement pipeline. `OrderSlaRecorder.legOf` falls back to `UNSET` only for an order without a leg.

**Closest existing example** for a test that holds a knowledge base page to the code:
`AlertRulesProvisioningTest`, which reads `../oms-knowledge-base/infrastructure/observability.md`.

## Approach

**1. Order Lifecycle page.** Edited in place. Section numbers that other files quote (§4.9.1, §8.1,
§9.2) keep their meaning, so no section is removed or renumbered; the three sections about transitions
that do not exist are given the subject that is true.

| Section | Change |
|---|---|
| Opening note, 1 | Says the page matches the state machine and is checked by a test; covers market orders, links to `order-state.md` for client orders |
| 2.2 | *Finished states* FILLED, CXL, REJ, EXP; *terminal state* CLOSED only |
| 3 | Diagram with exactly the 14 transitions plus the LIVE self-loop for a partial fill; `CLOSED --> [*]` only. A short list headed **Not transitions** names the ones readers expect and says what happens instead |
| 4.2 | Becomes *Refused creates*: 400, nothing stored |
| 4.3 | Becomes *Cancel before the acknowledgement*: refused, a cancel request needs a LIVE order |
| 4.6 | Becomes *UNACK → EXP* |
| 4.8 | Adds that a replace down to the executed quantity also fills the order |
| 4.10, 5.4, 5.5 | Expiry by the OMS's own poll without a cancel to the venue; IOC goes through LIVE, its remainder is cancelled |
| 4.12 to 4.14 (new) | LIVE → REJ, FILLED → LIVE (bust), finished → CLOSED (end of day) |
| 6 | Matrix with exactly the 14 transitions plus the partial fill row |
| 9.3, 9.4 | A duplicate accept and a fill before the accept are refused; what happens to them over Kafka |
| 11.1, 11.2 | The example sets states by hand, which P-10 forbids: replaced by one that asks the state machine. The scenarios follow the real paths |

**2. Pages that list the differences.** `order-state.md` loses *Differences from the Order Lifecycle
specification* (the pages agree now) and keeps its link. `order-capture.md` and `execution-processing.md`
lose the matching *Known gaps* bullets.

**3. Leg.** `order-sla-monitoring.md` drops the known gap and says what the tag holds. The class comment
of `OrderSlaRecorder`, the comment in `OrderSlaRecorderTest` and the last paragraph of
`OrderStateMachineConfig`'s class comment are corrected.

**4. Register.** The TD-6 and TD-10 rows are deleted and described under *Resolved since the reviews*;
the sentence there about the alerting half of TD-10 is adjusted. `log.md` gets an entry.

**5. Test.** `OrderLifecyclePageTest` in `oms-core/src/test/java/org/omslab/common/state/`, a plain unit
test. It reads the page and compares, against `product()`:
- the arrows of the `stateDiagram-v2` block of section 3;
- the From and To columns of the table of section 6;
- every arrow between two state names anywhere else on the page (`A → B`, chains included), except in
  the **Not transitions** list.

Self-loops and `[*]` are ignored. The comparison is a package-private method that returns the refused
and the missing transitions as text (`refused: NEW → REJ`, `missing: UNACK → EXP`), so that the test
can run it on made-up input too.

## Contract Changes

None — documentation, comments and tests only.

## Data & Persistence

None — no entity or table is touched.

## Events & Messaging

None — no event, topic or message changes.

## Domain, State & Orchestration

None — the state machine is the reference and stays as it is; the page is brought in line with it.

## Alternatives & Decisions

- **D-1: check the page with a test in oms-core.** Alternatives: no check, which is how the page drifted;
  or a rule in `tools/okf-check`, which would have to parse Java. The test reads the real
  configuration. It adds no dependency.
- **D-2: keep the section numbers.** Deleting 4.2, 4.3 and 4.6 would renumber 4.9.1, which the exchange
  simulator's page quotes. Each of the three has a true subject that belongs in the same place.
- **D-3: keep a short list of what is not a transition.** Someone who knows FIX expects
  NEW → REJ and an immediate fill. Saying that they do not exist, and what happens instead, helps more than
  leaving them out. The list has one fixed heading, so the test can exempt it alone.
- **D-4: leave the `UNSET` fallback.** Removing it changes behaviour, which the goal excludes.
- **D-5: declare the page as an input of the `test` task** (`oms-core/build.gradle`). Changed during
  verification: without it Gradle reports the test as up to date after an edit of the page alone. The
  other files that unit tests read are declared in the same block.
- **D-6: `capabilities/order-acceptance.md` is corrected too.** Changed during verification: it quoted the
  old section 9.3, like the three pages the proposal names.
- **D-7: `HeldKeyIntegrationTest` mints its token for each request.** Changed during verification, and not
  about this ticket's goal: the first full run failed three of its tests with 401. Its token was a
  constant, valid for 5 minutes and minted when `CommandLogKafkaIntegrationTest` first calls the class;
  on a slow run it expired before the class ran. Fixed here because it blocks the evidence; a rerun would
  only have hidden it.

## Risks & Mitigations

- **A page edit breaks the oms-core build.** Intended, and only for transitions. The failure message names
  the page, the section and the transition.
- **oms-core's tests need the knowledge base folder next to the module.** Already so for
  `AlertRulesProvisioningTest`. The image build must not run the test without that folder; task 1
  checks this.
- **The rewrite introduces new wrong statements.** The test covers the transitions; the acceptance
  review checks the prose of 5.4, 9.3, 9.4 and 11.2 against the classes named in Context.
- **Broken anchors** after changed headings: `docs-check` and `check-kb-refs` run in verify.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit | OrderLifecyclePageTest#theDiagramShowsTheStateMachine, #theMatrixListsTheStateMachine (new) | Both sets equal `product()`'s transitions |
| AC-2 | unit | OrderLifecyclePageTest#aRefusedOrMissingTransitionIsNamed (new) | A made-up diagram and matrix with NEW → REJ and without UNACK → EXP report both by name |
| AC-3 | unit + review | OrderLifecyclePageTest#noOtherArrowOnThePageIsRefused (new); acceptance review of 5.4, 9.3, 9.4, 11.2 | Every arrow outside **Not transitions** is allowed by the state machine; the prose agrees with the code |
| AC-4 | unit | SetOrderStateTaskTest#theAckTimerCarriesTheLeg (new) | Without a leg: `leg=MKT` on the order and the timer; with CLI: `leg=CLI` |
| AC-5 | review + checkers | `grep` for "not populated", "Nothing populates" and "nothing in the system populates" near `leg`; `okf-check` | No current page or comment says so; TD-6 and TD-10 are only in the resolved section |
| AC-6 | build + review | `./gradlew check` (oms-core), the `oms-knowledge-base` verify commands, `git diff oms-core/src/main` | All pass; the diff of main has comment lines only |

## Policy Compliance

<!-- For every policy in specs/policies/architecture-policies.md: Status is `comply`, `n/a` or
     `exception`. For comply, say *how* briefly. n/a and exception need a justification. Any
     exception forces human approval of this design. -->

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract is touched |
| P-02 | Specification before code, generated models only | n/a | No API or message changes |
| P-03 | Never edit generated code | comply | No generated file is edited; `openwiki/` is left alone |
| P-04 | Contracts evolve compatibly | n/a | No contract is touched |
| P-05 | Every state change is recorded in the event log | n/a | No state change is added or altered |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging code is touched |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | n/a | No command handling changes |
| P-09 | Commands and queries stay separate | n/a | No API code is touched |
| P-10 | State transitions go through the state machine and task pipeline | comply | The machine is unchanged and becomes the page's reference; the page's example no longer sets states by hand |
| P-11 | Layering and conventions | comply | The new test sits next to the state machine's own tests |
| P-12 | Jackson 3 only | n/a | No JSON handling |
| P-13 | Errors and validation follow the framework specs | n/a | No error or validation changes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | The page test is written first and fails on today's page; AC-5 and the prose part of AC-3 are text and are checked by search and review |
| P-15 | Observability | comply | Metric names and tags are unchanged; their description is corrected |
| P-16 | Security | n/a | No input, secret or entitlement is involved |
| P-17 | Simplicity and dependencies | comply | One small test, no dependency; one test input declared (D-5) |
| P-18 | Modules build standalone | comply | oms-core and oms-knowledge-base pass their own checks; the test reads a sibling folder as an existing one does |
| P-19 | Documentation follows behaviour | comply | This ticket is that correction |

## Knowledge Base Updates

- `domain/concepts/order-lifecycle.md`: transitions, workflows, matrix and scenarios as the state machine has them.
- `domain/model/order-state.md`: the list of differences goes.
- `capabilities/order-capture.md`, `capabilities/execution-processing.md`, `capabilities/order-acceptance.md`: what they quote from the old page goes.
- `capabilities/order-sla-monitoring.md`: what the `leg` tag holds; the known gap goes.
- `architecture/technical-debt/technical-debt-register.md`: TD-6 and TD-10 resolved.
- `log.md`: an entry for the ticket.
