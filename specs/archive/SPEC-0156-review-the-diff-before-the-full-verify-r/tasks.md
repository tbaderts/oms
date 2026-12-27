# Tasks — SPEC-0156: Review the diff before the full verify run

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

- [x] **T-1** Add the test file `reviews.test.mjs` with a helper that puts a ticket at the verify stage in a throwaway repository with a given `verification.md`, and write `the verify gate requires the Reviews section`, `a finding needs a resolution`, `a rejected finding needs a reason` and `reviews that found nothing pass` failing. Then replace `## Independent Review` by `## Reviews` in `specs/templates/verification.md` (the two tables of the design, with the template's usual fill markers), require `Reviews` in `GATES.verify`, and add `checkReviews(t, r, md, opts)` with the checks of the design's table except the security path check (AC-1, AC-2, AC-3, AC-4)
  - files: specs/tools/spec.mjs, specs/templates/verification.md, specs/tools/reviews.test.mjs
  - verify: `cd specs/tools && node --test reviews.test.mjs` passes
- [x] **T-2** Write `a security-relevant path requires the security review` and `without configured paths the security review is never required` failing. Then read `reviews.securityPaths` from `specs/config.json` (default: none), match it against `changedFiles(<merge base>)` with `matchAny` and the same `--base` option as the policy check, and fail the gate with `security-review is required: <first matching path> is security-relevant` when the review is not `yes`. Add the four paths of the design to this repository's `specs/config.json` (AC-5, AC-9)
  - files: specs/tools/spec.mjs, specs/config.json, specs/tools/reviews.test.mjs
  - verify: `cd specs/tools && node --test reviews.test.mjs` passes
- [x] **T-3** Write `spec ci accepts a done ticket in the old form` failing (a done ticket with `## Independent Review` and no `## Reviews` passes `spec ci`; the same file on a ticket at verify fails `spec advance`). Then pass `recheck: true` in the gate options of `spec ci` and, in a re-check, check a `verification.md` without `## Reviews` that has `## Independent Review` as before this change, without the path check (AC-8)
  - files: specs/tools/spec.mjs, specs/tools/reviews.test.mjs
  - verify: `cd specs/tools && node --test reviews.test.mjs` passes, and `node specs/tools/spec.mjs ci` exits 0 in this repository
- [x] **T-4** Write `review steps are accepted before any verify run` and `the progress line counts seven steps` failing, and update the tests of SPEC-0154 in `spec.test.mjs` that pin five steps. Then make `VERIFY_STEPS` the seven steps of the design with their `STEP_LABELS`, store `review` as `acceptance-review` (also when read from an older progress file), make `spec step <id> security-review` print `required: <path> is security-relevant` or `not required: no security-relevant path is changed`, and report a running verify run as step 4 of 7 (AC-6, AC-7)
  - files: specs/tools/spec.mjs, specs/tools/reviews.test.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test reviews.test.mjs spec.test.mjs` passes
- [x] **T-5** Write `the skills and templates state the new order` failing. Then rewrite `spec-verify` to the order of the design (code review at level `medium` or `yes (manual)` where the skill is not available; security review when `spec step` prints `required`, else `n/a` with the printed reason; acceptance review with the added sentence in the reviewer's prompt; findings fixed test-first at the verify stage and recorded; then `spec verify`, trace, policy, write-up; how to replace `## Independent Review` in a `verification.md` from the old template). `spec-implement` no longer ends with the full verification and rewrites an old plan's last task to the policy check, recording it under Notes; `spec-plan` rule 6 and `specs/templates/tasks.md` name `Run the policy check` with `node specs/tools/spec.mjs check` exits 0 as the last task (AC-1, AC-6)
  - files: .claude/skills/spec-verify/SKILL.md, .claude/skills/spec-implement/SKILL.md, .claude/skills/spec-plan/SKILL.md, specs/templates/tasks.md, specs/tools/reviews.test.mjs
  - verify: `cd specs/tools && node --test reviews.test.mjs` passes
- [x] **T-6** Run the engine's whole test suite and refresh the installed copies in the sibling repositories with `spec install`. Their `specs/config.json` is not touched (AC-10)
  - files: specs/tools/spec.mjs
  - verify: `cd specs/tools && node --test` passes, and `node specs/tools/spec.mjs install ../developer-cockpit --check` and `node specs/tools/spec.mjs install ../knowledge-server --check` report no drift
- [x] **T-7** Update the documentation: `specs/README.md` ("How done is established" and "Following a verification": the order of the verify stage, the `## Reviews` record and what the gate checks, the `reviews.securityPaths` setting, the plan's last task), `oms-knowledge-base/delivery/spec-driven-development.md` (the same in short, with the reason: a review finding no longer costs a second full run), `oms-knowledge-base/log.md` (AC-1)
  - files: specs/README.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/log.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-8** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-8 was `Run spec verify`. Rewritten to the policy check, as T-5 makes `spec-implement` do: the reviews
  need the verify stage, and the full run follows them there.
- T-6 also copies `specs/README.md` to the siblings: `spec install` does not refresh it and a test compares it.
- `spec gate <id> verify` takes `--base`, `spec advance` does not. The design says "with the same `--base`
  option as the policy check"; on `advance`, an agent could choose a base that hides the change.
- Added to the design's path check: both names of a moved file count, and a base that cannot be read
  requires the security review instead of crashing `spec status`.
- `reviews.securityPaths` has more paths than the design's four: the filter chain and its helpers in
  `oms/config`, the admin and redrive controllers, the Kafka command listener, `RestPrincipal`, the
  streaming service's security, and the UI's `AuthService` (findings of the reviews).
- Also updated: `specs/docs/01-spec-driven-process.md` and `02-adoption-guide.md`, which show the order of
  the verify stage.
- This plan ends with `Run spec verify`, the rule in force while it is written. From T-5 on, new
  plans end with the policy check.
- After T-1 this ticket's own `verification.md` (created from the old template) needs the
  `## Reviews` block in place of `## Independent Review`; so does every other open ticket when it
  reaches verify. The gate's error names the section and the skill says what to paste.
- Tickets that are at implement with a plan ending in `Run spec verify` (sixteen on 2026-12-19)
  keep working: the implement skill rewrites that task when the ticket is picked up after this
  change lands.
- T-6 writes to the sibling repositories `../developer-cockpit` and `../knowledge-server`. The
  change there is committed by the maintainer in those repositories.
- The hooks block edits to the engine's files for sessions that do not own this ticket; implement
  it in the session that runs it, with no other ticket's verify run going.
