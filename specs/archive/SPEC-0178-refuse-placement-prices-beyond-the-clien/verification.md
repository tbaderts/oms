# Verification — SPEC-0178: Refuse placement prices beyond the client's limit

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Results are from the JUnit reports of oms-core's own check.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A buy placed above the limit is refused, nothing is written | `PlacementLimitIntegrationTest#aBuyAboveTheLimitIsRefused`; `ClientLimitTest#eachSideAndPriceType`; `ValidatePlacementTaskTest#refusesWhatTheClientsLimitDoesNotAllow` | PASS |
| AC-2 | A sell or short sell below the limit is refused, above it placed | `PlacementLimitIntegrationTest#aSellBelowTheLimitIsRefusedAndAboveItIsPlaced` | PASS |
| AC-3 | The limit, a better price and no price are placed | `PlacementLimitIntegrationTest#theLimitABetterPriceAndNoPriceArePlaced` | PASS |
| AC-4 | A replace beyond the limit is refused, one within goes to PMOD | `MarketOrderReplaceIntegrationTest#aPriceBeyondTheClientsLimitIsRefused`, `#theLimitHoldsForAClientOrderThatIsNotItsOwnRoot`; `ValidateLifecycleActionTaskTest#aReplaceThatKeepsThePriceIsNotCheckedAgainstTheLimit` | PASS |
| AC-5 | MARKET, STOP and MARKET_ON_CLOSE are refused for a client with a limit | `PlacementLimitIntegrationTest#aTypeWithoutALimitIsRefusedForALimitOrder` | PASS |
| AC-6 | Without a limit, or without a client order, any positive price goes | `PlacementLimitIntegrationTest#aClientOrderWithoutALimitTakesAnyPrice`; `MarketOrderReplaceIntegrationTest#anOrderWithoutAClientTakesAnyPrice` | PASS |
| AC-7 | On Kafka the refusal is final: logged, acknowledged, no dead letter | `CommandLogKafkaIntegrationTest#aPlacementBeyondTheLimitIsRefusedForGood` | PASS |
| AC-8 | A repeat is a duplicate; a new placement meets the new limit | `PlacementLimitIntegrationTest#aRepeatIsADuplicateAndANewOneMeetsTheNewLimit` | PASS |

## Goal Assessment

A market order can no longer be placed, or moved by a replace, at a price worse for the client than the client order's limit, nor placed without a
limit under a client order that has one. Before the change the tests of the refusals got 201 and 200.

**Accepted limit:** raising the quantity of a market order that is already beyond the limit is not refused, because its price does not move (approved
in the design's table and D3). See Follow-ups.

## Policy Review

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts` changes |
| P-02 | Specification before code, generated models only | PASS | The contract describes the refusals; no hand-written model |
| P-03 | Never edit generated code | N/A | No generated file in the diff |
| P-04 | Contracts evolve compatibly | PASS | Descriptions only, 3.10.0 to 3.11.0; marked breaking in the proposal and `log.md` |
| P-05 | Every state change is recorded in the event log | PASS | A refusal changes no state and appends nothing |
| P-06 | Kafka only through the transactional outbox | PASS | A refusal writes no outbox row |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change |
| P-08 | Concurrency and idempotency are explicit | PASS | Checked under the lock of the tree; a repeat is found first and answers 409 |
| P-09 | Commands and queries stay separate | N/A | No query change |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Both rules sit in the validation tasks of the pipelines |
| P-11 | Layering and conventions | PASS | The rule stands once, next to the other tree classes |
| P-12 | Jackson 3 only | N/A | No JSON code |
| P-13 | Errors and validation follow the framework specs | PASS | The answers of the other refusals: `placement-refused`, and `CommandResult` FAILED for a replace |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Each AC has a passing test; the tests of the refusals failed before |
| P-15 | Observability | PASS | Reason in the command log and the log line; on Kafka counted by `oms_commands_consumed` with outcome `refused` |
| P-16 | Security | PASS | Security review without a finding; roles unchanged |
| P-17 | Simplicity and dependencies | PASS | No dependency, no setting, one small class |
| P-18 | Modules build standalone | PASS | Every module passed its own check |
| P-19 | Documentation follows behaviour | PASS | FR-059 is new; seven pages and `log.md` updated |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 2 |
| security-review | yes | 0 |
| acceptance-review | yes | 4 |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The quantity of a market order already beyond the limit can be raised | rejected | The approved design accepts it (table of cases, D3); under Follow-ups for a decision |
| F-2 | code-review | The check of a replace was skipped when the client order is not the root of its tree | fixed | D7; `MarketOrderReplaceIntegrationTest#theLimitHoldsForAClientOrderThatIsNotItsOwnRoot` failed before. A second round had no finding |
| F-3 | acceptance-review | For the same client orders, a market order took a replace while its client's own was pending, and could end beyond the new limit | fixed | The guard finds the client order in the same way; the test above was extended and failed before |
| F-4 | acceptance-review | FR-057 and FR-002 did not name the limit as a bound of a placement | fixed | Both updated |
| F-5 | acceptance-review | The Avro `doc` of `OrderPlaceCmd` does not name the refusals | rejected | The proposal rules out an Avro change; reason recorded in D8 |
| F-6 | acceptance-review | The Kafka test did not count the events | fixed | It compares the number of events |

## Automated Evidence

`evidence/last-run.json`: 2026-12-28 10:58 UTC, result **pass**, policy check 0 errors.

| Module | Command | Exit | Time |
|---|---|---|---|
| oms-core | `./gradlew check` | 0 | 1322 s |
| oms-contracts | `./gradlew check` | 0 | 19 s |
| oms-streaming-service | `./gradlew check` | 0 | 229 s |
| oms-exchange-simulator | `./gradlew check` | 0 | 134 s |
| oms-price-service | `./gradlew check` | 0 | 17 s |
| oms-knowledge-base | `node ../tools/okf-check/okf-check.mjs .` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/okf-check test` | 0 | 4 s |
| oms-knowledge-base | `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | 1 s |
| oms-knowledge-base | `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | 1 s |
| oms-knowledge-base | `npm --prefix ../tools/docs-check test` | 0 | 7 s |

oms-core: 1464 unit and 697 integration tests, 0 failed, 5 skipped.

The working tree also held changes that do not belong to this ticket: archive moves and other tickets under `specs/`.

## Follow-ups

- **Decide whether a quantity increase should be refused too** when the market order's price is already beyond its client's limit. Today it sends more
  at that price. Such an order can only come from before this ticket, or from a client's price replace that some market orders accepted and others refused.
- **Client orders created under another order's root:** an increase of a market order's quantity is not checked against the unplaced quantity there. This
  is older than the ticket. Either look the client order up as the limit check does, or refuse such client orders.
- **When deploying:** senders that place MARKET orders for clients with a limit are refused from the first command.

## Verdict

Verdict: GOAL MET
