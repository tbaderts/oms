# Verification — SPEC-0183: Correct the leg and order lifecycle documentation

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests ran and passed in `evidence/oms-core-1.log`; reports in `oms-core/build/test-results/test`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | The page's diagram and matrix equal the state machine | `OrderLifecyclePageTest#theDiagramShowsTheStateMachine`, `#theMatrixListsTheStateMachine`; both failed on the old page | PASS |
| AC-2 | A refused or missing transition is reported by name | `OrderLifecyclePageTest#aRefusedOrMissingTransitionIsNamed` | PASS |
| AC-3 | The refused transitions appear only as such; 5.4, 9.3, 9.4 and 11.2 describe the code | `OrderLifecyclePageTest#noOtherArrowOnThePageIsRefused`; the prose checked against the code by the acceptance review, two rounds (F-3 to F-12) | PASS |
| AC-4 | The order and `oms.order.time_to_ack` carry the leg | `SetOrderStateTaskTest#theAckTimerCarriesTheLeg`, cases none → MKT, MKT and CLI | PASS |
| AC-5 | Nothing current says `leg` is not populated; TD-6 and TD-10 are resolved | A search of `oms-knowledge-base` and `oms-core/src` finds no such statement; the register has no open row for either and describes both as resolved | PASS |
| AC-6 | Main code changes in comments only; the verify commands pass | `git diff -U0 oms-core/src/main` has 0 lines that are not comments; every command in `evidence/last-run.json` exits 0 | PASS |

## Goal Assessment

The goal is met. The Order Lifecycle page shows the transitions the state machine has, and a test keeps
it so. The SLA page, the register and the comments say what `leg` holds. No behaviour changed.

The reviews found more wrong statements about consequences than the goal listed (fills after a cancel, held
orders, late rejects, corrections of closed orders). They are corrected too. The test guards the transitions,
not the prose around them; that still depends on review.

One change is not about the goal: `HeldKeyIntegrationTest` mints its token for each request (design D-7),
because its expired token failed the first full run.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | N/A | No API or message change |
| P-03 | Never edit generated code | PASS | No generated file edited |
| P-04 | Contracts evolve compatibly | N/A | No contract touched |
| P-05 | Every state change is recorded in the event log | N/A | No state change added |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging code touched |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling changed |
| P-09 | Commands and queries stay separate | N/A | No API code touched |
| P-10 | State transitions go through the state machine and task pipeline | PASS | State machine unchanged; the page no longer shows an example that sets states by hand |
| P-11 | Layering and conventions | PASS | The new test sits next to the state machine's tests |
| P-12 | Jackson 3 only | N/A | No JSON handling |
| P-13 | Errors and validation follow the framework specs | N/A | No error handling changed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | The page test was written first and failed; AC-5 is text, checked by search |
| P-15 | Observability | PASS | Metric names and tags unchanged, their description corrected |
| P-16 | Security | N/A | No input, secret or entitlement; the test token comes from the test issuer |
| P-17 | Simplicity and dependencies | PASS | No dependency; one test input declared, recorded as D-5 (warning R10) |
| P-18 | Modules build standalone | PASS | oms-core and oms-knowledge-base pass their own checks |
| P-19 | Documentation follows behaviour | PASS | This ticket is the correction; the log has an entry |

## Reviews

<!-- They run on the finished diff, before the full `spec verify` run. Findings = the number of rows
     with that source in the second table; 0 states that the review found nothing. -->

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 3 |
| security-review | n/a: no security-relevant path is changed | 0 |
| acceptance-review | yes (two rounds, verdict MET in both) | 11 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | Gradle reports the page test as up to date after an edit of the page alone | fixed | The page is an input of the `test` task (design D-5). Checked: adding NEW → REJ to the diagram alone re-ran the test and failed it; the page was then restored |
| F-2 | code-review | `order-acceptance.md` still quoted the old section 9.3 | fixed | The known gap states the behaviour without the quote (design D-6) |
| F-3 | code-review | Section 4.3 said a cancel request is always refused while a market order is UNACK; a client order's cancel reaches it | fixed | 4.3 and 11.2 tell the two cases apart, as `FanOutToChildrenTask` and `OrderRepository.findOpenChildren` do |
| F-4 | acceptance-review | 9.3 left out that a dead-lettered duplicate acknowledgement holds the order's later commands | fixed | 9.3 names the hold and how it is released |
| F-5 | acceptance-review | 9.2 said a fill after an accepted cancel is ignored | fixed | It is refused and kept for an operator to book |
| F-6 | acceptance-review | CLOSED described as "nothing more happens", but busts and corrections still apply | fixed | Page, `order-state.md` and the class comment of `OrderStateMachineConfig` |
| F-7 | acceptance-review | 8.1 gave REJ no executions, and had no CLOSED row | fixed | A late reject keeps its fills; CLOSED row added |
| F-8 | acceptance-review | 5.4 said an IOC order always passes through LIVE | fixed | Limited to fills and cancels |
| F-9 | acceptance-review | 4.8 left out a correction as a way to FILLED | fixed | Added |
| F-10 | acceptance-review | 4.14 said end of day closes every finished order | fixed | Says that some wait, and links to the capability |
| F-11 | acceptance-review | `execution-reporting.md` described the page's link as NEW→LIVE→FILLED | fixed | Now LIVE → FILLED |
| F-12 | acceptance-review | 9.2 did not say that the refused fill holds the order's later commands (second round) | fixed | Added |
| F-13 | acceptance-review | `order-expiry-and-close.md` still said that nothing more happens to a CLOSED order (second round) | fixed | Reworded. The same phrase in the `OrderCloseCmd` contract and in two code comments is a follow-up |
| F-14 | acceptance-review | An overlong line in the class comment of `OrderStateMachineConfig` (second round) | fixed | Rewrapped |

## Automated Evidence

`evidence/last-run.json`, run of 2026-12-28 20:31 UTC: result pass.

- oms-core: `./gradlew check` exit 0 in 30 min. 1473 unit and 697 integration tests, 0 failed, 5 skipped.
- oms-knowledge-base: five commands, exit 0, reused from the run before because the module had not changed since.
- Policy check: no error; one warning, R10 on `oms-core/build.gradle` (design D-5).

The run before it failed: three tests of `HeldKeyIntegrationTest` got 401. The cause and the fix are in design D-7.

## Follow-ups

- "Nothing more happens" to a CLOSED order is still in the `OrderCloseCmd` descriptions in `oms-contracts` and in
  the comments of `LifecycleAction.CLOSE` and `Event.CLOSE`. A bust or correction can still change its quantities.
- `domain/concepts/order-replace.md` has a state diagram with NEW → FILLED (out of scope here).
- `VenueFactRefusalIntegrationTest`, `CommandRedriveIntegrationTest` and `OutboxRedriveIntegrationTest` hold a token in a
  constant too. No other class initialises them early, so they are at risk only if one of them runs for over 5 minutes.

## Verdict

Verdict: GOAL MET
