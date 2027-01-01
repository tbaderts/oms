# Changelog

What each release of OMSLab contains, newest first. Versions below 1.0 may change anything between
two releases. Each change in detail is a ticket in [specs/archive](specs/archive/).

## 0.1.0 — 2027-01-01

The first release: an order management system for securities trading that runs completely on one
machine, against a simulated venue.

### What it contains

- **Orders:** create, accept, reject, cancel and replace over REST or Kafka, with order rules. A new
  order is also checked against pre-trade limits per account. Day and session orders expire by a
  trading calendar per venue.
- **Executions:** fills, busts, whacks and corrections. A duplicate delivery has no second effect.
- **Event log:** every change of an order is stored as an event, from which its state at any version
  can be rebuilt in code. The events have an endpoint, the rebuilding has none.
- **Publication:** a transactional outbox sends orders and executions to Kafka in order. Messages
  that keep failing are parked and can be sent again.
- **Queries and streaming:** a search API, a read-only query service on a replica, and live updates
  over RSocket.
- **Admin tool:** blotters, order entry, and the operation of the outbox and of dead letters.
- **Simulated venue and prices:** an exchange simulator that fills market orders, and a price
  service with a market data provider or end-of-day closes.
- **Security:** sign-in through Keycloak, roles per command type, and account entitlements on order
  and execution reads.
- **Observability:** traces, metrics and logs in Grafana, with dashboards and alert rules.
- **Mission control:** load runs with latency charts, and scenarios against the running stack.

### Known limits

- It is not for live trading. The only venue is the simulator; there is no FIX connection to a real one.
- Commands over REST are checked for the caller's role, not for the account: a client system can change
  an order of any account. Commands that arrive over Kafka are not authenticated at all.
- Pre-trade limits are checked when an order is created, not when it is replaced. A replace can take
  an account past its limits.
- The local stack uses development passwords and connections without encryption, and nearly all its
  ports listen on every network interface. Run it only on a trusted network or behind a firewall.
- There is no backup, no restore procedure and no deployment beyond the local stack.
- Quotes, grouping of client orders, block allocation, booking and post-trade analytics are not built.
- APIs, events and the database schema may change without a migration. A new release can require an
  empty database.
- No container images or Maven artifacts are published. Build them from source, as the
  quick start in the README shows.

### For those who built an earlier state

- Each service's jar is now `build/libs/application.jar`, without the version in its name. Run
  `./gradlew bootJarAll` before you build the images.
