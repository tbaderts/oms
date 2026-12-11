# Design — SPEC-0122: Add an MIT license to the repository

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

oms has no licence anywhere:
- no root `LICENSE`;
- no `## License` section in `README.md`;
- no `license` field in the five tracked `package.json` files: `package.json`,
  `mission-control/package.json`, `oms-ui/frontend/package.json`, `tools/okf-check/package.json`
  and `tools/docs-check/package.json`.

The README's structure is enforced by `tools/docs-check/docs-check.mjs` (SPEC-0117):
- `checkRepo(root, config)` returns `{ errors: [{file, rule, message}] }`;
- `main` prints the errors and exits 1 on findings and 2 on a bad argument or config;
- the tests in `tools/docs-check/test/docs-check.test.mjs` copy `test/fixtures/valid` and apply
  edits (`tree`, `check`, `has`, `none`);
- `test/repo.test.mjs` runs the check on the real repository.
- The tests run in `spec verify` through the oms-knowledge-base module (SPEC-0121).

**Closest example:** knowledge-server's KS-0006 (`../knowledge-server/tools/docs-check/docs-check.mjs`)
added exactly this to the sibling copy of the same tool:
- an `MIT_TEMPLATE` constant;
- `normalisedLines` / `mitDifference`;
- a `ConfigError` class;
- a `LICENSE` rule driven by `config.license = { file, spdx, copyright }`;
- `root.sectionLinks: { "License": "LICENSE" }`, which makes the README section link the file.

developer-cockpit's DC-0005 did the same. Both repositories carry "Copyright (c) 2026 Toni
Badertscher" and this README text:

> [MIT](LICENSE) © 2026 Toni Badertscher. You may use, copy, modify and distribute the code,
> provided the copyright notice and the licence text stay in copies.

## Approach

**1. Files**
- Add `LICENSE` with the SPDX MIT text and the copyright line, a byte-for-byte copy of
  `../developer-cockpit/LICENSE`.
- In `README.md`, append `## License` with the sibling wording above, and add
  `<a href="#license">License</a>` to the header navigation.
- Add `"license": "MIT"` to the five `package.json` files, after `version` (or after `name` where
  there is no version). Only that field changes; key order and formatting stay as they are.

**2. docs-check (port from KS-0006, plus package.json)**
- `MIT_TEMPLATE`, `normalisedLines`, `mitDifference(text, copyright)` (first differing line,
  1-based, or 0) and `export class ConfigError`, copied from knowledge-server.
- `checkRepo` handles `config.license = { file, spdx, copyright, packages }`:
  - `spdx !== 'MIT'` or a missing `copyright` → throws `ConfigError`;
  - a missing file → `LICENSE` "`LICENSE` does not exist";
  - different text → `LICENSE` "`LICENSE` differs from the MIT text at line n";
  - **new for oms:** `packages` is a list of globs. For each matching file:
    - unparseable JSON → `LICENSE` "`<file>` is not valid JSON";
    - `license` !== `spdx` → `LICENSE` "`<file>` declares license `<value or none>`, expected MIT".
- `root.sectionLinks`: for each `{section: target}`, the root README's `## section` must contain a
  link that resolves to `target`. Otherwise it is a `SECTIONS` finding: "the "## License" section
  does not link LICENSE". A section that is missing is already reported by the sections check.
- `main` wraps `checkRepo` and exits 2 with `docs-check: <message>` on a `ConfigError`.

**3. Config.** `docs-check.config.json` gets:
- `"License"` appended to `root.sections`;
- `root.sectionLinks: { "License": "LICENSE" }`;
- `license: { file: "LICENSE", spdx: "MIT", copyright: "Copyright (c) 2026 Toni Badertscher",
  packages: ["package.json", "*/package.json", "oms-ui/frontend/package.json", "tools/*/package.json"] }`.

Explicit globs, rather than every `package.json` the walk finds, keep test fixtures and nested
tool folders out. `repo.test.mjs` guards against a new package being missed: every
`git ls-files` `package.json` must match a glob.

**4. Fixture.** `test/fixtures/valid` gets:
- a `LICENSE` with the fixture holder;
- a `## License` section in its README;
- a `pkg/package.json` with `"license": "MIT"`;
- the `license` and `sectionLinks` config.

**5. Docs.**
- `tools/docs-check/README.md`: a `LICENSE` row in the rules table, and the `SECTIONS` row
  mentions `sectionLinks`.
- `oms-knowledge-base/log.md`: an entry.

## Contract Changes

None — no API or schema is involved.

## Data & Persistence

None — no database or persisted state.

## Events & Messaging

None — no events or messages.

## Domain, State & Orchestration

None — no domain logic. The only "errors" are docs-check findings and its exit codes:
- 0: clean;
- 1: findings;
- 2: configuration or argument error, now also for `ConfigError`.

## Alternatives & Decisions

- **Port KS-0006's rule instead of writing a new one.** The three repositories then check the
  licence the same way, with the same message wording.
  - Rejected: only a test in `repo.test.mjs`. A test cannot be reused through config, and it
    would not catch an edited licence in `spec verify` output as clearly as a rule does.
- **Check `package.json` in the same `LICENSE` rule, not a new rule.** It is the same concern,
  and one rule keeps the table short.
  - Rejected: a `PACKAGE-LICENSE` rule. That would be more rules without more meaning.
- **Explicit package globs instead of "every package.json".** The walk would include test
  fixtures, and a fixture without a licence would make the real repository fail.
  - Rejected: skipping `fixtures` in the walk. That also hides fixture READMEs from link checks,
    which we use.
- **Copy the MIT text rather than fetch or generate it.** It is fixed text, and docs-check stays
  free of network access.
- **Changed during implementation (from the independent review):**
  - The repository test leaves out `test/fixtures/` paths, because a git pathspec `*/package.json` matches at any depth, so the committed fixture would have failed it.
  - A `license.packages` entry that matches no file is now a `LICENSE` finding, so a moved package cannot silently drop out.
  - npm writes the `license` field into a lockfile's root entry (the oms-ui install did), so all five `package-lock.json` files carry it, to keep them consistent.
- **No new dependency.** js-yaml is already there and not needed for this. No build change (P-17).

## Risks & Mitigations

- **Holder or year wrong.** The assumption is recorded in the proposal and is a one-line change
  in `LICENSE` and the config.
- **CRLF checkout makes the text differ.** `normalisedLines` ignores line endings and trailing
  whitespace; a test covers CRLF.
- **A future package is added without a licence.** The packages glob plus the `repo.test.mjs`
  coverage assertion fail verify.
- **Reformatting `package.json`.** Only the one field is inserted, through a text edit, not a JSON
  re-serialise. `mission-control npm test` and the `oms-ui` checks run in verify.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit (repo) | `tools/docs-check/test/repo.test.mjs#the repository is MIT licensed` | `LICENSE` matches the MIT text with the holder line (`mitDifference(...) === 0`); `checkRepo` on the repository has no `LICENSE` finding |
| AC-2 | unit (repo) | `repo.test.mjs#the repository passes docs-check` (existing), plus `#the repository is MIT licensed` | `README.md` has `## License` linking `LICENSE`; no findings at all |
| AC-3 | unit (repo) | `repo.test.mjs#every package.json declares MIT` | Each `git ls-files` `package.json` parses with `license === 'MIT'` and matches a `license.packages` glob |
| AC-4 | unit (fixture) | `docs-check.test.mjs#licence: missing, altered, unlinked or undeclared` | Four fixture edits: no `LICENSE`; an altered line (the finding gives that line); a License section without the link (`SECTIONS`); `pkg/package.json` without the field (`LICENSE` naming the file). A CRLF copy of the valid `LICENSE` passes. The CLI exits 1 |
| AC-5 | unit (CLI) | `docs-check.test.mjs#licence: only MIT is supported` | A config with `spdx: "Apache-2.0"` → the CLI exits 2 with a message naming `license.spdx` |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contracts |
| P-02 | Specification before code, generated models only | comply | Proposal and design first; no models |
| P-03 | Never edit generated code | comply | No generated files touched |
| P-04 | Contracts evolve compatibly | n/a | No contracts |
| P-05 | Every state change is recorded in the event log | n/a | No domain state |
| P-06 | Kafka only through the transactional outbox | n/a | No messaging |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema |
| P-08 | Concurrency and idempotency are explicit | n/a | A read-only check |
| P-09 | Commands and queries stay separate | n/a | No API |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No order state |
| P-11 | Layering and conventions | comply | Same structure as the existing rules and the sibling KS-0006 code |
| P-12 | Jackson 3 only | n/a | No Java |
| P-13 | Errors and validation follow the framework specs | n/a | CLI exit codes follow docs-check's existing 0/1/2 convention |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Tests for AC-1..5 written red first (table above) |
| P-15 | Observability | n/a | Tooling and files only |
| P-16 | Security | comply | No secrets, no network; the licence grants rights the owner chose to grant |
| P-17 | Simplicity and dependencies | comply | No dependency or build change; package.json metadata only |
| P-18 | Modules build standalone | comply | The `license` field does not affect any build; the module verifies run unchanged |
| P-19 | Documentation follows behaviour | comply | README License section, docs-check README rules table, log.md |

## Knowledge Base Updates

- `oms-knowledge-base/log.md`: an entry. oms is MIT licensed, and docs-check enforces the licence
  file, the README section and the package.json fields.
- No concept page changes. The knowledge base doesn't describe licensing, and `tools/` docs-check
  is documented in its own README.
