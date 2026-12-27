# Proposal — SPEC-0161: Evaluate the spec-reviewer on seeded defects

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The `spec-reviewer` is the one judge in the workflow that fails silently.

- **Every other check says when it fails.** A gate names the missing section, a test names the
  failed assertion, the policy check names the rule. When the reviewer misses a defect, nothing
  happens: the ticket is done.
- **It is trusted with a lot.** With the default approvals, nothing after the design is seen by a
  human. The reviewer is what stands between "the tests pass" and "the goal is met", and the plan
  to let more work run unattended rests on it.
- **It changes without notice.** Its prompt (`.claude/agents/spec-reviewer.md`), the policies and
  the model behind it all change over time. Today nobody can say whether a change made it better
  or worse at finding defects.
- **There is material to test it with.** More than a hundred finished tickets are in the archive
  with their code on `main`. A known defect seeded into such a change has a known right answer.

The Goal asks whether the skills need evals. The reviewer is where a missed defect costs most, so
it comes first.

If nothing is done, trust in unattended verification stays an assumption.

## What Changes

- **A set of eval cases.** Each case is a finished ticket at the commit that completed it, plus a
  small change that seeds one known defect. The four kinds of defect are the ones the Goal names:
  - a test whose assertion is always true;
  - an acceptance criterion with no test;
  - an edited, already applied Liquibase changelog;
  - a direct Kafka publish from the command path.
- **Clean controls.** Some cases seed nothing, to count the findings the reviewer raises on a
  change that was accepted.
- **A command that runs the eval.** For each case it builds the code with the seeded defect in a
  place of its own, runs the reviewer on it with the agent definition as it is in the repository,
  and scores the reviewer's findings.
- **A report**, as text and JSON, with:
  - per case: caught or missed, and the findings;
  - the catch rate in total and per kind of defect;
  - the number of blocking and major findings on the clean controls;
  - what was evaluated: the model, a hash of the reviewer prompt and of the policies, the date.
- **A first result is recorded** in the knowledge base as the baseline.
- **It runs on demand**: when the reviewer prompt, the policies or the model change. It is not
  part of `spec verify` or of CI, because each case costs one reviewer run.
- **The working tree is not touched.** The eval leaves the checkout, its branch and its files as
  they were.

## Scope

### In scope

- The case format, at least ten cases, the runner, the scoring and the report.
- Tests of the runner and the scoring that need no model.
- The baseline result and a knowledge-base page that says how to run the eval and read it.

### Out of scope

- **Evals of the other skills** (propose, design, plan, implement).
- **A threshold that blocks anything.** The first run sets the baseline; a threshold can follow
  once the numbers are known.
- **Changing the reviewer prompt.** The eval measures it; improving it is a later ticket that can
  now be judged.
- **Scoring by a second model.** The first version scores by fixed rules.
- **Running in CI or on a schedule.**
- **The sibling repositories.** The cases come from the oms archive.

## Acceptance Criteria

- **AC-1** — Given the case set, when it is listed, then it has at least two cases of each of the
  four kinds of defect, taken from at least four different archived tickets, and at least two
  clean controls.
- **AC-2** — Given a case, when the eval prepares it, then the code is that of the case's commit
  with the seeded change applied, and the seeded change is the only difference from that commit.
- **AC-3** — Given a recorded reviewer output that reports the seeded defect as blocking or major
  and names the file the defect is in, when it is scored, then the case counts as caught.
- **AC-4** — Given a recorded reviewer output that reports only unrelated findings, when it is
  scored, then the case counts as missed, and on a clean control each blocking or major finding
  counts as a false finding.
- **AC-5** — Given the same recorded outputs, when they are scored twice, then both reports have
  the same numbers.
- **AC-6** — Given a finished eval run, when its report is read, then it states for each case
  caught, missed or error, the catch rate in total and per kind of defect, the false findings on
  the controls, the model, the hash of the reviewer prompt, the hash of the policies and the date,
  as text and as JSON with the same numbers.
- **AC-7** — Given a case whose reviewer run fails or exceeds its time limit, when the report is
  written, then the case is reported as an error, it is left out of the catch rate, and the
  command exits with a non-zero code.
- **AC-8** — Given a case whose commit is not in the repository, when the eval runs, then that
  case is reported as an error and the other cases still run.
- **AC-9** — Given a checkout with uncommitted changes, when the eval has run, then the branch,
  the staged and unstaged changes and the untracked files are the same as before, and nothing the
  eval created is left behind.
- **AC-10** — Given the reviewer's agent definition, when the eval runs a case, then the reviewer
  runs with that file unchanged and with its read-only tools, and the report's prompt hash is that
  file's hash.
- **AC-11** — Given the first full run, when the knowledge base is read, then a page records its
  report as the baseline and says how to run the eval.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. The seeded changelog edit exists only inside the eval's own copy of the code |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | None. The eval uses the maintainer's Claude Code login for the reviewer runs: about a dozen reviewer runs per full eval |
| Knowledge base | A page under `oms-knowledge-base/delivery/` with the method and the baseline, linked from `delivery/spec-driven-development.md`; `specs/README.md` names the eval |

## Open Questions

- [resolved] How is "caught" decided without judgement? → by fixed rules on the reviewer's
  structured findings: a finding of severity blocking or major that names the seeded file (and,
  where the case gives them, one of its keywords). The design fixes the rules, and AC-5 keeps them
  deterministic.
- [resolved] Where does the seeded code live while a case runs? → assumption: in a temporary git
  worktree at the case's commit, removed afterwards. AC-9 holds whatever the design chooses.
- [resolved] Is the eval specific to oms? → the cases are; the runner and the scoring are not. The
  design says whether the runner belongs to the installed engine or stays in oms.
- [resolved] Does it gate anything? → no. It reports. A minimum catch rate is set after the
  baseline is known.
- [deferred] Defects beyond the four kinds (a wrong rounding, a missing rollback, a race). → The
  case format takes any seeded change. More kinds are added once the first four have a baseline.
