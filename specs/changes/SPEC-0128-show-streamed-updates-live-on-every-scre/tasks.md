# Tasks — SPEC-0128: Show streamed updates live on every screen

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

- [x] **T-1** Carry rootOrderId on streamed executions and filter on it, test first (AC-8)
  - files: oms-streaming-service/src/main/java/org/example/streaming/model/ExecutionDto.java, .../mapper/ExecutionMessageMapper.java, .../client/OmsQueryClient.java, .../service/FilterService.java, .../service/MetadataService.java, and the four tests named in the design
  - verify: `cd oms-streaming-service && ./gradlew test --tests '*ExecutionMessageMapperTest' --tests '*FilterServiceTest' --tests '*OmsQueryClientTest' --tests '*MetadataServiceTest'` passes, and the new tests failed before the change
- [x] **T-2** Add the fake live stream and the liveStream service, and mock it for every test (setup for AC-1..AC-7)
  - files: oms-ui/frontend/src/services/liveStream.ts, oms-ui/frontend/src/testing/fakeLiveStream.ts, oms-ui/frontend/src/setupTests.ts, oms-ui/frontend/src/types/streaming.ts (rootOrderId?)
  - verify: `cd oms-ui/frontend && npx vitest run` passes unchanged (451 tests)
- [x] **T-3** Write useLiveSubscription test first: subscribe, resubscribe on reconnect, silent failures, unsubscribe on unmount (AC-6, AC-7)
  - files: oms-ui/frontend/src/hooks/useLiveSubscription.ts, oms-ui/frontend/src/hooks/useLiveSubscription.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/hooks/useLiveSubscription.test.tsx` passes
- [x] **T-4** Make the order and execution details live through useLiveObject in DetailModal, test first (AC-1, AC-2, AC-5, AC-6, AC-7)
  - files: oms-ui/frontend/src/hooks/useLiveObject.ts, oms-ui/frontend/src/components/DetailModal.tsx, oms-ui/frontend/src/components/DetailModal.live.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/DetailModal.live.test.tsx src/components/DetailModal.test.tsx` passes
- [x] **T-5** Prove both blotters' dialogs go live (AC-1)
  - files: oms-ui/frontend/src/components/Blotter.test.tsx, oms-ui/frontend/src/components/StreamingBlotter.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/Blotter.test.tsx src/components/StreamingBlotter.test.tsx` passes
- [x] **T-6** Make the Executions tab live: subscribe by rootOrderId or orderId, upsert by row id with version guard, merge with the REST load, reload on resubscribe, test first (AC-3, AC-4, AC-6)
  - files: oms-ui/frontend/src/components/OrderExecutions.tsx, oms-ui/frontend/src/components/OrderExecutions.test.tsx
  - verify: `cd oms-ui/frontend && npx vitest run src/components/OrderExecutions.test.tsx` passes
- [x] **T-7** Update the knowledge base: live detail dialogs and Executions tab, rootOrderId on the execution stream
  - files: oms-knowledge-base/ui/admin-ui.md, oms-knowledge-base/architecture/context/streaming-service.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors
- [x] **T-8** Run spec verify (AC-9)
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0128` exits 0
- [x] **T-9** Address the review: the tab's first fetch waits for its subscription and fetches again on a later activation; keep a known execution's execType; a REST order's txNr follows eventId; the note after live adds; test liveStream (AC-6, AC-4, AC-1)
  - files: oms-ui/frontend/src/hooks/useLiveSubscription.ts(+test), hooks/useLiveObject.ts(+new test), components/OrderExecutions.tsx(+test), services/liveStream.test.ts, KB ui/admin-ui.md
  - verify: `node specs/tools/spec.mjs verify SPEC-0128` exits 0

## Notes

T-9 was added after the independent review (findings 1, 3, 4, 5 and 6), and T-8's verify is re-run with it. T-1 is independent of the ui tasks. T-2 must come before any ui test, because it makes every DetailModal render use the fake stream.
