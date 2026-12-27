# Proposal — SPEC-0123: Align tradable instruments with price service search

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Order entry in oms-ui looks instruments up through the price service. Once a day,
`ReferenceDataRefresher` downloads Alpha Vantage's `LISTING_STATUS` into `InstrumentCatalog`. The
running catalog has **14,570** instruments: 8,452 stocks and 6,118 ETFs, all USD, listed on NYSE,
NASDAQ, BATS, AMEX, NYSE ARCA and NYSE MKT. oms-core decides what may be traded from its
`instrument` table (SPEC-0102), and the `instrument-known` order rule checks every new order
against it. That table has only the **33** rows seeded by `027-instruments.csv`.

So a trader can search for a symbol such as `F` or `T`, choose it, see its quote, fill in the
ticket, and still have the create refused with 400 `Unknown or inactive instrument: F`. The search
gives no warning that this will happen. SPEC-0102 deliberately deferred syncing the two lists
(proposal, open question 1). The gap is not recorded in the technical-debt register, and the
[reference data](../../../oms-knowledge-base/domain/model/reference-data.md) page mentions it only
in passing. If nothing changes, every symbol outside the 33 fails late. Traders lose trust in the
lookup, and nothing writes the split down as intended.

The requester wants three things:
- oms-core states what it accepts, and the UI shows that in the search results;
- the split is written down;
- the tradable set is filled once from the price service's listing, so it is far more complete.

## What Changes

- **oms-core query API**: a new read-only instruments endpoint (`oms-query-api.yml`). Given a list
  of symbols, it returns those that are active instruments, with their names. It is served by
  oms-core and by the `query`-profile read service.
- **oms-core reference data**: new changelog `029` adds, once, every row of the price service's
  listing (a snapshot taken on 2026-12-14 and committed to the repository) that the `instrument`
  table does not already hold, as active instruments. The 33 existing rows are unchanged.
- **oms-ui order entry**: when the instrument lookup returns results, the UI asks oms-core which of
  them are tradable. Results oms-core would refuse are marked *Not tradable* and cannot be chosen.
  If oms-core cannot answer, the results are shown unmarked with a notice, and the lookup still
  works.
- **Knowledge base**: the reference-data page states the split and the import; the query engine and
  FR pages list the new endpoint; a new technical-debt register entry records that the two lists
  are not synced.
- No breaking changes. The endpoint is additive. Every symbol accepted today is still accepted.

## Scope

### In scope

- The query endpoint, its contract and tests, on oms-core and the read service.
- A committed snapshot of the price service's listing, and changelog 029 that loads it once,
  additively, on the primary and on the replica (no context, like 027).
- Marking non-tradable search results in oms-ui order entry, with the fallback when oms-core cannot
  answer.
- Knowledge-base updates: reference-data, query engine / FR pages, and the technical-debt register.

### Out of scope

- **Keeping the lists in sync.** There is no scheduled import and no Kafka reference-data topic.
  Instruments listed or delisted after the snapshot are not reflected. A later refresh is a new
  changeset; the debt entry records this.
- **Prices for the new instruments.** Being tradable is not the same as having a price. A MARKET
  order needs a reference price (FR-057 `reference-price-available`), and the exchange simulator
  rejects a symbol it cannot price. Many imported symbols will have neither until the price service
  has a quote or close for them. This ticket does not change either rule.
- Extra instrument attributes in oms-core (`type`, `region`, `currency`), symbology or `securityId`
  checks, and an admin API or UI to maintain instruments.
- Checking a symbol typed by hand before submit. The existing 400 still covers it.
- Changes to the price service.

## Acceptance Criteria

- **AC-1** — Given changelog 029 has run on an empty database, when the `instrument` table is
  read, then it holds every symbol of the committed listing snapshot plus the 33 rows of
  `027-instruments.csv`, every row is `active`, and each of the 33 earlier rows keeps the `name`
  it was given by 027.
- **AC-2** — Given a database migrated with 027 only (the state of every existing installation),
  when changelog 029 runs, then it succeeds without a primary-key conflict and the table ends in
  the same state as in AC-1. Running Liquibase again changes nothing.
- **AC-3** — Given an imported symbol that was not in the 33 rows (e.g. `F`, Ford Motor Co), when
  an order for it is created through the command API with an active account, then the create is not
  refused by `instrument-known`. A symbol in neither list (e.g. `ZZZZ`) is still refused with 400
  `Unknown or inactive instrument: ZZZZ`.
- **AC-4** — Given an authenticated caller, when it asks the query API's instruments endpoint
  about `AAPL`, `F` and `ZZZZ`, then the response lists `AAPL` and `F` with their names and does
  not list `ZZZZ`. An inactive instrument is not listed either. Without a token the endpoint answers
  401. The read service (`query` profile) gives the same answer.
- **AC-5** — Given the instrument lookup returns `AAPL` and `ZZZZ`, and oms-core reports only
  `AAPL` as tradable, when the results are shown in order entry, then `AAPL` can be chosen and
  `ZZZZ` is marked *Not tradable* and cannot be chosen by click or Enter.
- **AC-6** — Given the instrument lookup returns results, and oms-core's instruments endpoint fails
  or cannot be reached, when the results are shown, then every result can be chosen, unmarked, and
  a notice says tradability could not be checked.
- **AC-7** — Given the change is done, when the knowledge base is checked, then the reference-data
  page describes the import (snapshot date, row counts, how a later refresh is done) and the split
  (the price service owns market data and search; oms-core decides what may be traded), the
  technical-debt register has an entry for the unsynced lists, and every module's verify commands
  pass, including the KB checkers.
- **AC-8** — Given an empty Postgres database (Testcontainers), when oms-core migrates on startup,
  then changelog 029 takes under 15 s, as measured by the integration test that checks AC-1.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-core, oms-ui, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-query-api.yml`: one new GET operation and its response model (additive). No Avro change. |
| Data (tables, migrations) | New changelog `029` and a data file of about 14.5k rows (about 0.8 MB), inserted into the existing `instrument` table. Additive; no schema change; rollback deletes the imported rows. |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui order entry calls the new endpoint. Other clients are unaffected; symbols accepted today stay accepted. |
| Knowledge base | `domain/model/reference-data.md`, `framework/query-engine.md` (endpoint list), `capabilities/functional-requirements/FR-002-validate-new-orders.md` (seed size), the order-entry UI spec page if it describes the lookup, `architecture/technical-debt/technical-debt-register.md` (new entry) |

## Open Questions

- [resolved] Which listing rows are imported? → assumption: all of them, stocks and ETFs (14,570
  in the 2026-12-14 snapshot), including the 6 unusual symbols such as `CAPTW(EXP20260807)` and
  `NYCB- PR-U`, stored exactly as the price service lists them, because the order rule matches
  exactly. The 32 symbols already in 027 keep their rows. `BTCUSD` stays, though it is not listed.
- [resolved] Can listing data from Alpha Vantage be committed to the repository? → assumption: yes.
  The requester asked for it, and the file only holds public listing facts (symbol, name, type,
  exchange, currency) that the price service already writes to disk. The approver should confirm.
- [resolved] Mark or filter non-tradable results? → assumption: mark them and refuse to choose
  them, so the trader sees why a known instrument is not offered. Cheap to change.
- [resolved] What does the UI do when oms-core cannot answer? → assumption: fail open (AC-6). The
  create is still checked by `instrument-known`, so failing open cannot let a bad order through.
- [resolved] Who may call the endpoint? → assumption: any authenticated caller. Instruments are
  not account data, so SPEC-0105 entitlements do not apply.
- [deferred] Ongoing sync between the two lists → safe to defer: the debt entry records it, and a
  later refresh is a new changeset with the same shape as 029.
- [deferred] Prices for imported instruments with no quote → safe to defer: the existing rules
  refuse unpriceable MARKET orders, and the simulator rejects unknown symbols. Nothing is accepted
  that should not be.
