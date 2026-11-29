# Tasks — SPEC-0081: Activate the spec workflow hooks

> **Stage 3 of 3 — the executable plan.** The implement stage works top to bottom and ticks each
> box only when its `verify:` check passes. Keep tasks small (one focused change, about one
> red→green cycle) and in dependency order:
>
> 1. Contracts (oms-contracts) and regeneration
> 2. Migration (new Liquibase changelog)
> 3. Behaviour, one task per AC or slice: write the failing test, implement, make it green
> 4. Wiring: API, messaging, configuration
> 5. Observability (logs, metrics)
> 6. Knowledge base and docs
> 7. Full verification (`spec verify`)
>
> Format, which the gate parses:
>
> ```
> - [ ] **T-1** Imperative summary (AC-1, AC-2)
>   - files: path/one.java, path/two.yaml
>   - verify: `./gradlew test --tests 'org.example.oms…SomeTest'` passes
> ```
>
> Every AC must be covered by at least one task, and every task needs a `verify:` line. Tasks may
> be added during implementation; record why under Notes.

## Tasks

- [x] **T-1** Write the failing hook check: settings parity plus the registered PreToolUse and Stop commands run through Git Bash (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6)
  - files: tools/spec-hooks/check-hooks.test.mjs
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` runs all six cases. The AC-1 case fails, and the command cases fail because `.claude/settings.json` registers no hook command (red)
- [x] **T-2** Merge the reference hooks and the CLI permission into `.claude/settings.json`, keeping `Bash(curl:*)` (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6)
  - files: .claude/settings.json
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` passes every case (green)
- [x] **T-3** Update the Hooks section of the spec README to say the hooks are registered in `.claude/settings.json`, that the reference is kept in step, and how to check (AC-7)
  - files: specs/README.md
  - verify: `grep -n "Copy it to" specs/README.md` finds nothing, and `grep -n ".claude/settings.json" specs/README.md` finds the Hooks section
- [x] **T-4** Name the hook registration in the knowledge base's spec-driven-development page (AC-7)
  - files: oms-knowledge-base/delivery/spec-driven-development.md
  - verify: the page mentions `.claude/settings.json` in the hooks bullet, and `node tools/okf-check/okf-check.mjs oms-knowledge-base` exits 0
- [x] **T-5** Run spec verify
  - files: (none)
  - verify: `node specs/tools/spec.mjs verify SPEC-0081` exits 0

## Notes

- T-1 must run before T-2, so the check is seen failing against the un-merged settings (P-14).
- The check takes the command strings from `.claude/settings.json` itself, so T-2 is the only change
  that turns it green.
- During T-1 the run command changed from `node --test tools/spec-hooks/` to
  `node --test tools/spec-hooks/check-hooks.test.mjs`, because Node 22 does not accept a directory
  there (see design → Alternatives & Decisions).
