---
name: spec-verify
description: Verification stage of the spec workflow. Prove with evidence that a spec ticket really meets its goal, every acceptance criterion and every architecture policy. Reviews the finished diff (code review, security review where it applies, acceptance review by the spec-reviewer agent), then runs the automated gates, traces each AC to a passing test, and writes verification.md with a verdict. Use when a ticket is at the verify stage or the user asks "are we done / did we meet the goal".
argument-hint: "<ticket id>"
---

# Verify: is the goal really met?

`spec` means `node specs/tools/spec.mjs`. Ticket: $ARGUMENTS.

Your job here is to **try to prove the ticket is not done**, and to conclude GOAL MET only when that
fails. Self-assessment is biased toward "done", which is why this stage combines reviews by others,
machine evidence and traceability.

## 1. Review the finished diff

The reviews come before the full run, so that a confirmed finding does not cost a second one. Announce
each step when you start it, so that `spec status` shows where the verification is (the developer
cockpit will too, with DC-0012). They need no verify run.

1. **`spec step <id> code-review`** — run the `code-review` skill at level `medium` on the current diff.
   It looks for correctness bugs. The costlier levels are the user's choice. Where the skill is not
   available, review the diff for correctness bugs yourself and record `yes (manual)`.
2. **`spec step <id> security-review`** — it prints whether the diff touches a security-relevant path
   (`reviews.securityPaths` in `specs/config.json`). When it prints `required: …`, run the
   `security-review` skill. Otherwise record `n/a` with the reason it printed.
3. **`spec step <id> acceptance-review`** (with a note such as "second round" when you repeat it) — launch
   the **spec-reviewer** agent (Agent tool, `subagent_type: "spec-reviewer"`) with a prompt like:

   > Review spec ticket <id> in specs/changes/<dir>. Determine whether the implementation meets the
   > ticket Goal, every acceptance criterion in proposal.md and every policy in
   > specs/policies/architecture-policies.md. Base branch: main. The full verify run comes after this
   > review, so judge the diff and run single tests where you need to. Report findings as instructed.

   It starts with fresh context and a skeptical brief.

Tell each review which paths belong to the ticket: a plain `git diff` leaves out new, untracked files
(name them), and the checkout may also hold other work.

Record every finding in `verification.md` under `## Reviews`, one `F-<n>` row each, and resolve it:
- **confirmed**: fix it test-first, here at the verify stage, and write `fixed` with how. A finding that
  changes the design or an acceptance criterion reopens that stage instead: `spec reopen <id> design "<why>"`.
- **not a problem**: write `rejected` with the reason and the evidence.
- **confirmed but out of scope**: write `rejected` with that reason, and add it under Follow-ups.

After a fix that is more than a few lines, repeat the review that found the problem.
After a reopen for a change of the approach, repeat all three reviews: the record describes code that has
changed since. The verify gate checks this record. It cannot
check that a review ran, so never record one that did not.

A `verification.md` from before this order has `## Independent Review`: replace that section with the
`## Reviews` block of `specs/templates/verification.md`.

## 2. Automated evidence

Only when every finding is resolved:

```bash
node specs/tools/spec.mjs verify <id>
```

This runs the policy check and `verify` commands for every affected module plus its consumers
(`impacts` in `specs/config.json`: a contracts module also verifies the modules that consume it).
It can take several minutes, so use a long timeout or run it in the background.
It writes `evidence/last-run.json` and one log per command. While it runs, `spec status <id>`
shows the command it is on, its position, the elapsed and the usual time; that is how the user
follows it, so you need not report progress yourself.

When another run is using one of the modules, this one waits: `spec status` shows `queued behind <ticket>
(<module>)`. That is normal. Run it in the background, leave it alone, and don't start a second one or stop the run ahead of
it. `--no-wait` exits with code 4 instead of waiting.

After the run, announce the remaining steps in the same way: `spec step <id> trace`, `spec step <id>
policy`, `spec step <id> write-up`.

On failure: read the log tail, fix it test-first here, at the verify stage, and run it again. Reopen
(`spec reopen <id> implement "<failure>"`) only when the fix changes the approach. The next `spec verify` runs only the modules that changed since their last pass (and the
modules that consume them); the others are reused and marked so in `last-run.json`. Use
`spec verify <id> --all` when an earlier result is in doubt, for example after changing the
environment the commands run in. After `autopilot.maxVerifyAttempts` failed rounds on the same problem, block the ticket.

## 3. Trace every acceptance criterion

`spec step <id> trace`. For each AC in `proposal.md`:

- Find the test(s) that prove it (start from design → Test Strategy).
- Confirm they **ran and passed in this verify run**: check the test reports or the verify logs in
  `evidence/` (`specs/project.md` says where this repository's test reports are) for the test, with
  no failure and not skipped. If the log only lists files, re-run those test files verbosely.
- **Read the test.** Does its assertion really check the AC's *then* clause, for the AC's *given*
  context? A test that exercises the code but asserts something weaker does not count.
- If there is no adequate test, the result is FAIL: go back to implement.

## 4. Policy review against the actual diff

`spec step <id> policy`. `git diff $(git merge-base main HEAD)` plus untracked files. For each policy, answer its Check
questions against the code as written, not the design. `spec verify` already covers the `auto`
rules; the `review` ones are yours. `EXCEPTION` is only valid where design.md declared it and it
was approved.

## 5. Write `verification.md`

`spec step <id> write-up`.

- **Acceptance Criteria Results**: one row per AC: evidence (test class#method + log file),
  result `PASS` / `FAIL` / `PARTIAL`.
- **Goal Assessment**: re-read the Goal in `ticket.md`. Would the requester agree it is done, in
  spirit and not only by the letter of the ACs? Name any gap honestly. A gap between goal and ACs
  is a finding, not something to hide.
- **Policy Review**: every row `PASS` / `N/A` / `EXCEPTION` with notes for anything except PASS.
- **Reviews**: one row per review (did it run, how many findings) and one per finding with its resolution.
- **Automated Evidence**: summary of `evidence/last-run.json`.
- **Verdict**: `Verdict: GOAL MET` only if every AC passes, no blocking finding is open and the goal
  assessment has no material gap. Otherwise `Verdict: GOAL NOT MET` with the reason, then reopen
  the right stage.

Changing any code after the run makes the evidence stale; the gate checks a content fingerprint.
Re-run `spec verify` after the last code change.

## 6. Gate

```bash
node specs/tools/spec.mjs advance <id>
```

Exit 0 → `done`. Exit 3 → sign-off configured; present the verdict summary and stop. Then give the
user the outcome: the ACs with their evidence, follow-ups, and the suggested next step
(`/spec-archive <id>`, commit or PR).
