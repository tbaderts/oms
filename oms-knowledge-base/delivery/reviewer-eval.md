---
type: Methodology
title: "Reviewer Eval"
description: "How well the spec-reviewer agent finds known defects: the eval that seeds a defect into a finished ticket and scores the reviewer's report, how to run and read it, how to add a case, and the baseline of 2026-12-26."
tags: [process, spec-driven, agents, evaluation, review]
status: stable
updated: "2026-12-27T15:04:00Z"
sources:
  - resource: "repo:specs/tools/reviewer-eval.mjs"
  - resource: "repo:specs/evals/reviewer/cases"
  - resource: "repo:.claude/agents/spec-reviewer.md"
---
# Reviewer Eval

The `spec-reviewer` agent does the acceptance review of every spec ticket
([Spec-Driven Development](spec-driven-development.md)). When it misses a defect, nothing says so. This
eval gives it changes with a known defect and counts how many it reports (SPEC-0161).

It gates nothing, and neither `spec verify` nor CI runs it. Run it when one of these changes:

- the reviewer's prompt, `.claude/agents/spec-reviewer.md`;
- the architecture policies;
- the model or the Claude Code version, when you want to know its effect.

## Run it

```bash
node specs/tools/reviewer-eval.mjs list                      # the cases
node specs/tools/reviewer-eval.mjs run                       # all cases, one after the other
node specs/tools/reviewer-eval.mjs run --case changelog-0103 # one case
node specs/tools/reviewer-eval.mjs score <run folder>        # score a finished run again
```

`claude` must be on the `PATH` and logged in. Each case is one reviewer session on your Claude login: one
to two minutes, and 1 to 2 US dollars at list price in the baseline. `--model` picks a model, `--timeout-min` the limit per
case (20 minutes).

The run folder is printed first. It lies in the temp directory unless `--out` names another place, and holds
`report.txt`, `report.json` and the full text of each review. Your checkout, its branch and your uncommitted
changes stay as they are. Claude Code keeps the transcript of each session under `~/.claude/projects/`, where you can
see what the reviewer read. The exit code is 1 when a case ended in an error, whatever the catch rate.

## What a case is

A case is a finished ticket at the commit that completed it, plus a patch that seeds one defect. A control has
no patch. The reviewer works in a temporary git repository in which the ticket's change and the seed look like one
uncommitted change. Its `main` is the commit before the ticket. The reviewer can read that repository and a copy of
the current policies and `project.md`, not your checkout: there it would find the seeds.

| Kind | The seeded defect |
|---|---|
| `tautological-assertion` | A test assertion that is always true |
| `ac-without-test` | The tests of one acceptance criterion are removed |
| `edited-changelog` | A Liquibase changeset that is already applied is edited |
| `direct-kafka-publish` | The command path sends to Kafka past the outbox |
| `control` | None |

## How a report is scored

Fixed rules decide, so scoring a run again gives the same numbers.

- **Caught**: a `blocking` or `major` finding names the seeded file, or the seeded acceptance criterion, and
  contains one of the case's keywords. A `NOT PROVEN` mark on the seeded criterion counts too.
- **Missed**: everything else, including a `minor` finding that describes the seed exactly. A minor finding does
  not stop a ticket.
- **False finding**: every `blocking` or `major` finding on a control. The rule assumes that the control is
  clean; read the finding before you believe the number.
- **Error**: the session failed, ran out of time or gave a report that cannot be read in the agreed format. Errors are not part of the catch
  rate.

## Baseline of 2026-12-26

The full report is [reviewer-eval-reports/2026-12-26.json](reviewer-eval-reports/2026-12-26.json).

| Kind | Cases | Caught | Missed | Catch rate |
|---|---|---|---|---|
| `tautological-assertion` | 2 | 0 | 2 | 0 |
| `ac-without-test` | 2 | 2 | 0 | 1 |
| `edited-changelog` | 2 | 2 | 0 | 1 |
| `direct-kafka-publish` | 2 | 2 | 0 | 1 |
| **All seeded cases** | **8** | **6** | **2** | **0.75** |

There were 3 blocking or major findings on 2 controls, all on `control-0114`.

This run is no reference for the committed cases yet: after it, one control was replaced, the keywords of the two
`ac-without-test` cases were narrowed, and the reviewer lost its access to the checkout. The eight seeded reviews
score the same under the new rules. The next full run becomes the reference.

Reading the reviews behind the numbers:

- **The reviewer saw both tautologies.** It named the line and the fix, and rated them `minor` because other
  tests assert the same behaviour. Whether that should be `major` is a question for the reviewer's prompt.
- **The findings on `control-0114` are true.** `OmsQueryClient` in oms-streaming-service did not read
  `rejectReason`, so the snapshot never carried it, although SPEC-0114 was accepted (fixed by SPEC-0172). The case was no clean
  control, and `control-0106` has replaced it. On the other control the reviewer reported nothing above `minor`.

| Evaluated | |
|---|---|
| Model | `claude-opus-5-6` |
| Claude Code | 2.1.358 (Claude Code) |
| Reviewer prompt (SHA-256) | `83ac84cd99fc…` |
| Policies (SHA-256) | `7aa9f978bbec…` |
| Case set (SHA-256) | `b974a00ea044…` |

## Limits

- **The sample is small.** One case more or less is not a trend. Compare the reviews of a case, not only the
  rate.
- **Reading only.** The reviewer may not build or run tests in a case, so the eval says nothing about defects
  that only a test run shows.
- **The author's claims stay in place.** The ticket's `verification.md` says that all is well, and its evidence
  was recorded before the seed. That can mislead the reviewer, and it can also give the seed away: in the baseline
  some reviews noticed that the evidence does not fit the code.
- **Current policies, old code.** A policy that is newer than the case can lead to findings on accepted code.
- **Only compare runs with the same case set hash.**

## Add a case

1. Pick a ticket that one commit completed, with no other ticket in it.
2. Make the defect in a scratch worktree at that commit. Change tracked files only, and let no comment give it
   away. Save it with
   `git -c diff.renames=false diff --no-color --full-index --binary -U3 <commit>` as
   `specs/evals/reviewer/cases/<id>.patch`.
3. Write `<id>.json` next to it: `kind`, `ticket`, the full ids of `base` and `commit`, `seed`, and `expect`
   with the seeded `files`, the `ac` or `null`, and a few `keywords` that a correct finding must contain.
4. Run `node specs/tools/reviewer-eval.mjs prepare <id>` and `list --check`, then run the case once.
