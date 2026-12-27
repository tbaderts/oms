# Verification — SPEC-0123: Align tradable instruments with price service search

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests below ran and passed in the `spec verify` run of 2026-12-14 (`oms-core/build/test-results`,
evidence logs as named).

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Empty DB → listing ∪ seed, all active, seed names kept | `InstrumentListingMigrationIntegrationTest#emptyDatabaseGetsEveryListedInstrument` (3/3 pass, evidence/oms-core-1.log): symbol set equals 029 CSV ∪ 027 CSV, every row active, all 33 027 names unchanged, `F`, `CAPTW(EXP20260807)`, `NYCB- PR-U` with listed names, staging table dropped. `ReferenceDataSeedTest#listingSnapshotIsWellFormed`, `#listingRollbackKeepsTheSeed` (3/3) | PASS |
| AC-2 | Upgrade from 027 without conflict; re-run changes nothing | `InstrumentListingMigrationIntegrationTest#upgradeFrom027AddsTheListingWithoutConflict`: `updateToTag before-029-instrument-listing` → 33 rows; update → AC-1 state; second update → same `databasechangelog` and `instrument` counts | PASS |
| AC-3 | Imported symbol accepted; ZZZZ still refused | `OrderValidationIntegrationTest#importedInstrumentIsAccepted` (201, order persisted with symbol F), `#unknownInstrumentIsRefused` (400 `Unknown or inactive instrument: ZZZZ`, nothing written); 10/10 pass | PASS |
| AC-4 | Endpoint lists active among given; 401 without token; read service same | `InstrumentQueryIntegrationTest#listsActiveInstrumentsAmongTheGivenSymbols` (`ZZZZ,F,ZZZQ(inactive),AAPL` → `[AAPL, F]` with names), `#rejectsTooManyOrOverlongSymbols` (101 / 65 chars → 400; 100 / 64 → 200); `InstrumentQueryControllerWebMvcTest` (2/2: mapping, missing → 400); `ApiAuthenticationIntegrationTest#withoutATokenEveryApiAnswers401AndNothingIsWritten` (includes `/api/query/instruments`); `QueryProfileIntegrationTest#servesInstruments` (query instance answers the primary's JSON) | PASS |
| AC-5 | Non-tradable result marked, not choosable | `OrderEntry.test.tsx` › "marks results oms-core will not accept as not tradable" (evidence/oms-ui-1.log, 19/19): ZZZZ `aria-disabled="true"` with "Not tradable"; click and Enter leave the symbol unchosen and ask no quote; AAPL is chosen | PASS |
| AC-6 | oms-core fails → all choosable + notice | `OrderEntry.test.tsx` › "keeps results choosable when tradability cannot be checked" (notice shown, nothing disabled, ZZZZ choosable); `OMSApiService.test.ts` › tradableSymbols (null on rejection and on a non-list answer, empty set without a call; 26/26) | PASS |
| AC-7 | KB records import and split; TD entry; all verify commands pass | reference-data.md (import, "Two instrument lists, on purpose", tradable ≠ priceable), query-api.md (§ Tradable instruments, `covers` `openapi:/instruments`), query-engine.md, order-entry.md, FR-002, TD-18; okf-check, check-kb-refs, docs-check and their tests exit 0 (evidence/oms-knowledge-base-1..5.log); every module's verify exits 0 | PASS |
| AC-8 | Changelog 029 under 15 s on an empty DB | `InstrumentListingMigrationIntegrationTest#listingChangesetTakesUnder15Seconds` (`dateexecuted` difference < 15 s; the whole migration from empty, 029 included, ran in about 6.5 s per test) | PASS |

## Goal Assessment

The goal asked for three things, and each is delivered:

1. **oms-core exposes its instrument list through the query API, and oms-ui marks results oms-core
   will not accept.** `GET /api/query/instruments?symbols=…` (AC-4) answers on the primary and on the
   read service. Order entry marks non-tradable lookup results and refuses to choose them (AC-5). It
   fails open, with a notice, when oms-core cannot answer (AC-6).
2. **The split is recorded.** reference-data.md has a "Two instrument lists, on purpose" section, and
   the debt register has TD-18 (AC-7).
3. **oms-core's table is filled once from the price service's listing through a new Liquibase
   changelog.** Changelog 029 adds 14,538 symbols (14,570 listed, minus 32 already seeded), for 14,571
   in total (AC-1, AC-2). Imported symbols are accepted on a create (AC-3). A full migration from an
   empty database takes a few seconds (AC-8).

Left out on purpose (proposal, Out of scope):
- ongoing sync with the price service (TD-18);
- prices for imported instruments with no quote, so MARKET orders for them are still refused by
  `reference-price-available`, and the simulator rejects unpriced symbols;
- a pre-submit check of symbols typed by hand (oms-core's 400 covers it).

None of these is a gap against the goal as worded.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | PASS | Only `oms-contracts/src/main/openapi/oms-query-api.yml` changed; no service-local contract folder |
| P-02 | Specification before code, generated models only | PASS | Contract changed first (T-1); `InstrumentDto` and `InstrumentsApi` are generated; controller implements the generated interface |
| P-03 | Never edit generated code | PASS | Nothing under `build/generated` edited |
| P-04 | Contracts evolve compatibly | PASS | Additive: new path `/instruments`, tag `Instruments`, schema `InstrumentDto`; version 3.3.0 → 3.4.0; no Avro change |
| P-05 | Every state change is recorded in the event log | N/A | No order state change; reference data and a read-only query |
| P-06 | Kafka only through the transactional outbox | N/A | No messages |
| P-07 | Schema changes through new Liquibase changesets | PASS | New `029-instrument-listing.yaml` + include; 027/028 untouched; no schema change to `instrument` (entity only gains a Lombok constructor) |
| P-08 | Concurrency and idempotency are explicit | PASS | `ON CONFLICT (symbol) DO NOTHING`, one run per changeset id; `upgradeFrom027AddsTheListingWithoutConflict` re-runs update with no effect |
| P-09 | Commands and queries stay separate | PASS | Endpoint is in the query API, read-only (`@Transactional(readOnly = true)`), served by the `query` profile (`servesInstruments`) |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No state transitions |
| P-11 | Layering and conventions | PASS | `InstrumentQueryController` → `ReferenceDataService.activeInstruments` → `InstrumentRepository`; MapStruct `InstrumentDtoMapper`; constructor injection |
| P-12 | Jackson 3 only | PASS | No Jackson imports added |
| P-13 | Errors and validation follow the framework specs | PASS | 400s come from Spring parameter and method validation through the existing `GlobalExceptionHandler`. Tests assert the status, not the body (follow-up). Unknown symbols are omitted, not errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Every AC mapped to tests written before the code (see AC table); red runs observed for T-2, T-3, T-5, T-7, T-8 |
| P-15 | Observability | PASS | No `System.out`/`printStackTrace`; the endpoint is covered by the standard `http.server.requests` metrics and traces |
| P-16 | Security | PASS | No secrets; `/api/**` needs a token (401 test); input bounded to 100 symbols × 64 chars; no entitlement by design (instruments are not account data, stated in the contract) |
| P-17 | Simplicity and dependencies | PASS | No new dependency or build change |
| P-18 | Modules build standalone | PASS | `spec verify` ran every affected module and the contracts consumers |
| P-19 | Documentation follows behaviour | PASS | reference-data, query-api, query-engine, order-entry, FR-002 and TD-18 updated; KB checkers pass |

## Independent Review

The spec-reviewer agent returned **VERDICT: MET**. It found every AC proven, with no goal gap. It
also checked the AC-8 timing method against liquibase-core 5.0.3: the changeset commits before
`DATEEXECUTED` is written, so the difference measures the load. It reported five minor findings:

1. **verification.md incomplete** (the reviewer saw it mid-fill). Fixed: every section is filled.
2. **No `'401'` response on `/instruments`, unlike the design.** Accepted. No operation in the file
   declares 401, because the global `bearerAuth` covers it. Recorded in design.md (Alternatives &
   Decisions). The 401 is tested.
3. **The 400 tests assert only the status, not the Problem+JSON body.** Accepted as a follow-up. The
   400s come from Spring's parameter and method validation, which `GlobalExceptionHandler` already
   turns into Problem+JSON for every query operation. Adding the assertion would only re-prove that
   shared handler, at the cost of a second full verify run.
4. **`@AllArgsConstructor` added to the `Instrument` entity for tests.** Accepted and recorded in
   design.md. It is harmless: the entity stays read-only to the application.
5. **The test base class differs from the design.** Recorded in design.md. No functional effect.

No blocking or major finding.

## Automated Evidence

`node specs/tools/spec.mjs verify SPEC-0123` on 2026-12-14 → `verify: PASS` (evidence/last-run.json).
- Policy check (changes since main, merge-base 7a17bacf): PASS.
- oms-contracts `check`: exit 0 (3 s).
- oms-core `check` (unit + integration): exit 0 (1107 s).
- oms-streaming-service `check`: exit 0 (120 s). oms-exchange-simulator `check`: exit 0 (133 s).
  oms-price-service `check`: exit 0 (21 s).
- oms-ui `npm test` (52 files, 422 tests): exit 0. oms-ui gradle `check`: exit 0.
- oms-knowledge-base: okf-check, okf-check tests, check-kb-refs, docs-check, docs-check tests: all exit 0.

## Follow-ups

- Assert the `application/problem+json` body on one `/instruments` 400 in
  `InstrumentQueryIntegrationTest` (reviewer finding 3).
- TD-18: synchronise oms-core's instruments with the price service's listing (scheduled job or
  reference-data topic), including deactivating delisted symbols.

## Verdict

Verdict: GOAL MET
