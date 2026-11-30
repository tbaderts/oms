# Verification — SPEC-0022: Model market order legs with upward rippling

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Every test below ran and passed in the final `spec verify` (`evidence/last-run.json`, fingerprint
`07e00d4d721821e2`; oms-core reports timestamped 05:23–05:41 UTC on 2026-11-30, in
`oms-core/build/test-results/test/`). Each was read against its AC's *given* and *then*.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `CLI` create: LIVE, own root, `placeQty` 0, `leavesQty` = `orderQty`, `NEW_ORDER` with root, message `leg` CLI, simulator silent | `ClientOrderIntegrationTest#createsLiveClientOrderThatStaysInTheOms` (entity, event, consumed `oms_orders` record and key); `ExchangeEngineLegTest#ignoresClientAndLeglessOrders` (no sink call, including a PCXL update); `OrderStateMachinesTest#clientAndMarketConfigurations` | PASS |
| AC-2 | Default create: standalone MKT, own root, UNACK; existing flows unchanged; migration backfills leg and root | `ClientOrderIntegrationTest#defaultCreateIsStandaloneMarketOrder`; `OrderTreeMigrationIntegrationTest#backfillsLegAndRoot`; the full oms-core suite (891 tests, 0 failures) and `ReplayHarnessIntegrationTest` (recorded flows replay with zero differences) | PASS |
| AC-3 | Place 400 of 1000: child fields, UNACK, client `placeQty` 400, `PLACE` caused by the child's `NEW_ORDER`, both keyed by the client, result names the child | `OrderPlaceIntegrationTest#placesMarketOrderAndRaisesPlaceQty` (all listed fields, 201 with child id, `eventVersion` = PLACE's, both records keyed by C), `#appliesOverridesFromTheCommand`, `#childClOrdIdSkipsTakenIds`; `BuildMarketOrderTaskTest` (3) | PASS |
| AC-4 | Over-placement and non-positive quantity refused: 400 Problem+JSON naming the unplaced 200; Kafka REFUSED; nothing created; version unchanged | `OrderPlaceIntegrationTest#refusesOverPlacement` (problem+json, type `urn:oms:error:placement-refused`, detail "unplaced quantity 200"; Kafka REFUSED; `placeQty`, version and order count unchanged), `#refusesNonPositiveQuantity` (0 and −5 over REST, 0 over Kafka; nothing created; version unchanged) | PASS |
| AC-5 | Unknown 404, MKT or finished target 400, duplicate placement creates one child | `OrderPlaceIntegrationTest#refusesUnknownMarketAndFinishedTargets` (404 problem `urn:oms:error:not-found`; MKT and FILLED, CXL, EXP, CLOSED targets refused, nothing created), `#duplicatePlacementCreatesOneChild` (409 twice, also after the first placement used the whole quantity; one child; `placeQty` once) | PASS |
| AC-6 | Fills ripple: `cumQty` 100 then 1000, `leavesQty`, `avgPx` 170 then 171.2, FILLED with last event `FILL`; no client execution; `OrderExecution` only for the market orders, with root C and leg MKT | `OrderTreeRippleIntegrationTest#fillsRippleToClientWithWeightedAvgPx` (the AC's numbers; cause = M1's fill event; no client execution or projection row; the `oms_order_executions` topic carries exactly the 3 market order records, keyed and rooted by C, leg MKT; a projection rebuild skips the client); `ParentEffectsTest` (16); `ClientOrderIntegrationTest#marketOrderCarriesItsAvgPx` | PASS |
| AC-7 | Venue reject returns placed quantity; client LIVE; `CHILD_REJ` caused by the REJ | `OrderTreeRippleIntegrationTest#venueRejectReturnsPlacedQuantity` | PASS |
| AC-8 | Cancel (unsolicited or after its own request) returns open 300, `CHILD_CXL`; expiry at end of day `CHILD_EXP` | `OrderTreeRippleIntegrationTest#cancelReturnsOpenQuantity`, `#cancelAfterRequestReturnsOpenQuantity`, `#expiryReturnsOpenQuantity`, `#endOfDayExpiresTheTreeAndKeepsTheClientFinished` (through `EndOfDayService.run`: `CHILD_EXP`, open quantity returned, client CLOSED with `leavesQty` 0 in every finished snapshot) | PASS |
| AC-9 | Venue commands on CLI refused; cancel request cancels at once without open child, refused with one | `ClientOrderIntegrationTest#refusesVenueCommandsOnClientOrder` (accept, reject, cancel, cancel reject refused; fill 400; version unchanged), `#cancelRequestCancelsClientWithoutOpenChildren` (CXL, cancelState CXL, `leavesQty` 0, no PCXL), `#cancelRequestRefusedWithOpenChild` (child untouched) | PASS |
| AC-10 | Concurrent placements: exactly one wins; concurrent child fills: sum, contiguous versions, no failures | `OrderTreeConcurrencyIntegrationTest#concurrentPlacementsCannotOverPlace` (5 rounds of 2 latch-started threads), `#concurrentChildFillsSumOnClient` (5 rounds; `cumQty` 1000, `avgPx` 171; versions 1..n; no FAILED in the command log); `TreeLockTest` (4: root before member) | PASS |
| AC-11 | Every event names the tree; client events name their cause; replay reproduces the order; one query by root returns the tree in commit order | `OrderTreeRippleIntegrationTest#treeHistoryIsOneQueryWithCauses` (API `rootOrderId` on every event of C, M1, M2; causes resolve to events of the tree; `OrderReplayService.replay` equals the `orders` row on `txNr`, state, `placeQty`, `cumQty`, `leavesQty`, `avgPx`, no gaps; tree query covers every event, versions rise in id order, each cause recorded before its effect); `OrderEventQueryIntegrationTest#everyEventNamesItsTree`; `OrderEventAppenderTest#recordsTheTreeAndTheCausingChildEvent`; `OrderTreeMigrationIntegrationTest#eventLogGainsTreeColumnsNullOnOldRows` | PASS |
| AC-12 | Simulator: CLI and leg-less ignored; MKT worked as before | `ExchangeEngineLegTest#ignoresClientAndLeglessOrders`, `#worksMarketOrdersAsBefore`; the whole simulator suite with leg MKT on every test message (141 tests in the run it reused, 0 failures) | PASS |

## Goal Assessment

Against the Goal in ticket.md:
- **Populate leg, parentOrderId and rootOrderId.** Done on create and placement, and backfilled on
  existing orders.
- **`OrderPlaceCmd` for at most the unplaced quantity of a CLI client order.** Done (REST and Kafka),
  with the check under the root lock.
- **Root locked first in every command that touches a tree member.** `TreeLock` is the only path that
  locks an order (lifecycle, fills, placement).
- **Ripple placement, fills, venue rejects and cancels inside the market order's transaction.** Done,
  plus expiry, maintaining `placeQty`, `cumQty` and `leavesQty` as the paper defines.
  - The client's `avgPx` too, which needed a stored `avgPx` on orders (D11).
  - A finished client order keeps `leavesQty` 0 (D13).
- **`root_order_id`, `caused_by_order_id`, `caused_by_version` and `correlation_id` on
  `order_events`.** The first three are added; `correlation_id` existed since SPEC-0049.
- **`leg` on `OrderMessage.avsc`.** Done, with `placeQty` and `avgPx`.
- **The simulator acts only on leg MKT.** Done.

**Left out on purpose** (proposal, out of scope; recorded as follow-ups):
- busts and corrections of a market order's fill, which have no processor yet (D9, SPEC-0030);
- cancel and replace fan-out (SPEC-0023);
- manual allocation;
- an auto-router;
- oms-ui screens.

A requester would recognise the trees phase 1 of the review's §6 as delivered.

**Other consumers of `OrderMessage`, checked by reading.**
- **oms-streaming-service** maps `parentOrderId` and `rootOrderId` through (`mapper/OrderMessageMapper`,
  `FilterService`, `KafkaEventStreamProvider`) and makes no assumption about state or leg. A client
  order streams like any order. Its build passed in this verify.
- **The exchange simulator** is the only consumer that acts on an order's state, and it now filters
  on `leg` (AC-12).

## Policy Review

Against the working-tree diff (`git diff HEAD` plus untracked files). SPEC-0021's uncommitted changes
are in the same tree and were reviewed in that ticket.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | `OrderPlaceCmd.avsc`, `Order.avsc`, `OrderMessage.avsc`, `oms-cmd-api.yml`, `oms-query-api.yml` and `schema.yml` edited in oms-contracts only (auto R01) |
| P-02 | Specification before code, generated models only | PASS | Contracts came first (T-1, T-14). `OrderPlaceCmd`, `Leg`, DTO fields and Avro classes are generated. The contract tests pin the new shape (command count, versions, event types, DTO properties, registrar subjects, an expanded compatibility baseline for `OrderPlaceCmd`) |
| P-03 | Never edit generated code | PASS | Only specs changed; regeneration |
| P-04 | Contracts evolve compatibly | PASS | All additive:<br>- a new command and record type;<br>- optional `leg` on `Order`;<br>- `leg`, `placeQty` and `avgPx` last on `OrderMessage` with default null (Avro baselines pass);<br>- `OrderDto.avgPx` and three `OrderEventDto` fields;<br>- four new `OrderEventType` values (oms-ui shows types as text);<br>- a 404 that only `OrderPlaceCmd` answers.<br>Versions: cmd 3.5.0, query 2.9.0. The simulator ignoring leg-less messages is a documented behaviour change; oms-core always sets the leg |
| P-05 | Every state change is recorded in the event log | PASS | Every change to a client order (placement, ripple, client cancel) appends its own event through `OrderEventAppender` in the same transaction, with snapshot and cause. Replay equals the stored order (AC-11). A finished client order no longer records open quantity (D13) |
| P-06 | Kafka only through the transactional outbox | PASS | Both orders publish through the appender's outbox rows; no `KafkaTemplate` added (auto R04) |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `023-order-trees.yaml`, included last, unreleased when extended for `avg_px` (T-14). Schema changesets have no context (they run on the replica too); the backfill is primary-only. `LiquibaseMigrationIntegrationTest` and `OrderTreeMigrationIntegrationTest` pass |
| P-08 | Concurrency and idempotency are explicit | PASS | Root-first lock serialises a tree (AC-10 under real concurrency). `txNr` remains the net. Duplicate placements are found by `DeduplicateCommandTask` before validation, with the client's `(order_id, command_id)` key as backstop. `clOrdId` suffixes skip taken ids, and the session key backs them |
| P-09 | Commands and queries stay separate | PASS | New command through the command API and its own processor; the query API only gains read fields |
| P-10 | State transitions go through the state machine and task pipeline | PASS | `OrderStateMachineConfig.client()` chosen by leg in `OrderStateMachines`; placement, ripple and client cancel are pipeline tasks that consult it |
| P-11 | Layering and conventions | PASS | Processor → tasks → repositories; `service.tree` and `service.place` packages; MapStruct mappers extended; constructor injection |
| P-12 | Jackson 3 only | PASS | No new `com.fasterxml.jackson.databind` use (auto R03) |
| P-13 | Errors and validation follow the framework specs | PASS | Placement refusals are RFC 7807 problem details (400 `urn:oms:error:placement-refused`, 404 `urn:oms:error:not-found`, design D14); duplicates are 409 problem details; the other commands keep their documented `CommandResult` refusals. Refusals are logged with the order id |
| P-14 | Test first, every AC proven by an automated test | PASS | Every AC maps to tests that ran in this verify (above); tests were written before code in each task, and again for the review fixes (T-15) |
| P-15 | Observability | PASS | `@Observed` on the new processor; pipeline and task spans include the new tasks (`PipelineTracingIntegrationTest`); new events counted in `oms_order_events{event}`; ripple and refusal logs carry order ids |
| P-16 | Security | PASS | Input validated at the boundary (quantity sign and scale, target leg and state); no secrets. Auto R09 warns only on SPEC-0021's compose file |
| P-17 | Simplicity and dependencies | PASS | No new library or infrastructure; no saga runtime. Auto R10 warns only on SPEC-0021's compose file |
| P-18 | Modules build standalone | PASS | `spec verify` ran `./gradlew check` in oms-contracts, oms-core, oms-streaming-service, oms-exchange-simulator and oms-price-service: all exit 0 |
| P-19 | Documentation follows behaviour | PASS | Updated:<br>- order-quantity-calculations, order-grouping (concept and capability) and order-capture (new "Client orders and market orders" section);<br>- state-machine, order-state, order, order-event;<br>- command-api, message-api, query-api;<br>- exchange-simulator and target-architecture §10.<br>okf-check: 0 errors; its test suite passes |

## Independent Review

The spec-reviewer agent reviewed the implementation before the final verify. Its verdict was "NOT
MET", for nine findings, all addressed (T-15, design D13–D17):

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | major | The ripple set a finished (EXP or CLOSED) client order's `leavesQty` back above 0. End of day expires the client before its children | **Fixed** (D13). `leavesQty` stays 0 on CXL, EXP, CLOSED. Proven through `EndOfDayService.run` (`#endOfDayExpiresTheTreeAndKeepsTheClientFinished`) |
| 2 | major | AC-4 asks for 400 Problem+JSON; the refusal was a `CommandResult` | **Fixed** (D14). Placement refusals are problem details; tests assert content type, type and detail |
| 3 | minor | No `DeduplicateCommandTask`: a redelivery after the quantity was used up was refused, not 409 | **Fixed** (D15). Asserted in `#duplicatePlacementCreatesOneChild` |
| 4 | minor | Child `clOrdId` could collide with another order of the session and block every later placement | **Fixed** (D16). `#childClOrdIdSkipsTakenIds`, `BuildMarketOrderTaskTest#skipsClOrdIdsTheSessionAlreadyHolds` |
| 5 | minor | A MARKET override kept the client's limit price | **Fixed** (D17). Asserted in both the unit and the integration test |
| 6 | minor | Circular replay assertion | **Fixed.** Replay compared with the `orders` row, contiguity, and commit order of the tree query |
| 7 | minor | AC-6 `OrderExecution` checked through the projection table only | **Fixed.** The topic is consumed and asserted |
| 8 | minor | "After its own cancel request" untested | **Fixed.** `#cancelAfterRequestReturnsOpenQuantity` |
| 9 | process | No evidence yet; verification.md unfilled | **Resolved** by this verify and this document |

**The final full run found three more problems, also fixed:**
- **A real defect (D18).** The projection rebuild failed on a client order's fill events, which name
  no execution. They are now skipped, and the rebuild is asserted.
- **A replay gap (D19).** Leg and root defaults moved to `SetOrderStateTask`, because the id
  assignment is skipped for replayed creates (`ReplayHarnessIntegrationTest`).
- **An expected test update.** The tracing test now expects the ripple task's span.

No finding is open.

## Automated Evidence

`evidence/last-run.json`: result `pass`, fingerprint `07e00d4d721821e2`. It ran after the last code
change (D18, D19).
- **Modules:** oms-contracts, oms-core and the consumers oms-streaming-service,
  oms-exchange-simulator and oms-price-service; oms-knowledge-base by okf-check.
- **Policy check:** PASS, 0 errors; 2 warnings, both on SPEC-0021's `docker-compose.yml` (R09,
  R10).
- **`./gradlew check`, all exit 0:**

  | Module | Time | Log |
  |---|---|---|
  | oms-contracts | 2 s | `evidence/oms-contracts-1.log` |
  | oms-core | 759 s | `evidence/oms-core-1.log` |
  | oms-streaming-service | 4 s | `evidence/oms-streaming-service-1.log` |
  | oms-exchange-simulator | 3 s | `evidence/oms-exchange-simulator-1.log` |
  | oms-price-service | 3 s | `evidence/oms-price-service-1.log` |

  The last three were up to date: their inputs were unchanged since the previous verify run, where
  their suites ran and passed (simulator 117 s, 141 tests).
- **oms-core test results:** 153 classes, 891 tests, 0 failures, 0 errors, 1 skipped
  (`LoadSuiteRunnerTest`, opt-in with `OMS_LOAD_SUITE=true`).
- **Earlier runs:**
  - one stopped as stale after the review;
  - one failed on the three issues fixed as D18, D19 and the tracing expectation.

## Follow-ups

- **oms-ui support for order trees:** placing, viewing a tree, `placeQty`/`avgPx` columns (deferred
  in the proposal).
- **Busts and corrections of a market order's fill** ripple with SPEC-0030 (D9); `ParentEffects` is
  ready for it.
- **Cancel and replace fan-out:** SPEC-0023.
- **A 404 problem detail for an unknown order on the lifecycle commands,** aligned with
  `OrderPlaceCmd` (D7, D14).
- **Trees deeper than two levels**, and grouping (many client orders under one market order), are
  not built.

## Verdict

Verdict: GOAL MET
