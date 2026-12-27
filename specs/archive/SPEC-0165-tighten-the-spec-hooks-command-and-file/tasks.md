# Tasks — SPEC-0165: Tighten the spec hooks' command and file matching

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

- [x] **T-1** Write the table tests of the shell reader and its decision for bash failing: `a human-only command is denied in every spelling`, `a human-only command is found anywhere in a line`, `a human-only command is found in the text given to a shell`, `text that mentions a human-only command is allowed`, `a line that cannot be read is denied when it names a human-only command`. Let `spec.mjs` run `main()` only when it is started as a program, add `readShell` and the decision function, and use them in `hookPreTool` (AC-1, AC-2, AC-3, AC-5, AC-6)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0165|SPEC-0157|hook" spec.test.mjs` passes
- [x] **T-2** Write `a human-only command is denied in PowerShell` failing, then add the PowerShell dialect, chosen by `tool_name` (AC-4)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0165" spec.test.mjs` passes
- [x] **T-3** Write `a session claims with autopilot on as its own command` and `a mention or a wrapped autopilot on claims nothing` failing, change the SPEC-0157 expiry test to a claim from a real command (D5), then claim only for a plain command at the top level (AC-7, AC-8)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0165|SPEC-0157|SPEC-0112|autopilot" spec.test.mjs` passes
- [x] **T-4** Write `the ticket's own files are protected in any case` and `policies, tools, templates and config are protected in any case on autopilot` failing, then make the four process rules ignore case (AC-9, AC-10)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0165|hook" spec.test.mjs` passes
- [x] **T-5** Write `ordinary commands and edits are allowed` with the lines and files of the criterion, everyday lines that contain the CLI's name, and a line of 1 MB; fix what it finds (AC-11)
  - files: specs/tools/spec.mjs, specs/tools/spec.test.mjs
  - verify: `cd specs/tools && node --test --test-name-pattern "SPEC-0165" spec.test.mjs` passes
- [x] **T-6** Extend the pinned input list and add `pre-tool denies spec request-changes` to the check-hooks test; then make check-hooks a verify command of spec-tooling with its inputs, and a step of the CI job (AC-12)
  - files: tools/spec-hooks/check-hooks.test.mjs, specs/config.json, specs/tools/spec.test.mjs, .github/workflows/build.yml
  - verify: `node --test tools/spec-hooks/check-hooks.test.mjs` passes, and `cd specs/tools && node --test --test-name-pattern "declares the inputs" spec.test.mjs` passes
- [x] **T-7** Write `CLAUDE.md names every human-only command` failing, then change the rule in CLAUDE.md, the README section "Hooks", the row of the `node` job in ci-cd.md, and add the log.md entry (AC-13)
  - files: CLAUDE.md, specs/README.md, oms-knowledge-base/delivery/ci-cd.md, oms-knowledge-base/log.md, specs/tools/spec.test.mjs
  - verify: `node tools/docs-check/docs-check.mjs --root .` and `node tools/okf-check/okf-check.mjs oms-knowledge-base` exit 0
- [x] **T-8** Install the engine into developer-cockpit and knowledge-server and copy the README there (AC-14)
  - files: ../developer-cockpit, ../knowledge-server
  - verify: `node specs/tools/spec.mjs install <repo> --check` exits 0 for both
- [x] **T-9** Run the policy check (AC-1, AC-2, AC-3, AC-4, AC-5, AC-6, AC-7, AC-8, AC-9, AC-10, AC-11, AC-12, AC-13, AC-14)
  - files: none
  - verify: `node specs/tools/spec.mjs check` exits 0

## Notes

- **Rules added to the design's list while implementing and in the reviews.** The design looks for a shell later in the
  same pipeline. That rule holds for the output of a search (`grep`, `rg`, `git`). A text that the line itself writes
  (`echo`, `cat`, `printf`) is followed further: into any program behind its pipe that is not a known filter, into a
  script that the line writes and starts, or into a variable. The words after a variable that may stand for the CLI
  (`$SPEC approve 1`) and the arguments of `bash -c` text count too. Text that goes nowhere stays allowed, so a commit
  message next to `source .env` is no problem.
- **`sed` and `awk` (design D3)** are judged as programs that can run commands: when their own arguments hold the CLI and
  such a command, or a script that runs its input (`s/a/b/e`, `print | "sh"`), the line is denied. Behind a pipe they
  count as filters otherwise.
- **More of the shell is read than the design lists,** because each gap made ordinary lines unreadable or hid a
  command: `case`, `$(( ))`, prefixes such as `timeout 5` and `env X=1`, PowerShell's `(Join-Path …)`, and `cmd /c`,
  where `#` and `'` mean nothing.
- **Left open on purpose** (the hook is no security boundary): a copy of the CLI under another name, a globbed
  path (`spec.mj?`), PowerShell's `--%`, an escape inside the script's own name (`$'spec\x2emjs'`), and an escape or a
  brace in text that is piped to a shell or held in a variable for `eval`. `"${x#'"'}"` cannot be read, so a line with it is denied when it names a command.
- **A human-only command counts only as a word of its own**, not as a part of a path, a file name or a `/pattern/`.
  That keeps `git add specs/tools/spec.mjs docs/approve.md` and an `awk` pattern allowed.
- **Measured on about 1,820 shell lines of past sessions, 523 of which hold `spec.mjs`:** against the old pattern, 7 lines
  are newly denied (Python scripts that quote the command, the design's rule for unknown programs), none is newly
  allowed, and all can be read. Lines of 1 MB take about 1 s on this laptop; the test
  allows 5 s, for slower build machines.
- **Size.** The reader and its rules are about 485 lines, not the 150 that the design expected. The difference is the
  shell syntax above and the rules that keep ordinary lines allowed.
