# Verification — SPEC-0128: Show streamed updates live on every screen

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

oms-ui tests ran in the latest `spec verify` (`evidence/oms-ui-1.log`: 60 files, 484 tests, 0 failed);
lint found 0 errors (`oms-ui-2.log`). oms-streaming-service `gradlew check` passed
(`oms-streaming-service-1.log`; `build/test-results/test`: 110 tests, 0 failures, 0 skipped). Every
test named below failed before its change and passes after (tasks.md T-1, T-3, T-4, T-6, T-9).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | An open order detail shows its order's streamed update, from either blotter, staying open on its tab | `DetailModal.live.test.tsx` › "an order's detail shows a streamed update of that order and keeps its tab" (subscription `orderId` EQ with snapshot 1; FILLED and the new price show after the event; the Executions tab stays selected); `Blotter.test.tsx` › "a REST blotter's order detail shows a streamed update"; `StreamingBlotter.test.tsx` › "a streaming blotter's order detail shows a streamed update" | PASS |
| AC-2 | Other orders' updates don't change it | `DetailModal.live.test.tsx` › "updates of other orders do not change the order's detail" (text identical), › "an older version does not replace a newer one", › "a field the stream does not carry keeps its loaded value" | PASS |
| AC-3 | A root order's tab adds its own and child orders' streamed fills without Refresh; unrelated fills don't appear | `OrderExecutions.test.tsx` › "a streamed fill of the order or a child order appears without Refresh" (filter `rootOrderId` EQ; a child fill adds a row, no second fetch; another tree's fill is ignored), › "a child order's tab subscribes on its orderId", › "the first fill of an order without fills shows the grid" | PASS |
| AC-4 | A correction or bust updates its row; no duplicates | `OrderExecutions.test.tsx` › "a streamed correction or bust updates its row in place" (BUSTED in place, the count unchanged; a repeat adds none; an older version changes nothing), › "a fill streamed during the load is kept", › "a streamed bust keeps the loaded exec type"; `useLiveObject.test.tsx` › "a streamed bust keeps the loaded exec type" | PASS |
| AC-5 | An open execution detail updates live, standalone or from the tab | `DetailModal.live.test.tsx` › "an execution's detail shows a streamed update" (subscription `execId` and `orderId` EQ; a correction's quantities show; another order's fill with the same execId and an older version are ignored), › "the execution opened from the Executions tab updates live" | PASS |
| AC-6 | Unavailable or dropped stream: data kept, no error; caught up after reconnect | `useLiveSubscription.test.tsx` › "a failed connect leaves the data and subscribes when connected", › "a dropped stream resubscribes on reconnect and says so"; `DetailModal.live.test.tsx` › "the detail keeps its data while disconnected and catches up after", › "an unreachable stream leaves the detail as loaded, with no error"; `OrderExecutions.test.tsx` › "reloads after the connection comes back, to catch up on missed fills", › "a tab opened while the stream is unavailable fetches again once connected", › "loads once, after its subscription is active" | PASS |
| AC-7 | Closing cancels the subscriptions | `useLiveSubscription.test.tsx` › "unmount unsubscribes and removes the listener"; `DetailModal.live.test.tsx` › "closing the dialogs cancels their subscriptions" (order, tab and execution subscriptions all unsubscribed, no listener left) | PASS |
| AC-8 | Streamed executions carry `rootOrderId` and can be filtered on it | `ExecutionMessageMapperTest#carriesRootOrderId` (on the DTO and in the JSON), `FilterServiceTest#filtersExecutionsOnRootOrderId` (EQ R matches, EQ another root does not), `OmsQueryClientTest#storedExecutionsCarryRootOrderId`, `MetadataServiceTest#executionRootOrderIdIsFilterable` | PASS |
| AC-9 | All existing tests pass; History unchanged | the whole verify: oms-ui 474 tests, lint, gradle check; oms-streaming-service check; the KB checks. `OrderHistory.test.tsx` and the SPEC-0074 `DetailModal` history tests ("fetches history only when the History tab is selected") pass unchanged | PASS |

## Goal Assessment

The goal: whatever is streamed about a domain object shows on screen at once, e.g. in the order
detail, its Executions tab and an open execution detail, with History excluded.
- **Every screen that shows one streamed object is now live:** the order detail and the execution
  detail, wherever they are opened and in both data modes, and the Executions tab. The streaming
  blotters already were.
- **History** stays as it was, by the goal's own exclusion.
- **Disconnects** are covered: the dialogs keep their data and catch up through the subscription's
  snapshot, and the tab through a fetch.

**Not live, by decision (proposal, approved):**
- the REST-mode blotter grids, which the user picks as the non-streaming view;
- the Outbox and Dead letters views, whose data is not streamed;
- quotes, which have no streams.

**Not checked:** no end-to-end run against a live streaming service. The ui tests use a fake stream,
and the service side is unit-tested. The filter path from the ui condition to the server accessor
uses the same field name, `rootOrderId`, on both sides.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | no oms-contracts change; the streaming DTO is the service's own model |
| P-02 | Specification before code, generated models only | PASS | proposal and design first; Avro `Execution.rootOrderId` read through the generated class |
| P-03 | Never edit generated code | PASS | no generated file touched |
| P-04 | Contracts evolve compatibly | PASS | the RSocket payload gains a nullable field and a filter field, additive |
| P-05 | Every state change is recorded in the event log | N/A | no state change |
| P-06 | Kafka only through the transactional outbox | N/A | nothing published |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database |
| P-08 | Concurrency and idempotency are explicit | PASS | stale and repeated events are dropped by version (`eventId`/`txNr`, `orderVersion`) and row key; tested (AC-2, AC-4, AC-5) |
| P-09 | Commands and queries stay separate | PASS | read-only streams and queries |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no transitions |
| P-11 | Layering and conventions | PASS | ui: service `liveStream`, hooks `useLiveSubscription` and `useLiveObject`, components use them; service: model, mapper, client, service |
| P-12 | Jackson 3 only | PASS | `OmsQueryClient` uses its existing Jackson 3 `JsonNode`; no `com.fasterxml` import |
| P-13 | Errors and validation follow the framework specs | N/A | no API errors; stream failures in dialogs are logged and retried (AC-6) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | every AC has named tests that failed first (tasks.md) |
| P-15 | Observability | N/A | no new server path; existing stream logs and metrics apply |
| P-16 | Security | PASS | dialog subscriptions use the same authenticated streams and account entitlements as the blotters (SPEC-0105) |
| P-17 | Simplicity and dependencies | PASS | no dependency; one hook reused in three places |
| P-18 | Modules build standalone | PASS | each module builds and checks alone (verify) |
| P-19 | Documentation follows behaviour | PASS | `ui/admin-ui.md` Live details and Executions tab Live; `architecture/context/streaming-service.md`; okf-check 0 errors |

## Independent Review

**First review: NOT MET.** One blocking finding and five minor ones.
1. **[blocking, fixed]** An Executions tab opened while the stream was unavailable never fetched
   again once the stream came back, so it missed the fills made meanwhile (AC-6). A fill made
   between the REST read and the subscription could be lost the same way.
   - Fixed in T-9: the hook reports every activation and an unavailable start. The tab's first
     fetch waits for its subscription (at most 1 s), and any later activation fetches again.
   - New tests: "a tab opened while the stream is unavailable fetches again once connected" and
     "loads once, after its subscription is active". The design records the change.
2. [minor, follow-up] A stream the server ends normally while the connection stays up is only made
   again on the next reconnect. See Follow-ups.
3. [minor, fixed] A bust or correction showed the published ExecType H/G, while a Refresh shows the
   venue's. A known execution now keeps its loaded `execType`.
4. [minor, fixed] A REST order's `txNr` went stale. It now follows the streamed `eventId`.
5. [minor, fixed] After live adds to a truncated list the note said "the first N+1". It now reads
   "Showing N of T executions".
6. [minor, fixed] `liveStream.ts` had no test. Added `services/liveStream.test.ts` (configured URL
   and fallback).

**Re-check after T-9: MET.** All ACs PROVEN, all policies PASS, no goal gap. Three minor findings,
all recorded under Follow-ups:
- the 1 s fallback path has no fake-timer test (the code reads correctly);
- a residual race of one request round trip between the client-side subscribe and the server
  registering the stream;
- a row first seen through the stream as a bust or correction keeps H/G until Refresh (cosmetic).

## Automated Evidence

`evidence/last-run.json`, run 2026-12-15T08:27Z, result **pass**, modules oms-ui, oms-streaming-service
and oms-knowledge-base. The policy check passed.

| Module | Command | Exit code |
|---|---|---|
| oms-ui | `npm test` | 0 (60 files, 484 tests) |
| oms-ui | `npm run lint` | 0 (0 errors, 8 existing warnings) |
| oms-ui | `gradlew check` | 0 |
| oms-streaming-service | `gradlew check` | 0 |
| oms-knowledge-base | okf-check, its tests, check-kb-refs, docs-check, its tests | 0 each |

## Follow-ups

- Resubscribe a dialog's stream when the server completes it while the connection stays up, perhaps
  after a delay (review 1, finding 2). Today it is made again on the next reconnect.
- Add a fake-timer test for the tab's 1 s fallback with a `connect()` that never settles (re-check,
  finding 1).
- Close the residual window between the client-side subscribe and the server registering the stream,
  for example with one extra fetch after the first streamed event or a short delay (re-check,
  finding 2). The window is one request round trip.
- A fill first seen through the stream as a bust or correction shows ExecType H/G until Refresh
  (re-check, finding 3, cosmetic).
- An end-to-end check against a running streaming service: open an order's detail, let the exchange
  simulator fill it, and watch the detail and the Executions tab update.

## Verdict

Verdict: GOAL MET
