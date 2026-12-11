# Proposal — SPEC-0122: Add an MIT license to the repository

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

The goal asks for licensing information in the oms, knowledge-server and developer-cockpit
repositories under a permissive licence such as MIT. Today oms has none:
- no `LICENSE` file at the root;
- no licence section in `README.md`;
- no `license` field in any of its five `package.json` files.

On GitHub that means "no licence": by default nobody may use, copy or modify the code, which
contradicts the requester's intent. The two sibling repositories already have their MIT licence,
from their own tickets KS-0006 and DC-0005. Each has a `LICENSE` with "Copyright (c) 2026 Toni
Badertscher", a `## License` README section that links it, and a docs-check rule that keeps both
in place. Doing nothing leaves oms the only one of the three without a licence.

## What Changes

- A root `LICENSE` with the standard MIT text (the SPDX text that GitHub detects) and the line
  "Copyright (c) 2026 Toni Badertscher".
- `README.md`:
  - a `## License` section that links `LICENSE`, worded like the sibling repositories';
  - a licence entry in the header navigation.
- Every tracked `package.json` gets `"license": "MIT"`: the root, `mission-control`,
  `oms-ui/frontend`, `tools/okf-check` and `tools/docs-check`.
- docs-check gets:
  - a `LICENSE` rule: the licence file is missing, its text differs from MIT, or a tracked
    `package.json` does not declare the licence;
  - `root.sectionLinks`, so the README's License section must link the file.
  
  Its config and README are updated to match.

## Scope

### In scope

- The oms repository: the licence file, the README section, the package.json fields and the
  docs-check rule.

### Out of scope

- knowledge-server and developer-cockpit: already licensed by KS-0006 and DC-0005.
- Per-file licence headers or SPDX comments in source files.
- A third-party licence inventory or NOTICE file for dependencies.
- Licence metadata in the Gradle builds or the Docker images. Nothing is published to a registry.

## Acceptance Criteria

- **AC-1** — Given the repository, when the root `LICENSE` is read, then its text equals the MIT
  text with the line "Copyright (c) 2026 Toni Badertscher", ignoring line endings and trailing
  whitespace. docs-check reports no `LICENSE` finding on the repository.
- **AC-2** — Given `README.md`, when docs-check runs on the repository, then the root README has a
  `## License` section that links `LICENSE`, and docs-check exits 0.
- **AC-3** — Given every tracked `package.json`, when it is parsed, then its `license` field is
  exactly `MIT`.
- **AC-4** — Given a fixture repository with any one of these defects, when docs-check runs, then
  it exits non-zero and reports the matching finding:
  - no `LICENSE` → `LICENSE`, file missing;
  - a `LICENSE` with altered text → `LICENSE`, giving the first differing line;
  - a README License section without the link → `SECTIONS`;
  - a `package.json` without `"license": "MIT"` → `LICENSE`, naming that file.
- **AC-5** — Given a docs-check config whose `license.spdx` is not `MIT`, when docs-check runs,
  then it exits 2 with a configuration error rather than passing.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-knowledge-base: its verify runs docs-check and the docs-check tests. mission-control and oms-ui: a `license` field in their package.json. |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | none |
| Consumers (oms-ui, downstream) | none. The package.json field is metadata; every package stays `private`. |
| Knowledge base | `log.md` entry. `tools/docs-check/README.md` documents the new rule. No concept page changes. |

## Open Questions

- [resolved] Who is the copyright holder, and which year? → assumption: "2026 Toni Badertscher",
  the same line as knowledge-server and developer-cockpit (KS-0006, DC-0005) and the repository
  owner. Easy to change before the first release.
- [resolved] Should this ticket also license knowledge-server and developer-cockpit? → No. Each
  has its own spec workflow, and KS-0006 and DC-0005 already did it.
- [resolved] Copy the sibling's docs-check rule, or invent a new check? → Port KS-0006's
  `LICENSE` rule and `root.sectionLinks`, so the three repositories check the licence the same
  way. Extending the rule to `package.json` is the oms addition.
