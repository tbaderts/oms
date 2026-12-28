# Tasks — SPEC-0174: Recover the blotter after a stream error

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Give a refused filter the RSocket code `0x301`, with its text unchanged (AC-6)
  - files: oms-streaming-service/src/main/java/org/example/streaming/controller/TradeBlotterController.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/EntitledStreamIntegrationTest.java
  - verify: `EntitledStreamIntegrationTest.aRefusedFilterEndsTheStreamWithItsReason` in oms-streaming-service passes; its check of the code failed before
- [x] **T-2** Pass a stream error on with its code, and prove that every subscription fetches a token (AC-6, AC-8)
  - files: oms-ui/frontend/src/types/streaming.ts, oms-ui/frontend/src/services/RSocketStreamingService.ts, oms-ui/frontend/src/services/RSocketStreamingService.test.ts
  - verify: `npx vitest run src/services/RSocketStreamingService.test.ts` passes; "passes on the code of a refusal" failed before
- [x] **T-3** One backoff function for the connection and the blotter (AC-1)
  - files: oms-ui/frontend/src/services/backoff.ts, oms-ui/frontend/src/services/backoff.test.ts, oms-ui/frontend/src/services/RSocketStreamingService.ts
  - verify: `npx vitest run src/services/backoff.test.ts src/services/RSocketStreamingService.test.ts src/services/RSocketStreamingService.reconnect.test.ts` passes
- [x] **T-4** Let the row store replace its rows by a new snapshot in one step, or drop a half-read one (AC-2, AC-3)
  - files: oms-ui/frontend/src/services/rowStore.ts, oms-ui/frontend/src/services/rowStore.test.ts
  - verify: `npx vitest run src/services/rowStore.test.ts` passes; "a replacement keeps the rows until it ends" and "an abandoned replacement changes nothing" failed before
- [x] **T-5** Say that the rows are not live when a stream ends, keep them, and subscribe again after 3, 6, 12, 24 and 48 s (AC-1, AC-2, AC-9)
  - files: oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `npx vitest run src/components/StreamingBlotter.test.tsx` passes; the three tests of AC-1, AC-2 and AC-9 failed before
- [x] **T-6** Recover: swap the rows, counters and note when the new subscription delivers, with and without a snapshot (AC-3, AC-4)
  - files: oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `npx vitest run src/components/StreamingBlotter.test.tsx` passes; the tests of AC-3 and AC-4 failed before
- [x] **T-7** Retry only this blotter, and leave a refused filter alone until it changes (AC-5, AC-6)
  - files: oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `npx vitest run src/components/StreamingBlotter.test.tsx` passes; the tests of AC-5 and AC-6 failed before
- [x] **T-8** Cancel a pending try on Disconnect, a filter change and unmounting; never two streams (AC-7)
  - files: oms-ui/frontend/src/components/StreamingBlotter.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `npx vitest run src/components/StreamingBlotter.test.tsx`, `npx tsc --noEmit` and `npm run lint` in oms-ui/frontend pass
- [x] **T-9** Update the knowledge base and the README of the streaming service, with the deployment order
  - files: oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/capabilities/real-time-streaming.md, oms-knowledge-base/architecture/context/streaming-service.md, oms-knowledge-base/capabilities/functional-requirements/FR-031-live-blotter.md, oms-streaming-service/README.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base`, `npm --prefix tools/okf-check test`, `node tools/okf-check/check-kb-refs.mjs` and `node tools/docs-check/docs-check.mjs --root .` exit 0
- [x] **T-10** Run the policy check
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

Decisions made while implementing, within the design:

- During a recovery, the quiet fallback (a snapshot without an end marker is shown after 1 s) does not replace the old rows
  by half a snapshot. The fallback alone does not count as "delivered" either.
- The user's own Disconnect marks the rows as not live, without a reason and without a next try.
- A refused filter is also not tried again when the shared connection returns.
- The note says "Trying again." only while the connection is up or being opened. Its button is Retry then, and Connect while
  the connection is down.
- The count of events held back by a paused blotter starts again with the new subscription.
- `onError` receives `Error & { code?: number }`; `StreamError` and `isRefusedFilter` are in `types/streaming.ts`.
- Two existing tests changed with the behaviour: "resets the window and event counter…" (rows now stay until the new
  snapshot is in) and SPEC-0170's "shows why a filter was refused…" (no Retry for a refused filter).
- After a filter change on a live blotter the status stays `connected` with "Loading snapshot...", as before the ticket; the
  design's status table says `not live`. There are no old rows on screen then, so nothing can be taken for live.
- Changed by the code review: Disconnect ends a snapshot that is loading, and the 3 s after which a stream without a snapshot
  counts as working start when its request is sent (`onOpen`), not while its token is fetched.
- The tests of T-5 to T-8 were written and seen failing together, before the component changed; one run proves all four.
