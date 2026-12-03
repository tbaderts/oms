# Tasks — SPEC-0084: Show Docker image build age and freshness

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

- [x] **T-1** Add the optional freshness fields (`imageCreated`, `newerImage`, `sourceChange`, `DockerSourceChange`) to the shared Docker types (AC-1, AC-2, AC-3)
  - files: ../developer-cockpit/src/shared/types/docker.ts
  - verify: `cd ../developer-cockpit && npm run typecheck` exits 0
- [x] **T-2** Image build time and newer image, test first: write the DockerFreshness tests for AC-1, AC-2 and the image-inspect half of AC-7, see them fail, then implement `DockerFreshness.annotate` steps 1–2 (docker inspect, image inspect with partial-stdout parsing, RepoTags matching) (AC-1, AC-2, AC-7)
  - files: ../developer-cockpit/src/main/services/DockerFreshness.ts, ../developer-cockpit/test/main/DockerFreshness.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/DockerFreshness.test.ts` passes
- [x] **T-3** Source changed via compose and git, test first: write the DockerFreshness tests for AC-3, AC-4, AC-5 and the compose/git half of AC-7, see them fail, then implement step 3 (compose config build contexts, git log/status/rev-parse, mtime, commit before uncommitted) (AC-3, AC-4, AC-5, AC-7)
  - files: ../developer-cockpit/src/main/services/DockerFreshness.ts, ../developer-cockpit/test/main/DockerFreshness.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/DockerFreshness.test.ts` passes
- [x] **T-4** 60 s source-check cache per compose project, test first: write the AC-8 test with an injected clock, see it fail, then add the cache (failures cached too) (AC-8)
  - files: ../developer-cockpit/src/main/services/DockerFreshness.ts, ../developer-cockpit/test/main/DockerFreshness.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/DockerFreshness.test.ts` passes
- [x] **T-5** Wire DockerFreshness into `DockerService.listContainers` (optional constructor parameter, try/catch fallback to plain rows), test first with "SPEC-0084 AC-7: listContainers still returns ok when freshness throws" (AC-7)
  - files: ../developer-cockpit/src/main/services/DockerService.ts, ../developer-cockpit/test/main/DockerService.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/main/DockerService.test.ts test/main/docker.ipc.test.ts` passes
- [x] **T-6** Image age helper, test first: `test/renderer/imageAge.test.ts`, then `src/renderer/lib/imageAge.ts` (`formatImageAge` and the UTC title format) (AC-1)
  - files: ../developer-cockpit/src/renderer/lib/imageAge.ts, ../developer-cockpit/test/renderer/imageAge.test.ts
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/imageAge.test.ts` passes
- [x] **T-7** DockerView build age, badges and summary line, test first: write the three SPEC-0084 DockerView tests (AC-1 age and title, AC-2/AC-3 badges, AC-6 summary), see them fail, then update the Image cell and add the summary (AC-1, AC-2, AC-3, AC-6)
  - files: ../developer-cockpit/src/renderer/views/docker/DockerView.tsx, ../developer-cockpit/test/renderer/DockerView.test.tsx
  - verify: `cd ../developer-cockpit && npx vitest run test/renderer/DockerView.test.tsx` passes
- [x] **T-8** Docs: cockpit README Docker row and a short Docker section (build age, badges, limits: build context only, no registry check), and the Docker paragraph in oms-knowledge-base/tools/developer-cockpit.md
  - files: ../developer-cockpit/README.md, oms-knowledge-base/tools/developer-cockpit.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports no errors other than the two pre-existing ADR-006 OMS-SRC errors, and `grep -l "source changed" ../developer-cockpit/README.md oms-knowledge-base/tools/developer-cockpit.md` lists both files
- [x] **T-9** Run spec verify
  - verify: `node specs/tools/spec.mjs verify SPEC-0084` exits 0

## Notes

- All code lives in the sibling repository `../developer-cockpit`.
- T-2 to T-4 grow one class test-first in three slices: images, then source, then the cache.
- Before T-9, also check the real stack by hand: with the OMS compose stack up, the service should
  flag `oms-core` as "source changed" (image 2026-11-29, commit 1f9a28d on 2026-11-30), unless it
  has been rebuilt since.
- Live-stack check (2026-12-01, before T-9): compiled the main process and called
  `DockerService.listContainers()` against the running OMS stack. `oms-core`,
  `oms-streaming-service` and `oms-exchange-simulator` were flagged `source changed` (commit
  `1f9a28d`). `kb-server`/`kb-explorer` (compose project in `../knowledge-server`) were flagged by
  `df284b3`. Registry images got the build age only. `oms-query` runs `oms-core:latest` but has no
  `build:`, so it gets no badge, as AC-5 specifies. That limit is documented and recorded as a
  follow-up in verification.md.
- T-5 added a second DockerService test ("SPEC-0084: listContainers returns the rows with their
  image freshness"), because the AC-7 test alone passed before the wiring existed.
- Verify-stage review fixes (see verification.md → Independent Review): the in-flight source check
  is cached per project (AC-8 under overlapping refreshes), build contexts are checked in parallel,
  `docker.io/…` references are normalised (AC-2), and the README notes compose profiles. Each code
  fix came with a test that failed before it, and `spec verify` was re-run afterwards.
