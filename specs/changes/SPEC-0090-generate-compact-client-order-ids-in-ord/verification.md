# Verification — SPEC-0090: Generate compact client order ids in order entry

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Both suites passed in the `spec verify` run (`evidence/oms-ui-1.log`: `PASS src/services/orderTicket.test.ts`,
`PASS src/components/OrderEntry.test.tsx`, 47 suites, 384/384 tests). The log lists files only, so
the two suites were re-run verbosely (`npx react-scripts test --watchAll=false --verbose orderTicket OrderEntry.test`):
48/48 passed, every test named below shown as passing.

Note: Jest here runs jsdom 16, which has no `crypto`. Tests that call the generator without a stub
therefore exercise the `Math.random` fallback. The Web Crypto branch that real browsers take is
proven separately by `… › draws its base from Web Crypto when the browser has it` (stubbed
`getRandomValues`, called once with 5 bytes; bytes `FF×5` → `ZZZZZZZZ` then wraps to `00000000`;
`01 00 00 00 2A` → `0400001A`).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `UI-`, unambiguous alphabet, ≤ 20 chars | `orderTicket.test.ts` › compact clOrdId (SPEC-0090) › `is UI- plus unambiguous upper-case characters, at most 20 long`: `newTicket().clOrdId` matches `^UI-[0-9A-HJKMNP-TV-Z-]+$` and `^UI-\d{6}-[0-9A-HJKMNP-TV-Z]{8}$`, length ≤ 20 | PASS |
| AC-2 | local date `YYMMDD` after `UI-` | `… › carries the local date after UI-`: local `2026-12-03 23:30` → `UI-261203-`, `2027-01-05 00:01` → `UI-270105-` (late evening and padding both covered) | PASS |
| AC-3 | 100,000 ids in a tight loop distinct | `… › 100,000 ids from one generator are distinct` (frozen clock, Set size 100,000, all match the format); `… › wraps around at the top of the id space` (`ZZZZZZZZ` → `00000000`) | PASS |
| AC-4 | two generators at the same instant share no id | `… › two generators at the same instant share no id` (same frozen `now`, 10,000 each, intersection `[]`) | PASS |
| AC-5 | works without Web Crypto | `… › works without Web Crypto`: first shows a stubbed crypto is used, then with `globalThis.crypto = undefined` the generator does not throw and the id matches the format; crypto restored in `finally` | PASS |
| AC-6 | retry keeps the id, success / reset gives a new one | `OrderEntry.test.tsx` › OrderEntry (SPEC-0072) › `a retry keeps the clOrdId, a new order gets a new one` and `a reset gives a new clOrdId`: same id on retry, different after success / reset, every sent id matches the compact format | PASS |
| AC-7 | `OrderCreateCmd` carries the compact id | `OrderEntry.test.tsx` › `submits a limit order and shows the new order id`: `cmd.order.clOrdId` matches `^UI-\d{6}-[0-9A-HJKMNP-TV-Z]{8}$` (the old `UI-<uuid>` does not: checked with `node -e`, `false`) | PASS |

## Goal Assessment

Goal: "a more compact client order id for oms-ui order entry screen … more compact, human friendly
id. It needs to be unique, but the full uuid is an overkill."

- Compact: 18 characters instead of 39 (`UI-261203-7K4M2Q9D` vs `UI-3f2b8c1e-9a4d-4e7b-b1c2-5d6e7f8a9b0c`).
- Human friendly: a readable date, upper-case only, no look-alike characters, and ids from one
  trader's page run in sequence.
- Unique: never repeats within a page (counter over a 2^40 space, AC-3); across pages a collision
  needs two random 40-bit runs to overlap (AC-4, risk estimate in design.md). This is "practically
  unique", not guaranteed across browsers. That trade is exactly what the goal asked for ("the full
  uuid is an overkill"), and the proposal's assumption on it was approved.
- Left out on purpose: other id generators (load harness, test scripts, simulator), server-issued
  ids. No gap between the goal and the ACs.

## Policy Review

Judged on SPEC-0090's own diff: `oms-ui/frontend/src/services/orderTicket.ts`,
`orderTicket.test.ts`, `oms-ui/frontend/src/components/OrderEntry.test.tsx`,
`oms-knowledge-base/ui/order-entry.md`. The policy check's two warnings (R07 oms-streaming-service,
R10 oms-exchange-simulator/build.gradle) come from other tickets' uncommitted work in the shared
tree, not from this ticket.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract touched |
| P-02 | Specification before code, generated models only | PASS | Format specified in proposal/design before code; KB page updated; no hand-written models |
| P-03 | Never edit generated code | PASS | Only hand-written files changed |
| P-04 | Contracts evolve compatibly | N/A | No contract change; `clOrdId` stays a free string |
| P-05 | Every state change is recorded in the event log | N/A | No server-side change |
| P-06 | Kafka only through the transactional outbox | N/A | No messaging change |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema change; 18 chars fit `VARCHAR(255)` |
| P-08 | Concurrency and idempotency are explicit | PASS | `(sessionId, clOrdId)` idempotency unchanged; per-page counter plus random base, proven by AC-3/AC-4 tests |
| P-09 | Commands and queries stay separate | N/A | No API change |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state transitions |
| P-11 | Layering and conventions | PASS | Generator stays in the ticket service `orderTicket.ts`; `newTicket` and `OrderEntry.tsx` untouched |
| P-12 | Jackson 3 only | N/A | No Java code |
| P-13 | Errors and validation follow the framework specs | N/A | No error or validation change |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | T-1 tests ran red (6 failed, 24 passed) before T-2; every AC has a passing test above |
| P-15 | Observability | N/A | Front-end id format only |
| P-16 | Security | PASS | Web Crypto `getRandomValues`; no secrets; ids are not security tokens |
| P-17 | Simplicity and dependencies | PASS | ~40 lines in one existing file, no dependency or build change |
| P-18 | Modules build standalone | PASS | oms-ui `npm test` and gradle `check` both exit 0 |
| P-19 | Documentation follows behaviour | PASS | `ui/order-entry.md` clOrdId paragraph rewritten, `updated` bumped; okf-check 0 errors |

## Independent Review

spec-reviewer verdict: **MET**. All seven ACs proven, no blocking findings, no goal gap.

1. **[major] Web Crypto branch of `randomBase()` never executed by a test** (jsdom 16 has no
   `crypto`, so every test used the `Math.random` fallback). **Fixed**: reopened implement, added
   T-6 → `… › draws its base from Web Crypto when the browser has it`, which stubs
   `getRandomValues` and asserts exact encodings for two byte patterns and a single 5-byte draw per
   generator.
2. **[minor] verification.md unfilled.** Was a draft at review time; **fixed** by this document.
3. **[minor] AC-5 test removed a `crypto` that was already absent.** **Fixed** in T-6: the test now
   first proves a stubbed crypto is used, then removes it and shows the fallback still works.

Process note: the first `spec verify` after T-6 failed because 4 unrelated suites could not start
(Jest transform-cache `ENOENT`, most likely a concurrent Jest run from a parallel session; no test
assertion failed). T-5 had been ticked in error by a chained command; it was unticked, implement
reopened, and `spec verify` re-run cleanly before ticking it again.

## Automated Evidence

`evidence/last-run.json`, ran 2026-12-03T06:32:47Z (after the last code change), result `pass`,
module `oms-ui`:
- policy check: 0 errors; 2 warnings, both from other tickets' work in the shared tree (see Policy Review);
- `npm test -- --watchAll=false --passWithNoTests`: exit 0, 23 s, 47 suites, 384/384 tests (`evidence/oms-ui-1.log`);
- `..\gradlew.bat -p .. check`: exit 0, 31 s (`evidence/oms-ui-2.log`).

## Follow-ups

None.

## Verdict

Verdict: GOAL MET
