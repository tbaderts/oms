# Tasks — SPEC-0095: Commit and archive SPEC-0087 to SPEC-0094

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

`D` below is `specs/changes/SPEC-0095-commit-and-archive-spec-0087-to-spec-009`. Each archive task
uses the design's steps 1 to 5 and its commit template.

- [x] **T-1** Write the failing checks: `D/check-archive.mjs` with `checkArchived`, `checkCommitSubjects`, `checkCommitBodies`, `checkHistory`, `checkKnowledgeBase` and `checkRefusesUndone` (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6)
  - files: D/check-archive.mjs
  - verify: `node D/check-archive.mjs` exits 1. AC-1 to AC-5 print FAIL, because nothing is archived or committed and two listed pages drift. AC-6 prints PASS
- [x] **T-2** Archive and commit SPEC-0087 (AC-1, AC-2, AC-3, AC-4)
  - files: specs/changes/SPEC-0087-*, specs/archive/SPEC-0087-*
  - verify: `git log -1 --format=%s` starts with `chore(specs): archive SPEC-0087`, `git show --name-only HEAD` lists only that ticket's paths, and `git status --porcelain` shows only untracked SPEC-0095 to 0111 folders
- [x] **T-3** Correct `architecture/concepts/state-store.md` against the 2026-12-04 changes to `db.changelog-master.yaml` and `application-query.yml`, and bump `updated` (AC-5)
  - files: oms-knowledge-base/architecture/concepts/state-store.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and no `OMS-DRIFT` line for state-store.md
- [x] **T-4** Correct `domain/interfaces/message-api.md` against the 2026-12-04 changes to `OrderMessage.avsc` and `application.yml`, and bump `updated` (AC-5)
  - files: oms-knowledge-base/domain/interfaces/message-api.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` reports 0 errors and no `OMS-DRIFT` line for message-api.md
- [x] **T-5** Archive and commit SPEC-0088, with the two pages from T-3 and T-4 in the same commit (AC-1, AC-2, AC-3, AC-5)
  - files: specs/changes/SPEC-0088-*, specs/archive/SPEC-0088-*, the two pages
  - verify: `git show --name-only HEAD` lists the SPEC-0088 paths and the two pages only; subject starts with `chore(specs): archive SPEC-0088`
- [x] **T-6** Archive and commit SPEC-0089 (AC-1, AC-2, AC-3)
  - files: specs/changes/SPEC-0089-*, specs/archive/SPEC-0089-*
  - verify: subject starts with `chore(specs): archive SPEC-0089` and `git show --name-only HEAD` lists only its paths
- [x] **T-7** Archive and commit SPEC-0090 (AC-1, AC-2, AC-3)
  - files: specs/changes/SPEC-0090-*, specs/archive/SPEC-0090-*
  - verify: subject starts with `chore(specs): archive SPEC-0090` and `git show --name-only HEAD` lists only its paths
- [x] **T-8** Archive and commit SPEC-0091 (AC-1, AC-2, AC-3)
  - files: specs/changes/SPEC-0091-*, specs/archive/SPEC-0091-*
  - verify: subject starts with `chore(specs): archive SPEC-0091` and `git show --name-only HEAD` lists only its paths
- [x] **T-9** Archive and commit SPEC-0092 (AC-1, AC-2, AC-3)
  - files: specs/changes/SPEC-0092-*, specs/archive/SPEC-0092-*
  - verify: subject starts with `chore(specs): archive SPEC-0092` and `git show --name-only HEAD` lists only its paths
- [x] **T-10** Archive and commit SPEC-0093 (AC-1, AC-2, AC-3)
  - files: specs/changes/SPEC-0093-*, specs/archive/SPEC-0093-*
  - verify: subject starts with `chore(specs): archive SPEC-0093` and `git show --name-only HEAD` lists only its paths
- [x] **T-11** Archive and commit SPEC-0094 (AC-1, AC-2, AC-3)
  - files: specs/changes/SPEC-0094-*, specs/archive/SPEC-0094-*
  - verify: subject starts with `chore(specs): archive SPEC-0094` and `git show --name-only HEAD` lists only its paths
- [x] **T-12** Run all checks green (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6)
  - files: none
  - verify: `node D/check-archive.mjs` exits 0 with six PASS lines
- [x] **T-13** Run spec verify
  - files: none
  - verify: `node specs/tools/spec.mjs verify SPEC-0095` exits 0

## Notes

- Order is fixed: T-1 before any archive, so the checks are seen failing first. T-3 and T-4 come
  before T-5 so the page fixes land in the SPEC-0088 commit.
- Before each commit, `git status --porcelain` must show nothing but the untracked SPEC-0095 to
  0111 folders and the current ticket's paths. Otherwise stop: a peer session is editing.
- On EPERM from `spec archive`: `git checkout -- specs/changes/<dir>/ticket.md`, then block.
- Nothing is pushed.
- Found during implementation: `0ece945` changes only `ExpireTimeBackfill.java` and its
  integration test, and touches no ticket folder. So only the expire-time tickets name it:
  SPEC-0089 ("1368243, backfill fix in 0ece945") and SPEC-0093 ("8738b3f, backfill fix in
  0ece945"). The others name only the commit that added their folder.
- 2026-12-04: the first `spec archive SPEC-0087` failed with EPERM while the developer cockpit was
  running. ticket.md was reverted; nothing was archived or committed.
