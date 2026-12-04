# Tasks — SPEC-0092: Review streaming-service memory of past orders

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

All `./gradlew` commands run in `oms-streaming-service/`.

- [x] **T-1** Write failing tests: no replay of earlier events to a new subscriber, on both routes, with and without a snapshot (AC-1, AC-2, AC-3)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` fails exactly in `consumedEventsForOrdersMissingFromTheSnapshotAreNotSent`, `consumedFillsMissingFromTheSnapshotAreNotSent` and `liveOnlySubscriberGetsNoEarlierEvents`
- [x] **T-2** Replace the replay sinks with `Sinks.many().multicast().directBestEffort()` and update the sink comment (AC-1, AC-2, AC-3)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java
  - verify: `./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` passes for the three T-1 tests and for every existing test in the class
- [x] **T-3** Write failing tests: events during a held snapshot read follow `SNAPSHOT_END`, are de-duplicated against the snapshot, and count toward the overflow bound (AC-4, AC-5, AC-6, AC-7)
  - files: oms-streaming-service/src/test/java/org/example/streaming/service/KafkaEventStreamProviderTest.java
  - verify: `./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` fails in exactly the four new tests, `orderEventsDuringTheSnapshotReadFollowSnapshotEnd`, `fillsDuringTheSnapshotReadFollowSnapshotEnd`, `eventsDuringTheSnapshotReadAtOrBelowItsVersionAreDropped` and `overflowDuringTheSnapshotReadEndsTheStream` (the events of the read are lost now that there is no replay, so each waits in vain); every other test passes
- [x] **T-4** Attach live first: `Flux.mergeSequential(snapshot, boundedForSubscriber(live))` in both snapshot branches, with the version de-duplication applied after the merge and snapshot events exempt; update the class javadoc (AC-4, AC-5, AC-6, AC-7)
  - files: oms-streaming-service/src/main/java/org/example/streaming/service/KafkaEventStreamProvider.java
  - verify: `./gradlew test --tests 'org.example.streaming.service.KafkaEventStreamProviderTest'` passes, every test
- [x] **T-5** Both receivers start at `latest`: test first (`KafkaConfigTest#bothReceiversStartAtLatest`, replacing the "orders unchanged" assertion), then set it in the base consumer properties and drop the per-topic override; `StreamErrorPolicyIntegrationTest` waits for the orders receiver too (AC-8)
  - files: oms-streaming-service/src/test/java/org/example/streaming/config/KafkaConfigTest.java, oms-streaming-service/src/main/java/org/example/streaming/config/KafkaConfig.java, oms-streaming-service/src/test/java/org/example/streaming/kafka/StreamErrorPolicyIntegrationTest.java
  - verify: `./gradlew test --tests 'org.example.streaming.config.KafkaConfigTest'` passes, after failing on `bothReceiversStartAtLatest` before the config change; `./gradlew test --tests 'org.example.streaming.kafka.StreamErrorPolicyIntegrationTest'` passes
- [x] **T-6** Remove the unused `streaming.buffer` block (`replay-size`, `timeout-seconds`) from application.yml, and the equally unused `streaming.buffer.max-size` from the dev and test profiles
  - files: oms-streaming-service/src/main/resources/application.yml, oms-streaming-service/src/main/resources/application-dev.yml, oms-streaming-service/src/main/resources/application-test.yml
  - verify: Grep for `replay-size`, `REPLAY_BUFFER_SIZE` and `streaming.buffer` under `oms-streaming-service/src` and the root `docker-compose.yml` finds nothing; `./gradlew test` passes
- [x] **T-7** Update the knowledge base: no events held between subscriptions, live attached before the snapshot read, both receivers at `latest`, `max-pending` from subscription time
  - files: oms-knowledge-base/architecture/context/streaming-service.md, oms-knowledge-base/capabilities/real-time-streaming.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors, and neither page mentions a replay of past events
- [x] **T-8** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0092` exits 0

## Notes

- T-3's verify was corrected during implementation: the plan expected the AC-6 and AC-7 tests to
  pass already after T-2, but they need events consumed during the snapshot read, which T-2 alone
  loses. All four fail until T-4 for that one reason.
- T-5 grew to include `StreamErrorPolicyIntegrationTest`: it waited only for the fills receiver to
  be reading, since that was the only one at `latest`. With orders at `latest` too, it now probes
  both, or its first order record could precede the receiver's assignment and be skipped.
