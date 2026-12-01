# Verification — SPEC-0081: Activate the spec workflow hooks

> **Is the goal really met?** Every claim here must point to evidence: a passing test, a file in
> `evidence/`, a command output. "Looks right" is not evidence. The gate requires every AC to be
> PASS, every policy reviewed, fresh automated evidence, and the verdict `GOAL MET`.

## Acceptance Criteria Results

Tests: `node --test tools/spec-hooks/check-hooks.test.mjs`, run 2026-11-29 from the repository root
on Windows (Node 22.20.0, Git Bash `C:\Apps\Git\usr\bin\bash.exe`). Result after the review fixes: `# tests 7`,
`# pass 7`, `# fail 0`, exit 0. This module is not covered by `spec verify`'s module commands (see
Automated Evidence), so the run is recorded here and repeatable with the same command.

| AC | Criterion (short) | Evidence | Result |
|---|---|---|---|
| AC-1 | settings.json is valid JSON, `hooks` equals the reference, permissions are kept | `check-hooks.test.mjs#"settings.json registers the reference hooks and keeps existing permissions"`. It parses the file, `deepEqual`s `hooks` against `specs/tools/settings-hooks.json`, checks that `permissions.allow` contains the reference entries and `Bash(curl:*)`, and that top-level keys are `{permissions, hooks}` | PASS |
| AC-2 | The registered PreToolUse command denies a `ticket.md` Edit with exit 2 | `#"pre-tool denies editing a ticket.md"`. Command read from `.claude/settings.json`, run via Git Bash with `CLAUDE_PROJECT_DIR`=repo root. Status 2, stderr matches `ticket.md belongs to the requester` | PASS |
| AC-3 | Denies `spec approve` and `spec withdraw` | `#"pre-tool denies spec approve and spec withdraw"`. Both status 2. stderr matches `Approvals are a human gate` and `Withdrawing a ticket is the requester's decision` | PASS |
| AC-4 | Allows an unguarded edit | `#"pre-tool allows an unguarded edit"`. Edit of `<root>/README.md`: status 0, stderr `''` | PASS |
| AC-5 | Blocks `oms-*` edits before the plan gate on autopilot | `#"pre-tool blocks code edits before the plan gate on autopilot"`. Fixture with SPEC-9999 at `design`, autopilot on. Edit of `<fixture>/oms-core/X.java`: status 2, stderr matches `implementation edits are blocked until the plan gate passes` | PASS |
| AC-6 | Stop blocks an unfinished autopilot ticket, and allows when there is none | `#"stop blocks an unfinished autopilot ticket and allows otherwise"`. The fixture at `implement` with autopilot on gives status 2, with stderr matching `Autopilot:` and `SPEC-9999`. With autopilot off: status 0. `#"stop lets an autopilot session end while its ticket awaits approval or is blocked"` was added after review finding 4: autopilot tickets that are awaiting, blocked or done get status 0. Also observed live: after the merge, this session's own Stop was refused with `Autopilot: SPEC-0081 … is at stage "verify"`, from `node "$CLAUDE_PROJECT_DIR/specs/tools/spec.mjs" hook stop` | PASS |
| AC-7 | Docs no longer say "copy to enable", both name `.claude/settings.json`, okf-check passes | `grep -n "Copy it to" specs/README.md` finds nothing (exit 1). `specs/README.md:162` and `oms-knowledge-base/delivery/spec-driven-development.md:41` name `.claude/settings.json`. `node tools/okf-check/okf-check.mjs oms-knowledge-base` gives `0 error(s), 105 warning(s)`, exit 0. The warnings are existing `OMS-DRIFT` notes on other pages | PASS |

## Goal Assessment

The Goal is to merge `specs/tools/settings-hooks.json` into `.claude/settings.json` so the
PreToolUse and Stop guardrails actually run.

- **Merged.** `.claude/settings.json` now holds the reference's `hooks` unchanged and its
  CLI permission, and keeps `Bash(curl:*)` (AC-1).
- **Actually run.** The registered command lines, executed as Claude Code executes them, through
  Git Bash with `CLAUDE_PROJECT_DIR`, deny and allow as the workflow describes (AC-2 to AC-6).
  Beyond the tests, the Stop hook fired in this very session after the merge. Claude Code picked up
  the registration and enforced it on a live autopilot ticket.
- **Docs.** The two documents that described the hooks no longer tell readers to install them by
  hand (AC-7).

Gaps, left out on purpose and listed in the proposal's Out of scope:

- Edits made with shell commands are still not intercepted, by design.
- There is no CI-enforced drift guard between the reference and the live settings. The local check
  catches drift, but nothing runs it automatically. See Follow-ups.
- The generated OpenWiki page still says the hooks are inactive until the next OpenWiki update.

None of these is material to the Goal as stated.

## Policy Review

The diff reviewed covers `.claude/settings.json`, `tools/spec-hooks/check-hooks.test.mjs` (new),
`specs/README.md` (lines 162–168), `oms-knowledge-base/delivery/spec-driven-development.md`
(lines 39–42), and this ticket's documents. Other uncommitted changes in the tree belong to other
work (OpenWiki initialization, SPEC-0080, a peer session's knowledge-server changes) and were not
reviewed here.

| Policy | Title | Result | Notes |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | N/A | No contracts touched |
| P-02 | Specification before code, generated models only | N/A | No models or APIs |
| P-03 | Never edit generated code | N/A | No generated code touched |
| P-04 | Contracts evolve compatibly | N/A | No contracts touched |
| P-05 | Every state change is recorded in the event log | N/A | No order state |
| P-06 | Kafka only through the transactional outbox | N/A | No Kafka |
| P-07 | Schema changes through new Liquibase changesets | N/A | No schema |
| P-08 | Concurrency and idempotency are explicit | N/A | No OMS data paths. Test fixtures are private `mkdtemp` directories, removed in `after()` |
| P-09 | Commands and queries stay separate | N/A | No APIs |
| P-10 | State transitions go through the state machine and task pipeline | N/A | No OMS transitions |
| P-11 | Layering and conventions | PASS | `tools/spec-hooks/` follows the `tools/okf-check` layout: a Node tool run from the repository root |
| P-12 | Jackson 3 only | N/A | No Java |
| P-13 | Errors and validation follow the framework specs | N/A | No OMS API errors |
| P-14 | Test first, every acceptance criterion is proven by an automated test | PASS | T-1 was seen red, with all six cases failing for the intended reason, before T-2 turned them green. AC-1 to AC-6 have tests. AC-7 is a documentation criterion, proven by grep and okf-check |
| P-15 | Observability | N/A | No runtime service behaviour |
| P-16 | Security | PASS | No secrets. The added permission only allows the repository's own CLI. The hooks strengthen the human-approval boundary |
| P-17 | Simplicity and dependencies | PASS | No new dependency. The test uses only `node:` built-ins. No build changes |
| P-18 | Modules build standalone | N/A | No module build touched |
| P-19 | Documentation follows behaviour | PASS | `specs/README.md` → Hooks and `oms-knowledge-base/delivery/spec-driven-development.md` updated. After review finding 1, `specs/docs/01-spec-driven-process.md` was also updated (Hooks row, gap G1). No generated `openwiki/` page edited |

## Independent Review

The spec-reviewer agent returned **VERDICT: MET**. It re-ran the tests (6/6 at the time) and
okf-check, and found no blocking issue. Its findings and how each was resolved:

| # | Severity | Finding | Resolution |
|---|---|---|---|
| 1 | major | `specs/docs/01-spec-driven-process.md` still said the hooks are not registered (gap G1, line 319) and pointed the Hooks row at `settings-hooks.json` (line 77). This is P-19 drift | **Fixed.** G1 is marked resolved by SPEC-0081, and the Hooks row points at `.claude/settings.json` with the reference copy and the check. `specs/docs/02-adoption-guide.md` still tells adopters to merge the file, which is correct advice for other repositories, so it is unchanged |
| 2 | minor | `evidence/last-run.json` has `commands: []`, so the machine evidence does not prove AC-1 to AC-6, and red-first cannot be checked from it | **Accepted and stated.** Automated Evidence now says so explicitly. Running the check automatically stays a follow-up, because `specs/config.json` and `specs/tools` were frozen for this ticket |
| 3 | minor | The test file's header still gave `node --test tools/spec-hooks/`, which fails on Node 22 | **Fixed.** The header now gives the file path |
| 4 | minor | The Stop allow case covered only `autopilot: false`, not autopilot tickets that are awaiting, blocked or done | **Fixed.** Added the test `stop lets an autopilot session end while its ticket awaits approval or is blocked`, which passes |

The reviewer also confirmed two things. `.claude/settings.local.json` has no `hooks` or
`disableAllHooks` key that would override the registration. None of the unrelated working-tree
changes contradicts a SPEC-0081 claim.

## Automated Evidence

`evidence/last-run.json`:

- Ran 2026-11-29T07:40:21Z with result `pass` and fingerprint `6aee655a67704f13`.
- Modules: `oms-knowledge-base`, whose `verify` list in `specs/config.json` is empty, so no module
  command ran.
- Policy check (changes since `main`, merge base `c0e936eb`): **0 errors, 51 warnings**. All 51
  warnings are `R11 P-19` on the uncommitted, generated `openwiki/` files from the separate OpenWiki
  initialization, not on files this ticket changed.

Because no module command covers `.claude/` or `tools/`, the behavioural evidence for AC-1 to AC-6
is the `node --test tools/spec-hooks/check-hooks.test.mjs` run above. It was re-run after the last
change, with 7/7 passing. **The machine evidence in `last-run.json` does not cover AC-1 to AC-6**:
`commands` is empty. Their proof is that test run, which anyone can repeat, and the reviewer's
independent re-run.

`ListAgents` before the run showed both peer sessions idle (oms-70, oms-c7).

## Follow-ups

- Run `node --test tools/spec-hooks/check-hooks.test.mjs` automatically, for example by adding it to
  `spec ci` or to a module's `verify` in `specs/config.json`, so drift between
  `settings-hooks.json` and `.claude/settings.json` fails CI. Both files were frozen for this
  ticket.
- The OpenWiki page `openwiki/workflows/spec-driven-development.md` will be refreshed by the next
  OpenWiki update. It still says the hooks are inactive.

## Verdict

Verdict: GOAL MET
