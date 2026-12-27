# Proposal — SPEC-0156: Review the diff before the full verify run

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The only review in the workflow comes after the most expensive step, and it is an acceptance
review, not a code review.

- **Order of work today** (`.claude/skills/spec-verify/SKILL.md`): first `spec verify`, which runs
  every affected module's build and tests; then the trace of the acceptance criteria, the policy
  review, the independent review by the `spec-reviewer` agent, and the write-up.
- **A confirmed finding costs a second full run.** The reviewer reads the code after the run. A
  fix makes the evidence stale, so `spec verify` runs again. For oms-core one run takes about
  16 minutes (966 s in the evidence of SPEC-0139).
- **It happens often.** The spec process analysis of 2026-12-17 found that 60 of 137 tickets were
  sent back to implement by the reviewer after a verify run.
- **No step looks for plain bugs.** The `spec-reviewer` judges the goal, the acceptance criteria
  and the policies. Claude Code's built-in `/code-review` looks for correctness bugs in a diff,
  and `/security-review` for security problems. Neither is part of the workflow.

If nothing is done, more than four tickets in ten keep paying for two full verify runs, and
correctness bugs outside the acceptance criteria are found only by chance.

## What Changes

- **The reviews run on the finished diff before the full `spec verify` run.** The verify stage
  starts with:
  1. a code review of the diff with the built-in `/code-review`;
  2. a security review with `/security-review`, when the diff touches paths the project marks as
     security-relevant;
  3. the acceptance review by the `spec-reviewer`.

  Then come the fixes, and only then `spec verify`. After the run, the author traces each
  acceptance criterion to a test that passed in that run, as today.
- **Each finding is recorded in `verification.md`** with its source (code review, security review,
  acceptance review) and its resolution: `fixed`, or `rejected` with the reason.
- **The verify gate checks the record.** It fails while the review section is missing, while a
  finding has no resolution, while a rejected finding has no reason, or while the security review
  is missing although the diff touches a security-relevant path.
- **The project says which paths are security-relevant**, in `specs/config.json`. In oms: the
  security packages, the command controller, the command API contract and the Keycloak realm.
- **`spec status` shows the review steps.** `spec step` accepts them before a verify run exists,
  and the progress line counts them.
- **A plan no longer ends with the full run.** Today the last task of every plan is
  `Run spec verify`, so the full run happens at the end of implement, before any review. The last
  task becomes the policy check (`spec check`), and the full run belongs to the verify stage,
  after the reviews.
- **The skills say the new order**: `spec-verify`, the end of `spec-implement`, and the last
  task in `spec-plan` and in the tasks template.
- A ticket that passed its verify gate before this change is not checked again.

## Scope

### In scope

- The review section of the `verification.md` template and the verify gate's checks.
- The security-relevant paths in `specs/config.json`.
- The review steps in `spec step` and `spec status`.
- The `spec-plan` skill and the `tasks.md` template (the last task of a plan).
- The `spec-verify` and `spec-implement` skills, `specs/README.md` and the knowledge-base delivery
  page.
- Refreshing the installed engine in developer-cockpit and knowledge-server.

### Out of scope

- **The content of `/code-review` and `/security-review`.** They are Claude Code's own.
- **Review levels above the default.** The skill names the level; the costly levels stay a human
  choice.
- **Posting findings to a pull request.** That comes with the branch and pull request workflow
  (SPEC-0159).
- **Changing the `spec-reviewer` prompt.** SPEC-0161 evaluates it first.
- **Proving that a review really ran.** The gate checks the record, as it does for the independent
  review today.
- **Showing the review steps in the developer cockpit.** The JSON is additive; a cockpit ticket
  can use it.

## Acceptance Criteria

- **AC-1** — Given a ticket at verify whose `verification.md` has no review section, or one with a
  fill marker left, when the verify gate runs, then it fails and names the section.
- **AC-2** — Given a review section with a finding whose resolution is empty, when the gate runs,
  then it fails and names the finding. With the resolution `fixed` it passes that check.
- **AC-3** — Given a finding with the resolution `rejected` and no reason, when the gate runs,
  then it fails. With a reason it passes that check.
- **AC-4** — Given a review section that states that the reviews found nothing, when the gate
  runs, then it passes that check.
- **AC-5** — Given a ticket whose diff touches a path listed as security-relevant, when the gate
  runs and the review section has no security review entry, then it fails and names the path.
  When no listed path is touched, an entry `n/a` passes.
- **AC-6** — Given a ticket at verify with no verify run yet, when `spec step <id> code-review` is
  run, then it is accepted, and `spec status` and `status --json` show that step.
- **AC-7** — Given a ticket whose review steps were announced and whose verify run then starts,
  when `spec status` is read, then the progress line counts the review steps before the run and
  the remaining steps after it.
- **AC-8** — Given a ticket that passed its verify gate before this change, when `spec ci` checks
  it, then it still passes without a review section.
- **AC-9** — Given a repository whose `specs/config.json` lists no security-relevant paths, when
  the gate runs, then the security review is never required and the other checks apply.
- **AC-10** — Given developer-cockpit and knowledge-server, when `spec install <repo> --check`
  runs after this change, then it reports no drift.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | None |
| Data (tables, migrations) | None. `specs/config.json` gains the security-relevant paths; `verification.md` gains a section |
| Events / Kafka topics | None |
| Consumers (oms-ui, downstream) | Tickets in flight: a ticket at verify when this lands needs the new section. developer-cockpit and knowledge-server get the refreshed engine. The cockpit reads steps through `status --json`, which only gains values |
| Knowledge base | `specs/README.md`, `specs/docs/01-spec-driven-process.md`, `oms-knowledge-base/delivery/spec-driven-development.md` |

## Open Questions

- [resolved] Skills or the built-in mechanism? → the built-in `/code-review` and
  `/security-review`, called from the `spec-verify` skill. They are maintained by Claude Code and
  need no prompt of ours.
- [resolved] Does the acceptance review also move before the run? → yes. Its findings are the ones
  that cost the second run today. What needs the run, that each test passed in it, stays after
  the run as the author's trace.
- [resolved] How is "security-relevant" decided? → by path patterns in `specs/config.json`,
  checked against the ticket's diff. That is deterministic and each repository sets its own.
- [resolved] Must this wait for SPEC-0155? → yes for the implementation. Both change the verify
  code of the engine, and SPEC-0155 is in progress in another session.
- [resolved] What about plans written before this change, whose last task is `Run spec verify`?
  → the `spec-implement` skill tells the author to rewrite that task to the policy check and to
  record it under Notes, as for any task changed during implementation. The plan gate does not
  check the last task, so no ticket fails a gate over it.
- [deferred] A change made after the reviews, for a failing test in the full run, is not reviewed
  again. → The author's trace and the gate's fingerprint cover the run. A second review round
  after large fixes stays the author's judgement, as today.
