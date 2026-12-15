---
type: Domain Concept
title: "Reference Data"
description: "The instrument and account lists oms-core checks a new order against: tables instrument and account, seeded by Liquibase (instruments also imported once from the price service's listing), where only active rows are accepted."
tags: [reference-data, instrument, account, validation, entity]
status: draft
updated: "2026-12-14T13:00:00Z"
entity: "Instrument, Account, AccountLimit"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-05T14:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/Instrument.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/Account.java"
  - resource: "repo:oms-core/src/main/java/org/example/oms/model/AccountLimit.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/028-account-limits.yaml"
  - resource: "repo:oms-core/src/main/java/org/example/oms/service/ReferenceDataService.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/027-reference-data.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/027-instruments.csv"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/027-accounts.csv"
  - resource: "repo:oms-core/src/main/resources/db/changelog/029-instrument-listing.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/029-instrument-listing.csv"
  - resource: "repo:oms-core/src/main/java/org/example/oms/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/InstrumentListingMigrationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/model/ReferenceDataSeedTest.java"
  - resource: "repo:oms-core/src/test/java/org/example/oms/integration/OrderValidationIntegrationTest.java"
---
# Reference Data

oms-core keeps two reference lists (SPEC-0102). A new order's `symbol` must name an active
instrument and its `account` an active account, or the create is refused by the order rules
`instrument-known` and `account-known` (see [FR-002](../../capabilities/functional-requirements/FR-002-validate-new-orders.md)).

| Table | Key | Columns | Entity |
|---|---|---|---|
| `instrument` | `symbol` (primary key `pk_instrument`) | `name`, `active` (not null, default true) | `Instrument` |
| `account` | `account_id` (primary key `pk_account`) | `name`, `active` (not null, default true) | `Account` |

- **Active.** Only a row with `active = true` is accepted. An inactive row is refused exactly like a
  missing one: `Unknown or inactive instrument: <symbol>` / `Unknown or inactive account: <account>`.
  Matching is exact and case-sensitive.
- **Read-only to the application.** `ReferenceDataService` answers `isActiveInstrument` and
  `isActiveAccount` with one primary-key query each, uncached. There is no API or UI to maintain the
  lists: a new instrument or account, or a deactivation, is a **new Liquibase changeset**, never an
  edit of changelog `027-reference-data.yaml`.
- **No foreign key from `orders`.** The check belongs to order creation, not to the schema: stored
  orders may name values that were never seeded, and placed market orders inherit the client
  order's already-checked values.
- **Replica.** The changelog has no context, so the archive replica gets the tables and rows from it
  too; they are not in the `oms_history` publication.
- **Only `symbol`.** `securityId` is not checked: there is no symbology mapping.
- **Readable through the query API** (SPEC-0123): `GET /api/query/instruments?symbols=…` returns
  which of the given symbols are active instruments. oms-ui uses it to mark lookup results oms-core
  would refuse (see [Order Entry](../../ui/order-entry.md)).

## Two instrument lists, on purpose

The [price service](../../architecture/context/price-service.md) and oms-core each keep an
instrument list, and they answer different questions (SPEC-0123):

| | Price service `InstrumentCatalog` | oms-core `instrument` table |
|---|---|---|
| Answers | what can be **searched and priced** (market data) | what may be **traded**: the order rule `instrument-known` |
| Source | Alpha Vantage `LISTING_STATUS`, downloaded daily | Liquibase changesets only |
| Changes | by itself, every day | only with a new changeset |

oms-core does not ask the price service at order time, so order entry does not depend on it being up.
The lists are not synchronised; that debt is **TD-18** in the
[technical debt register](../../architecture/technical-debt/technical-debt-register.md).

**Tradable does not mean priceable.** An imported instrument with no quote or close still cannot take
a MARKET order (`reference-price-available`, [FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md)),
and the exchange simulator rejects a symbol it cannot price.

## The seed and the listing import

**The listing import (changelog `029-instrument-listing.yaml`, SPEC-0123).**
- The price service's downloaded listing of 2026-12-14 is committed verbatim as
  `data/029-instrument-listing.csv`: 14,570 US stocks and ETFs, as `symbol,name,type,region,currency`.
- 029 loads it into a staging table, inserts every symbol `instrument` does not hold yet as active
  (`ON CONFLICT DO NOTHING`), and drops the staging table. It runs once, on the primary and on the
  replica.
- The 33 seeded rows keep their names. 32 of them are in the listing; `BTCUSD` is not.
- That makes 14,571 instruments.
- Only `symbol` and `name` are kept. `type`, `region` and `currency` stay with the price service.
- Symbols are stored exactly as listed, unusual ones included (`CAPTW(EXP20260807)`, `NYCB- PR-U`).
- On an empty database it takes a few seconds; `InstrumentListingMigrationIntegrationTest` bounds it
  at 15 s.
- **A later refresh is a new changeset** of the same shape, with a new snapshot file. 029 is never
  edited. Its rollback deletes every instrument except the 33 seeded symbols.

**The 027 seed** covers every value the repository's own clients send, so they keep working:

- **Instruments (33):** AAPL, MSFT, IBM, NVDA, INTC, ORCL, BTCUSD and the order generator's
  30 US equities (ADBE … XOM).
- **Accounts:** `ACC-SMOKE` (the lgtm and query-service smoke scripts, and the oms-ui browser e2e
  journey of SPEC-0110), `ACC-PERF` (instrumentation-overhead.ps1), `load-account` (the SPEC-0101
  load suite), `replay-account`, `mc-account` (mission-control), `golden-account`, `test-account`
  (the OpenAPI example), `account-01` … `account-10` (order generator, API templates), and the test
  accounts `A1`, `ACC`, `ACC-1`, `ACC-2`, `ACCT-1` and `ACC-<name>` used by oms-core's tests.

`ReferenceDataSeedTest` pins the values used outside CI, so removing one fails the build. It also
checks that the listing snapshot is well formed (five fields, no duplicate or comma in a symbol) and
holds none of the tests' unknown or inactive symbols (`ZZZZ`, `ZZZI`, `ZZZQ`). A test
that needs an account unique to its run registers it first (`ReferenceDataFixtures.activeAccount`).

## Pre-trade limits

Since SPEC-0103 every account also needs a row in `account_limit` (changelog `028-account-limits.yaml`,
entity `AccountLimit`), or its orders are refused
([FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md)):

| Column | Type | Meaning |
|---|---|---|
| `account` | `varchar(255)`, primary key `pk_account_limit`, foreign key `fk_account_limit_account` → `account(account_id)` | the account |
| `max_order_qty` | `numeric(18,8)` | largest `orderQty` of one order |
| `max_order_notional` | `numeric(28,8)` | largest `orderQty × check price` of one order |
| `max_open_exposure` | `numeric(28,8)` | largest open exposure, the new order included |
| `currency` | `varchar(3)` | currency of the two amounts |

- All values positive (`ck_account_limit_positive`) and not null.
- **Seed:** every account of the reference data gets the same generous USD limits: order quantity
  10,000,000, order notional 1,000,000,000 and open exposure 10,000,000,000,000. The repository's
  tests, scripts, UI journey and load suite stay far below them.
- **A new account needs its own limit row**, in the same new changeset that adds it; without one
  its orders are refused (fail closed). `ReferenceDataFixtures.activeAccount` gives a test account
  the seed's limits; `accountWithLimits` and `accountWithoutLimits` set others.
- Read-only to the application, like the lists above. The exposure check locks the account's row
  (`SELECT … FOR UPDATE`) to serialise creates for one account.
- `orders(account, state)` is indexed (`idx_orders_account_state`) for the exposure sum.
