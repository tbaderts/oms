---
type: Domain Concept
title: "Reference Data"
description: "The tradable instruments, the accounts and the pre-trade limits per account that oms-core checks a new order against: tables instrument, account and account_limit, how the instruments follow the price service's listing, and how to change each table."
tags: [reference-data, instrument, account, pre-trade-limits, validation]
status: stable
updated: "2026-12-30T21:45:32Z"
entity: "Instrument, Account, AccountLimit"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-05T14:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/Instrument.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/Account.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/AccountLimit.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/028-account-limits.yaml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ReferenceDataService.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/instrument/InstrumentSync.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/036-instrument-sync.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/027-reference-data.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/027-instruments.csv"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/027-accounts.csv"
  - resource: "repo:oms-core/src/main/resources/db/changelog/029-instrument-listing.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/029-instrument-listing.csv"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentListingMigrationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentSyncIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentReplicationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/model/ReferenceDataSeedTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderValidationIntegrationTest.java"
relations:
  specifies: [/capabilities/market-and-reference-data.md, /capabilities/order-capture.md]
---
# Reference Data

oms-core keeps three reference tables. A new order must name an active instrument and an active account, and the
account must have limits, or the create is refused
([FR-002](../../capabilities/functional-requirements/FR-002-validate-new-orders.md),
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md)).

| Table | Key | Other columns | Entity | Order rule |
|---|---|---|---|---|
| `instrument` | `symbol` | `name`, `active`; `listed` and `delisted_at` for the sync | `Instrument` | `instrument-known` |
| `account` | `account_id` | `name`, `active` | `Account` | `account-known` |
| `account_limit` | `account` (foreign key to `account`) | the limits, below | `AccountLimit` | `account-has-limits` |

## How instruments and accounts are checked

- **Only active rows count.** An inactive row is refused like a missing one:
  `Unknown or inactive instrument: <symbol>`. Matching is exact and case-sensitive.
- **`ReferenceDataService` asks the database** for every order; nothing is cached.
- **Checked at creation only.** `orders` has no foreign key to these tables, and a placed market order inherits
  the client order's values.
- **Only `symbol` is checked.** `securityId` is not, because there is no symbology mapping.
- **Readable:** `GET /api/query/instruments?symbols=…` returns which of the given symbols are active. oms-ui uses it
  to mark search results that oms-core would refuse ([Order Entry](../../ui/order-entry.md)).

## Changing reference data

There is no API or screen to maintain these tables. The sync below changes `instrument`. Every other change is a
**new Liquibase changeset**, never an edit of an applied one.

**Accounts and limits.** The changesets also run on the archive replica. A new account needs its `account_limit` row in the same changeset. Without one, its orders are refused.

**Instruments.** The sync leaves an operator's decisions alone:
- **Add one that is not in the listing:** insert it with `active = true`. `listed` is false by default, so the sync
  never deactivates it.
- **Stop trading in a listed one:** set `active = false` and `delisted_at = null`. The sync reactivates only rows
  that have a `delisted_at`, which it sets itself.
- **Keep trading in one that the sync deactivated:** set `active = true`, `listed = false` and `delisted_at = null` on
  the existing row. With `listed` still true, the next run deactivates it again.
- **Such a changeset needs `context: primary`.** The replica receives the rows by replication. Run there too, an
  insert would conflict with the replicated row, and that stops replication of the order history as well.

## The instrument sync

`InstrumentSync` compares the whole [listing of the price service](../interfaces/market-data-api.md) with the
`instrument` table, a minute after the start and then every hour, on the scheduler leader. In one transaction it
- adds listed symbols that the table does not have;
- deactivates active rows that came from the listing (`listed`) and are no longer in it, and sets `delisted_at`;
- reactivates the rows it deactivated once they are listed again, with the name from the listing, because an exchange
  can give a symbol to another company.

Orders that already exist are not touched, and a client order for a delisted symbol can still be placed at the venue.

**A run that finds something wrong changes nothing**, and the next run tries again:

| Outcome | Meaning |
|---|---|
| `NO_LISTING` | The price service has only its seed, for example because it has no provider key |
| `UNAVAILABLE` | The price service gave no usable answer |
| `STALE` | The listing was downloaded more than seven days ago (`OMS_INSTRUMENT_SYNC_MAX_LISTING_AGE`). The price service serves its last download for as long as it has no newer one; an old list would deactivate symbols listed since |
| `REFUSED` | The listing is empty, or it would deactivate more than 10 % of the active listed instruments. It is then more likely broken than true, so its new symbols are not added either |
| `FAILED` | A database error; the run was rolled back |

**After a refusal**, compare the two numbers of the WARN line `[instrument-sync] refused the listing` with the
listing. If that many instruments really were delisted, for example because oms-core did not run for months, start it once
with a higher `OMS_INSTRUMENT_SYNC_MAX_DEACTIVATED_SHARE`, and then set it back. The settings are in the README of
oms-core.

**The archive replica** receives `symbol`, `name` and `active` through the publication `oms_history`, so the query
service gives the same answer. When the subscription is about to copy the table, oms-core empties the replica's old rows
first (`ReplicaSchema`), also when an earlier copy failed on them. If the replica cannot subscribe at that start, the query service lists no instruments until
oms-core starts again. Orders are checked on the primary and are not affected.

**After a rollback to `before-036-instrument-sync`**, the instruments that the sync had deactivated are active again.
Such a rollback also brings back the table that changelog 038 dropped, so **roll back the replica first**
([Dropping a replicated table](../../architecture/concepts/retention-and-archive.md#dropping-a-replicated-table)). The
symbols that the sync had added then count as an operator's, so they stay active when they are delisted. Mark them again with
`UPDATE instrument SET listed = true WHERE symbol IN (…)`.

**If the replica's instruments differ from the primary's**, let them be copied again. This can happen when someone changed
instruments between a rollback and the second upgrade while the replica was unreachable. It touches no order history:
1. on the primary: `ALTER PUBLICATION oms_history DROP TABLE instrument`;
2. on the replica: `ALTER SUBSCRIPTION <name> REFRESH PUBLICATION`;
3. on the primary: `ALTER PUBLICATION oms_history ADD TABLE instrument (symbol, name, active)`;
4. restart oms-core, which empties the replica's table and has it copied.

## Two instrument lists: tradable and priceable

The [price service](../../architecture/context/price-service.md) has an instrument list of its own, for another
question.

| | Price service `InstrumentCatalog` | oms-core `instrument` table |
|---|---|---|
| Answers | What can be searched and priced | What may be traded |
| Source | US listing of Alpha Vantage, downloaded daily | That listing, applied every hour, and Liquibase changesets |

- **They differ on purpose** in the instruments that a changeset added or deactivated, and for up to an hour after a
  download.
- **oms-core does not ask the price service during order entry whether a symbol exists**, so this check does not
  depend on it.
- **Tradable does not mean priceable.** A MARKET order for an instrument without a price is refused by the rule
  `reference-price-available`, and the exchange simulator rejects a symbol that it cannot price.

## Where the rows come from

- **Changelog 027** seeds 33 instruments and the accounts that the repository's tests, scripts and tools use.
  `ReferenceDataSeedTest` fails when an instrument is removed, or one of the 20 accounts that it lists. The other
  accounts are not checked.
- **Changelog 029** adds the US listing of 2026-12-14 from `data/029-instrument-listing.csv`: 14,570 stocks and ETFs.
  It adds only missing symbols, so 32 seeded ones keep their names. That makes 14,571 instruments. `BTCUSD` is
  the seeded one that the listing does not have.
- **Changelog 028** gives every account the same generous limits in USD: 10,000,000 per order quantity,
  1,000,000,000 per order notional, 10,000,000,000,000 open exposure.

- **Changelog 036** marks the symbols of 029's listing as `listed`; from then on, the sync keeps them current. `BTCUSD`
  and anything an operator added stay unmarked.

Tests that need an account or a limit of
their own create it with `ReferenceDataFixtures`.

## Pre-trade limits per account

The limits stop an order that is too large (a fat-finger check) and cap an account's open risk.

| Column of `account_limit` | Type | Meaning |
|---|---|---|
| `max_order_qty` | `numeric(18,8)` | Largest `orderQty` of one order |
| `max_order_notional` | `numeric(28,8)` | Largest `orderQty` × check price of one order |
| `max_open_exposure` | `numeric(28,8)` | Largest open exposure, the new order included |
| `currency` | `varchar(3)` | Currency of the two amounts |

All values are required and positive. The exposure check locks the account's limit row, so creates for one account
run one after the other. The rules and the check price are in
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md).

## Related

[Order](order.md), [Order Capture](../../capabilities/order-capture.md), [Glossary](glossary.md)
