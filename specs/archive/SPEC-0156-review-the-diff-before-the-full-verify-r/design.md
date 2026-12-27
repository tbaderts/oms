# Design — SPEC-0156: Review the diff before the full verify run

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The engine** is `specs/tools/spec.mjs`. What this change touches:
  - `GATES.verify` (line 617) checks `verification.md`: the sections in `VERIFY_SECTIONS`
    (among them `Independent Review`), a PASS row per acceptance criterion, a row per policy, the
    verdict, and the evidence file with its freshness.
  - `VERIFY_STEPS` is `['evidence', 'trace', 'policy', 'review', 'write-up']`. `spec step` accepts
    the last four (`STEP_LABELS`) at the verify stage and stores the step in the progress file.
    `verifyProgress` reports `step`, `stepIndex` and `stepTotal`; a running verify run is always
    step 1.
  - `spec ci` re-runs the passed gates of every active ticket with
    `{ skipPolicy: true, freshness: false }`.
  - `changedFiles(base)` lists the files that differ from the base branch, untracked ones
    included, and `matchAny(globs, file)` matches paths against globs. The policy check uses both.
- **Where the full run happens today.** The `spec-plan` skill makes `Run spec verify` the last
  task of every plan, and the tasks template says the same. So the full run is the end of the
  implement stage, and the verify stage usually starts with fresh evidence. A review finding then
  reopens implement, and the run is repeated.
- **The verify skill** (`.claude/skills/spec-verify/SKILL.md`) orders the stage: run, trace,
  policy review, independent review, write-up.
- **The reviews that exist as skills of Claude Code:** `code-review` (correctness bugs in the
  current diff, with an effort level) and `security-review`. The `spec-reviewer` agent
  (`.claude/agents/spec-reviewer.md`) is this workflow's own.
- **`specs/config.json`** has no setting for reviews. The files that matter for security in oms:
  `oms-core/src/main/java/org/example/oms/security/`, `…/oms/api/CommandController.java`,
  `oms-contracts/src/main/openapi/oms-cmd-api.yml` and `oms-core/keycloak/oms-realm.json`.
- **Installed copies.** `engineFiles()` lists what `spec install` copies to developer-cockpit and
  knowledge-server: the engine, the templates, the `spec-*` skills and the reviewer agent.
- SPEC-0155, which changed the verify code of the engine, is done.

Closest example: SPEC-0154, which added the verify steps, `spec step` and the progress line.

## Approach

### 1. The order of the verify stage

1. `code-review`: the built-in code review on the diff.
2. `security-review`: the built-in security review, when the diff touches a security-relevant
   path.
3. `acceptance-review`: the `spec-reviewer` agent.
4. Fix the confirmed findings, test-first, at the verify stage. A finding that changes the design
   or the acceptance criteria still reopens that stage.
5. `evidence`: the full `spec verify` run.
6. `trace`, `policy`, `write-up`, as today.

The full run leaves the implement stage: the last task of a plan becomes
`Run the policy check` with the verify `node specs/tools/spec.mjs check` exits 0.

### 2. The record in `verification.md`

The template's section `## Independent Review` is replaced by `## Reviews`:

```markdown
## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | (fill: yes) | (fill: number) |
| security-review | (fill: yes, or n/a with the reason) | (fill: number) |
| acceptance-review | (fill: yes) | (fill: number) |

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
(fill: one row per finding, F-1, F-2, …; Resolution is fixed or rejected; Notes say how it
 was fixed, or why it is not a real problem. No rows when the reviews found nothing.)
```

Each `(fill: …)` above is one of the template's usual fill markers, so an untouched section fails
the gate with the existing placeholder error.

### 3. The gate

`GATES.verify` requires `Reviews` in place of `Independent Review` and checks it with a new
function `checkReviews(t, r, md, opts)`:

| Check | Error |
|---|---|
| the section is missing, empty or has a fill marker | `verification.md: section "## Reviews" is missing` (or the existing placeholder error) |
| a row for each of `code-review`, `security-review`, `acceptance-review` | `verification.md: Reviews has no row for <review>` |
| `Ran` of `code-review` and `acceptance-review` starts with `yes` | `verification.md: <review> did not run` |
| `Ran` of `security-review` starts with `yes`, or with `n/a` followed by a reason | `verification.md: security-review must be yes or n/a with a reason` |
| the diff touches a security-relevant path and `security-review` is not `yes` | `verification.md: security-review is required: <first matching path> is security-relevant` |
| each `F-<n>` row has a source that is one of the three reviews | `verification.md: F-<n> has no valid source` |
| each `F-<n>` row has the resolution `fixed` or `rejected` | `verification.md: F-<n> has no resolution` |
| a `rejected` row has notes | `verification.md: F-<n> is rejected without a reason` |
| the number in `Findings` equals the `F-` rows of that source | `verification.md: <review> states <n> finding(s) but <m> are listed` |

- A section with three rows, `0` findings each and no `F-` rows passes: the reviews found nothing
  (AC-4).
- **Security-relevant paths** come from a new setting, read with a default of none:
  ```json
  "reviews": {
    "securityPaths": [
      "oms-core/src/main/java/org/example/oms/security/**",
      "oms-core/src/main/java/org/example/oms/api/CommandController.java",
      "oms-contracts/src/main/openapi/oms-cmd-api.yml",
      "oms-core/keycloak/**"
    ]
  }
  ```
  The diff is `changedFiles(<merge base of the base branch>)`, the same files the policy check
  reads, with the same `--base` option. With an empty list the path check never applies (AC-9).
- **Tickets that passed before (AC-8).** `spec ci` passes `recheck: true` in the gate options.
  In a re-check, a `verification.md` without `## Reviews` that has `## Independent Review` is
  checked as before this change, and the path check is skipped, as the policy check is. A ticket
  can only reach done through `spec advance`, which is not a re-check, so every ticket verified
  after this change has the section.
- **A ticket at verify whose `verification.md` comes from the old template** fails the gate with
  the "section is missing" error; the skill tells the author to replace `## Independent Review`
  with the block above.

### 4. Steps

- `VERIFY_STEPS` becomes
  `['code-review', 'security-review', 'acceptance-review', 'evidence', 'trace', 'policy', 'write-up']`,
  and `STEP_LABELS` gets the three review steps.
- `spec step <id> review` stays accepted and is stored as `acceptance-review`, so a session that
  runs the old skill text does not fail.
- `spec step` needs no verify run (it reads `readProgress(t) || {}` today); a test pins that.
- `spec step <id> security-review` also prints whether it is required:
  `required: <path> is security-relevant` or `not required: no security-relevant path is changed`.
- A running verify run reports `stepIndex` 4 of 7 (the index of `evidence`), not 1.
- The JSON of `spec status` keeps its fields; `step` can have three new values and `stepTotal`
  is 7.

### 5. Skills, template and documents

- **`spec-verify`**: the new order of part 1.
  - Code review: `spec step <id> code-review`, then the `code-review` skill at level `medium` on
    the current diff. Where the skill is not available, the author reviews the diff for
    correctness bugs and writes `yes (manual)`.
  - Security review: `spec step <id> security-review`; when it prints `required`, the
    `security-review` skill; otherwise `n/a` with the reason it printed.
  - Acceptance review: `spec step <id> acceptance-review`, then the `spec-reviewer` agent as
    today. Its prompt gains one sentence: the full verify run comes after this review, so it
    judges the diff and runs single tests where it needs to.
  - Findings are fixed at the verify stage and recorded; then `spec verify`; then trace, policy
    and write-up. A fix after the run for a failing test follows the existing rule (re-run).
- **`spec-implement`**: its end no longer runs the full verification. If a plan written before
  this change ends with `Run spec verify`, the author rewrites that task to the policy check and
  records it under Notes.
- **`spec-plan`** rule 6 and **`specs/templates/tasks.md`**: the last task is the policy check.
- **`specs/templates/verification.md`**: part 2.
- **`specs/README.md`** ("How done is established", "Following a verification") and
  `oms-knowledge-base/delivery/spec-driven-development.md`: the order, the record, the setting.
- **Installed copies**: `spec install ../developer-cockpit` and `spec install ../knowledge-server`
  after the change. Their `specs/config.json` is not touched, so they have no security paths
  until their maintainers add some.

Mapping of the proposal's What Changes: the reviews before the run → parts 1 and 5; the record →
part 2; the gate → part 3; the security-relevant paths → part 3; `spec status` and `spec step` →
part 4; the plan's last task → parts 1 and 5; the skills → part 5; tickets that passed before →
part 3.

## Contract Changes

No OMS contract changes. Two outputs of the engine change, both additively:

- `spec status --json` → `verify.step` may be `code-review`, `security-review` or
  `acceptance-review`; `verify.stepTotal` is 7.
- `specs/config.json` → the optional object `reviews.securityPaths` (an array of globs).

## Data & Persistence

None for the OMS. File formats of the workflow:

- `verification.md` gets the `## Reviews` section in place of `## Independent Review`. Existing
  files are not migrated: done tickets are read in the old form (part 3), open tickets get the
  section when they reach verify.
- The progress file's `agentStep.step` can hold the new step names. A file with `review` from
  before the change is read as `acceptance-review`.

## Events & Messaging

None — the spec tooling sends no messages.

## Domain, State & Orchestration

No ticket stage is added. Within the verify stage the steps are ordered as in part 1, and the gate
enforces the record, not the order: it cannot know when a review ran (the proposal's scope).
Code changes at the verify stage are allowed today and stay so; the evidence fingerprint makes any
change after the run visible.

## Alternatives & Decisions

- **D1 — The reviews are steps of the verify stage, and the full run moves there.** Alternative:
  reviews as the last tasks of implement, with the run kept at its end. Rejected: `spec step` and
  the progress line belong to the verify stage, the record belongs to `verification.md`, and the
  approved proposal places them there.
- **D2 — The last task of a plan is the policy check.** Alternative: no fixed last task. Kept as a
  cheap check that the diff is clean of rule violations before the reviews read it. The plan gate
  does not enforce the last task today and is not changed.
- **D3 — One `## Reviews` section with two tables.** Alternative: keep `## Independent Review` and
  add two sections. Rejected: three places for findings, and the gate would have to tie them
  together.
- **D4 — A stated count per review.** It makes "found nothing" an explicit statement (AC-4) and
  catches a row that was forgotten.
- **D5 — The old form is accepted only in a re-check.** Alternative: a date or a version field in
  the ticket. Rejected: the stage already tells; a ticket cannot pass `advance` without the
  section after this change.
- **D6 — The security review is required by paths in the configuration**, the proposal's resolved
  question. In a checkout shared by several tickets the diff holds the other tickets' files too,
  as it does for the policy check; that can require a review once too often, never once too
  rarely.
- **D7 — Level `medium` for the code review.** The proposal keeps the costly levels a human
  choice. The level is one word in the skill text.
- **D8 — `review` stays an alias.** Removing it would fail a running session that has the old
  skill text loaded.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| The gate is satisfied by a record of reviews that did not run | Out of scope by the proposal, as for the independent review today; SPEC-0161 measures the reviewer |
| Fixes at the verify stage are made without tests | The skill says test-first; the full run and the trace come after the fixes |
| The seventeen open tickets have the old template and the old last task | Part 3 (the gate names the missing section) and part 5 (the implement skill rewrites the task) |
| The cockpit shows a step it does not know | The step names are free text in its view; `stepTotal` comes from the JSON. A `DC-` ticket can add labels |
| Tests in `spec.test.mjs` pin five steps | They are updated in this ticket; the step tests of SPEC-0154 are the red tests here |
| The reviewer agent refuses to judge without evidence | The skill's prompt tells it the order; its own file is not changed (the proposal leaves it to SPEC-0161) |
| Engine drift in the sibling repositories | `spec install <repo> --check` is AC-10 and part of the existing sibling test |

## Test Strategy

New tests go into `specs/tools/reviews.test.mjs` (a new file, run by `node --test` in
`specs/tools`), with throwaway repositories as in `spec.test.mjs`. Tests of SPEC-0154 that pin the
step list are updated in `spec.test.mjs`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration (CLI) | `reviews.test.mjs` › `the verify gate requires the Reviews section` | Without the section, and with a fill marker in it, `spec gate <id> verify` fails and names `## Reviews` |
| AC-2 | integration (CLI) | `reviews.test.mjs` › `a finding needs a resolution` | An `F-1` row with an empty resolution fails and names `F-1`; with `fixed` that error is gone |
| AC-3 | integration (CLI) | `reviews.test.mjs` › `a rejected finding needs a reason` | `rejected` without notes fails; with notes it passes that check |
| AC-4 | integration (CLI) | `reviews.test.mjs` › `reviews that found nothing pass` | Three rows with `yes`, `0` and no `F-` rows give no Reviews error; a stated count that differs from the rows fails |
| AC-5 | integration (CLI) | `reviews.test.mjs` › `a security-relevant path requires the security review` | With a changed file under a configured glob and `n/a`, the gate fails and names the path; with `yes` it passes; with no such file `n/a — no security-relevant path` passes |
| AC-6 | integration (CLI) | `reviews.test.mjs` › `review steps are accepted before any verify run` | `spec step <id> code-review` exits 0 on a ticket at verify without a progress file; `spec status` and `status --json` show `code-review`, step 1 of 7; `review` is stored as `acceptance-review` |
| AC-7 | integration (CLI) | `reviews.test.mjs` › `the progress line counts seven steps` | After the review steps, a started verify run shows step 4 of 7, and `trace`, `policy`, `write-up` show 5, 6 and 7 |
| AC-8 | integration (CLI) | `reviews.test.mjs` › `spec ci accepts a done ticket in the old form` | A done ticket with `## Independent Review` and no `## Reviews` passes `spec ci`; the same file on a ticket at verify fails `spec advance` |
| AC-9 | integration (CLI) | `reviews.test.mjs` › `without configured paths the security review is never required` | With no `reviews` setting, a change to any file passes with `n/a`, and the other Reviews checks still fail a missing resolution |
| AC-10 | integration | `spec.test.mjs` › the existing check of the installed copies; `spec install <repo> --check` | developer-cockpit and knowledge-server report no drift |
| (skills) | integration | `reviews.test.mjs` › `the skills and templates state the new order` | `spec-verify` names the three review steps before `spec verify`; `spec-plan` and `tasks.md` name the policy check as the last task; the verification template has `## Reviews` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No OMS contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model of the OMS changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No OMS contract; the engine's JSON and configuration change additively |
| P-05 | Every state change is recorded in the event log | n/a | No order state involved |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No database |
| P-08 | Concurrency and idempotency are explicit | n/a | No concurrent write is added; `spec step` writes the progress file as today |
| P-09 | Commands and queries stay separate | n/a | No OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order transition; ticket stages are unchanged |
| P-11 | Layering and conventions | comply | A gate check function next to the existing ones; settings read with a default, as `verify.concurrency` is |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | No OMS error path; gate errors follow the form of the existing ones |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above, written before the gate changes |
| P-15 | Observability | n/a | No service code |
| P-16 | Security | comply | The change adds a security review for the paths the project names; no secret is involved |
| P-17 | Simplicity and dependencies | comply | No dependency; the built-in reviews are used as they are |
| P-18 | Modules build standalone | comply | `node --test` in `specs/tools` stays the module's verify command |
| P-19 | Documentation follows behaviour | comply | The skills, templates, README and delivery page change in this ticket |

## Knowledge Base Updates

- `specs/README.md` — the order of the verify stage, the `## Reviews` record and what the gate
  checks, the `reviews.securityPaths` setting, the plan's last task.
- `oms-knowledge-base/delivery/spec-driven-development.md` — the same, in short, with the reason
  (a review finding no longer costs a second full run).
- `oms-knowledge-base/log.md` — the entry for this ticket.
- The skills `spec-verify`, `spec-implement` and `spec-plan`, the templates `verification.md` and
  `tasks.md`, `specs/config.json`, and the installed copies in `../developer-cockpit` and
  `../knowledge-server`.
