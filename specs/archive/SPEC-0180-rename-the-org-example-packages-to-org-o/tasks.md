# Tasks — SPEC-0180: Rename the org.example packages to org.omslab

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
> 7. Last task: `Run the policy check` with verify: `node specs/tools/spec.mjs check` exits 0. The
>    full `spec verify` run comes at the verify stage, after the reviews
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

- [x] **T-1** Save the state before the change: test names and counts per module, and the files each path pattern matches (AC-2, AC-7)
  - files: none in the repository (scratchpad)
  - verify: the baseline lists the test names of all seven Gradle modules and the matches of all 19 patterns
- [x] **T-2** Write the checks that fail before the rename: no old name is left; the patterns in `rules.json` match (AC-1, AC-7)
  - files: tools/docs-check/test/repo.test.mjs, specs/tools/reviews.test.mjs
  - verify: "the placeholder package name is gone" fails and names files; the `rules.json` test passes on the old names
- [x] **T-3** Prove that the relay refuses a row of the former message package (AC-6)
  - files: oms-core OutboxRelayTest, AvroPayloadCodecTest
  - verify: the new test fails while the message package is still the old one, and passes after T-4
- [x] **T-4** Run the rename script: contents, then `git mv` of the directories (AC-1)
  - files: every tracked file in the design's file list
  - verify: the AC-1 test passes, and the replay check shows that every file equals the old one with the rules applied, except the hand-edited ones
- [x] **T-5** Clean and build the contracts, and compare the schemas with the commit before (AC-3, AC-4)
  - files: none (generated code)
  - verify: `cd oms-contracts && ./gradlew clean check` passes; the schema comparison shows no difference but the namespace; the compatibility result is saved
- [x] **T-6** Clean, build and unit-test the library and each service alone (AC-2, AC-6)
  - files: none
  - verify: `./gradlew clean test` passes in the six other Gradle modules
- [x] **T-7** Update the knowledge base by hand where the script cannot: `updated`, the reset of the volumes, the service template, the log (AC-8)
  - files: oms-knowledge-base/**
  - verify: `okf-check`, `check-kb-refs` and `docs-check` report no error
- [x] **T-8** Check that every path pattern matches the renamed files (AC-7)
  - files: specs/config.json, specs/policies/rules.json (renamed by T-4)
  - verify: `node --test specs/tools/reviews.test.mjs` passes, and the matches equal the baseline of T-1 after the rename rules
- [x] **T-9** Run the system on an empty stack of its own (AC-4, AC-5)
  - files: none in the repository (Compose override in the scratchpad)
  - verify: schemas register in the empty registry; an order reaches FILLED and the streaming blotter; no dead letter; every `payload_type` starts with the new package; then the project is removed
- [x] **T-10** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

<!-- Optional: sequencing constraints, tasks added during implementation and why. -->
