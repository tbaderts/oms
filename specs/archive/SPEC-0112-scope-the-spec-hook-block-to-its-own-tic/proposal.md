# Proposal — SPEC-0112: Scope the spec hook block to its own ticket

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The PreToolUse hook (`node specs/tools/spec.mjs hook pre-tool`, registered in
`.claude/settings.json`) applies the `early` rules of `specs/config.json` → `hooks.deny` while an
autopilot ticket is before its plan gate. In oms that rule is `^oms-(?!knowledge-base/)[^/]+/`:
no code in any `oms-*` module may change. Today `hookPreTool` picks the first autopilot ticket at
`proposal`, `design` or `plan` (`autopilot.find(...)`) and applies the rule to the **whole
repository**, whatever modules that ticket declares. Several sessions share one working tree (see
the ticket Goal), so one session's ticket in early stages blocks every other session's
implementation, even in a module the early ticket never touches.

Evidence: on 2026-12-02 SPEC-0088 (oms-contracts, oms-core) was blocked at implement because
SPEC-0089 was on autopilot at its proposal stage in another session; the requester had to turn
SPEC-0089's autopilot off to free it (SPEC-0088 `ticket.md` log, follow-ups in both
`specs/archive/SPEC-0088-…/verification.md` and `specs/archive/SPEC-0089-…/verification.md`).
Doing nothing keeps parallel tickets serialised behind whichever one is still being designed, and
pushes agents to block their own tickets or ask the human to toggle autopilot.

## What Changes

- An `early` hook rule denies an edit only when the edited path lies inside a module folder of an
  autopilot ticket that is before its plan gate (`proposal`, `design` or `plan`). A module's folder
  is the same one `spec verify`'s fingerprint uses: its name, plus its `cwd` when configured.
- An edit outside every early autopilot ticket's modules is allowed by the `early` rules (the
  other rules still apply unchanged).
- When several autopilot tickets are early, the deny message names the ticket (and its stage)
  whose module contains the path, not simply the first early ticket found.
- An early autopilot ticket with no modules recorded yet keeps today's behaviour: its `early`
  rules apply to the whole repository (fail closed).
- `specs/README.md` (hooks table and "New hook rule" text) says the `early` rules are scoped to the
  early ticket's modules.

No breaking changes for consumers; the only "consumers" are the spec hook users and repositories
that install the engine with `spec install` (knowledge-server, developer-cockpit), which gain the
same narrowing.

## Scope

### In scope

- `hookPreTool` in `specs/tools/spec.mjs`: scope the `early` rules to the modules of the early
  autopilot ticket(s).
- Tests in `specs/tools/spec.test.mjs` for the acceptance criteria below.
- The `specs/README.md` hooks description.

### Out of scope

- The autopilot block on `specs/policies|tools|templates/` and `specs/config.json`: it protects
  the gates every ticket is judged by, so it stays repository-wide.
- The non-early rules (P-01, P-03), the `ticket.md` / `evidence/` blocks and the
  `spec approve|withdraw` block: unchanged.
- Associating tickets with sessions (the hook input's `session_id`); the boundary is the ticket's
  modules, not who started it. An agent on an early ticket can therefore still edit a module that
  is not its own; this ticket does not prevent that.
- The Stop hook nudging about other sessions' autopilot tickets.
- Changing the `early` rule pattern in `specs/config.json` or the stage list (`proposal`,
  `design`, `plan`).

## Acceptance Criteria

- **AC-1** — Given an autopilot ticket at `proposal` with modules `oms-core` and no other autopilot
  ticket, when the pre-tool hook receives an edit of `oms-price-service/src/main/java/A.java`, then
  it exits 0 with no deny message (another ticket's module is not blocked).
- **AC-2** — Given the same autopilot ticket at `proposal` with modules `oms-core`, when the
  pre-tool hook receives an edit of `oms-core/src/main/java/A.java`, then it exits 2 and stderr
  starts with `SPEC-0001 is in the proposal stage on autopilot, so implementation edits are
  blocked` (the ticket's own module still is blocked).
- **AC-3** — Given an autopilot ticket with modules `oms-contracts,oms-core` at `design`, when the
  hook receives edits of `oms-contracts/src/main/avro/X.avsc` and of
  `oms-core/src/main/java/A.java`, then both exit 2 naming that ticket and stage `design`; and
  when the same ticket is at `plan`, an edit in `oms-core` still exits 2 with stage `plan`.
- **AC-4** — Given a module with a `cwd` different from its name (oms `oms-ui`, `cwd`
  `oms-ui/frontend`) on an autopilot ticket at `proposal`, when the hook receives edits of
  `oms-ui/frontend/src/App.tsx` and `oms-ui/src/main/java/A.java`, then both exit 2.
- **AC-5** — Given two autopilot tickets, SPEC-0001 at `proposal` with modules `oms-core` and
  SPEC-0002 at `design` with modules `oms-streaming-service`, when the hook receives an edit of
  `oms-streaming-service/src/main/java/A.java`, then it exits 2 and the message names `SPEC-0002`
  and `design`; and an edit of `oms-exchange-simulator/src/main/java/A.java` exits 0.
- **AC-6** — Given an autopilot ticket at `proposal` with no modules recorded, when the hook
  receives an edit of any path matching an `early` rule (e.g. `oms-price-service/src/main/java/A.java`),
  then it exits 2 as today.
- **AC-7** — Given an autopilot ticket with modules `oms-core` that has passed its plan gate
  (status `implement`), when the hook receives an edit of `oms-core/src/main/java/A.java`, then it
  exits 0; and given an early autopilot ticket in `oms-core`, edits of
  `oms-core/build/generated/X.java` (P-03), `specs/tools/spec.mjs` (autopilot tooling block) and
  `oms-knowledge-base/index.md` keep exactly today's exit code and message.

## Impact

| Area | Impact |
|---|---|
| Modules | spec-tooling (`specs/tools/spec.mjs`, `specs/tools/spec.test.mjs`); `specs/README.md` |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | Agent sessions in this repository: fewer cross-ticket blocks. Repositories using the engine via `spec install` (knowledge-server, developer-cockpit) get the same narrowing on their next install. `tools/spec-hooks/check-hooks.test.mjs` is unaffected (registration does not change). |
| Knowledge base | none in `oms-knowledge-base`; `specs/README.md` hooks section. The auto-memory note on the cross-ticket block becomes obsolete once this ships. |

## Open Questions

- [resolved] Should "the ticket's modules" include the modules its modules `impacts` (e.g. an
  `oms-contracts` ticket also blocking `oms-core`)? → assumption: no, only the modules declared on
  the ticket. `impacts` says what verify must re-check, not what the ticket edits; a ticket that
  plans to edit a downstream module should declare it. Cheap to widen later.
- [resolved] What if the early ticket has no modules yet (allowed before the proposal gate)? →
  assumption: fail closed with today's repository-wide block (AC-6); the proposal gate requires
  modules, so this window is short.
- [resolved] Scope by session (hook `session_id`) instead of modules? → assumption: no; tickets
  record no owning session and the Goal asks for module scoping. Out of scope.
- [resolved] Does the `specs/tools` autopilot block stay global? → yes, out of scope; it guards the
  gates for every ticket. Note it also blocks this ticket's own implementation while any ticket is
  on autopilot.
