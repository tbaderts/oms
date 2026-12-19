# Design — SPEC-0153: Ask for design approval and allow requesting changes

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All of this is in `specs/tools/spec.mjs` (the engine) and `specs/config.json`.

- **Approval.** `approvalRequired(stage, r)` is true when `CONFIG.approvals[stage] === true`, or for
  a design with a policy exception. `cmdAdvance` runs the gate and, when approval is required and
  the stage is not in `meta.approvals`, sets `meta.awaiting = stage`, logs
  `<stage> gate passed; awaiting human approval` and exits 3. `cmdApprove` adds the stage to
  `approvals`, clears `awaiting` and calls `cmdAdvance` again. So a design approval already works
  end to end (it is used today for policy exceptions); only `approvals.design` is `false`.
- **Waiting.** `cmdWait` polls `ticket.md` while `meta.awaiting` is set or the status is `blocked`,
  then prints the new state and the log lines written since it started. `hookStop` skips tickets
  that are awaiting, blocked or done, and otherwise denies the stop with `NEXT[status]`.
- **Human-only commands.** `hookPreTool` denies a Bash or PowerShell command that matches
  `/spec\.mjs["']?\s+(approve|withdraw)\b/`.
- **Ticket state** is the front-matter of `ticket.md`, read by `parseFrontmatter` into `meta` and
  written by `saveTicket`. Optional keys are added when needed (`withdrawn_from`,
  `withdrawn_reason`); the cockpit reads `meta` from `list --json` and ignores keys it does not
  know (`SpecTicketsService.toSummary`).
- **JSON.** `ticketJson(t)` is the ticket object of `list --json`; `statusJson(t)` spreads it and
  adds goal, log, tasks, gate, evidence and `next` (from `nextStep(t)`).
- **Closest example:** `cmdWithdraw` (SPEC-0040): a human-only command with a reason, its hook
  rule, its refusals before anything is written, and its tests. Tests are in
  `specs/tools/spec.test.mjs`: they build a temp git repository with `repoWith(...)`, run that
  repository's copy of the CLI with `spec(repo, args, input)` and assert exit code and output.
- **Sibling repositories.** `siblingRepoChecks` in the same test file already fails when a checked
  out developer-cockpit or knowledge-server holds an engine copy that differs from oms's.
- **Knowledge base.** `oms-knowledge-base/delivery/spec-driven-development.md` is the overview of this
  workflow. Its "Stages and gates" table says the design gate is "Automatic, unless a policy
  exception needs approval".
- Read: `specs/README.md`, the five stage skills and `spec-run`, SPEC-0040 and SPEC-0112 designs,
  `oms-knowledge-base/delivery/spec-driven-development.md`.

## Approach

1. **Configuration.** `specs/config.json` → `approvals.design: true`. The requester already set this
   in oms in commit 7abc73b (2026-12-17), so this ticket's own design is the first to stop for
   approval; what is left of this step is the AC-1 test that pins it and the two sibling
   repositories (step 9). No engine change is needed for the stop itself. `spec install` already copies `CONFIG.approvals` into a new repository's
   starter config.
2. **`spec request-changes <id> "<feedback>" [--by name]`**, new `cmdRequestChanges(t, feedback, opts)`
   next to `cmdApprove`:

   ```js
   function cmdRequestChanges(t, feedback, opts) {
     const text = feedback.replace(/\r?\n/g, ' ').trim();
     if (!text) fail(`usage: ${CLI} request-changes <id> "<feedback>"`);
     const stage = t.meta.awaiting;
     if (t.meta.status === 'blocked') fail(`${t.id} is blocked; unblock it first`);
     if (!stage) fail(`${t.id} is not awaiting approval (status ${t.meta.status}). Changes are requested on a stage `
       + `that awaits approval; to go back to an earlier stage use \`${CLI} reopen ${t.id} <stage> "<reason>"\``);
     const by = opts.by || gitUser() || 'unknown';
     Object.assign(t.meta, { awaiting: '', changes_requested: text, changes_requested_stage: stage, changes_requested_by: by });
     logTo(t, `changes requested on ${stage} by ${by}: ${text}`);
     saveTicket(t);
     console.log(`${t.id}: changes requested on ${stage}. The author revises ${DOCS[stage]} and runs \`${CLI} advance ${t.id}\`.`);
   }
   ```

   Every refusal happens before `saveTicket`, so a refused call leaves `ticket.md` untouched (AC-5).
   `main()` gets `case 'request-changes': return cmdRequestChanges(ticket(), args.slice(1).join(' '), opts);`
   and `HELP` a line under `approve`: `request-changes <id> "<feedback>"   human only: send a stage that awaits approval back with feedback`.
3. **Outstanding feedback.** One helper reads it, one clears it:

   ```js
   const asText = v => (Array.isArray(v) ? `[${v.join(', ')}]` : String(v ?? ''));
   function changesRequested(t) {
     const stage = asText(t.meta.changes_requested_stage);
     return stage ? { stage, feedback: asText(t.meta.changes_requested), by: asText(t.meta.changes_requested_by) } : null;
   }
   function clearChangesRequested(t) {
     for (const k of ['changes_requested', 'changes_requested_stage', 'changes_requested_by']) delete t.meta[k];
   }
   ```

   `asText` is needed because `parseValue` turns a value such as `true` or `[x]` into a boolean or
   an array. The keys are deleted, not emptied, so a ticket without outstanding feedback has the
   same front-matter as today.
   - Cleared in `cmdAdvance` whenever the gate passes (both when it sets `awaiting` again and when
     it moves to the next stage; in the first case the ticket is saved even if `awaiting` was
     already that stage), in `cmdReopen` and in `cmdWithdraw`.
   - `ticketJson(t)` gains `changesRequested: changesRequested(t)` (so `list --json` and
     `status --json` both carry it; `null` when there is none).
   - `nextStep(t)`: with outstanding feedback it returns
     `Changes were requested on <stage> by <by>: <feedback> Revise <doc>, then \`spec advance\`.`
     `cmdStatus` prints it as `Next:` and adds `(changes requested)` to the status line; `cmdList`
     adds the same suffix in the status column; `cmdWait`'s `describe` adds it to the state it prints.
4. **Hooks.**
   - `hookPreTool`: the pattern becomes `(approve|withdraw|request-changes)\b` with its own message:
     `Requesting changes is the requester's action. Do not run \`spec request-changes\`; to rework
     a document that awaits approval, edit it and run \`spec advance\` again.`
   - `hookStop`: the deny message uses `nextStep(t)` instead of `NEXT[t.meta.status]`, so an agent
     that tries to stop after changes were requested is told the feedback. Nothing else changes:
     once `awaiting` is cleared the ticket is again one the Stop hook holds (AC-7).
5. **`spec wait`** needs no logic change: clearing `awaiting` ends the poll, and the
   `changes requested on …` line is among the log lines it prints (AC-4).
6. **Skills** (engine files, installed into the siblings):
   - `spec-design` §3: exit 3 is the usual outcome. Summarise the key decisions (and any policy
     exception), say how to approve or request changes, and stop. Do not `spec block` a design to get
     it reviewed.
   - `spec-propose` §3 and `spec-design` §3: when the requester answers with `changes requested`,
     revise that document along the feedback and run `spec advance` again.
   - `spec-run`: the hook list names `spec request-changes`; "Report when stopping" gives both
     commands (`! node specs/tools/spec.mjs approve <id>` and
     `! node specs/tools/spec.mjs request-changes <id> "<feedback>"`); "Wait for the human" says that
     when the wait output shows `changes requested`, the agent revises that stage's document,
     advances (exit 3 again), reports what changed and waits again; an autonomy rule says never to
     run `request-changes`.
7. **`specs/README.md`**: the commands block, the diagram caption and "Human gates and autonomy"
   (proposal and design are approved by default; how to request changes), a short "Requesting
   changes" section after "Withdrawing a ticket", and the hook table cell
   (`spec approve`, `spec request-changes` and `spec withdraw`).
8. **Knowledge base**: `oms-knowledge-base/delivery/spec-driven-development.md`, see Knowledge Base
   Updates.
9. **Sibling repositories**: `node specs/tools/spec.mjs install ../developer-cockpit` and
   `../knowledge-server`, then `approvals.design: true` in each repository's `specs/config.json`.
   The changes stay uncommitted there for the requester.

What Changes → where:

| Proposal bullet | Where |
|---|---|
| design stage asks for approval | `specs/config.json` (step 1) |
| `spec request-changes` | `cmdRequestChanges`, `main`, `HELP` (step 2) |
| status and JSON show the feedback until resubmitted | `changesRequested`, `ticketJson`, `nextStep`, `cmdStatus`, `cmdList`, clearing in `cmdAdvance` (step 3) |
| human action only | `hookPreTool` pattern (step 4) |
| skills and README | steps 6 and 7, and the knowledge-base overview (step 8) |
| reopened design needs approval again | unchanged `cmdReopen` (it already clears approvals from that stage on) plus step 1 |
| sibling repositories | step 9 |

## Contract Changes

None in OpenAPI or Avro. The CLI's interface changes additively:

- New command `request-changes <id> "<feedback>" [--by name]`: exit 0 on success, 1 on refusal.
- `list --json` → each ticket, and `status --json`, gain

  ```json
  "changesRequested": { "stage": "design", "feedback": "…", "by": "Toni Badertscher" }
  ```

  or `"changesRequested": null`. The same values are also in `meta` as `changes_requested`,
  `changes_requested_stage` and `changes_requested_by` while feedback is outstanding.
- No existing command changes its exit code. Text output gains the `(changes requested)` suffix
  and a different `Next:` line only while feedback is outstanding.

## Data & Persistence

`ticket.md` front-matter gains three optional keys, present only while feedback is outstanding:
`changes_requested` (one line of text), `changes_requested_stage`, `changes_requested_by`. No
migration: tickets without them read as "none", and the template is unchanged. The log line
`changes requested on <stage> by <user>: <feedback>` is the permanent record.

## Events & Messaging

None — the spec tooling has no events or Kafka.

## Domain, State & Orchestration

Ticket stages are unchanged. One new transition inside a stage:

```
<stage>, awaiting=<stage>  --request-changes-->  <stage>, awaiting='' + feedback outstanding
<stage>, feedback outstanding  --advance (gate passes)-->  <stage>, awaiting=<stage>, feedback cleared
```

`approvals` is never changed by `request-changes`. Refusals (exit 1, nothing written): no feedback
text; ticket not awaiting approval; ticket blocked (even if it was awaiting when it was blocked).
An archived or withdrawn ticket is not resolved by the command at all (`No ticket matches`).

## Alternatives & Decisions

- **Decision — switch the existing approval on instead of a new "review" state.** Alternative: a
  `review` flag separate from approval. Rejected: the approval gate already stops, waits, shows in
  the cockpit and resumes; the only missing piece was the setting.
- **Decision — `request-changes` keeps the ticket at its stage.** Alternative: reuse `spec reopen`.
  Rejected: reopen moves to an earlier stage and clears that stage's approval; changes on a design
  would throw away the proposal approval.
- **Decision — outstanding feedback in the front-matter.** Alternative: derive it from the log
  (last `changes requested` line after the last `awaiting` line). Rejected: the log is free text
  that notes also write to; a state that tools act on belongs in `meta`, like `blocked_reason`.
- **Decision — feedback is cleared when the gate next passes**, not when the document is edited.
  The engine cannot tell whether an edit answered the feedback; the resubmission is the author's
  statement that it did, and the requester judges it at the next approval.
- **Decision — a blocked ticket refuses `request-changes`.** Alternative: clear `awaiting` and stay
  blocked. Rejected: two human signals on one ticket at once; unblock first.
- **Decision — the hook test for the new rule goes into `spec.test.mjs`** (where
  `process rules hold everywhere` already checks `approve`), not into
  `tools/spec-hooks/check-hooks.test.mjs`. That file is outside the `spec-tooling` module and tests
  the registration, which does not change.
- **Decision — sibling READMEs are not edited.** They are each repository's own copy, already
  behind oms's (they lack the SPEC-0112 text). Follow-up for those repositories.
- **Changed after the proposal approval — the ticket also covers `oms-knowledge-base`.** The
  proposal's Impact table said no knowledge-base page describes the approval flow; one does
  (`delivery/spec-driven-development.md`). P-19 requires updating it, so the module was added
  (`spec set modules spec-tooling,oms-knowledge-base`) and the Impact rows were corrected. No
  acceptance criterion or scope item changed.
- **Changed during implementation — one existing test was adjusted.** `oms config keeps SPEC ids and
  an unchanged list (SPEC-0086 AC-1)` compares `list --all --json` of the committed engine with the
  working one and failed on the new `changesRequested` field. It now asserts that the field is
  `null` for every existing ticket and that the rest of the listing is identical. The additive
  field is the approved AC-3; no other output changed.
- **Changed during implementation — a bare `--by` falls back to the git user** in
  `request-changes`, instead of recording the flag's `true`.
- **Changed after the independent review.**
  - The adjusted SPEC-0086 AC-1 test asserted `changesRequested === null` for every live ticket, so
    it would have failed whenever a ticket had feedback outstanding. It now asserts null exactly
    when the ticket has no `changes_requested_stage`.
  - Feedback is flattened on any line break, also a lone carriage return and the Unicode line
    separators, which would otherwise cut the front-matter value.
  - A stage without a document (implement, when `approvals.implement` is on) is named
    "the implement work" in the messages instead of `undefined`.
  - `cmdAdvance` saves the cleared feedback also when `awaiting` was already that stage (a
    hand-edited ticket), as step 3 of the approach says.
  - New tests: odd feedback text through the front-matter, clearing in reopen and withdraw, feedback
    on a blocked ticket, a reopened design needing approval again; two proxy assertions tightened.
  - Accepted, not changed: feedback written as a list (`[a,b]`) is shown normalised (`[a, b]`),
    because the front-matter parser reads it as a list. The log line keeps the original text.
  - **The sibling READMEs are now updated after all** (reverses the decision above): each said the
    default asks only for proposal approval, which contradicted the setting this ticket puts into
    its config. Both are now copies of oms's `specs/README.md`, whose stale reference to the
    cockpit's `spec/03-features.md` was corrected to `spec/03-views.md` first.
  - `specs/docs/01-spec-driven-process.md` and `02-adoption-guide.md` described proposal-only
    approval; the sentences that became false were corrected. The `spec-new` skill names both
    approval stops.
- No new dependency or build change.

## Risks & Mitigations

- **The implementation edits `specs/tools/spec.mjs`, `specs/config.json`, `specs/README.md` and `.claude/skills`,**
  and the hook denies the first two while any ticket is on autopilot, this one included.
  Mitigation: at the implement stage the ticket is blocked with that reason and the requester
  switches autopilot off (as on SPEC-0086 and SPEC-0112). The tests run a copy of the engine in a
  temp repository and never go through the live hook.
- **Tickets in flight when the setting flips.** A ticket already past design is unaffected
  (`approvalRequired` is only consulted at the design gate). A ticket at design, or blocked for a
  design review after it advanced to plan, behaves as today: unblock continues it.
- **A reopened design waits for approval again.** Accepted in the proposal.
- **Feedback text that looks like a flag** (`--x`) is parsed as an option by `parseArgs`; the same
  holds for `block` and `note` today. The command then fails with the usage message; nothing is
  written.
- **Front-matter values are one line.** Newlines in the feedback become spaces, as for
  `blocked_reason`.
- **Timing in the `spec wait` test.** The test starts `spec wait --interval 1` asynchronously,
  waits for its first output line before calling `request-changes`, and has a 20 s timeout.

## Test Strategy

All tests go into `specs/tools/spec.test.mjs` (run by `node --test` in `specs/tools`, the
`spec-tooling` verify command), as a group "SPEC-0153: design approval and request-changes".

**Fixture.** A helper `awaitingTicket(stage)` builds `repoWith({ engine: NEW_ENGINE(), config:
baseConfig() })` (oms's real `approvals`, one module `app`), creates a ticket with
`spec new "T" --modules app --goal "g"`, and fills its documents with `fillDoc(repo, file)`: every
unfilled policy cell of the template becomes `| n/a | fixture |`, and every other template
placeholder comment becomes `Fixture: AC-1, given a, when b, then c.` It then runs `spec advance 1` (exit 3 at
proposal); for `design` it runs `spec approve 1 --by Tester`, fills `design.md` and advances again.
A helper `meta(repo)` parses the fixture ticket's front-matter and `ticketText(repo)` reads the file.

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (CLI in temp repo) | `spec.test.mjs` → `the design stage stops for approval (SPEC-0153 AC-1)` | `JSON.parse(NEW_CONFIG()).approvals.design === true`; with the fixture at design, `advance` → code 3, `status: design`, `awaiting: design`, log line `design gate passed; awaiting human approval`; `approve 1 --by Tester` → `status: plan` |
| AC-2 | unit (CLI in temp repo) | `spec.test.mjs` → `request-changes clears the wait and keeps the stage (SPEC-0153 AC-2)` | for `proposal` and for `design`: `request-changes 1 "Use one table"` → code 0, `awaiting` empty, status unchanged, stage not in `approvals`, log matches `changes requested on <stage> by Spec Test: Use one table` |
| AC-3 | unit (CLI in temp repo) | `spec.test.mjs` → `status and json show the feedback until the stage is resubmitted (SPEC-0153 AC-3)` | after `request-changes`: `status 1` output contains `changes requested`, the stage and the feedback; `status 1 --json` and `list --json` have `changesRequested` deep-equal `{ stage, feedback, by }`; then `advance 1` → code 3 and both JSON outputs have `changesRequested === null`, `status 1` no longer contains the feedback, and `ticket.md` has no `changes_requested` key |
| AC-4 | unit (CLI in temp repo) | `spec.test.mjs` → `a running wait returns with the feedback (SPEC-0153 AC-4)` | `spec wait 1 --interval 1` spawned asynchronously; after its `waiting for a human` line, `request-changes 1 "Split AC-2"`; the wait exits 0 and its output contains `now design` and `changes requested on design by Spec Test: Split AC-2` |
| AC-5 | unit (CLI in temp repo) | `spec.test.mjs` → `request-changes refuses a ticket that is not awaiting, and empty feedback (SPEC-0153 AC-5)` | ticket in progress at proposal; ticket awaiting then `block`ed; ticket set to `done`; awaiting ticket with no feedback argument: each → code 1, stderr names the reason (`not awaiting approval` with `reopen`, `is blocked`, usage), and `ticket.md` is identical before and after |
| AC-6 | unit (CLI in temp repo) | `spec.test.mjs` → `the hook reserves request-changes for humans (SPEC-0153 AC-6)` | `hook pre-tool` with `{ tool_input: { command: 'node specs/tools/spec.mjs request-changes SPEC-0001 "x"' } }` → code 2, stderr matches `Requesting changes is the requester's action`; the same with `note`, `status` and `advance` → code 0 |
| AC-7 | unit (CLI in temp repo) | `spec.test.mjs` → `the stop hook holds a ticket again after changes were requested (SPEC-0153 AC-7)` | fixture awaiting design with `autopilot 1 on`: `hook stop` (input `{}`) → code 0; after `request-changes`: `hook stop` → code 2, stderr contains `SPEC-0001`, `design` and the feedback; after `advance` (awaiting again): `hook stop` → code 0 |
| AC-8 | unit (file content) | `spec.test.mjs` → `README and skills describe design approval and request-changes (SPEC-0153 AC-8)` | `specs/README.md` contains `spec.mjs request-changes`, a `## Requesting changes` heading, `spec request-changes` in the hook table row, and states proposal and design approval as the default; `spec-run` and `spec-design` SKILL.md contain `request-changes` and `changes requested`; `spec-propose` contains `changes requested` |
| AC-9 | unit (sibling checkouts) | `spec.test.mjs` → `<repo> asks for design approval and has the current engine (SPEC-0153 AC-9)`, one per sibling, skipped when it is not checked out | `omsSpec(['install', repo, '--check'])` → code 0; the repository's `specs/config.json` has `approvals.design === true` |

The existing tests stay green: `process rules hold everywhere (SPEC-0086 AC-2)` still denies
`approve`, the install tests copy `approvals` into a starter config, and `siblingRepoChecks` pass
after the sibling engines are refreshed.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched; spec tooling only |
| P-02 | Specification before code, generated models only | n/a | no OpenAPI or Avro model involved; the proposal ACs are the spec |
| P-03 | Never edit generated code | n/a | no generated code touched |
| P-04 | Contracts evolve compatibly | n/a | no API or Avro contract; the CLI's JSON output only gains a field and no exit code changes |
| P-05 | Every state change is recorded in the event log | n/a | no order state; the ticket log records the request with stage, user and feedback |
| P-06 | Kafka only through the transactional outbox | n/a | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database |
| P-08 | Concurrency and idempotency are explicit | n/a | single-user CLI writing one ticket file per command, as every existing command does |
| P-09 | Commands and queries stay separate | n/a | no OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no order state machine; the ticket transition is defined in this design and enforced in `cmdRequestChanges` |
| P-11 | Layering and conventions | comply | one new command function beside `cmdApprove`, in the engine's existing style; shared helpers for reading and clearing the feedback |
| P-12 | Jackson 3 only | n/a | Node.js tooling, no Java |
| P-13 | Errors and validation follow the framework specs | n/a | no OMS error responses; refusals use the CLI's `fail` (message on stderr, exit 1) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | one `node --test` test per AC in `specs/tools/spec.test.mjs`, written before the engine change |
| P-15 | Observability | n/a | CLI, no service logging or metrics; the ticket log line is the audit record |
| P-16 | Security | comply | no secrets; the command is reserved for humans by the hook, like approve and withdraw |
| P-17 | Simplicity and dependencies | comply | about 40 engine lines, no dependency, no new config key; alternatives recorded above |
| P-18 | Modules build standalone | comply | `spec-tooling` verify (`node --test` in `specs/tools`) passes, including the sibling checks after the refresh |
| P-19 | Documentation follows behaviour | comply | `oms-knowledge-base/delivery/spec-driven-development.md`, `specs/README.md` and the three skills are updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/spec-driven-development.md`:
  - "Stages and gates" table, Design row: the gate becomes "Human approval (default)".
  - The sentence "Only humans approve (`spec approve`)" also names `spec request-changes`, which
    sends a stage that awaits approval back with feedback.
  - "Working with agents": the hooks also stop an agent from requesting changes.
  - `updated` in the front-matter.
- Not in the knowledge base: `specs/README.md` (commands, "Human gates and autonomy", a new
  "Requesting changes" section, the hook table), updated in this ticket.

Checked with the `oms-knowledge-base` verify commands (`okf-check`, `check-kb-refs`, `docs-check`).
