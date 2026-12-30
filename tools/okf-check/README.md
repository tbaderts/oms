# okf-check

Conformance checker for `oms-knowledge-base/` as an
[Open Knowledge Format](https://github.com/GoogleCloudPlatform/open-knowledge-format) v0.2 bundle
(SPEC-0009). The project conventions it enforces are documented in
[`oms-knowledge-base/okf-conventions.md`](../../oms-knowledge-base/okf-conventions.md).

## Usage

Requires Node.js 22.18 or later.

```bash
# from the repository root
npm --prefix tools/okf-check install                    # first time only
node tools/okf-check/okf-check.mjs oms-knowledge-base
```

Output is one `ERROR <file> [<rule>]: <message>` line per finding, one `WARN …` line per
warning, and a summary. Exit code `0` when the bundle conforms, `1` when there are
errors (warnings never fail), `2` on a usage error (directory missing, unknown option).

```bash
node tools/okf-check/okf-check.mjs oms-knowledge-base --json                  # { concepts, errors, warnings, stats }
node tools/okf-check/okf-check.mjs oms-knowledge-base --fix-indexes --dry-run  # list missing index entries
node tools/okf-check/okf-check.mjs oms-knowledge-base --fix-indexes            # add them
```

`--json` adds `stats`: documents by type, status and top-level folder; requirements by
`implementation` and `priority`; review age (`current`, `due`, `unknown` against
`review_after_days`; archive excluded); and whether git could date the sources (`drift`).
`--fix-indexes` only adds lines: each missing concept or sub-folder index gets
`- [Title](link) — description`, after the last entry of its kind, else at the end of its section
(`## Documents`/`## Concepts`, `## Sections`/`## Folders`), else in a new section; a folder
without `index.md` gets one. It is idempotent and keeps the file's line endings (SPEC-0064). The
Developer Cockpit's Knowledge Base Health panel runs both.

The `storyboards/` folder at the bundle root is not part of the bundle and is skipped. Storyboards
have their own file format and their own check, `npm run check:storyboards` in the
[developer cockpit](https://github.com/tbaderts/developer-cockpit)'s checkout (SPEC-0014). A folder named `storyboards` deeper in the bundle is checked as usual.

```bash
npm --prefix tools/okf-check test             # fixtures + the real bundle
```

## Rules

| Rule | Source | Check |
|---|---|---|
| `OKF-FM` | OKF §11.1 | every non-reserved `.md` starts with a parseable YAML mapping between `---` lines |
| `OKF-TYPE` | OKF §11.2 | `type` is a non-empty string |
| `OMS-KEYS` | project | `title`, `description` are non-empty strings; `tags` is a non-empty list of strings |
| `OKF-STATUS` | OKF §5.4 | `status` is `draft`, `stable` or `deprecated` (required by the project) |
| `OMS-VOCAB` | project | `type` is listed in `type_vocabulary` of `<bundle>/okf-conventions.md` |
| `OKF-TIME` | OKF §5 | `updated`, `stale_after`, `generated.at`, `verified[].at`, `sources[].last_modified` are ISO 8601 instants with an offset |
| `OKF-ACTOR` | OKF §7 | `generated.by`, `verified[].by` are `human:<id>`, `process:<id>` or `<producer>/<version>` |
| `OMS-VERIFIED` | project (SPEC-0185) | `verified` is a non-empty list of `{ by, at }`; `by` and `at` are required (`OKF-ACTOR`, `OKF-TIME`) |
| `OMS-REL` | project (SPEC-0185) | `relations` maps `specifies`, `decidedBy` or `dependsOn` to a non-empty list of targets; each target is the path or `id` of another page, without an anchor, listed once; the types of both ends are those of `RELATIONS` in the script |
| `OKF-INDEX-ROOT` | OKF §8, §12 | root `index.md` exists with front matter exactly `okf_version: "0.2"` |
| `OKF-INDEX` | OKF §8 | other `index.md` files have no front matter; every folder with concepts has an `index.md` linking each concept and child folder index |
| `OKF-LOG` | OKF §9 | `log.md` has no front matter and `## YYYY-MM-DD` headings, newest first |
| `OKF-LINK` | OKF §6 | relative and `/`-prefixed markdown links outside code stay inside the bundle and resolve to a file, or to a folder that has an `index.md` |
| `OMS-CAP` | project (SPEC-0010, SPEC-0061) | a `Capability` has `maturity` (implemented, partial, planned), a `commands` list (may be `[]`) and links at least one `Requirement` and one `Use Case` |
| `OMS-REQ` | project (SPEC-0010) | a `Requirement` has a unique `id` (`FR-nnn` in `capabilities/functional-requirements/`, `NFR-nnn` in `capabilities/non-functional-requirements/`), a MoSCoW `priority`, an `implementation` (implemented, partial, not-implemented) and a `capability` pointing to a `Capability` |
| `OMS-UC` | project (SPEC-0061) | a `Use Case` has a unique `UC-nnn` that starts its file name, lives in `capabilities/use-cases/`, has `actors` that resolve to `Actor` concepts, a `capability`, and links at least one `Requirement` |
| `OMS-ACTOR` | project (SPEC-0061) | an `Actor` has `kind` (human, system, external) and lives in `capabilities/actors/` |
| `OMS-TRACE` | project (SPEC-0061) | every `Requirement` is linked from at least one `Use Case` |
| `OMS-ADR` | project (SPEC-0061) | a `Decision` has a unique `ADR-nnn` that starts its file name |
| `OMS-REVIEWED` | project (SPEC-0061) | outside `archive/`, `updated` is on or after the conventions' `reviewed_since` (off when it is not set) |
| `OMS-RETIRED` | project (SPEC-0061) | outside `archive/` and `point_in_time: true` documents, prose (not code) contains none of the conventions' `retired_terms`, case-insensitive |
| `OMS-ARCHIVE` | project (SPEC-0061) | documents in `archive/` are `deprecated`; every `deprecated` document has `superseded_by` (a concept path or `none`) |
| `OMS-ALIAS` | project (SPEC-0061) | `aliases` are strings, unique across the bundle, and never the id of an existing concept |
| `OMS-SRC` | project (SPEC-0010) | every `repo:<path>` source exists under the repository root; an implemented or partial requirement cites a main source (a file under a `src/` tree) and a test (`src/test/…`, `*.test.*` or `*Test.java`), as `repo:` paths or, for code in another repository, GitHub file URLs (`https://github.com/<owner>/<repo>/blob/<ref>/<path>`, not checked for existence) |
| `OMS-PROV` | project (SPEC-0010) | concepts of the structured types (Capability, Requirement, Domain Concept, Glossary, Interface, Architecture, Component, Decision) carry `generated` by a tool actor and non-empty `sources` |
| `OMS-AGE` (warning) | project (SPEC-0064) | outside `archive/`, `updated` is older than the conventions' `review_after_days` (off when not set) |
| `OMS-STALE` (warning) | OKF §5 | `stale_after` has passed; review it, then move `stale_after` or delete the document |
| `OMS-DEPRECATED` (warning) | project (SPEC-0064, SPEC-0117) | a `deprecated` document lies outside `archive/`; since SPEC-0117 the fix is to delete it (git history keeps it) |
| `OMS-UNRELATED` (warning) | project (SPEC-0185) | outside `archive/`, a Specification, Interface, Domain Concept, Pattern, Architecture, Component or Decision has no valid relation in either direction |
| `OMS-DRIFT` (warning) | project (SPEC-0064) | outside `archive/`, a `repo:` source has a git commit later than both the document's `updated` and its own last commit (skipped without git) |

`repo:` paths resolve against the repository root, by default the bundle's parent directory;
override with `--repo <dir>` (the tests pass the fixture directory).

YAML is parsed with the JSON schema, so timestamps and versions stay strings and must be quoted.

## Reference check

```bash
node tools/okf-check/check-kb-refs.mjs        # from the repository root; exit 0 clean, 1 findings
```

`check-kb-refs.mjs` scans every tracked and untracked, not ignored text file and fails on:

- `oms-knowledge-base/<path>` or `oms-core/docs/<path>`, when the path does not exist;
- the retired folders `oms-concepts/`, `oms-framework/` and `oms-methodolgy/`;
- a retired file name: the last part of an id in a page's `aliases`, when no current page has that
  name. `aliases` must be an inline list (`aliases: [a/b, c/d]`) for this. The names of pages that were deleted
  without a successor are in the list `DELETED` of the script.

Excluded: archived and in-flight spec tickets, OpenWiki, an `archive/` folder of the knowledge base,
the log, the conventions, applied Liquibase changelogs, and this tool's own README, tests and
`check-kb-refs.mjs`. Test sources are checked only for the retired folders and file names, since their
fixtures name paths in temporary workspaces. `aliases:` lines are skipped.

## Tests

- `test/okf-check.test.mjs`: each rule against variants of `test/fixtures/valid/`, the CLI, and
  the real bundle.
- `test/kb-content.test.mjs`: what the pages say (SPEC-0184).
  - There is no review or assessment document and no such type.
  - Each required topic has one page, linked from its folder's index.
  - Pages name only classes that exist in the source code. Planned pages are exempt, and so are pages
    about the sibling repositories (`OTHER_REPOSITORIES` in the test).
  - The debt register holds only open debt, with a place, an impact and a fix.
  - The suggestions for the semantic layer have every column filled.
  - Every page that can have a relation has one, exemptions carry a reason (`UNRELATED_EXEMPT`), and the pages describe
    the relations and reviews as the checker enforces them (SPEC-0185).
- `test/kb-coverage.test.mjs`: the structured content against the code and contracts.
  - Every command schema is in exactly one capability, which is not `implemented` unless the command is
    dispatched.
  - Every OpenAPI path, other HTTP endpoint, RSocket route, scheduled job and UI tab is in the `features` of a capability,
    and every listed feature exists. Exemptions carry a reason (`FEATURE_EXEMPT`).
  - Every OpenAPI path, controller base path, Avro schema and Kafka topic is in exactly one `Interface`.
  - Every entity and state symbol is documented.
  - Every document is reachable from the root index, and every specification in a product folder
    (domain, framework, ui) is linked from a capability.
  - The developer cockpit's scan finds every requirement, and the bundle root has the agreed layout.
- `test/check-kb-refs.test.mjs`: the reference check against throw-away repositories.
- `test/fix-indexes.test.mjs` and `test/report.test.mjs`: `--fix-indexes`, and the warnings and
  statistics of `--json`.
