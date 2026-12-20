# Design — SPEC-0157: Bind autopilot hooks to the owning session

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Everything is in the spec engine, `specs/tools/spec.mjs`, a zero-dependency Node CLI. Claude Code
calls it for two hooks registered in `.claude/settings.json`: `spec.mjs hook pre-tool` before every
`Edit|Write|MultiEdit|NotebookEdit|Bash|PowerShell` call, and `spec.mjs hook stop` when a session
ends its turn. Both read the hook input as JSON on stdin and refuse with exit code 2 and a message
on stderr (`deny`).

How it works today:

- **Autopilot is a flag.** `cmdAutopilot(t, mode)` sets `autopilot` in the ticket's front-matter,
  deletes the ticket's `.autopilot.json` and logs `autopilot on|off`. It knows nothing about
  sessions.
- **`.autopilot.json`** (in the ticket folder, git-ignored by `specs/*/*/.autopilot.json`, removed
  by `moveToArchive`) holds the Stop hook's state: `{ "strikes": n, "lastFp": "<fingerprint>" }`.
- **`hookStop`** takes the first active ticket with autopilot on that is not `done`, `blocked` or
  awaiting approval, counts a strike when `stop_hook_active` is set and the progress fingerprint is
  unchanged, switches autopilot off at `autopilot.maxIdleStops` strikes, and otherwise denies the
  stop with the next step. It never looks at `session_id`.
- **`hookPreTool`** collects the unfinished autopilot tickets. For a command (`tool_input.command`)
  it only denies the human-only commands. For a file edit it applies the always-on rules, the block
  on `specs/(policies|tools|templates)/` and `specs/config.json` while any ticket is on autopilot,
  and the `early` rules of `hooks.deny` when a ticket before its plan gate owns the path through its
  module folders (SPEC-0112). It never looks at `session_id` either.
- `ticketJson(t)` builds the object behind `list --json` and `status --json`; `cmdStatus` prints the
  text form with a line `autopilot: on|off`.

What Claude Code passes (hooks reference, read on 2026-12-18): every hook input has `session_id`;
a tool call made by a subagent has the same common fields plus `agent_id` and `agent_type`. No
environment variable with the session id is documented for tool commands. Observed in this
repository: the transcripts of this session's two subagents
(`…/d3592ce4-…/subagents/agent-*.jsonl`) carry the parent's `sessionId`, and the session kept its
transcript id across two context compactions.

Closest existing example: SPEC-0112 (`early rule spares other modules …` tests and the
`earlyTickets` selection in `hookPreTool`) narrowed the same block by module; this change narrows
it, and the Stop hook, by session. Read: `specs/README.md` (Hooks), the `spec-run` skill,
`oms-knowledge-base/delivery/spec-driven-development.md`, `tools/spec-hooks/check-hooks.test.mjs`.

## Approach

The owner is one more field, `session`, in the ticket's `.autopilot.json`. It gets there in two
steps, because only the hook knows the session and only the command knows that autopilot really
was switched on:

```mermaid
sequenceDiagram
    participant A as Session A (agent)
    participant H as spec.mjs hook pre-tool
    participant C as spec.mjs autopilot <id> on
    participant F as .autopilot.json
    A->>H: Bash "node specs/tools/spec.mjs autopilot SPEC-1 on", session_id A
    H->>F: claim = A
    H-->>A: exit 0
    A->>C: the command runs
    C->>F: { strikes: 0, session: A }  (claim consumed)
    C-->>A: "SPEC-1: autopilot on (session A…)."
```

### 1. State and helpers (new, next to `logTo`)

```js
const autopilotFile = t => path.join(t.dir, '.autopilot.json');
const autopilotState = t => readJsonSafe(autopilotFile(t)) || {};
/** The session that drives an autopilot ticket; '' when there is none, autopilot is off or the ticket is done. */
function ownerSession(t) {
  return t.meta.autopilot && t.meta.status !== 'done' ? asText(autopilotState(t).session) : '';
}
/** Do the autopilot hooks act on this session for this ticket? Yes without an owner or a session id (as before SPEC-0157). */
const holds = (t, sessionId) => { const owner = ownerSession(t); return !owner || !sessionId || owner === sessionId; };
const shortSession = id => id.slice(0, 8);
```

`.autopilot.json` becomes `{ strikes, lastFp, session?, claim? }`. `hookStop` and `cmdAutopilot`
use `autopilotFile` / `autopilotState` instead of building the path themselves.

### 2. Claim: `hookPreTool`, command branch

After the human-only check (so a command that is denied leaves no claim), for every match of

```js
/spec\.mjs["']?\s+autopilot\s+["']?([^\s"']+)["']?\s+["']?on\b/g
```

in `tool_input.command`, the hook looks the reference up among the active tickets with the same
matching `resolveTicket` uses. That matching moves into `findTickets(ref, all)`, which returns the
hits; `resolveTicket` keeps its error messages. With exactly one hit the hook sets
`claim = input.session_id` in that ticket's `.autopilot.json`, or removes `claim` when the input has
no `session_id`. No hit or several hits: nothing is written and the command reports its own error.
The hook still exits 0 and prints nothing.

### 3. Binding: `cmdAutopilot`

```js
function cmdAutopilot(t, mode) {
  if (!['on', 'off'].includes(mode)) fail(`usage: ${CLI} autopilot <id> on|off`);
  const prev = autopilotState(t);
  // A claim comes from the PreToolUse hook of the session that runs this command. Without one, a
  // ticket that is already on keeps its owner; a ticket switched on elsewhere has none.
  const session = mode === 'on' ? asText(prev.claim) || ownerSession(t) : '';
  t.meta.autopilot = mode === 'on';
  fs.rmSync(autopilotFile(t), { force: true });
  if (session) fs.writeFileSync(autopilotFile(t), JSON.stringify({ strikes: 0, session }));
  logTo(t, session ? `autopilot on (session ${shortSession(session)})` : `autopilot ${mode}`);
  saveTicket(t);
  console.log(`${t.id}: autopilot ${mode}${session ? ` (session ${shortSession(session)})` : ''}.`);
}
```

- **Bind (AC-1):** claim A → `session: A`.
- **Take over (AC-7):** owned by A, claim B → `session: B`, strikes reset because the file is
  rewritten.
- **No owner (AC-6):** `on` without a claim (terminal, cockpit) on a ticket that was off → no file,
  no owner.
- **Release (AC-8):** `off` deletes the file. `done` needs no write: `ownerSession` returns `''`
  for a done ticket, and for one whose autopilot the Stop hook switched off. Withdraw and archive
  already clear the flag and delete the file.

### 4. Stop hook: `hookStop`

```js
const sid = asText(input.session_id);
const t = activeTickets().find(x => x.meta.autopilot && !['done', 'blocked'].includes(x.meta.status)
  && !x.meta.awaiting && holds(x, sid));
if (!t) return;
```

The rest is unchanged; it reads the state with `autopilotState(t)` and writes the whole object
back, so `session` survives strike counting. A session that owns nothing skips owned tickets
(AC-3), is still held by a ticket without an owner (AC-6), and each owner is held by its own
ticket (AC-5). Strikes are written only by a session the ticket holds, so they are the owner's.

### 5. Early edit block: `hookPreTool`, file branch

```js
const sid = asText(input.session_id);
const earlyTickets = autopilot.filter(t => ['proposal', 'design', 'plan'].includes(t.meta.status) && holds(t, sid));
```

Nothing else changes: the block on policies, templates, tooling and gate config keeps using the
unfiltered `autopilot` list (AC-11), and the always-on rules do not depend on tickets. A subagent's
input has the owner's `session_id`, and `agent_id` is ignored (AC-9). An input without
`session_id` gives `sid === ''`, for which `holds` is true (AC-10).

### 6. Showing the owner

- `ticketJson(t)` gains `autopilotSession: ownerSession(t) || null` (the full id), so
  `list --json` and `status --json` both carry it.
- `cmdStatus`: `autopilot: on (session d3592ce4)`, `autopilot: on (no session bound; the hooks hold
  every session)`, or `autopilot: off`.
- The log line and the command output name the short id (section 3).

### 7. Documentation

- `specs/README.md`: the hooks table's autopilot column and a paragraph "Which session a ticket
  holds" under it (owner, take over with `/spec-run`, no owner when switched on from the cockpit or
  a terminal, what `spec status` shows); the `spec status` / autopilot text where it says the Stop
  hook keeps "the agent" going.
- `.claude/skills/spec-run/SKILL.md`: Start section (the session that runs `autopilot on` owns the
  ticket; the hooks hold this session and its subagents only; `/spec-run` in another session takes
  it over).
- `oms-knowledge-base/delivery/spec-driven-development.md`: see Knowledge Base Updates.
- Sibling repositories: `node specs/tools/spec.mjs install ../developer-cockpit` and
  `../knowledge-server` refresh the engine and the skill; their `specs/README.md` is the same file
  as oms's today and is copied again.

### Mapping of the proposal's What-Changes bullets

| Bullet | Where |
|---|---|
| A ticket on autopilot has an owning session | sections 1–3 |
| The Stop hook acts only on the owner | section 4 |
| The early edit block acts only on the owner | section 5 |
| A subagent counts as its session | section 5 (`agent_id` ignored), checked for real in verification |
| Taking over is explicit | section 3 |
| A ticket without an owner behaves as today | `holds` (section 1) |
| The owner is visible | section 6 |
| Unchanged rules | section 5 |

## Contract Changes

None for OpenAPI or Avro — spec tooling only. The CLI's JSON output gains one field, additive:

```jsonc
// list --json (each ticket) and status --json
{
  "id": "SPEC-0157",
  "meta": { "autopilot": true, "...": "..." },
  "autopilotSession": "d3592ce4-c417-4e1c-b8c5-25a0b1703a3a"   // null: no owner, autopilot off, or done
}
```

Text output: the `autopilot:` line of `spec status` and the `autopilot on` log line and command
output gain `(session <first 8 characters>)`. Exit codes do not change. The hook input field read
is Claude Code's `session_id`; nothing is added to the hook registration.

## Data & Persistence

No database. The ticket's `.autopilot.json` gains two optional string fields:

```json
{ "strikes": 0, "lastFp": "…", "session": "<session_id of the owner>", "claim": { "session": "<session_id that is about to switch autopilot on>", "at": 1797610000000 } }
```

The file is git-ignored and local to the checkout, deleted by `autopilot off`, withdraw and
archive. No migration: a file written by the old engine has no `session`, so its ticket has no
owner and behaves as before. Nothing is written to `ticket.md` except the log line.

## Events & Messaging

None — no order events, outbox or Kafka. The ticket log is the record: `autopilot on (session
d3592ce4)` when a session binds or takes over, `autopilot on` / `autopilot off` otherwise.

## Domain, State & Orchestration

No order state machine. Ownership of an autopilot ticket:

| From | Trigger | To |
|---|---|---|
| off | `autopilot on` run by session A's agent (claim A) | on, owner A |
| off | `autopilot on` from a terminal or the cockpit (no claim) | on, no owner |
| on, owner A | `autopilot on` run by session B's agent (claim B) | on, owner B, strikes 0 |
| on, owner A | `autopilot on` without a claim | on, owner A, strikes 0 |
| on, no owner | `autopilot on` run by session A's agent | on, owner A |
| on, any | `autopilot off`, withdraw, archive | off, no owner |
| on, owner A | Stop hook reaches `maxIdleStops` for A | off, no owner |
| on, owner A | ticket reaches `done` | reported without owner; a reopen restores owner A |

Hook decision for a session `S` and an unfinished autopilot ticket: the Stop hook and the early
rules act when the ticket has no owner, when the input has no `session_id`, or when `S` is the
owner; otherwise they ignore the ticket. No new error responses; a refused stop or edit keeps its
existing message.

## Alternatives & Decisions

- **Decision — bind through a claim written by the PreToolUse hook and consumed by
  `autopilot on`.** Alternatives:
  - *Rewrite the command in the hook* (`hookSpecificOutput.updatedInput`, appending
    `--session <id>`): no intermediate state, but the hook would start editing commands inside
    compound shell lines and answering on stdout as JSON, a second protocol next to exit code 2,
    whose interplay with permission rules I could not confirm. Rejected as fragile.
  - *A SessionStart hook that exports the id through `CLAUDE_ENV_FILE`*: needs a new hook
    registration in three repositories, covers Bash but not certainly PowerShell, and sessions
    already running would not have it. Rejected.
  - *The hook binds directly, without the command taking part*: a command that never runs would
    still move the ownership of a running ticket. Rejected; with the claim, ownership changes only
    when autopilot is really switched on.
- **Decision — the owner lives in `.autopilot.json`, not in `ticket.md`.** A session id is local
  to one machine and one checkout and must not be committed; the file is already git-ignored and
  already cleared at the right moments. Alternative: a front-matter key, rejected for that reason.
- **Decision — `done`, a strike-off and a missing session id need no extra writes.** `ownerSession`
  and `holds` derive the answer from the flag, the status and the file. Alternative: clearing
  `session` at each of those transitions; more places to forget, and a reopened ticket would lose
  its driver.
- **Decision — a ticket without an owner, and an input without `session_id`, are treated as
  before** (resolved in the proposal). No guardrail disappears for tickets in flight, the cockpit
  toggle or a client that does not send the id.
- **Decision — the short id (8 characters) in text and log, the full id in JSON.** The log stays
  readable; tools get the exact value.
- **Decision — no time limit on a claim.** A claim is consumed by the next `autopilot on` for the
  ticket and removed by `autopilot off`. A timeout would make behaviour depend on how long a
  permission prompt stays open. The remaining case is listed under Risks.
- No new dependency, no build change, no new config key, no change to the hook registration.

**Changed during implementation** (independent review, 2026-12-18):

- **A claim now expires after two minutes**, reversing "no time limit on a claim" above. The claim
  is stored as `{ session, at }` and `autopilot on` ignores one older than `CLAIM_TTL_MS`. Why:
  the reviewer showed that a session which only quoted the command text (a `grep` for it) left a
  claim that bound it to the ticket at the next `autopilot on` from a terminal, even days later
  and after a strike-off. That is the Goal's own failure, and it contradicted the row "on, owner A
  | `autopilot on` without a claim | on, owner A". The cost I had weighed, a permission prompt that
  stays open longer than the limit, ends in a ticket without an owner, which is visible in the
  command's output and in `spec status`; the `spec-run` skill now has the agent check that and
  run the command again. Alternative: drop a session's claim at its next tool call; rejected
  because parallel tool calls in one message would drop it before the command runs.
- **The Stop hook takes the progress fingerprint before it reads the state, and writes nothing if
  the ticket no longer holds the stopping session.** Before, it read the state, ran git for the
  fingerprint and wrote the old object back, which undid a take-over that happened in between
  (9 of 18 runs in the reviewer's script; 0 of 18 after the change).
- **A session is held by a ticket it owns before a ticket without an owner.** Otherwise a ticket
  switched on from the cockpit pre-empted an owner and collected its idle stops.
- **Edits to a ticket's `.autopilot.json` are denied by the PreToolUse hook**, like `ticket.md`
  and `evidence/`: the file now decides who is held.
- **The sibling repositories ignore `specs/*/*/.autopilot.json`.** Only oms's `.gitignore` had the
  line; without it the session id showed up as an untracked file there. `spec install` does not
  add the line (follow-up in verification.md).

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A real subagent call does not carry the parent's `session_id`, so the owner's subagents escape the early block | Transcripts of this session's subagents show the parent's id. Verification checks a real hook input: the reviewer subagent runs a harmless command whose text matches the claim pattern, and the recorded claim is compared with this session's id. If they differ, the ticket goes back to design (`spec reopen`). |
| `session_id` changes on `--resume` or `/clear`; the ticket is bound to a session that no longer exists and holds nobody | `spec status` shows the bound session; `/spec-run <id>` in the new session rebinds (AC-7). The README and the skill say so. What is observed is recorded in verification.md. |
| A claim is left behind because the command never ran, or because text only mentioned the command, and a later `autopilot on` from a terminal binds the ticket to that session | The claim expires after two minutes (changed during implementation, see Alternatives & Decisions). Within those two minutes the effect remains; `spec status` shows the owner, and `autopilot off` then `on` clears it. |
| The claim pattern matches text that is not a real invocation (a quoted command) | The effect is only a claim for the session that typed it, which nothing uses unless `autopilot on` runs for that ticket within two minutes. Same known limit as the human-only pattern (out of scope). |
| The claim pattern cannot read a command whose ticket id or CLI path is in a shell variable; autopilot is then on without an owner | The command's output and `spec status` say so, and the `spec-run` skill tells the agent to spell the id out and to check the status line. |
| Two hooks write `.autopilot.json` at the same moment and one write is lost | The file is written whole in one `writeFileSync`. A lost strike costs one extra continuation prompt; a lost claim leaves the ticket without an owner, which is today's behaviour. As first designed, a stop of the old owner could also write the old owner back over a take-over; the Stop hook now reads the state after the slow fingerprint and skips the write when the ticket was taken over (changed during implementation). The window that remains is the few milliseconds between that read and the write. |
| The old-versus-new listing test (`SPEC-0086 AC-1`) fails on the additive field | It already strips `changesRequested`; it strips `autopilotSession` the same way and asserts it is `null` for tickets without an owner. |
| The engine cannot be edited while this ticket is on autopilot (tooling block) | As in SPEC-0153: the maintainer is asked before autopilot is switched off for the implementation. |

## Test Strategy

All tests go into `specs/tools/spec.test.mjs` (run by `node --test` in `specs/tools`, the
`spec-tooling` verify command), as a group "SPEC-0157: session-owned autopilot".

**Fixture.** `earlyRepo(tickets)` (SPEC-0112) already builds a temporary repository with an `early`
rule and tickets at given stages with modules. New helpers:
- `asSession(repo, id, command)`: runs `spec hook pre-tool` with
  `{ session_id: id, tool_input: { command } }`, then the command's own arguments through
  `spec(repo, …)`, as Claude Code does for an agent's Bash call;
- `stopAs(repo, id, active = true)`: `spec hook stop` with
  `{ session_id: id, stop_hook_active: active }` (without `session_id` when `id` is null);
- `editAs(repo, id, file, extra = {})`: `spec hook pre-tool` with
  `{ session_id: id, tool_input: { file_path: file }, ...extra }`;
- `owner(repo, n)`: `autopilotSession` from `status <n> --json`.

Sessions are the literal ids `aaaaaaaa-0000-4000-8000-000000000001` (A) and
`bbbbbbbb-0000-4000-8000-000000000002` (B).

| AC | Level | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (CLI in temp repo) | `spec.test.mjs` → `autopilot on binds the ticket to the session that runs it (SPEC-0157 AC-1)` | `asSession(A, 'node specs/tools/spec.mjs autopilot 1 on')` for the Bash form and a quoted PowerShell form (`node "…/spec.mjs" autopilot DC-0001 on`): `owner` is A's full id, `status 1` contains `autopilot: on (session aaaaaaaa)`, the log has `autopilot on (session aaaaaaaa)`, `list --json` carries the same `autopilotSession` |
| AC-2 | unit (CLI in temp repo) | `spec.test.mjs` → `the stop hook holds the owner and counts its idle stops (SPEC-0157 AC-2)` | owned by A: `stopAs(A)` → code 2, stderr names the ticket and its next step; after `maxIdleStops` idle stops in total → code 0, `autopilot: false`, log matches `autopilot switched off: no progress` |
| AC-3 | unit (CLI in temp repo) | `spec.test.mjs` → `stops of another session pass and leave the ticket alone (SPEC-0157 AC-3)` | owned by A: five `stopAs(B)` with and without `stop_hook_active` → each code 0 with empty stdout and stderr, `ticket.md` and `.autopilot.json` byte-identical before and after; then `stopAs(A)` → code 2 and `.autopilot.json` has `strikes: 0` |
| AC-4 | unit (CLI in temp repo) | `spec.test.mjs` → `the early rule blocks the owner only (SPEC-0157 AC-4)` | ticket at design with module `app`, owned by A: `editAs(A, 'app/src/x.js')` → code 2 with the rule's message; `editAs(B, …)` → code 0 |
| AC-5 | unit (CLI in temp repo) | `spec.test.mjs` → `each session is held by its own ticket (SPEC-0157 AC-5)` | tickets 1 (owner A) and 2 (owner B): `stopAs(B)` → code 2, stderr contains ticket 2's id and not ticket 1's; ticket 1's `.autopilot.json` and front-matter unchanged |
| AC-6 | unit (CLI in temp repo) | `spec.test.mjs` → `a ticket without an owner holds every session (SPEC-0157 AC-6)` | `spec autopilot 1 on` without a hook call: `owner` is `null`, `status 1` contains `no session bound`; `stopAs(A)` and `stopAs(B)` → code 2 and strikes are counted across both; `editAs(B, early path)` → code 2 |
| AC-7 | unit (CLI in temp repo) | `spec.test.mjs` → `autopilot on from another session takes the ticket over (SPEC-0157 AC-7)` | owned by A with `strikes: 1`: `asSession(B, … autopilot 1 on)` → `owner` is B, `.autopilot.json` has `strikes: 0`, log has `autopilot on (session bbbbbbbb)`; `stopAs(B)` → code 2, `stopAs(A)` → code 0; also `autopilot 1 on` without a claim keeps owner B |
| AC-8 | unit (CLI in temp repo) | `spec.test.mjs` → `autopilot off and done release the session (SPEC-0157 AC-8)` | owned by A at design: after `autopilot 1 off` → `stopAs(A)` code 0, `editAs(A, early path)` code 0, `owner` null. Second ticket owned by A set to `done` with `setStatus` → `stopAs(A)` code 0, `owner` null |
| AC-9 | unit (CLI in temp repo) | `spec.test.mjs` → `a subagent of the owner is held like the owner (SPEC-0157 AC-9)` | owned by A at design: `editAs(A, early path, { agent_id: 'agent-1', agent_type: 'general-purpose' })` → code 2; the same input with B's id → code 0. The real-input check is in verification.md (Risks, first row) |
| AC-10 | unit (CLI in temp repo) | `spec.test.mjs` → `an input without a session id is held as before (SPEC-0157 AC-10)` | owned by A: `stopAs(null)` → code 2; `editAs(null, early path)` → code 2; `hook pre-tool` with the `autopilot 1 on` command and no `session_id`, then the command → `owner` unchanged (A), and on a ticket that was off → `owner` null |
| AC-11 | unit (CLI in temp repo) | `spec.test.mjs` → `policies, tools, templates and config stay blocked for every session (SPEC-0157 AC-11)` | ticket owned by A, then a ticket without owner: `editAs(B, p)` → code 2 with `cannot change while` for `specs/policies/x.md`, `specs/tools/spec.mjs`, `specs/templates/design.md`, `specs/config.json`; with no ticket on autopilot → code 0 |
| AC-12 | unit (file content, sibling checkouts) | `spec.test.mjs` → `README, skill and knowledge base describe the owning session (SPEC-0157 AC-12)` and `<repo> has the session-aware engine (SPEC-0157 AC-12)`, one per sibling, skipped when it is not checked out | `specs/README.md`, `.claude/skills/spec-run/SKILL.md` and `oms-knowledge-base/delivery/spec-driven-development.md` each contain `owning session` and name `/spec-run` as the way to take a ticket over; the README's hook table row says the autopilot column applies to the owning session; `omsSpec(['install', repo, '--check'])` → code 0 and the sibling's `spec.mjs` contains `autopilotSession`. The full `node --test` run is the `spec verify` evidence |

Also covered, without an AC of their own: a claim for an unknown ticket reference writes nothing
and exits 0; a command that is denied (a human-only command in the same line) leaves no claim.

The existing tests stay green: the SPEC-0112 early-rule tests and the SPEC-0153 stop-hook test send
no `session_id` and switch autopilot on without a hook, so they exercise the "no owner" path;
`oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)` strips the new field;
`tools/spec-hooks/check-hooks.test.mjs` (outside this module, run by hand) still passes because the
registered commands do not change.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | no contract touched; spec tooling only |
| P-02 | Specification before code, generated models only | n/a | no OpenAPI or Avro model involved; the proposal ACs are the spec |
| P-03 | Never edit generated code | n/a | no generated code touched |
| P-04 | Contracts evolve compatibly | n/a | no API or Avro contract; the CLI's JSON output only gains a field and no exit code changes |
| P-05 | Every state change is recorded in the event log | n/a | no order state; the ticket log records which session switched autopilot on |
| P-06 | Kafka only through the transactional outbox | n/a | no Kafka |
| P-07 | Schema changes through new Liquibase changesets | n/a | no database; the local state file gains optional fields and needs no migration |
| P-08 | Concurrency and idempotency are explicit | comply | the change is about concurrent sessions: ownership is explicit, strikes are written by the owner only, and the one remaining race (whole-file writes of `.autopilot.json`) is named under Risks with its effect |
| P-09 | Commands and queries stay separate | n/a | no OMS API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | no order state machine; the ownership transitions are tabled in this design and live in `cmdAutopilot` |
| P-11 | Layering and conventions | comply | three small helpers beside the existing ticket helpers, one predicate used by both hooks, in the engine's existing style |
| P-12 | Jackson 3 only | n/a | Node.js tooling, no Java |
| P-13 | Errors and validation follow the framework specs | n/a | no OMS error responses; hook refusals keep `deny` (stderr, exit 2) |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | one `node --test` test per AC in `specs/tools/spec.test.mjs`, written before the engine change |
| P-15 | Observability | n/a | CLI, no service logging or metrics; `spec status` and the ticket log show the owner |
| P-16 | Security | comply | no secrets; the session id is an opaque local identifier kept in a git-ignored file and never committed. The hooks stay guardrails, not a security boundary, and no rule is loosened for a session that owns a ticket |
| P-17 | Simplicity and dependencies | comply | about 40 engine lines, no dependency, no config key, no change to the hook registration; alternatives recorded above |
| P-18 | Modules build standalone | comply | `spec-tooling` verify (`node --test` in `specs/tools`) passes, including the sibling checks after the refresh |
| P-19 | Documentation follows behaviour | comply | `oms-knowledge-base/delivery/spec-driven-development.md`, `specs/README.md` and the `spec-run` skill are updated in this ticket |

## Knowledge Base Updates

- `oms-knowledge-base/delivery/spec-driven-development.md`:
  - "Working with agents": the Stop hook and the early edit block act on the owning session of an
    autopilot ticket, the session that ran `/spec-run`; another session takes the ticket over by
    running `/spec-run` for it; a ticket switched on from the cockpit or a terminal has no owning
    session and holds every session.
  - `updated` in the front-matter.
- Not in the knowledge base: `specs/README.md` (hooks table, a paragraph on which session a ticket
  holds) and `.claude/skills/spec-run/SKILL.md`, updated in this ticket.

Checked with the `oms-knowledge-base` verify commands (`okf-check`, `check-kb-refs`, `docs-check`).
