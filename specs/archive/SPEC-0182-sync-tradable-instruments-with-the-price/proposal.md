# Proposal — SPEC-0182: Sync tradable instruments with the price service

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

oms-core accepts a new order only for an active row of its `instrument` table (order rule
`instrument-known`). That table was filled once, by changelog 029, from the price service's US
listing of 2026-12-14 (SPEC-0123). The price service downloads the listing again every day, but
nothing carries the changes over. This is TD-18 in the technical debt register.

- **Newly listed symbols cannot be traded.** Order entry finds them, because search uses the price
  service's list, and marks them *Not tradable*. Each one needs a Liquibase changeset and a release.
- **Delisted symbols stay tradable.** The OMS accepts the order, and it fails later at the venue.

The gap grows with every trading day. If nothing is done, someone has to commit a new snapshot by
hand at regular intervals. Related pages: `domain/model/reference-data.md`,
`architecture/context/price-service.md`, FR-002.

**Today's behaviour that the change must respect**

- Without a provider key, or before its first download, the price service has only a seed of five
  symbols. Read as a listing, it would deactivate nearly everything.
- `BTCUSD` is tradable on purpose but is not in the US listing.
- The read-only query service (`oms-query`) answers `GET /api/query/instruments` from the archive
  replica. The replica fills `instrument` from the changelog and receives no later changes to it.

## What Changes

- **The price service offers its whole downloaded listing** through a new read-only operation of the
  market data API, with the time it was downloaded. While it has only its seed, it says that no
  listing is available.
- **oms-core applies the listing to its tradable instruments**, shortly after start and then every
  hour, on one instance only:
  - a listed symbol it does not know is added as active;
  - an active instrument that came from the listing and is no longer in it is deactivated, never
    deleted;
  - an instrument that the sync deactivated becomes active again when it is listed again, with the
    name from the listing, because exchanges reuse symbols.
- **Orders follow the table, as today.** A new order for an added symbol passes `instrument-known`;
  one for a deactivated symbol is refused with `Unknown or inactive instrument: <symbol>`.
- **The sync leaves an operator's decisions alone.** It never deactivates an instrument that did not
  come from the listing (`BTCUSD`), and never reactivates one that a changeset deactivated.
- **A safety limit.** A listing that would deactivate more than 10 % of the active listed instruments
  is not applied at all. The limit is a setting. The run is logged at WARN and counted.
- **An old listing is not applied.** The price service keeps its last download on disk and serves it
  for as long as it has nothing newer. A listing older than seven days changes nothing; it is logged at
  WARN and counted. The age is a setting.
- **The query service gives the same answer as oms-core**, because the changes reach the replica.
- **New metrics** show each run's outcome and the age of the listing last applied. The OMS Overview
  dashboard shows both.

No breaking change: the contract change is additive, and order commands and their errors stay as
they are.

## Scope

### In scope

- The listing operation in `oms-marketdata-api.yml` and its implementation in oms-price-service.
- The scheduled sync in oms-core, its settings, its safety limit and its metrics.
- Two panels on the OMS Overview dashboard, one per metric. An existing test requires every metric to
  be on a dashboard.
- The schema change that records where an instrument came from and that the sync deactivated it.
- Replication of `instrument` to the archive replica, for new and existing installations.
- The knowledge base pages under Impact; TD-18 leaves the open entries of the technical debt register.

### Out of scope

- **Orders that already exist when their symbol is delisted.** They are not cancelled, and a client
  order can still be replaced and placed: `instrument-known` checks only order creation, and this
  ticket does not add the check elsewhere.
- **Prices.** Tradable still does not mean priceable: a MARKET order needs a reference price, and the
  simulator rejects a symbol that it cannot price.
- A Kafka reference-data topic, and pushing changes within seconds. The listing changes once a day.
- An API or UI to maintain instruments, and further attributes in oms-core (`type`, `region`,
  `currency`).
- Accounts and account limits.
- Alert rules for the new metrics.
- Any change to how or when the price service downloads the listing.

## Acceptance Criteria

- **AC-1** — Given the price service has a downloaded listing, when a client requests the whole
  listing, then it gets every instrument with symbol and name, and the time of the download. Given it
  has only its seed, then the answer is 404 Problem+JSON and holds no instruments. Neither request
  asks the provider.
- **AC-2** — Given a listing with a symbol that oms-core does not have, when the sync runs, then the
  symbol is an active instrument with the listing's name, `GET /api/query/instruments` returns it,
  and an order create for it is not refused by `instrument-known`.
- **AC-3** — Given an active instrument that came from the listing, when the sync applies a listing
  without it, then its row is kept as inactive, `GET /api/query/instruments` no longer returns it, and
  an order create for it is refused with 400 `Unknown or inactive instrument: <symbol>`. An open
  order for that symbol stays unchanged.
- **AC-4** — Given an instrument that the sync deactivated, when a later listing contains it again,
  then the sync makes it active with that listing's name.
- **AC-5** — Given `BTCUSD`, which is not in the listing, and a listed instrument that a changeset
  deactivated, when the sync runs, then `BTCUSD` stays active and the other one stays inactive.
- **AC-6** — Given the price service cannot be reached, answers with an error or an unreadable body,
  or has only its seed, when the sync runs, then no row of `instrument` changes, oms-core keeps
  accepting orders, the outcome is counted, and the next run tries again.
- **AC-7** — Given a listing that would deactivate more than the configured share (default 10 %) of
  the active listed instruments, when the sync runs, then no row changes, nothing is added either, a
  WARN names both numbers, and the outcome is counted as refused. An empty listing is refused too.
- **AC-8** — Given the same listing again, when the sync runs, then it writes no row. Given two
  oms-core instances, only the scheduler leader runs the sync.
- **AC-9** — Given the archive replica is on, when the sync adds one instrument and deactivates
  another on the primary, then the replica shows both changes within 10 s. This holds for a new
  installation and for one whose replica already holds the instruments of changelogs 027 and 029, and
  order history keeps replicating in both.
- **AC-10** — Given the full 14,570-row listing, when the sync applies it to an empty `instrument`
  table in the integration test, then the run takes under 15 s. A run that changes nothing takes
  under 5 s.
- **AC-11** — Given the change is done, when the knowledge base is checked, then the reference data
  page describes the sync, its safety limit and how to change an instrument by changeset from now on,
  the technical debt register no longer lists TD-18 as open debt, and the knowledge base checkers pass.
- **AC-12** — Given the provisioned dashboards, when their queries are compared with the registered
  metrics, then OMS Overview queries both the outcomes of the sync's runs and the age of the listing.
- **AC-13** — Given a listing that was downloaded longer ago than the configured maximum age (default
  seven days), when the sync runs, then no row changes, a WARN names the download time and the setting,
  and the outcome is counted as stale.
- **AC-14** — Given an installation with an active instrument that an operator added and that is not in
  the listing of changelog 029, when it is upgraded and the sync runs, then that instrument stays active.
- **AC-15** — Given an upgraded installation whose sync deactivated an instrument, when the upgrade is
  rolled back, then the instrument is active again. When it is then upgraded again, whether or not the
  replica was rolled back too, the replica holds the same instruments as the primary and receives later
  changes.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-contracts, oms-price-service, oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | `oms-marketdata-api.yml`: one new operation and its response schema, additive. No Avro change |
| Data (tables, migrations) | A new changelog: `instrument` gets its origin and the sync's deactivation, filled for existing rows; `instrument` joins the publication `oms_history`; the replica's own copy of the rows is replaced by the replicated one |
| Dashboards | `oms-overview.json`: two new panels; the Services row moves down |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | oms-ui needs no change: order entry already asks which symbols are tradable. During the first start after the upgrade, the query service can briefly return no instruments while the replica copies the table |
| Knowledge base | `domain/model/reference-data.md`, `architecture/context/price-service.md`, `domain/interfaces/market-data-api.md`, FR-002, `capabilities/market-and-reference-data.md` and FR-089 (both new with SPEC-0184), `infrastructure/observability.md`, `architecture/technical-debt/technical-debt-register.md`, `log.md`; others that call the lists unsynchronised, if a search finds any |

## Open Questions

- [resolved] How old may a listing be? → assumption: seven days. The price service downloads daily, so
  a week covers a long outage of the provider, and refusing an old listing changes nothing.
- [resolved] Scheduled pull or a Kafka topic? → assumption: a scheduled pull over HTTP. The listing
  changes once a day, oms-core already calls the price service, and the price service has no Kafka
  connection today.
- [resolved] Does one missing listing entry mean delisted? → assumption: yes. If the provider left a
  symbol out by mistake, the next listing that has it makes it tradable again.
- [resolved] Which safety limit? → assumption: 10 %, about 1,450 instruments. It stops a truncated
  listing, but lets a normal period of delistings through. After a long outage, or on a new
  installation long after the 029 snapshot, an operator may have to raise it for one run.
- [resolved] Should placing a market order for a client order also be refused once the symbol is
  delisted? → assumption: not in this ticket. It would change the rules for existing orders, and the
  venue still refuses such an order. The approver should confirm this, because the goal can be read
  to include it.
