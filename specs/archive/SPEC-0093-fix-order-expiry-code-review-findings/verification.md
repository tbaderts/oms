# Verification — SPEC-0093: Fix order expiry code-review findings

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | A LIVE DAY order without expire_time is expired by the poll, "DAY order expired: no expire time" | `EndOfDayIntegrationTest#pollExpiresOpenOrderWithoutExpireTime`; `OrderExpiryServiceTest#reasonTexts` | PASS |
| AC-2 | No start-up writer, no ExpireTimeBackfill bean | `EndOfDayIntegrationTest#startupHasNoExpireTimeWriter`; class, its test and `oms.expiry.backfill-enabled` deleted (grep under oms-core/src finds only changeset 025's immutable comment) | PASS |
| AC-3 | End of day fired early or late uses the scheduled 17:00 cutoff | `EndOfDaySchedulerTest#endOfDayUsesTheScheduledCutoffWhenFiredEarly`, `#…WhenFiredLate`; `EndOfDayTimesTest#nearestCutoff`; `EndOfDayIntegrationTest#endOfDayAtTheCutoffExpiresOrdersDueThen` | PASS |
| AC-4 | GTC refused on create and on placement with the exact message | `ValidateOrderTaskTest#refusesGoodTillCancel`; `OrderExpireTimeIntegrationTest#goodTillCancelOrderIsRejected`; `OrderPlaceIntegrationTest#placementWithGoodTillCancelIsRefused`; `ExpireTimePolicyTest#gtcHasNoRule` | PASS |
| AC-5 | An open GTC order is expired by the poll with the GTC text | `EndOfDayIntegrationTest#pollExpiresOpenGoodTillCancelOrders`; `OrderExpiryServiceTest#reasonTexts` | PASS |
| AC-6 | oms-ui offers GOOD_TILL_DATE, not GTC; GTD needs an expire time | `orderTicket.test.ts` › "offers GOOD_TILL_DATE, not GOOD_TILL_CANCEL", "requires an expire time for GOOD_TILL_DATE" (47 suites, 386 tests pass) | PASS |
| AC-7 | Market order expiry capped at the client's; GTD takes it; refused when it would expire at once | `BuildMarketOrderTaskTest#capsAtClientExpireTime`, `#keepsEarlierOwnExpireTime`, `#goodTillDateTakesClientExpireTime`, `#refusesWhenClientExpireTimeHasPassed`; `OrderPlaceIntegrationTest#marketOrderExpiresNoLaterThanItsClientOrder` | PASS |
| AC-8 | GTD checked against the received time | `ValidateOrderTaskTest#goodTillDateCheckedAgainstReceivedTime`, `#goodTillDateAtReceivedTimeRefused` | PASS |
| AC-9 | Expiry texts say why (GTD poll, DAY end of day), on the EXP event's command text (requester decision 2026-12-04: not on the order's `text`) | `OrderExpiryServiceTest#reasonTexts`, `#endOfDayReasonTexts`; `EndOfDayIntegrationTest#expiryTextSaysWhy` | PASS |

## Goal Assessment

The goal was to fix the nine review findings F1–F9 on SPEC-0089 (numbered as in ticket.md). Each is
addressed in the form the requester chose:
- F1: an open order without an expire time is due at once, so the poll expires it (AC-1).
- F2 and F6: the start-up backfill is removed, together with its race and its cost (AC-2).
- F3: end of day runs for the nearest scheduled cutoff, not `clock.instant()` (AC-3).
- F4: changeset 025 stays. The requester ruled out backward compatibility with the previous build.
- F5: GTC is withdrawn instead of migrated. New GTC is refused on create and on placement, also
  when a placement would inherit it (AC-4). Open GTC orders are expired by the next poll (AC-5).
  oms-ui offers GTD instead (AC-6).
- F7: a market order's expire time is capped at its client order's, a GTD one takes it, and a
  placement that would expire at once is refused (AC-7).
- F8: the GTD check uses the received time (AC-8).
- F9: expiry texts say why (AC-9), on the EXP event's `OrderExpireCmd.text`. The requester decided
  (2026-12-04) that the reason must not go to the order's `text`, which holds client and broker
  instructions; a structured per-order notices field is SPEC-0094.

Left out on purpose:
- GOOD_TILL_CANCEL stays in the OpenAPI and Avro enums. Removing it would break the contract
  (P-04).
- The header comment of changeset 025 still names ExpireTimeBackfill, because applied changesets
  are immutable (P-07).

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | No contract file changed; GOOD_TILL_CANCEL stays in the enums |
| P-02 | Specification before code, generated models only | PASS | Proposal and design approved before code; no hand-written models |
| P-03 | Never edit generated code | PASS | Nothing under build/generated edited |
| P-04 | Contracts evolve compatibly | PASS | No contract change; refusing a value is behaviour, documented in the KB |
| P-05 | Every state change is recorded in the event log | PASS | Expiries go through OrderExpireCmd and the lifecycle pipeline, each an EXP event. The removed backfill was the only direct write |
| P-06 | Kafka only through the transactional outbox | PASS | No Kafka publishing added; expiries publish through the outbox as before |
| P-07 | Schema changes through new Liquibase changesets | PASS | No changelog added or edited. A comment edit to 025 was reverted after the implement gate flagged it |
| P-08 | Concurrency and idempotency are explicit | PASS | Deterministic `EXP-<id>-<day>` command ids kept; concurrency failures are still retried by the next run |
| P-09 | Commands and queries stay separate | PASS | `findDue` is a command-side repository query used only by the expiry service |
| P-10 | State transitions go through the state machine and task pipeline | PASS | Refusals in ValidateOrderTask, ValidatePlacementTask and BuildMarketOrderTask (task pipeline); EXP through the state machine |
| P-11 | Layering and conventions | PASS | Repository record in `org.example.oms.repository`; logic in `service.endofday` and `service.place.tasks` |
| P-12 | Jackson 3 only | N/A | No JSON code touched |
| P-13 | Errors and validation follow the framework specs | PASS | Refusals use `markValidationFailed` / `refuse`; REST gives 400 and Kafka REFUSED, as before |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC has a test that failed first in the implement stage and now passes |
| P-15 | Observability | PASS | `oms.end-of-day` counters unchanged; refusals logged at WARN with the reason |
| P-16 | Security | N/A | No auth, input surface or secrets changed |
| P-17 | Simplicity and dependencies | PASS | Net code removed (backfill, GTC rule, gtc-max-days); no dependency added |
| P-18 | Modules build standalone | PASS | oms-core `./gradlew check` and oms-ui `npm test` pass standalone |
| P-19 | Documentation follows behaviour | PASS | order-expiry-and-close.md, order.md, order-lifecycle.md, domain-model.md, ui/order-entry.md updated; okf-check 0 errors |

## Independent Review

The spec-reviewer returned NOT MET, on finding 1 only. AC-1 to AC-8 were judged proven (AC-2 as
weak, now strengthened). Findings 1 and 2 were resolved by the requester's decision of 2026-12-04
(ticket log).

1. **[blocking, resolved: requester decision]** AC-9 says the reason appears in "the order's `text` and
   its `EXP` event". The code puts it only in the EXP event's `OrderExpireCmd.text`:
   - `LifecycleAction.EXPIRE` has `ReasonEffect.NONE`;
   - the order's `text` belongs to the client and is never touched;
   - so the published `OrderMessage` does not carry the reason either.

   This was already so before SPEC-0089: F9's premise that the blotter showed the old text was
   wrong. Closing it needs either a narrower AC-9 (the EXP event's text only), or a decision on where
   the reason should appear on the order (for example `rejectReason`, which today means the latest
   refusal). Decision: the reason does not go to the order's `text`; AC-9 is met by the EXP event's
   command text. Order-level notices (jsonb with text, severity and type) are a separate feature,
   SPEC-0094.
2. **[major, moved to SPEC-0094]** The OpenAPI descriptions are stale: `oms-query-api.yml` `expireTime` still names
   `gtc-max-days`, and `oms-cmd-api.yml` never says GTC is refused. Fixing them is a description-only
   change in oms-contracts, which is outside this ticket's modules. SPEC-0094 changes oms-contracts
   anyway and takes it on (ticket log note).
3. **[minor, fixed]** A placement without its own time in force under a legacy GTC client inherited
   GTC. `ValidatePlacementTask` now refuses it with the GTC message.
   `OrderPlaceIntegrationTest#placementWithGoodTillCancelIsRefused` covers it.
4. **[minor, follow-up]** A placement received exactly at a cutoff gets own = receivedAt and is
   refused with a message that blames the client's expire time. This edge (`nextCutoff(t)` returns
   t at a cutoff) predates this ticket and also affects creates.
5. **[minor, fixed]** The AC-2 start-up check now covers every `ApplicationRunner` and
   `CommandLineRunner` in `org.example.oms`; only `ReplicaSchema` is allowed, and it writes no
   order.
6. **[minor, fixed]** `oms-core/scripts/order-generator.ipynb` no longer picks GOOD_TILL_CANCEL.
7. **[minor, fixed]** The Goal Assessment now uses ticket.md's finding numbers.
8. **[minor, fixed]** `EndOfDayIntegrationTest#endOfDayAtTheCutoffExpiresOrdersDueThen` also asserts
   the close command id `EOD-<id>-<date>`.

Rerun after the fixes: `EndOfDayIntegrationTest` (11 tests) and `OrderPlaceIntegrationTest` (10
tests) pass.

The verify rerun of 2026-12-04 failed `TwoInstanceIntegrationTest#schedulersRunOnTheLeaderOnly`
(none of the expired orders were closed). The test called `endOfDay()` at an arbitrary time of day. Since F3,
a run is the run for the nearest scheduled cutoff, and after 05:00 New York that was yesterday's
17:00, so the orders it had just expired were correctly left for the next end of day. The earlier
run (08:54 New York) happened to have today's cutoff as the nearest one. The test now schedules end
of day 1–2 minutes ahead in UTC and fires it as the cron would, near that cutoff; it passes
("End of day at …06:37:00Z: 3 closed"). Production is unaffected: the cron fires at the cutoff.

## Automated Evidence

`evidence/last-run.json` was written at 2026-12-04T06:52:18Z. Result: pass. Modules: oms-core, oms-ui,
oms-knowledge-base.

- Policy check, on the changes since main (merge-base 13682436): PASS, with no errors and no
  warnings.
- oms-core `./gradlew check`: exit 0 after 876 s, unit and integration tests
  (`evidence/oms-core-1.log`).
- oms-ui `npm test -- --watchAll=false --passWithNoTests`: exit 0 (`evidence/oms-ui-1.log`).
- oms-ui `gradlew check`: exit 0 (`evidence/oms-ui-2.log`).
- `node tools/okf-check/okf-check.mjs oms-knowledge-base`: 0 errors.

## Follow-ups

<!-- Optional: work discovered but out of scope, filed as new tickets. -->

- SPEC-0094: structured per-order notices (jsonb: text, severity, type) for system reasons such as
  expiry, and the stale OpenAPI descriptions (review finding 2).
- A placement or create received exactly at a cutoff gets expireTime = receivedAt (review
  finding 4); not filed yet.
- Changeset 025's header comment still names the removed backfill (immutable, P-07).
- OpenWiki pages on expiry need regenerating.
- `TwoInstanceIntegrationTest#contentionLeavesNothingDeadLettered` is timing-dependent: it requires
  the two instances' event-id blocks to interleave, and failed once in an isolated rerun of the class
  (unrelated to expiry).

## Verdict

Verdict: GOAL MET
