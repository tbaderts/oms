---
type: Domain Concept
title: "Reference Data"
description: "The tradable instruments, the accounts and the pre-trade limits per account that oms-core checks a new order against: tables instrument, account and account_limit, filled and changed only by Liquibase changesets."
tags: [reference-data, instrument, account, pre-trade-limits, validation]
status: stable
updated: "2026-12-28T23:08:59Z"
entity: "Instrument, Account, AccountLimit"
generated: { by: claude-code/claude-opus-5-5, at: "2026-12-05T14:00:00Z" }
sources:
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/Instrument.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/Account.java"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/model/AccountLimit.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/028-account-limits.yaml"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/service/ReferenceDataService.java"
  - resource: "repo:oms-core/src/main/resources/db/changelog/027-reference-data.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/027-instruments.csv"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/027-accounts.csv"
  - resource: "repo:oms-core/src/main/resources/db/changelog/029-instrument-listing.yaml"
  - resource: "repo:oms-core/src/main/resources/db/changelog/data/029-instrument-listing.csv"
  - resource: "repo:oms-core/src/main/java/org/omslab/core/api/InstrumentQueryController.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/InstrumentListingMigrationIntegrationTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/model/ReferenceDataSeedTest.java"
  - resource: "repo:oms-core/src/test/java/org/omslab/core/integration/OrderValidationIntegrationTest.java"
---
# Reference Data

oms-core keeps three reference tables. A new order must name an active instrument and an active account, and the
account must have limits, or the create is refused
([FR-002](../../capabilities/functional-requirements/FR-002-validate-new-orders.md),
[FR-057](../../capabilities/functional-requirements/FR-057-enforce-pre-trade-limits.md)).

| Table | Key | Other columns | Entity | Order rule |
|---|---|---|---|---|
| `instrument` | `symbol` | `name`, `active` | `Instrument` | `instrument-known` |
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

The application only reads these tables, and there is no API or screen to maintain them. A new or deactivated
instrument or account is a **new Liquibase changeset**, never an edit of an applied one. The changesets also run on
the archive replica.

A new account needs its `account_limit` row in the same changeset. Without one, its orders are refused.

## Two instrument lists: tradable and priceable

The [price service](../../architecture/context/price-service.md) has an instrument list of its own, for another
question.

| | Price service `InstrumentCatalog` | oms-core `instrument` table |
|---|---|---|
| Answers | What can be searched and priced | What may be traded |
| Source | US listing of Alpha Vantage, downloaded daily | Liquibase changesets |

- **The lists are not synchronised.** This is TD-18 in the
  [technical debt register](../../architecture/technical-debt/technical-debt-register.md).
- **oms-core does not ask the price service whether a symbol exists**, so this check does not depend on it.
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

A later refresh of the listing is a new changeset with a new snapshot file. Tests that need an account or a limit of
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
