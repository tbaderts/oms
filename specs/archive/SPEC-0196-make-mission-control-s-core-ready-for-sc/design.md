# Design — SPEC-0196: Make mission-control's core ready for scenario tests

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All paths are under `mission-control/src/` unless they start with another folder.

- **Snapshots.** `RunEngine.snapshot()` (`server/run/RunEngine.ts`) builds the whole report again on every call: it
  sorts the lateness of all sends (`LoadGenerator.result`), all samples (`OrderTracker.deltaStats`), all values of the
  five figures (`RunStats.figureStats`) and the values of every second (`RunStats.series`). `/mc/runs/:id/stream` calls it
  once a second per open browser, and `/mc/runs` and `/mc/runs/:id` call it on request. `LoadGenerator` sends from a 5 ms
  interval on the same thread.
- **Failures.** `RunEngine.drive()` catches every error, logs it and clears the active run. The stream then sends
  `done` with `null`, which `useRunStream` (`ui/api.ts`) cannot tell from "not done yet".
- **Subscribe.** `KafkaEventSource.start` resolves on kafkajs's `GROUP_JOIN`. kafkajs 2.2.4 looks up the latest offsets
  only in the fetch loop that starts after it (`offsetManager.resolveOffsets`).
- **Reader and client.** `RecordDecoder` turns a record into a `TrackerEvent` and drops the rest. `OmsClient.create`
  is the only command, sent with one token for the client `oms-dev-tools`.
- **Layers.** `ai/routes.ts` and `ai/tools.ts` import from `api/routes.ts`; `config.ts` imports from
  `run/StackFigures.ts`.
- **Old design.** `tools/docs-check/test/repo.test.mjs` requires `mission-control/docs/*.md` and the README's links to them.

Closest examples: SPEC-0144, which last extended the run report, and `test/repo/*.test.ts` for tests that read files.
Pages read: `tools/mission-control.md`, `domain/interfaces/command-api.md` (roles), `delivery/testing.md`.

## Approach

```mermaid
flowchart LR
    G[LoadGenerator] --> L[live counters]
    T[OrderTracker] --> L
    T --> S[all samples]
    L -->|every second| V[live snapshot]
    S -->|once, at the end| F[final report]
```

### 1. Live snapshots (AC-1, AC-2)

A live snapshot reads counters that are kept up to date with every event. The final report is still computed from all
samples, by today's code, once.

- **`LiveStats`** (new, `server/run/LiveStats.ts`): `record(value)` and `stats(): FigureStats`. It counts values in fine
  buckets, each 2 % wider than the one before, and in the display buckets `HISTOGRAM_BOUNDS`. Count, maximum and
  histogram are exact. A percentile is the upper bound of its fine bucket, at most the maximum, so it is up to 2 % high.
  Values below 0.01 ms share one bucket. The largest fine bucket ends at 700 s, longer than the longest run.
- **`RunStats`**: `recordFigure` also records into one `LiveStats` per figure; new `liveFigureStats()`. `series()` keeps
  the finished point of each second and computes a point again only after a new value for that second.
- **`OrderTracker`**: keeps the state counts and the rejected orders up to date when `lastState` changes, also when
  `markError` clears it. A delta is recorded live when it is first set, through `toStats`, so an order whose create
  fails adds nothing. New `live()` returns state counts, rejected orders and delta statistics.
- **`LoadGenerator`**: `result()` becomes `result(live = false)`; live, the p99 lateness comes from a `LiveStats`.
- **`RunEngine`**: `summary(run)` uses the live values while the status is `RUNNING` or `DRAINING`. When the run ends it
  computes the final summary once and keeps it, so snapshots taken during the wait for the stack figures cost nothing.
- **Long lists.** A live snapshot carries at most the first 100 create errors and rejected orders. The new field
  `issues` always has the full numbers, and the UI shows those.
- The live view says that its percentiles are approximate until the run ends.

### 2. Failed runs (AC-3)

- When `drive()` catches an error, the run gets the status `FAILED`, `endedAt` and `failure` (the message). It is logged
  as today.
- The engine keeps the last 10 failed runs in memory, without samples: a run that failed because it could not be stored
  cannot be read from disk. They are gone after a restart.
- `GET /mc/runs` lists them, and hides the unreadable folder that a half-finished save leaves for the same id.
  `GET /mc/runs/:id` and the stream's `done` return them. `GET /mc/runs/:id/samples` answers 404.
- `useRunStream` returns `ended` next to `final`, and `App` leaves the live view on `ended`. A result that cannot be
  loaded shows the error instead of "Loading run…" for ever. `RunResult` shows the reason.
- `scripts/e2e-run.mjs`, `scripts/write-cost-db.mjs` and `scripts/target-run.mjs` stop on `FAILED` and exit non-zero with
  the reason. Without that, `target-run.mjs` would report a fault of Mission Control as a rate that the OMS cannot hold.
- Reading the stack figures stays as it is: its failure leaves a stored, `COMPLETED` run.

### 3. Kafka reader (AC-4, AC-5)

- **`KafkaRecord`** (`server/kafka/EventConsumer.ts`) is what an `EventSource` delivers. See Contract Changes.
- **`RecordDecoder.decode(message)`** decodes a record of any topic. The subscription decides which topics are read.
- **`toTrackerEvent(record, topics)`** moves to `server/run/trackerEvents.ts`. `RunEngine` calls it, so `OrderTracker` does not
  change for this.
- **`KafkaEventSource.start`** reads the end offset of every partition with the admin client, then joins, and seeks to
  those offsets inside the first `GROUP_JOIN` event. kafkajs emits it synchronously before it fetches, so nothing can
  be skipped. The consumer keeps its own position per partition, seeks to it at every later join, after a rebalance,
  and commits nothing, because kafkajs loses a seek whose commit fails. If the offsets cannot be read, the start fails and
  the run is refused, as with a join that times out.
- `KafkaOptions` takes an optional `kafka` for tests.

### 4. OMS client (AC-6)

- **`OmsClient.send(command, role = 'client')`** posts any command and returns the answer. `create` uses it.
- **Tokens.** `OmsClient` takes one `ClientCredentialsTokens` per role. `roleTokens(env)` builds them:

  | Role | Client id | Secret | Default |
  |---|---|---|---|
  | `client` | `OMS_DEV_TOOLS_CLIENT_ID` | `OMS_DEV_TOOLS_CLIENT_SECRET` | `oms-dev-tools` / `dev-tools-secret` |
  | `venue` | `OMS_VENUE_DEV_CLIENT_ID` | `OMS_VENUE_DEV_SECRET` | `oms-venue-dev` / `dev-venue-secret` |
  | `ops` | `OMS_OPS_DEV_CLIENT_ID` | `OMS_OPS_DEV_SECRET` | `oms-ops-dev` / `dev-ops-secret` |

  The secrets' names are those that compose and the scripts use today. A token is fetched on first use, so a load run
  still asks for one only.

### 5. Layers (AC-7)

A file may import from its own layer's folder and from lower layers.

| Layer | Files |
|---|---|
| 5 | `server/index.ts` |
| 4 | `server/api/`, `server/ai/` (not from each other) |
| 3 | `server/run/` |
| 2 | `server/kafka/`, `server/oms/` |
| 1 | `server/*.ts` other than `index.ts` |
| 0 | `shared/` |

`ui/` may import only from `ui/` and `shared/`. To get there, `problem` moves to `server/http.ts`, `sortSamples` to
`server/run/samples.ts`, and the two defaults of `StackFigures.ts` to `config.ts`.

### 6. Old design documents (AC-8)

Delete `mission-control/docs/` and the README's "Design history". The test in `tools/docs-check` then asserts that the folder is gone.

## Contract Changes

No OpenAPI or Avro change. Mission Control's own types, all additive for its UI:

```ts
// shared/types.ts
type RunStatus = 'PREFLIGHT' | 'RUNNING' | 'DRAINING' | 'COMPLETED' | 'STOPPED' | 'REFUSED' | 'FAILED';
interface RunSummary {
  // …
  /** Why the run ended as FAILED. */
  failure?: string;
  /** Full numbers; a live snapshot lists at most the first 100 of each. Absent in runs stored before SPEC-0196. */
  issues?: { createErrors: number; rejected: number; incomplete: number };
}

// server/kafka/EventConsumer.ts
interface KafkaRecord {
  topic: string;
  partition: number;
  offset: string;
  key: string | null;
  /** Every value of a header, in order. */
  headers: Record<string, string[]>;
  /** The decoded record with all its fields. */
  value: Record<string, unknown>;
}
interface EventSource {
  /** Once resolved, every record published from then on is delivered, and none that was there before start. */
  start(groupId: string, onRecord: (record: KafkaRecord) => void): Promise<void>;
  stop(): Promise<void>;
  readonly decodeErrors: number;
}

// server/oms/OmsClient.ts
type OmsRole = 'client' | 'venue' | 'ops';
/** status is null when no HTTP answer came; error says why. */
interface CommandResponse { status: number | null; body: unknown; error?: string }
send(command: { type: string; [field: string]: unknown }, role?: OmsRole): Promise<CommandResponse>;
```

## Data & Persistence

No database change. `run.json` keeps `formatVersion` 1: the new fields are optional, so stored runs stay readable, and an
older Mission Control ignores them. `FAILED` runs are not written to disk.

## Events & Messaging

Mission Control only reads. Delivery stays at least once, and `OrderTracker` drops repeats as before. Each run
has its own consumer group, which commits no offsets.

## Domain, State & Orchestration

A run goes `RUNNING → DRAINING → COMPLETED`, or to `STOPPED` on request, or from any of them to `FAILED` on an error.
`FAILED` frees the slot at once. API errors stay Problem+JSON through `problem()`. `send` never throws; a refusal is an
answer like any other, with its status and body.

## Alternatives & Decisions

- **Live counters next to the exact report** — chosen. Rejected: a worker thread for the statistics, because every
  event would have to be copied to it and the UI does not need exact live values; and taking snapshots less often,
  because one of 2.7 s still stops the sending.
- **Own bucket counter** — chosen over a histogram library such as HdrHistogram: about 40 lines, no dependency.
- **Seek at the join** — chosen over `admin.setOffsets`, which starts and stops a hidden consumer per topic, and over a
  fixed pause after the join, which only makes the gap less likely.
- **Failed runs in memory** — chosen over a second storage folder, which would probably fail for the same reason.
- **One-run lock unchanged** — as the proposal resolved: SPEC-0197 runs in its own process and asks `/mc/health`.
- **Layer rule as a small test** — chosen over an ESLint plugin; mission-control has no linter today.
- **No trader role** — `OrderPlaceCmd` needs `oms-trader`, which no development client holds. SPEC-0197 leaves it out too.
- **Changed during implementation: a slow round of 7 snapshots is measured again, up to five rounds**, because another
  program's load (a full Gradle build of another session) raised one round's median from 3 ms to 26 ms. The measure is
  still the wall time of AC-1; the code before this ticket needs about 900 ms and fails every round.
- **Changed during implementation: the pure statistics functions moved from `RunStats.ts` to `run/stats.ts`**, because
  `RunStats` and `LiveStats` would otherwise import each other.
- **Changed after the code review:** `target-run.mjs` stops on a failed run; the consumer keeps its own position instead
  of committing offsets; and the generator-limited flag counts the sends in time, so that the live and the final
  report agree.
- **Changed after the acceptance review:** each second of the series is computed when the next one begins, not at the
  first snapshot; and a run shows `COMPLETED` or `STOPPED` only once it is stored, `DRAINING` or `RUNNING` until then.
- **No new dependency.** One build change: `npm test` runs the snapshot timing test in its second, separate run, next to
  `LoadGenerator.test.ts`, one file at a time, so that other tests do not slow it down.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| Live and final numbers differ | A test compares both for the same events: counts equal, percentiles within 2 % |
| The exact report changes by accident | A baseline recorded with the code before this ticket (AC-2) |
| The timing test fails on a busy machine | It takes the median of 7, runs alone, and the expected cost is far below 20 ms |
| kafkajs behaves differently from the fake in the test | One check against a real broker during implementation, noted in `verification.md`: publish at once after `start`, 20 times |
| A live request for sorted samples, or an AI question about a live run, still sorts all samples | Accepted: it happens once per request, not every second |

## Test Strategy

Paths are under `mission-control/test/`.

| AC | Level | Test | What it asserts |
|---|---|---|---|
| AC-1 | unit, timed | `server/LiveSnapshot.test.ts` — "takes under 20 ms with 120,000 orders" | An engine with a fake clock sends 120,000 orders and stays active; the median of 7 snapshots with their JSON is under 20 ms |
| AC-1 | unit | `server/LiveStats.test.ts`; `server/OrderTracker.test.ts` — "live counters match the final report" | Counts, maximum and histogram equal; percentiles within 2 %; an order whose create fails adds nothing |
| AC-2 | unit | `server/FinalReport.test.ts` — "equals the recorded baseline" | A fixed series of events gives the figures, deltas, series, counts and lists in `fixtures/final-report-baseline.json`, recorded before the change |
| AC-3 | unit | `server/RunEngine.test.ts` — "reports a run that cannot be stored as FAILED" | Status, reason, slot free, next run starts |
| AC-3 | web | `server/api.test.ts` — "serves a failed run"; `ui/App.test.tsx` — "leaves the live view when a run fails" | List, detail and `done` event; the reason is shown |
| AC-4 | unit | `server/KafkaEventSource.test.ts` — "delivers a record published right after start" | A fake broker that looks up offsets late, as kafkajs does: the new record arrives, the old ones do not; reading goes on at the right place after a rebalance, and needs no commit |
| AC-5 | unit | `server/EventConsumer.test.ts` — "keeps every field and the record's metadata", "counts records that cannot be decoded" | All fields, topic, partition, offset, key, headers |
| AC-6 | web | `server/OmsClient.test.ts` — "sends a command with the token of its role", "returns a refusal" | Token per role; status and body of a 201, 400 and 403; one retry on 401 |
| AC-7 | repo | `repo/layers.test.ts` — "layers import downwards only", "names a forbidden import" | No violation in `src/`; a bad example is reported with file and import |
| AC-8 | repo | `tools/docs-check/test/repo.test.mjs` — "legacy locations are gone" | `mission-control/docs` does not exist; the documentation checks have no errors |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | Tests read the Avro schemas from oms-contracts; no copy is made |
| P-02 | Specification before code, generated models only | comply | No contract changes; records keep the names of the contract and are not modelled by hand |
| P-03 | Never edit generated code | n/a | No generated code is touched |
| P-04 | Contracts evolve compatibly | comply | No OpenAPI or Avro change; Mission Control's own types only gain optional fields and a status |
| P-05 | Every state change is recorded in the event log | n/a | No OMS state change |
| P-06 | Kafka only through the transactional outbox | comply | Mission Control publishes nothing |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database change |
| P-08 | Concurrency and idempotency are explicit | comply | Repeated records are dropped as before; the run slot is freed in every case |
| P-09 | Commands and queries stay separate | n/a | oms-core is not changed |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state change |
| P-11 | Layering and conventions | comply | The layers are written down and tested |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | comply | Problem+JSON as today; a failed run is reported instead of swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; the baseline is recorded first |
| P-15 | Observability | comply | JSON log lines with `runId` stay; a failed run is still logged as an error |
| P-16 | Security | comply | Secrets come from the environment with the compose stack's development defaults, and are never logged; commands still go only to allowlisted hosts |
| P-17 | Simplicity and dependencies | comply | No new dependency; the test script change is recorded above |
| P-18 | Modules build standalone | comply | `npm run typecheck` and `npm test` in the module |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

- `oms-knowledge-base/tools/mission-control.md`: the status `FAILED`, approximate live percentiles, where a run starts reading
  Kafka, and the removed `docs/` folder.
- `mission-control/README.md`: the four new variables, the layers, and no "Design history".
- `oms-knowledge-base/log.md`: none — nothing changes for a user of the OMS.
