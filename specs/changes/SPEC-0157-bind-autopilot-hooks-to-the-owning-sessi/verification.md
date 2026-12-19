# Verification — SPEC-0157: Bind autopilot hooks to the owning session

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

All tests are in `specs/tools/spec.test.mjs` and ran in the latest `spec verify`
(`evidence/spec-tooling-1.log`: 69 tests, 69 pass, 0 fail, 0 skipped). Each exercises the engine as
Claude Code does: `spec hook pre-tool` / `spec hook stop` with the hook input on stdin, in a
temporary git repository.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | `autopilot on` run by session A's agent binds the ticket to A; status, JSON and log show it | `autopilot on binds the ticket to the session that runs it (SPEC-0157 AC-1)`: Bash form, quoted Windows path and compound line each give A's full id in `status --json` and `list --json`, `autopilot: on (session aaaaaaaa)` and the log line. Also `a claim needs a known ticket and a command that is let through` and `a claim expires, so quoted command text cannot bind a session later` | PASS |
| AC-2 | The Stop hook refuses the owner's stop and switches autopilot off after `maxIdleStops` idle stops | `the stop hook holds the owner and counts its idle stops (SPEC-0157 AC-2)`: exit 2 with ticket and next step; after `maxIdleStops` further idle stops exit 0, flag off, log line `autopilot switched off: no progress …` | PASS |
| AC-3 | Stops of another session pass and change nothing | `stops of another session pass and leave the ticket alone (SPEC-0157 AC-3)`: five stops of B exit 0 with no output, `ticket.md` and `.autopilot.json` byte-identical, A's next idle stop is its first | PASS |
| AC-4 | The early rule denies the owner's edit and allows another session's | `the early rule blocks the owner only (SPEC-0157 AC-4)` | PASS |
| AC-5 | With two owned tickets, each session is held by its own | `each session is held by its own ticket (SPEC-0157 AC-5)`; `a session is held by its own ticket before one without an owner` | PASS |
| AC-6 | A ticket without an owner holds every session as before; status says no session is bound | `a ticket without an owner holds every session (SPEC-0157 AC-6)`: owner `null`, `no session bound`, both sessions denied, strikes shared. Narrowed in the review round for one combination, see Goal Assessment | PASS |
| AC-7 | `autopilot on` from session B takes the ticket over and resets the strikes | `autopilot on from another session takes the ticket over (SPEC-0157 AC-7)`: state `{ strikes: 0, session: B }`, B held, A passes; a repeated `on` without a claim keeps B | PASS |
| AC-8 | `autopilot off` and `done` release the session | `autopilot off and done release the session (SPEC-0157 AC-8)`; `withdraw and archive release the session, a reopen restores it`; `a blocked or awaiting ticket keeps its owner` | PASS |
| AC-9 | A subagent's hook input (owner's `session_id` plus `agent_id`) is held like the owner | `a subagent of the owner is held like the owner (SPEC-0157 AC-9)`, and the real hook inputs recorded below | PASS |
| AC-10 | An input without `session_id` is held as before | `an input without a session id is held as before (SPEC-0157 AC-10)`: stop and early edit refused; no binding without an id | PASS |
| AC-11 | Policies, tools, templates and config stay blocked for every session | `policies, tools, templates and config stay blocked for every session (SPEC-0157 AC-11)`: four paths, sessions A, B and none, owned and unowned ticket; allowed once no ticket is on autopilot | PASS |
| AC-12 | Tests pass, siblings have the engine, the three documents describe the owning session | `README, skill and knowledge base describe the owning session (SPEC-0157 AC-12)`, `developer-cockpit has the session-aware engine`, `knowledge-server has the session-aware engine` (both ran, not skipped); `node specs/tools/spec.mjs install ../developer-cockpit --check` and `… ../knowledge-server --check` exit 0 ("up to date (16 files)") | PASS |

### Real hook input (T-10, the proposal's subagent question)

The tests construct the hook input. Two observations on 2026-12-18 show what Claude Code really
sends, taken with the new engine as this repository's live PreToolUse hook:

| Tool call | Command (its text matches the claim pattern; it only echoes) | Claim the hook recorded in `.autopilot.json` |
|---|---|---|
| This session (main agent, Bash) | `echo "probe: node specs/tools/spec.mjs autopilot SPEC-0157 on" > /dev/null` | `d3592ce4-c417-4e1c-b8c5-25a0b1703a3a` |
| A subagent of this session (`spec-reviewer`, Bash), after the file was removed | the same | `d3592ce4-c417-4e1c-b8c5-25a0b1703a3a` |

- The id is this session's transcript id
  (`~/.claude/projects/c--data-workspace-oms/d3592ce4-c417-4e1c-b8c5-25a0b1703a3a.jsonl`).
- A subagent's tool call carries its parent's `session_id`, so the proposal's assumption holds and
  no reopen of the design was needed.
- The session had been compacted several times by then: `session_id` survives context compaction.
  `--resume` and `/clear` were not tried (deferred in the proposal).
- Both probe files were removed afterwards; the ticket's autopilot was off throughout.

## Goal Assessment

The Goal asks to record which session drives an autopilot ticket and to let the Stop hook and the
early edit block act only for that session, so that sessions can run in parallel.

- **Met for a ticket started with `/spec-run`.** That session is recorded as the owner; other
  sessions stop freely, count no strike, and edit the ticket's modules. The two incidents the Goal
  names (SPEC-0135, SPEC-0139: the idle stops of a session that did not drive the ticket switched
  its autopilot off) cannot happen to an owned ticket: AC-3 is that scenario.
- **What still holds every session**, each stated in the approved proposal:
  - a ticket whose autopilot was switched on from the cockpit or a terminal, until a session runs
    `/spec-run` for it. `spec status` shows `no session bound`. **One deliberate narrowing of AC-6**
    came out of the review: a session that drives a ticket of its own is prompted about that ticket
    first, and its stops count no strike against the ticket without an owner while its own ticket
    holds it. AC-6 says the hooks act on "any session" as before; with a single ticket they do
    (the AC-6 test), and its early rule still applies to every session. Without the narrowing, a
    ticket switched on from the cockpit would collect the idle stops of a session that is working on
    its own ticket, which is the failure this ticket removes;
  - the block on `specs/policies`, `specs/tools`, `specs/templates` and `specs/config.json` while
    any ticket is on autopilot. Spec-tooling tickets therefore still cannot be implemented in
    parallel with an autopilot ticket; this ticket itself needed its autopilot switched off.
- **Limits of the binding**, documented in the README and the skill:
  - the hook reads the command text. A command with the ticket id or the CLI path in a shell
    variable switches autopilot on without an owner, and text that only quotes the command leaves a
    claim that is valid for two minutes;
  - an owner whose session id changes (`--resume` or `/clear`, not tested) holds nobody until
    `/spec-run` rebinds the ticket.
- **Not in this ticket:** the cockpit does not show the owner yet (the JSON field is there for it).

I see no material gap between the Goal and the result.

## Policy Review

Reviewed against the working tree's diff to `main` (7abc73b), SPEC-0157 parts only; the tree also
holds SPEC-0153, which is verified in its own ticket.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | no contract touched; spec tooling and documentation only |
| P-02 | Specification before code, generated models only | N/A | no OpenAPI or Avro model; the ACs were approved before the code |
| P-03 | Never edit generated code | N/A | no generated code touched |
| P-04 | Contracts evolve compatibly | N/A | no API or Avro contract; the CLI's JSON gains `autopilotSession`, no field or exit code changes |
| P-05 | Every state change is recorded in the event log | N/A | no order state; the ticket log names the session that switches autopilot on |
| P-06 | Kafka only through the transactional outbox | N/A | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | no database; `.autopilot.json` gains optional fields, old files read as "no owner" |
| P-08 | Concurrency and idempotency are explicit | PASS | ownership is explicit and tested for two sessions; the Stop hook no longer overwrites a take-over (reviewer's script: 0 of 18, was 9 of 18); a claim expires; the remaining windows are named in design.md → Risks |
| P-09 | Commands and queries stay separate | N/A | no OMS API |
| P-10 | State transitions go through the state machine and task pipeline | N/A | no order state machine; ownership transitions are tabled in design.md and live in `cmdAutopilot` |
| P-11 | Layering and conventions | PASS | small helpers beside the existing ticket helpers; one predicate, `holds`, used by both hooks; `findTickets` extracted from `resolveTicket` without changing its messages |
| P-12 | Jackson 3 only | N/A | Node.js tooling |
| P-13 | Errors and validation follow the framework specs | N/A | no OMS error responses; hook refusals keep `deny` (stderr, exit 2) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | each AC has a test named after it, written before the engine change and seen failing (AC-11 passed from the start: that block is unchanged); the review fixes were also written test first |
| P-15 | Observability | N/A | CLI; `spec status`, `--json` and the ticket log show the owner |
| P-16 | Security | PASS | no secrets; the session id stays in a file that git ignores in all three repositories (sibling `.gitignore` fixed in the review round) and that agents cannot edit; no rule is loosened for a session that owns a ticket (AC-11) |
| P-17 | Simplicity and dependencies | PASS | about 60 engine lines, no dependency, no config key, no change to the hook registration (`tools/spec-hooks/check-hooks.test.mjs`: 7 pass) |
| P-18 | Modules build standalone | PASS | `spec-tooling` verify (`node --test` in `specs/tools`) exit 0, including the sibling checks |
| P-19 | Documentation follows behaviour | PASS | `oms-knowledge-base/delivery/spec-driven-development.md`, `specs/README.md`, `specs/docs/01-spec-driven-process.md` and the `spec-run` skill; `okf-check` 0 errors, `check-kb-refs` and `docs-check` exit 0 |

## Independent Review

**Round 1** (spec-reviewer, on the first implementation): verdict MET, two major and six minor
findings. All were fixed after `spec reopen … implement` (tasks T-12 to T-15):

| # | Finding | Resolution |
|---|---|---|
| 1 | major — a claim never expired: a session that only quoted the command (a `grep`) became the owner at the next `autopilot on` from a terminal, also after a strike-off | Fixed: a claim is `{ session, at }` and is ignored after two minutes (`claimedSession`). Test `a claim expires, so quoted command text cannot bind a session later`. Residual: within two minutes the effect remains (design.md → Risks). This reverses the approved design decision "no time limit on a claim"; recorded in design.md → "Changed during implementation" |
| 2 | major — T-10's result was recorded nowhere | Recorded above under "Real hook input" |
| 3 | minor — a stop of the old owner that overlapped a take-over wrote the old owner back (9 of 18 runs) | Fixed: the Stop hook fingerprints first, then re-checks `holds` and re-reads the state. The reviewer's script now gives 0 of 18. The Risks row that understated the effect is corrected |
| 4 | minor — `.autopilot.json` could be edited through the Edit tools, and now decides who is held | Fixed: the PreToolUse hook denies it. Test `the hook state file cannot be edited` |
| 5 | minor — the sibling repositories did not ignore `.autopilot.json` | Fixed in both `.gitignore` files; the sibling test checks `git check-ignore`. `spec install` not adding the line is a follow-up |
| 6 | minor — a session that owns a ticket was held first by an earlier ticket without an owner | Fixed: the Stop hook prefers the session's own ticket. Test `a session is held by its own ticket before one without an owner` |
| 7 | minor — `specs/docs/01-spec-driven-process.md` hooks table, the skill's claim that both hooks are per session, the README's "done releases", no instruction to check the status line | Fixed in the three texts; the AC-12 test asserts each |
| 8 | minor — missing tests: quoted command text, release on withdraw and archive, reopen restoring the owner, blocked and awaiting | Added (tests named under finding 1 and AC-8) |

**Round 2** (same reviewer, on the fixes; evidence of 16:23Z): verdict MET, all eight findings
resolved, goal gap none material. It re-ran its experiments in temporary repositories (take-over
race 0 of 18; an aged claim no longer binds, also after a strike-off; the state file is denied by
absolute path, backslashes and dot segments). Two new minor findings:

| # | Finding | Resolution |
|---|---|---|
| 9 | minor — README, knowledge-base page and design still said a ticket without an owner "holds every session", which finding 6's fix narrowed | Fixed in `specs/README.md` and the knowledge-base page, named under Goal Assessment and in the AC-6 row; design.md records it under "Changed during implementation". `spec verify` was run again afterwards |
| 10 | minor — the process rules match paths case-sensitively on a case-insensitive file system: an edit of `.AUTOPILOT.JSON` (and of `TICKET.MD`, before this ticket) is not denied | Not fixed here: the same weakness exists for `ticket.md` and `evidence/` and should be closed for all three together. Follow-up |

## Automated Evidence

`evidence/last-run.json`, run 2026-12-18T16:30:31Z on the final code and documents (after the
round-2 wording fix), result `pass`, fingerprint `6ba39a2872851a5d`, modules `spec-tooling` and
`oms-knowledge-base`:

| Step | Exit | Log |
|---|---|---|
| Policy check (changes since main, merge-base 7abc73be) | PASS, 0 errors, 0 warnings | — |
| `spec-tooling`: `node --test` (69 tests, 69 pass) | 0 | `evidence/spec-tooling-1.log` |
| `oms-knowledge-base`: `node ../tools/okf-check/okf-check.mjs .` | 0 | `evidence/oms-knowledge-base-1.log` |
| `oms-knowledge-base`: `npm --prefix ../tools/okf-check test` | 0 | `evidence/oms-knowledge-base-2.log` |
| `oms-knowledge-base`: `node ../tools/okf-check/check-kb-refs.mjs ..` | 0 | `evidence/oms-knowledge-base-3.log` |
| `oms-knowledge-base`: `node ../tools/docs-check/docs-check.mjs --root ..` | 0 | `evidence/oms-knowledge-base-4.log` |
| `oms-knowledge-base`: `npm --prefix ../tools/docs-check test` | 0 | `evidence/oms-knowledge-base-5.log` |

Run by hand, outside the ticket's modules: `node --test tools/spec-hooks/check-hooks.test.mjs`
(7 tests, 7 pass) — the registered hook commands still deny and allow as described.

## Follow-ups

- `spec install` should add `specs/*/*/.autopilot.json` to the target's `.gitignore`, or
  `install --check` should report its absence. Both siblings have the line now, by hand.
- Show the owning session in the developer cockpit's Spec Tickets view (`autopilotSession` is in
  `list --json` and `status --json`), and consider binding when the cockpit starts a session.
- Decide whether the block on policies, tools, templates and config should be bound to sessions
  that own a ticket, so that a spec-tooling ticket can be implemented while another session's
  ticket is on autopilot. Left as it is here on purpose (proposal, Open Questions).
- The hook patterns match command text anywhere in a shell line (human-only commands, and now the
  claim). A stricter match would remove the two-minute window that remains for quoted text.
- Match the process rules for `ticket.md`, `evidence/` and `.autopilot.json` case-insensitively
  (review finding 10).
- Observe what `session_id` does on `--resume` and `/clear`, and document it in the README.
- The uncommitted SPEC-0153 changes are in the same files; the two tickets will be committed
  together or SPEC-0153 first.

## Verdict

Verdict: GOAL MET
