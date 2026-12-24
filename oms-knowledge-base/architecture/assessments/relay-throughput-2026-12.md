---
type: Assessment
title: "Relay Throughput (2026-12)"
description: "Published messages per second of the outbox relay on a backlog of 20,900 rows, before and after SPEC-0142 batches its reads and deletes, and the batch size chosen from it."
tags: [performance, outbox, relay, kafka, measurement]
status: stable
updated: "2026-12-24T17:00:00Z"
point_in_time: true
---
# Relay Throughput — December 2026

How fast the outbox relay publishes a backlog, before and after it reads a batch's snapshots and
executions in one query each and deletes the published rows in one statement (SPEC-0142, finding R-19
of the [architecture review](architecture-review-2026-12-16.md)).

**Finding in one line.** At the same batch size of 100 the relay is at least twice as fast (1,144 and
1,173 messages per second against 311 and 527), and the new default of 500 is the fastest size
measured (3,507).

## Results

Each run drains the same backlog of 20,900 rows five times. The rate is that of the median drain. The
runs are listed in the order they were made.

| Run | Batch size | Median seconds | Published messages/s | Slowest to fastest drain, messages/s |
|---|---|---|---|---|
| Before the change | 100 | 67.1 | **311** | 282 to 452 |
| After the change | 100 | 18.3 | **1,144** | 1,101 to 1,294 |
| After the change | 250 | 7.8 | **2,676** | 2,021 to 2,805 |
| After the change | 500 | 6.0 | **3,507** | 2,550 to 3,698 |
| After the change, repeated | 100 | 17.8 | **1,173** | 1,043 to 1,256 |
| Before the change, repeated | 100 | 39.7 | **527** | 485 to 596 |

No drain timed out. The default of `kafka.outbox.batch-size` (`OUTBOX_BATCH_SIZE`) is therefore 500.
`RelayThroughputRecordTest` holds it to the fastest recorded run, and holds the slowest run after the
change at size 100 to the fastest one before it.

**The index.** Changelog 030 over 100,000 events took 0.6 s, Liquibase's own start included
(`OrderEventIndexIntegrationTest#theIndexIsBuiltOverExistingEvents`). Writes to `order_events` wait
while the index is built. The time was taken on small test rows without a snapshot.

## How it was measured

`OutboxRelayThroughputRunnerTest` pauses the relay, applies 1,900 orders with an accept and three fills
each through the command dispatcher, which leaves 20,900 rows in the outbox, releases the relay and
times until the outbox is empty. It then puts the same rows back and drains them again. A smaller
backlog is drained first, so that every run measures warm code. PostgreSQL and Kafka run in
Testcontainers. The result files are next to this page in `relay-throughput-2026-12-reports/`; "before"
is the relay as it was, without the new index, measured with the same harness.

## How far to trust it

- **The machine is shared and its speed drifts.** It is a developer's machine with 4 processors, and the
  relay, the database, the broker and a desktop share it. The two runs before the change differ by
  a factor of 1.7. The pair at size 100 was therefore repeated in the opposite order. Take "at least
  twice as fast", not an exact ratio. The figures are not a capacity.
- **Sizes above 500 were not measured**, so 500 is the best of three and not a proven optimum.
- **A backlog of many small orders was measured, not one busy order.** The rows of one order tree are
  sent one after another, and a drain ends when its slowest order tree does. One busy tree in a
  batch therefore delays the next batch, and with it other orders, and a batch of 500 can hold
  more of its rows than a batch of 100. How long a message waits under such a load was not measured.
  If it matters, lower `OUTBOX_BATCH_SIZE`.
- **Kafka acknowledges fast here.** Behind a slower network the waiting for acknowledgements takes a
  larger share, and the gain is smaller.
- **The commit in the files** is the one the work started from. The change was not committed yet, which
  `treeClean: false` says; `code` tells the two versions apart.

A larger batch holds its rows locked, and its transaction open, until the whole batch is
acknowledged. The limit for that is 30 s (`kafka.outbox.drain-timeout-ms`).
