# Verification — SPEC-0161: Evaluate the spec-reviewer on seeded defects

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/reviewer-eval.test.mjs`.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | Case set: two of each kind, four tickets, two controls | "the case set has two cases of each kind, four tickets and two controls" (evidence/spec-tooling-1.log) | PASS |
| AC-2 | A prepared case is its commit plus the seed | "a prepared case is its commit plus the seed"; "every seed applies at its commit: kafka-0104"; "the reviewer cannot reach the seeds or what came after the case" (evidence/spec-tooling-1.log) | PASS |
| AC-3 | Seed named by a blocking or major finding: caught | "a blocking finding that names the seeded file is a catch"; "a NOT PROVEN mark on the seeded AC is a catch"; "a report is read in the forms reviewers write it" (evidence/spec-tooling-1.log) | PASS |
| AC-4 | Unrelated findings: missed; on a control: false | "unrelated findings are a miss"; "a minor finding or WEAK is not a catch"; "blocking and major findings on a control are false findings"; "what follows the findings is no part of the last one" (evidence/spec-tooling-1.log) | PASS |
| AC-5 | Scoring twice gives the same numbers | "scoring a run twice gives the same reports" (evidence/spec-tooling-1.log) | PASS |
| AC-6 | The report states outcomes, rates and what was evaluated | "the report states every case, the rates and what was evaluated"; "text and JSON carry the same numbers" (evidence/spec-tooling-1.log) | PASS |
| AC-7 | A failed or late reviewer is an error, exit code not 0 | "a failing reviewer is an error"; "a reviewer over its time limit is an error"; "an unparseable report is an error"; "a finding in another list form is read, and one that cannot be read is an error" (evidence/spec-tooling-1.log) | PASS |
| AC-8 | A missing commit is an error, the others run | "a case whose commit is missing is an error and the others run" (evidence/spec-tooling-1.log) | PASS |
| AC-9 | The checkout is as before | "the checkout is as before"; "an interrupted run leaves nothing: SIGHUP"; "git variables of the caller do not reach the checkout"; "worktrees of the user stay registered"; "an --out inside the checkout is refused" (evidence/spec-tooling-1.log) | PASS |
| AC-10 | Agent file unchanged, read-only tools, its hash | "the agent file is passed unchanged"; "the reviewer runs with the read-only tools" (evidence/spec-tooling-1.log) | PASS |
| AC-11 | The knowledge base records the baseline | "the knowledge base records the baseline" (evidence/spec-tooling-1.log) | PASS |

## Goal Assessment

The Goal asks for an eval that seeds known defects of four kinds into finished tickets and measures the
reviewer's catch rate, to be rerun when the reviewer, the policies or the model change. It exists, ran on the real
reviewer and gave a result: 6 of 8 caught, none missed among the edited changelogs, the missing tests and the direct
Kafka publishes.

What the ACs do not say:

- **The recorded baseline is no reference for later runs.** After it, a control was replaced, two keyword lists were
  narrowed and the reviewer's access was closed off. The eight seeded reviews score the same under the new rules. The
  page says so; the maintainer was asked about a second full run and has not decided. The next full run becomes the reference.
- **The two misses are a matter of severity.** The reviewer named both tautologies, line and fix, as `minor`,
  because other tests assert the same behaviour.
- **The eval found a real defect** in SPEC-0114 (follow-up below), on a ticket that had passed its own review.

## Policy Review

<!-- For each policy: PASS, N/A (with reason) or EXCEPTION (only if the design declared it).
     Answer the policy's review questions against the actual diff
     (`git diff $(git merge-base main HEAD)`), not against the design. -->

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contract |
| P-02 | Specification before code, generated models only | N/A | Tooling, no service code or model |
| P-03 | Never edit generated code | N/A | No generated file is touched |
| P-04 | Contracts evolve compatibly | N/A | No contract; the case and report formats are new |
| P-05 | Every state change is recorded in the event log | N/A | No application behaviour |
| P-06 | Kafka only through the transactional outbox | N/A | The seeded publishes exist only as patches and in throwaway repositories; never built |
| P-07 | Schema changes through new Liquibase changesets | N/A | The seeded changelog edits exist only as patches; no changelog of the repository is changed |
| P-08 | Concurrency and idempotency are explicit | N/A | No command handling; reviewer sessions run one after the other |
| P-09 | Commands and queries stay separate | N/A | No API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No application behaviour; no ticket state is changed |
| P-11 | Layering and conventions | PASS | Script, tests and fixtures sit in `specs/tools/` beside the engine, the cases in `specs/evals/` |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No service error; the script has its own exit codes |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | Tests were written first and seen failing, also for the review findings; no test needs a model |
| P-15 | Observability | N/A | No service; the report is the observation |
| P-16 | Security | PASS | The session has read tools and named inspection commands, reads only its own folder and a copy of the policies, loads no settings or MCP servers; no secret is read or stored |
| P-17 | Simplicity and dependencies | PASS | Node built-ins and git only; one script, one test file |
| P-18 | Modules build standalone | PASS | No build change; `node --test` still runs `spec-tooling` |
| P-19 | Documentation follows behaviour | PASS | New page `delivery/reviewer-eval.md`, linked from `spec-driven-development.md`, `index.md`, `log.md` and `specs/README.md` |

## Reviews

| Review | Ran | Findings |
|---|---|---|
| code-review | yes | 12 |
| security-review | n/a — no security-relevant path is changed | 0 |
| acceptance-review | yes | 7 |

The acceptance review ran on the diff after the code-review fixes. Its verdict: MET.

| Finding | Source | What | Resolution | Notes |
|---|---|---|---|---|
| F-1 | code-review | The reviewer could read the seeds in `specs/evals` of the checkout | fixed | A case is a repository of its own, the policies are copied, nothing else is readable. The transcripts of the ten sessions show that none read the seeds |
| F-2 | code-review | Findings in another layout were dropped silently | fixed | Bullets, `n)` and sub-headings are read; what cannot be read is an error |
| F-3 | code-review | The AC id as a keyword made any finding on that AC a catch | fixed | Removed; the name of the removed test and phrases for a missing test remain |
| F-4 | code-review | `control-0114` is no clean control | fixed | Replaced by `control-0106`, run once: no finding above minor |
| F-5 | code-review | The hooks path was a fixed name in the shared temp folder | fixed | `core.hooksPath` is the null device |
| F-6 | code-review | The user's settings could allow the reviewer more | fixed | `--setting-sources` is empty; tried in a real session |
| F-7 | code-review | `git worktree prune` could drop a worktree of the user | fixed | No worktree and no prune any more; tested |
| F-8 | code-review | A closed terminal left the reviewer running | fixed | SIGHUP is handled as SIGINT; `prepare` cleans up too |
| F-9 | code-review | A label or range before the mark lost the mark | fixed | Both are read; a missing mark on the seeded AC is an error |
| F-10 | code-review | Text after the findings was added to the last one | fixed | A finding ends at every heading, the section names count in any case |
| F-11 | code-review | Inherited `GIT_*` variables pointed the git calls at the checkout | fixed | They are removed from the environment at the start; tested |
| F-12 | code-review | The cases and the baseline were no `inputs` of `spec-tooling` | fixed | `verify-inputs.patch`, applied by the maintainer because the plan does not name `specs/config.json` |
| F-13 | acceptance-review | The baseline cannot be compared with a run of the committed cases | fixed | The page says so and why. A second full run needs the maintainer's go-ahead |
| F-14 | acceptance-review | An unreadable finding was dropped when another one was readable | fixed | An error under a severity heading or as a list item, whatever else was read; tested with the mixed case |
| F-15 | acceptance-review | The default run folder told the reviewer that this is an eval | fixed | It is `spec-review` now; tested without `--out` |
| F-16 | acceptance-review | The reflog led to the commit without the seed | fixed | No reflog is written and `ORIG_HEAD` is removed; tested |
| F-17 | acceptance-review | Each session leaves a transcript under `~/.claude/projects` | fixed | The page names them; they serve to audit a run |
| F-18 | acceptance-review | A label in capitals inside a finding cut it off | fixed | Only a line without indentation is a heading; tested |
| F-19 | acceptance-review | `specs/evals` and the baseline were no inputs (same as F-12) | fixed | The patch is applied; this verify run covers them |

## Automated Evidence

`node specs/tools/spec.mjs verify SPEC-0161`, summary in `evidence/last-run.json`:

```
Policy check (changes since main (merge-base d76897c2)): PASS
  WARN  [R10 P-17] docker-compose.yml: build or dependency change: record the decision in design.md (Alternatives & Decisions)

[spec-tooling] node --test

[oms-knowledge-base] node ../tools/okf-check/okf-check.mjs .
[oms-knowledge-base] exit 0 after 6s, log: specs/changes/SPEC-0161-evaluate-the-spec-reviewer-on-seeded-def/evidence/oms-knowledge-base-1.log

[oms-knowledge-base] npm --prefix ../tools/okf-check test
[oms-knowledge-base] exit 0 after 13s, log: specs/changes/SPEC-0161-evaluate-the-spec-reviewer-on-seeded-def/evidence/oms-knowledge-base-2.log

[oms-knowledge-base] node ../tools/okf-check/check-kb-refs.mjs ..
[oms-knowledge-base] exit 0 after 7s, log: specs/changes/SPEC-0161-evaluate-the-spec-reviewer-on-seeded-def/evidence/oms-knowledge-base-3.log

[oms-knowledge-base] node ../tools/docs-check/docs-check.mjs --root ..
[oms-knowledge-base] exit 0 after 3s, log: specs/changes/SPEC-0161-evaluate-the-spec-reviewer-on-seeded-def/evidence/oms-knowledge-base-4.log

[oms-knowledge-base] npm --prefix ../tools/docs-check test
[oms-knowledge-base] exit 0 after 17s, log: specs/changes/SPEC-0161-evaluate-the-spec-reviewer-on-seeded-def/evidence/oms-knowledge-base-5.log
[spec-tooling] exit 0 after 416s, log: specs/changes/SPEC-0161-evaluate-the-spec-reviewer-on-seeded-def/evidence/spec-tooling-1.log

verify: PASS (evidence/last-run.json)
```

Real reviewer sessions, outside the automated run: the full set (ten cases, no error), `changelog-0103` twice and
`control-0106` once with the final access rules. After the acceptance review only the parser, the folder name and the
reflog changed; the recorded run scores the same.

## Follow-ups

- **SPEC-0114 did not reach its goal**: `OmsQueryClient#toOrderDto` does not read `rejectReason` (nor `notices`), so
  the order snapshot never carries it. Suggested to the maintainer as a task of its own.
- Run the full set again and record it as the reference (ten reviewer sessions; needs the maintainer's go-ahead).
- Decide whether a tautological assertion should be `major` in the reviewer's prompt, and add a case whose
  tautology sits in the only test of an AC.

## Verdict

Verdict: GOAL MET
