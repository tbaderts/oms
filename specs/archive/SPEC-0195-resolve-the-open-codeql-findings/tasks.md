# Tasks — SPEC-0195: Resolve the open CodeQL findings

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
>   - verify: `./gradlew test --tests 'org.omslab.core…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Record the output of docs-check and okf-check before the change (AC-5)
  - files: none in the repository
  - verify: both checks run on a copy of the last commit and their output is saved outside the repository
- [x] **T-2** Remove comments, CDATA sections and the like in one pass, and find dark styles without a slow pattern (AC-1, AC-2)
  - files: tools/docs-check/docs-check.mjs, tools/docs-check/test/docs-check.test.mjs
  - verify: `node --test --test-name-pattern "SPEC-0195|svg rules" tools/docs-check/test/docs-check.test.mjs` passes
- [x] **T-3** Cut the fragment off a link target without a slow pattern (AC-3)
  - files: tools/okf-check/okf-check.mjs, tools/okf-check/test/fix-indexes.test.mjs
  - verify: `node --test tools/okf-check/test/fix-indexes.test.mjs` passes
- [x] **T-4** Read section headings of a review without exponential backtracking (AC-4)
  - files: specs/tools/reviewer-eval.mjs, specs/tools/reviewer-eval.test.mjs
  - verify: `node --test specs/tools/reviewer-eval.test.mjs` passes
- [x] **T-5** Limit the token of spec-gates and test it for every workflow (AC-6)
  - files: .github/workflows/spec-gates.yml, specs/tools/ci-workflow.test.mjs
  - verify: `node --test specs/tools/ci-workflow.test.mjs` passes
- [x] **T-6** Test that oms-core takes no cookie as a login, and comment the CSRF setting (AC-7)
  - files: oms-core/src/main/java/org/omslab/core/config/SecurityConfig.java, oms-core/src/test/java/org/omslab/core/config/SecurityConfigWebTest.java
  - verify: `./gradlew test --tests 'org.omslab.core.config.SecurityConfigWebTest'` passes in oms-core, in a worktree of the last commit with these two files if the checkout does not compile
- [x] **T-7** Test that the streaming service has only reading HTTP endpoints, and comment the CSRF setting (AC-8)
  - files: oms-streaming-service/src/main/java/org/omslab/streaming/security/RSocketSecurityConfig.java, oms-streaming-service/src/test/java/org/omslab/streaming/security/HttpEndpointsReadOnlyTest.java
  - verify: `./gradlew test --tests 'org.omslab.streaming.security.HttpEndpointsReadOnlyTest'` passes in oms-streaming-service, in the same worktree if the checkout does not compile
- [x] **T-8** Compare the outputs of docs-check and okf-check with those before the change, and run all tests of the tools (AC-5)
  - files: none
  - verify: both outputs are identical to T-1's, and the tests of docs-check, okf-check, specs/tools and ci-status pass
- [x] **T-9** Dismiss alerts 6, 7, 9, 10, 11, 12 and 13 on GitHub with their reasons (AC-9)
  - files: none
  - verify: `gh api` shows each of the 7 as `dismissed` with a reason and a comment, and alerts 1 to 5 and 8 unchanged
- [x] **T-10** Describe CodeQL and the workflow token rule in the knowledge base
  - files: oms-knowledge-base/delivery/ci-cd.md
  - verify: `node tools/okf-check/okf-check.mjs oms-knowledge-base` and `node tools/docs-check/docs-check.mjs` report no error
- [x] **T-11** Run the policy check
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-9 comes after T-6 and T-7, whose tests are the evidence for dismissing alerts 11 to 13.
- SPEC-0190 is changing oms-core in the same checkout; see design.md, Risks.
