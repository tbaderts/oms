# Verification — SPEC-0023: Fan out client cancel and replace to children

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the `spec verify` of 2026-11-30T11:13Z (evidence/oms-core-1.log;
`oms-core/build/test-results/test`, no `<failure>` or `<skipped>` in these classes). The simulator
tests are in evidence/oms-exchange-simulator-1.log (up to date from the T-16 run, 5/5 in
`ExchangeEngineReplaceTest`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Client cancel fans out to open market orders | `ClientCancelFanOutIntegrationTest#cancelRequestFansOutToOpenMarketOrders`: C LIVE/PCXL with `CXL_REQUEST`; M1 and M2 PCXL with `CXL_REQUEST` caused by C's event; M3 untouched; both published with PCXL and leg MKT. Guards: `#placementWhilePendingIsRefused`, `#fanOutRefusedWhileChildRequestPending`. Simulator answers PCXL: `ExchangeEngineTest` cancel tests | PASS |
| AC-2 | Last cancel answer cancels the client | `#lastCancelAnswerCancelsTheClient`: after M1 `CHILD_CXL` and still PCXL; after M2 C CXL, `leavesQty` 0, `cumQty` 100, `placeQty` 100, `CHILD_CXL` then `CXL` both caused by M2's event, `CXL` without `command_id`. `#closeOfLastPendingChildResolves` (D11) | PASS |
| AC-3 | Partial cancel: client LIVE, cancelState REJ; re-request | `#partialCancelLeavesClientLiveWithCancelRejected`, `#reRequestFansOutToStillOpenOnly` | PASS |
| AC-4 | A fill finishing a market order counts as answered | `#fillDuringPendingCancelCountsAsAnswered`: M1 FILLED; C CXL, `cumQty` 400, `leavesQty` 0, cancelState CXL, no open market order pending | PASS |
| AC-5 | One request at a time | `#secondRequestWhilePendingIsRefused` (PCXL), `ClientReplaceIntegrationTest#requestWhilePriceReplacePendingIsRefused` (PMOD), `#marketOrderRequestWhileClientPendingIsRefused`: refused, `txNr` unchanged on C and its market orders | PASS |
| AC-6 | Client quantity applies at once; refusals | `ClientReplaceIntegrationTest#quantityWithinPlacedAppliesAtOnce` (800, 1500; `REPLACE`, no `REPLACE_REQUEST` anywhere, no market order changed), `#quantityBelowPlacedOrFilledIsRefused` (600, 50), `#decreaseCountsPendingIncreases` (D10) | PASS |
| AC-7 | Client price fans out | `#priceFansOutToOpenMarketOrders`: C PMOD with `pendingPrice` 171; M1, M2 PMOD with 171 and causes; consumed from Kafka with PMOD and pending price; `#priceFanOutSkipsUnpricedMarketOrders` (D13) | PASS |
| AC-8 | All replaced: client takes the price | `#allReplacedAppliesClientPrice` | PASS |
| AC-9 | One refusal keeps the client's price | `#oneRefusalKeepsClientPrice`; `#filledChildsLateRefusalDoesNotDecide` (D12) | PASS |
| AC-10 | Standalone market order replace; simulator | `MarketOrderReplaceIntegrationTest#replaceRequestAndConfirm`, `#belowFilledIsRefused`, `#venueRefusalKeepsTheOrdersValues`, `#confirmBelowFilledIsRefused`, `#priceOnUnpricedTypeIsRefused`; `ExchangeEngineReplaceTest#confirmsAPendingQuantityAtLeastFilled`, `#refusesAQuantityBelowFilled`, `#refusesAPendingQuantityBelowFilledWhileOpen`, `#priceOnlyReplaceIsConfirmed`, `#laterFillsStayWithinTheReplacedQuantity`; Kafka mapping `CommandListenerTest#replaceRequestAndReplace_areDelegatedWithTheirFieldsAndHeader` | PASS |
| AC-11 | Placed market order replace within the client's unplaced | `#placedMarketOrderReplaceRipplesPlaceQty` (C `placeQty` 800, `CHILD_REPLACE` caused by M1's `REPLACE`), `#increaseBeyondClientUnplacedIsRefused`, `#pendingIncreaseIsReservedAgainstPlacement` | PASS |
| AC-12 | Concurrent answers resolve once | `TreeRequestConcurrencyIntegrationTest#concurrentAnswersResolveOnce`: 5 rounds of both cancels and a fill at once; one `CXL`, quantities add up, versions contiguous, no FAILED in `command_log` | PASS |
| AC-13 | Pending values visible; causes; replay | `ClientReplaceIntegrationTest#pendingValuesAreVisibleAndCleared` (`GET /api/query/orders/{id}`), `ClientCancelFanOutIntegrationTest#causesAndReplay` and `ClientReplaceIntegrationTest#quantityAndPriceTogetherAndReplay` (causes both ways; `assertReplayEquals` compares `txNr`, state, cancelState, quantities, price, pending values; contiguous) | PASS |

Unit support: `ParentEffectsTest` (21), `PendingRequestResolverTest` (8), `CancelStateMachineConfigTest`,
`OrderLifecycleCommandProcessorTest`, `ValidateLifecycleActionTaskTest`.

## Goal Assessment

The goal asks for:
- a client cancel that puts the client and every child with open quantity into PCXL in one
  transaction, with one venue request per child;
- answers that ripple up, with the client resolving on the last answer;
- partial outcomes kept as a state;
- a replace with PMOD and pending values of the same shape;
- a quantity decrease that completes without a venue round trip.

All of it is built and proven. AC-1 to AC-4 cover the cancel flow, with REJ as the partial state.
AC-6 to AC-11 cover replace, and AC-6 is the quantity decrease that needs no venue.

Two rounds of independent review made the resolution robust beyond the ACs' happy paths:
- placements and a child's own requests are refused while the client is pending (D8, §6);
- a fan-out is refused while a child's own request is pending (D9);
- any child event may resolve, so a CLOSE no longer strands the client (D11);
- the outcome no longer depends on the order answers arrive in (D12).

The maintainer reviewed these decisions on 2026-11-30.

Left out on purpose, as the proposal says:
- replace of fields other than quantity and price, and no `clOrdId` chain;
- trees deeper than two levels;
- a timeout for lost venue answers.

One known gap sits outside the goal: closing an open market order still returns no quantity to its
client (SPEC-0022 behaviour). With D11 the client does resolve on that close, so it no longer gets
stuck. See Follow-ups.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `OrderReplaceRequestCmd`, `OrderReplaceCmd`, OpenAPI and Avro, all in oms-contracts |
| P-02 | Specification before code, generated models only | PASS | Contracts written first (T-1); code uses the generated `cmd`, `msg` and `query` models |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | Additive: cmd 3.6.0, query 2.10.0, new `OrderMessage` fields with null defaults; compatibility baselines added; `./gradlew check` in oms-contracts passes |
| P-05 | Every state change is recorded in the event log | PASS | Every fan-out child change appends `CXL_REQUEST`/`REPLACE_REQUEST`; every client change appends `CHILD_*` or a resolution event (`appendFollowUpEvent`); replay equals the rows (AC-13) |
| P-06 | Kafka only through the transactional outbox | PASS | All publication through `OrderEventAppender`'s outbox rows; the simulator sends commands through `CommandGateway` as before |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `024-pending-replace.yaml`; earlier changesets untouched |
| P-08 | Concurrency and idempotency are explicit | PASS | The root lock serialises the tree (AC-12); child events keep the command id under their own key; resolution events carry none (D3); simulator answer ids are derived from the OMS event (`-REPL-`) |
| P-09 | Commands and queries stay separate | PASS | Commands through the lifecycle processor; pending values read through the query API's `OrderDto` |
| P-10 | State transitions go through the state machine and task pipeline | PASS | PMOD transitions in `CancelStateMachineConfig`; fan-out and resolver check each cancel-state change against it; LIVE → FILLED by a replace is checked at request and confirm (D14); all in pipeline tasks |
| P-11 | Layering and conventions | PASS | Tree logic in `service.tree`, lifecycle rules in `service.lifecycle`, queries in `OrderRepository`; Lombok builders, MapStruct mappers |
| P-12 | Jackson 3 only | PASS | No `com.fasterxml` imports added |
| P-13 | Errors and validation follow the framework specs | PASS | Refusals are pipeline results with reasons (400 / acknowledged on Kafka); an impossible cancel-state change throws as an internal error |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC traced above to passing tests; tests were written before each task's code |
| P-15 | Observability | PASS | New tasks run as pipeline spans (`task FanOutToChildrenTask`); resolution logged with cause; `simulator_replaces_total`; event-tag bound in `PipelineTracingIntegrationTest` follows the `Event` enum |
| P-16 | Security | PASS | No new endpoints or secrets. The `docker-compose.yml` warning (`REPLICA_DB_PASSWORD` default) is SPEC-0021's local-dev default, not this ticket's |
| P-17 | Simplicity and dependencies | PASS | No new dependencies. The `docker-compose.yml` change flagged by R10 belongs to SPEC-0021 (recorded in its design) |
| P-18 | Modules build standalone | PASS | Each affected module's `check` passes on its own (evidence logs) |
| P-19 | Documentation follows behaviour | PASS | Capability, use case, FR, order-state, order-event, order, interface, simulator and target-architecture pages updated (T-10, T-15, T-16); okf-check 0 errors, okf tests pass |

## Independent Review

The spec-reviewer agent reviewed the ticket twice.

**Round 1: verdict NOT MET, four major and five minor findings.** The design was reopened, and D8–D14
were reviewed and unblocked by the maintainer.
- **F1, placement while the client is pending:** fixed by D8 in `ValidatePlacementTask`.
- **F2, fan-out skipped children with their own request, which then decided the outcome:** fixed by D9.
- **F3, client decrease ignored pending increases:** fixed by D10.
- **F4, CLOSE of the last pending child stranded the client:** fixed by D11 (`resolveWithoutEffect`).
- **F5, the outcome depended on answer order:** fixed by D12 (only open children's refusals count).
- **F6, docs:** fixed.
- **F7, price on unpriced types:** fixed by D13.
- **F8, F9, test gaps:** closed. Added the simulator's open-but-below-filled case, AC-4's "nothing pending", AC-5 for PMOD, `CommandListenerTest`, and full replay comparison.
- **P-10:** fixed by D14.

**Round 2: all round-1 findings confirmed fixed; one new major and four minor findings.**
- **N1 (major), a desk cancel of a PMOD market order during the client's price replace could resolve
  the client early:** fixed. Design §6 already required refusing a child's own requests while the
  client is pending; the code now does
  (`ClientReplaceIntegrationTest#marketOrderRequestWhileClientPendingIsRefused`).
- **N2 (minor), CLOSE of an open child returns no quantity:** not fixed in this ticket. It is
  SPEC-0022 behaviour, recorded in the design's Risks, and listed under Follow-ups.
- **N3 (minor), price fan-out to MARKET-type children:** fixed. They are left out (D13,
  `#priceFanOutSkipsUnpricedMarketOrders`).
- **N4 (minor), venue confirm unguarded:** fixed. A pending quantity below fills since the request is
  refused, and LIVE → FILLED is checked (`#confirmBelowFilledIsRefused`).
- **N5 (minor), timing-dependent simulator test:** fixed. It now waits for the third command.

No blocking or major finding is open.

## Automated Evidence

`evidence/last-run.json`: ran 2026-11-30T11:13:21Z, result **pass**, fingerprint 7ac16e1e47183c29.
- **Modules:** oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator, oms-price-service and oms-knowledge-base.
- **Policy check:** PASS (no errors). Two warnings concern `docker-compose.yml` from SPEC-0021.
- **Command results:** every command passed.

| Module | Command | Exit code | Time |
|---|---|---|---|
| oms-contracts | `./gradlew check` | 0 | 1 s |
| oms-core | `./gradlew check` | 0 | 723 s |
| oms-streaming-service | `./gradlew check` | 0 | 4 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 3 s |
| oms-price-service | `./gradlew check` | 0 | 3 s |
| oms-knowledge-base | okf-check | 0 errors | — |

## Follow-ups

- **CLOSE of an open market order** should return its open quantity to the client's `placeQty`, with
  `CHILD_CLOSE` or a reused `CHILD_CXL` (SPEC-0022 gap, review N2).
- **A venue cancel of an unacknowledged market order (UNACK → CXL)** is not a transition. Venues that
  cancel without acknowledging first would leave a request pending.
- **Replace of other fields, and the `clOrdId`/`origClOrdId` chain.**
- **A timeout or desk action for a request whose venue answer is lost.**

## Verdict

Verdict: GOAL MET
