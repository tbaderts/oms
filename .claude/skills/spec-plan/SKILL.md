---
name: spec-plan
description: Stage 3 of the spec workflow. Turn an approved design into tasks.md, an ordered, test-first task list where every task traces to acceptance criteria and has its own verify check, and pass the plan gate. Use when a ticket is at the plan stage.
argument-hint: "<ticket id>"
---

# Stage 3: Plan (tasks)

`spec` means `node specs/tools/spec.mjs`. Ticket: $ARGUMENTS.

The plan is what the implement stage executes **without further thinking about structure**. A
good plan makes implementation mechanical; a vague one makes it improvise.

## Write `tasks.md` → `## Tasks`

Format (parsed by the gate):

```markdown
- [ ] **T-1** Reject an empty search query in the search API schema and regenerate (AC-1)
  - files: api/search.yml
  - verify: `npm run generate` passes and the generated `SearchRequest` has `minLength: 1`
```

Rules:

1. **Order** (skip phases that do not apply):
   contracts + regeneration → schema migration → behaviour slices → wiring (API, messaging,
   config) → observability → documentation → policy check.
2. **Test-first per behaviour slice.** Each behaviour task says: write the failing test named in the
   design's Test Strategy, implement, make it green. Its `verify:` runs exactly that test, e.g.
   ``verify: `<the module's single-test command from specs/project.md> SearchControllerTest` passes``.
3. **Small.** One focused change per task, about one red→green cycle. Split anything that touches
   more than one layer *and* more than a handful of files.
4. **Traceable.** List the ACs each task serves in parentheses. Every AC needs at least one task;
   tasks with no AC (setup, docs) are allowed but should be rare.
5. **Checkable.** Every task has a `verify:` line with a command or an objective observation.
   "Code looks right" is not a check.
6. **Last task:** `Run the policy check` with verify `node specs/tools/spec.mjs check` exits 0. The full
   `spec verify` run belongs to the verify stage, after the reviews.

## Gate

```bash
node specs/tools/spec.mjs advance <id>
```

Exit 1: fix and re-run. Exit 3: approval configured for plan; summarise and stop. Exit 0: the
ticket is at implement. If `git.branchPerTicket` is true in `specs/config.json` and you are on
`main`, create the branch now: `git switch -c spec/<id-lowercase>-<slug>`. Then continue with
`spec-implement`.
