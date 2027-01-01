# oms-price-service

**Prices and reference data for the other OMS services.** It searches instruments, quotes symbols,
and keeps end-of-day closes to fall back on. It is the only holder of the market data provider's
key (Alpha Vantage) and the only service that calls the provider.

| | |
| --- | --- |
| HTTP port | `8098` |
| API | Market Data API, `oms-contracts/src/main/openapi/oms-marketdata-api.yml` |
| Stack | Java 25, Spring Boot 4.1 (no database: files in a data directory) |
| Talks to | Alpha Vantage (optional) |
| Package | `org.omslab.price` |

## Purpose

Alpha Vantage's free key allows **25 requests a day and 5 a minute**. Before this service, oms-ui
and the exchange simulator each spent that quota through their own clients:

- every new search term cost a request;
- a symbol was quoted twice, once for the trader and once for the venue.

Once the quota ran out, only five hard-coded symbols were left. The price service owns the quota
instead:

- searches never reach the provider;
- every quote is cached;
- when no live price is available, a quote falls back to the last known close and says so.

Its callers:

| Caller | Uses it for |
| --- | --- |
| oms-ui | Instrument search and quotes in order entry, forwarded by the UI's server |
| oms-core | The reference price for pre-trade limits; no answer refuses the order (fail closed). Every hour, the whole instrument listing, to keep its tradable instruments in step |
| oms-exchange-simulator | The price market orders fill at. It falls back to its own static prices |

## Architecture

![oms-price-service architecture](docs/images/price-service-architecture.svg)

- **`MarketDataController`** and **`ReferenceDataController`** (the whole listing) implement the Market Data API
  generated from oms-contracts.
- **`PriceService`** answers a quote from the first source that can answer:
  1. **Cache.** The live answer of the last 15 minutes, "no quote" included.
  2. **Alpha Vantage.** One `GLOBAL_QUOTE` request if the budget allows (`source: ALPHA_VANTAGE`).
     The price is also kept as that day's close.
  3. **End-of-day store.** The latest close, with `asOf`, `previousClose`, `change` and a `notice`
     saying why it is not live (`source: END_OF_DAY`).
  4. **Nothing.** A 404 Problem+JSON.
- **`RequestBudget`** counts the service's own provider requests (by default 25 a day and 5 a
  minute) and keeps the count in `budget.txt`, so a restart neither spends the day again nor
  forgets a rate limit. A rate-limit answer from the provider counts as the rest of the day spent.
- **`InstrumentCatalog`** answers searches from the local instrument list, never from the provider.
  `ReferenceDataRefresher` replaces that list once a day with one `LISTING_STATUS` request: every
  active US listing, about 12,000 rows.
- **`EndOfDayStore`** merges three origins of closes. For each symbol the most recent date wins,
  and the seed never wins over the others:
  - the classpath seed;
  - CSVs the operator drops into `<data-dir>/eod/`;
  - closes learned from live quotes.

## Core features

- **Instrument search.** Case-insensitive. An exact symbol ranks first, then symbols that start with
  the query, then names that contain it. At most 25 results.
- **Quotes within a budget.** Concurrent cache misses for one symbol cost one request, and a blank
  or unlisted symbol costs none.
- **Honest fallbacks.** An end-of-day answer carries a notice: no key, budget spent, rate limited or
  unreachable. A seed close is labelled "demo price from the seed data, not a market close".
- **Operator-supplied closes.** Drop a CSV into `<data-dir>/eod/`. The service picks it up within a
  minute, no restart needed.
  - Format: `symbol,date,close[,previousClose[,currency]]` with ISO dates.
  - A malformed row is skipped and logged with its file and line.
  - `tools/stooq-eod` converts Stooq's downloads into this format.
- **Fast enough to fall back.** Provider calls give up after 1 s to connect and 2 s to read. That
  is below the simulator's 3 s read timeout, so a slow provider still leaves time to answer from
  the store.
- **The key stays secret.** It is never logged or returned, and provider messages that echo it are
  not passed on. `PriceServiceApiTest` checks both.
- **Observability.** Metrics `oms.price.requests{kind, source, outcome}` and
  `oms.price.provider.budget.remaining`. Traces, metrics and logs go over OTLP to Grafana Alloy.

## Run

With the rest of the stack, from the repository root:

```bash
(cd oms-price-service && ./gradlew bootJar)     # first: the image copies the jar
docker compose up -d --build price-service
```

In compose the service is `price-service`, with its data in the volume `price-data` (`/data`). To
supply closes: `docker cp closes.csv oms-price-service:/data/eod/`.

On the host:

```bash
./gradlew build          # tests included
./gradlew bootRun        # http://localhost:8098, data in ./data

curl 'http://localhost:8098/api/market-data/instruments?query=micro'
curl http://localhost:8098/api/market-data/quotes/MSFT
curl http://localhost:8098/api/market-data/instruments/listing   # 404 until a listing was downloaded
```

For live prices, set `ALPHAVANTAGE_API_KEY`. For compose, put it in the root `.env`, which passes it
to this service only. Without a key, quotes are end-of-day closes.

## Configuration

| Property | Env var | Default |
| --- | --- | --- |
| `server.port` | `SERVER_PORT` | `8098` |
| `oms.price.alpha-vantage.api-key` | `ALPHAVANTAGE_API_KEY` | none: quotes are end-of-day closes |
| `oms.price.alpha-vantage.base-url` | `ALPHAVANTAGE_BASE_URL` | `https://www.alphavantage.co` |
| `oms.price.budget.daily` | `PRICE_BUDGET_DAILY` | `25` |
| `oms.price.budget.per-minute` | `PRICE_BUDGET_PER_MINUTE` | `5` |
| `oms.price.budget.reset-zone` | — | `UTC` |
| `oms.price.quote-ttl` | — | `PT15M` |
| `oms.price.reference.refresh-interval` | — | `P1D` |
| `oms.price.data-dir` | `PRICE_DATA_DIR` | `./data` (`/data` in the container) |
| `oms.price.eod.reload-interval` | — | `PT1M` |
| OTLP export | `OTLP_EXPORT_ENABLED` / `OTLP_ENDPOINT` | `false` / `http://localhost:4318` |

## Further reading

- [Price service](../oms-knowledge-base/architecture/context/price-service.md): the full
  description, the choice of provider, the request budget and the end-of-day store
