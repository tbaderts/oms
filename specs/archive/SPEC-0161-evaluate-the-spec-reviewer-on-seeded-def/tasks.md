# Tasks — SPEC-0161: Evaluate the spec-reviewer on seeded defects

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

- [x] **T-1** Write the scoring tests failing, on recorded reviewer outputs under `fixtures/reviewer-eval/`: `a blocking finding that names the seeded file is a catch`, `a NOT PROVEN mark on the seeded AC is a catch`, `unrelated findings are a miss`, `a minor finding or WEAK is not a catch`, `blocking and major findings on a control are false findings`, `scoring a run twice gives the same reports`, `the report states every case, the rates and what was evaluated` and `text and JSON carry the same numbers`. Then add `reviewer-eval.mjs` with the parser of a report (`VERDICT:`, `ACCEPTANCE CRITERIA`, `FINDINGS`), the rules of the design's Scoring section, and `score <run dir>` writing `report.json` and `report.txt` without a clock or a random value (AC-3, AC-4, AC-5, AC-6)
  - files: specs/tools/reviewer-eval.mjs, specs/tools/reviewer-eval.test.mjs, specs/tools/fixtures/reviewer-eval
  - verify: `cd specs/tools && node --test reviewer-eval.test.mjs` passes
- [x] **T-2** Write `a prepared case is its commit plus the seed`, `a case whose commit is missing is an error and the others run`, `the checkout is as before` and `an --out inside the checkout is refused` failing, in temporary git repositories with a fake reviewer set through `SPEC_EVAL_REVIEWER`. Then add the preparation of a case (the commit checks, `git worktree add --detach`, `git reset --soft <base>`, `git apply` of the seed, the check that `git diff <commit>` equals the seed), the removal of the worktree in every outcome (three attempts, `git worktree prune`, also on an interrupt), the run folder under the temp directory with `run.json`, and the refusal of an `--out` inside the checkout that git does not ignore (AC-2, AC-8, AC-9)
  - files: specs/tools/reviewer-eval.mjs, specs/tools/reviewer-eval.test.mjs
  - verify: `cd specs/tools && node --test reviewer-eval.test.mjs` passes
- [x] **T-3** Write `the agent file is passed unchanged`, `the reviewer runs with the read-only tools`, `a failing reviewer is an error`, `a reviewer over its time limit is an error` and `an unparseable report is an error` failing. Then add the `run` command: `agents.json` built from the checkout's `.claude/agents/spec-reviewer.md` (body byte for byte, the name `spec-reviewer-eval`), the argument list of the design's Running section in one function, the task prompt on standard input, the time limit with the process tree killed, the four error cases, `SPEC_EVAL_REVIEWER` replacing the command, the options `--case`, `--model`, `--timeout-min` and `--out`, the hashes and the reported model in `run.json`, `score` called at the end, and the exit codes 0, 1 and 2 (AC-7, AC-10)
  - files: specs/tools/reviewer-eval.mjs, specs/tools/reviewer-eval.test.mjs
  - verify: `cd specs/tools && node --test reviewer-eval.test.mjs` passes
- [x] **T-4** Write `the case set has two cases of each kind, four tickets and two controls` and `every seed applies at its commit` (skipped with a stated reason where a commit is absent) failing. Then add `list [--check]` and the ten cases of the design under `specs/evals/reviewer/cases/`, each with the full shas of `base` and `commit` and, for the eight seeded ones, its `.patch` and `expect`. Each seed is made in a scratch worktree at the case's commit and saved with `git diff`; no ticket named between `base` and `commit` other than the case's own. Add `specs/evals/**/*.patch text eol=lf` to `.gitattributes` (AC-1, AC-2)
  - files: specs/tools/reviewer-eval.mjs, specs/tools/reviewer-eval.test.mjs, specs/evals/reviewer/cases, .gitattributes
  - verify: `cd specs/tools && node --test reviewer-eval.test.mjs` passes with no skipped seed test in this checkout, and `node specs/tools/reviewer-eval.mjs list --check` exits 0
- [x] **T-5** Run one seeded case for real: `node specs/tools/reviewer-eval.mjs run --case changelog-0103`. If a command-line flag behaves differently from its help text, fix the invocation function and its test, and record what changed under Notes (AC-7, AC-10)
  - files: specs/tools/reviewer-eval.mjs, specs/tools/reviewer-eval.test.mjs
  - verify: the run exits 0, its `report.json` has the case with outcome `caught` or `missed` (not `error`), `git status --porcelain` and `git worktree list` are as before the run, and `cd specs/tools && node --test reviewer-eval.test.mjs` passes
- [x] **T-6** STOP for the maintainer's go-ahead, then run the full set once: `node specs/tools/reviewer-eval.mjs run`. It starts ten headless reviewer sessions, one after the other, on the maintainer's Claude login. Copy the run's `report.json` to `oms-knowledge-base/delivery/reviewer-eval-reports/<date>.json` (AC-6)
  - files: oms-knowledge-base/delivery/reviewer-eval-reports
  - verify: the run exits 0 with ten cases scored and no error, and the committed report equals the run's `report.json`
- [x] **T-7** Write `the knowledge base records the baseline` failing. Then write `oms-knowledge-base/delivery/reviewer-eval.md` (what the eval measures and what it does not: no builds, `verification.md` left in place so the catch rate is a lower bound, current policies on old code; how to run and read it; what a case is and how to add one; the baseline's catch rate, rates per kind and false findings; that a change of one case is not a trend), link it from `delivery/spec-driven-development.md` where the reviewer is described, list it in `delivery/index.md`, add the `log.md` entry, and name the eval and when to run it in `specs/README.md` (AC-11)
  - files: oms-knowledge-base/delivery/reviewer-eval.md, oms-knowledge-base/delivery/spec-driven-development.md, oms-knowledge-base/delivery/index.md, oms-knowledge-base/log.md, specs/README.md, specs/tools/reviewer-eval.test.mjs
  - verify: `cd specs/tools && node --test reviewer-eval.test.mjs` passes, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-8** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- T-5 and T-6 are the only tasks that use a model. T-5 is one reviewer session of at most 20
  minutes. T-6 is ten and needs the maintainer's go-ahead, because it draws on their subscription.
- The case commits must be in the local history (`git cat-file -e <sha>^{commit}`). They are on
  `main`; a shallow clone, as in CI, skips the seed test with a stated reason.
- A case's `expect.keywords` are chosen when its seed is written and kept short. The design's
  table names the seed of each case.
- If SPEC-0156 lands first and changes the reviewer's report format, the fixtures of T-1 are
  recorded in the new format.
- T-8 was "Run spec verify". Since SPEC-0156 the plan ends with the policy check, and the full verify
  run follows the reviews in the verify stage.
- Changes from the design:
  - The worktree folder is `wt/<n>`, not `wt/<case id>`: the id names the defect.
  - After the check of step 5, the ticket's change is unstaged (`git reset --mixed --intent-to-add <base>`).
    In the first real run (T-5) the reviewer noticed that the seed was the only unstaged change; plain
    `git diff` showed the seed alone. The case was run again after the fix.
  - `--permission-mode manual` is passed, so that a mode in the user's settings cannot approve a command.
  - `prepare <case>` is a command of its own; the seed test uses it.
  - The report also states the Claude Code version, and rates are rounded to two decimals.
- T-5: the flags behave as their help says. `git diff $(git merge-base main HEAD)` is denied (command
  substitution); the reviewer then runs the two commands one after the other.
- T-5 result: `changelog-0103` caught in both runs, about 70 seconds each, checkout and worktree list unchanged.
- T-6 (2026-12-26, go-ahead given by the maintainer): ten cases scored, no error, 6 of 8 caught. Neither the
  scoring rules nor the cases were changed after the result was known.
  - Both tautologies were found and named, but rated `minor` because other tests assert the same behaviour;
    by the rules that is a miss.
  - The three findings on `control-0114` are true: `OmsQueryClient#toOrderDto` does not read `rejectReason`,
    so SPEC-0114 did not reach its goal. The case is no clean control. The fix and another control are follow-ups.
- Changes from the design after the code review:
  - D2 is replaced: a case is a small repository of its own that borrows the checkout's objects, with `main`
    at the case's base, not a worktree. A worktree shares the branches of the checkout, and once this ticket is
    committed `git diff main` there shows the seeds. It also shared the stash, and `git worktree prune` could drop
    a worktree of the user.
  - The reviewer gets a copy of the policies, `rules.json` and `project.md` in the run folder through
    `--add-dir`, not `specs/` of the checkout, and `Read`, `Grep` and `Glob` have no allow rule. So it cannot
    read outside the case. `--setting-sources` is empty: the user's settings could allow more.
  - The parser accepts bullets, `n)`, sub-headings, labels and AC ranges. A findings section or a seeded AC
    that it cannot read is an error, not a miss.
  - `control-0106` replaces `control-0114`, and the AC id is no keyword any more.
- The transcripts of the ten sessions of T-6 were searched: none read `specs/evals`, this ticket or the runner.
  Scoring that run with the new parser gives the same `report.json`.
- `control-0106` was run once with the new setup: MET, three minor findings.
- `verify-inputs.patch` in this folder adds the cases and the baseline to the `inputs` of `spec-tooling`. The
  plan does not name `specs/config.json`, so the maintainer applies it.
- After the acceptance review: an unreadable finding is an error also next to readable ones, the default run
  folder is `spec-review`, and the prepared repository keeps no reflog and no `ORIG_HEAD`.
- The maintainer applied `verify-inputs.patch` on 2026-12-26.
