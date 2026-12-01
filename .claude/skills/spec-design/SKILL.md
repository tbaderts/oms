---
name: spec-design
description: Stage 2 of the spec workflow. Write design.md for a spec ticket (approach, contract changes, persistence, events, state machine, decisions, risks, test strategy per acceptance criterion, compliance with every architecture policy) and pass the design gate. Use when a ticket is at the design stage.
argument-hint: "<ticket id>"
---

# Stage 2: Design (how)

`spec` means `node specs/tools/spec.mjs`. Ticket: $ARGUMENTS.

The design must be concrete enough that the plan can be written without re-reading the code, and
checked line by line against `specs/policies/architecture-policies.md`.

## 1. Inputs

- `proposal.md`: every AC must be addressed.
- `specs/policies/architecture-policies.md`: read all policies; you will rule on each one.
- `specs/project.md`: this repository's documentation, framework specs, patterns and test
  conventions. Read the ones that apply fully rather than skimming.
- **The closest existing example in the code.** Find the most similar existing flow (`specs/project.md`
  names typical ones) and design the change as a sibling of it. Following existing patterns beats
  inventing new ones.

## 2. Write `design.md`

Replace every `<!-- FILL … -->`. Specifically:

- **Contract Changes**: the actual contract snippets (API specs, schemas, IPC or tool signatures),
  not prose, and whether they are compatible. "None — <reason>" when nothing changes.
- **Data & Persistence**: schema or file-format changes and how they are migrated (`specs/project.md`
  says how this repository does migrations). Never rewrite an applied migration.
- **Events & Messaging**: events, messages and topics, and consumer idempotency, where relevant.
- **Domain, State & Orchestration**: state transitions, validation and the error responses.
- **Alternatives & Decisions**: at least the main decision with a rejected alternative. Any new
  dependency or build change must be justified here.
- **Test Strategy**: a table with **every AC**, its test level and the concrete test class#method
  (existing or to be created), following the test conventions in `specs/project.md`.
- **Policy Compliance**: one row per policy, already listed. Status:
  - `comply` + *how* in a few words (e.g. "new changelog 005-…, no edits to 001–004");
  - `n/a` + why it does not apply;
  - `exception` + justification. Use this only when complying would clearly be worse. It forces
    human approval of the design, which is intended.
- **Knowledge Base Updates**: which documentation pages change (see `specs/project.md`).

If designing reveals that the proposal is wrong (an AC is untestable, scope is missing), do not
paper over it: `spec reopen <id> proposal "<why>"` and fix the proposal. That clears the proposal
approval, so a human reviews it again.

## 3. Self-check, then gate

Before advancing, re-read the design against each AC and ask: *could a different engineer
implement this without asking me anything?* Then:

```bash
node specs/tools/spec.mjs advance <id>
```

- Exit 1: fix and re-run.
- Exit 3: approval needed (policy exception or configured). Summarise the exception(s) and the
  trade-off for the user, ask them to run `spec approve <id>`, and stop.
- Exit 0: continue with `spec-plan`.
