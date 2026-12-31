# docs-check

Structural checks for the repository's human-facing documentation (SPEC-0117): the root README,
the module READMEs, the diagrams they embed, links in the agent and project guides, retired terms in
live documentation, and knowledge-base coverage of the deployable modules. The knowledge base's own
conformance is checked by [okf-check](../okf-check/README.md).

## Usage

Requires Node.js 22.18 or later.

```bash
# from the repository root
npm --prefix tools/docs-check install     # first time only
node tools/docs-check/docs-check.mjs      # check the repository
npm --prefix tools/docs-check test        # fixture tests and the repository tests
```

Options: `--root <dir>` (default: the current directory) and `--config <file>` (default:
`docs-check.config.json` next to the script).

Output is one `ERROR <file> [<RULE>]: <message>` line per finding and a summary line. Exit code `0`
when clean, `1` on findings, `2` on a usage or configuration error. CI runs it in the `docs` entry of
the `node` job in `.github/workflows/build.yml`.

## Rules

| Rule | What it checks |
|---|---|
| `MISSING` | A configured service or library README exists. |
| `SECTIONS` | Every required `##` section is present. The match is a case-insensitive prefix, so `## Quick start (Docker)` satisfies "Quick start". Each `root.sectionLinks` entry, such as `{ "License": "LICENSE" }`, also requires that section of the root README to link the file. |
| `MODULE-LINKS` | The root README's `## Modules` section links every `includeBuild` of `settings.gradle` and every module in `specs/config.json`, except `spec-tooling`. |
| `SVG-COUNT` | The README embeds at least `minSvg` repository-local `.svg` files, as `![…](x.svg)` or `<img src="x.svg">`. |
| `SVG-RULES` | Every embedded SVG must pass all of these checks:<br>• It is well-formed XML.<br>• Its root is `<svg>` with a `viewBox`.<br>• It has no `<script>`, `<foreignObject>`, `<image>` or `on…=` handler. Element names count without their namespace prefix.<br>• It has no DOCTYPE with an internal subset (`[…]`).<br>• Its only `href` values are `#fragment` links.<br>• It is legible in dark themes: either the first drawn element is an opaque, full-size `<rect>`, or the file has `@media (prefers-color-scheme: dark)` styles. |
| `PORT` | The `HTTP port` row of a service README's "At a glance" table equals the default `server.port` in `src/main/resources/application.yml`, where `${SERVER_PORT:8090}` resolves to `8090`. For each module in `ports.modules`, the first port its row in the root README's Modules table states equals the first capture group of `pattern` in `file` (mission-control: `DEFAULT_PORT` in `src/server/config.ts`). |
| `PORT-CLASH` | No port in the root README's Modules table belongs to two owners. A row's owner is its first cell's link text (formatting such as `**[x](x/)**` is allowed), and its ports are the 2-5 digit numbers in the last cell. State each port as a plain number: a range or a grouped number such as `8096-8100` or `8,096` is reported as `PORT`. The `ports.reserved` entries (kb-server 8091, grafana-mcp 8096, kb-explorer 8097, Grafana 3000) count as owners too, because those tools run beside the OMS. One row may repeat its own port. |
| `LINKS` | Every relative link and image target in the `linkChecked` files exists. Anchors, URLs and links inside code are ignored. |
| `RETIRED` | No `retiredTerms` entry appears in `liveDocs`. Excluded: the `liveDocsExclude` paths (the knowledge-base log) and any document with `point_in_time: true`. |
| `KB-COVERAGE` | Each module in `kbCoverage.modules` has a concept whose front matter has a `repo:<module>/` source, and its folder's `index.md` links that concept. |
| `LICENSE` | `license.file` exists, and its text equals the MIT text with the `license.copyright` line. Line endings and trailing whitespace are ignored, and the finding names the first differing line. Every file matching `license.packages` (the five `package.json` files) declares `"license": "MIT"`, and an entry that matches no file is reported too. `license.spdx` other than `MIT` is a configuration error (exit 2). |

## Writing a diagram that passes

Diagrams are hand-written SVG in one house style. Start from an existing one, such as
`.github/readme/oms-architecture.svg`:

- a `viewBox`, `role="img"` and an `aria-label` that describes the picture;
- a white, full-size background `<rect>` as the first drawn element;
- arrowheads as `<marker>`s in `<defs>`;
- no external fonts, images or links.

## Publishing the OpenWiki to the GitHub wiki

`wiki-publish.mjs` converts the generated code wiki in `openwiki/` into flat GitHub wiki pages
(SPEC-0152). `.github/workflows/openwiki-wiki-publish.yml` runs it and pushes the result to the
repository's wiki whenever `openwiki/` changes on `main`, or on a manual run.

```bash
# from the repository root
node tools/docs-check/wiki-publish.mjs --src openwiki --out <empty or new dir> \
  [--repo-url https://github.com/tbaderts/oms] [--branch main] [--commit <sha>]
```

| What | Rule |
|---|---|
| Pages | Every `*.md` under `--src` except `INSTRUCTIONS.md` and anything under a dot-folder (`.claims/`). |
| Names | `index.md` → `Home`; `<section>/index.md` → `<section>`; `<section>/<page>.md` → `<section>-<page>`. Two sources with one name are an error. |
| Front matter | Removed. If the body has no `# ` heading, the front-matter `title` becomes one. The rest of the body is unchanged. |
| Links | A link to another page (or to a folder with an `index.md`) becomes the absolute `<repo-url>/wiki/<page>` URL, `#anchor` kept. It is absolute because the wiki home is served at `<repo-url>/wiki`, where a bare page name would resolve outside the wiki. A link to a repository file outside `--src` becomes `<repo-url>/blob/<branch>/<path>` (`/tree/` for a folder); a leading `/` means the repository root. URLs, `mailto:` and `#anchor` links are unchanged, and so are links in fenced code and inline code. A link to a missing page, or one that leaves the repository, is an error. |
| Not rewritten | Only inline links `[text](target)` and `![alt](target)` are handled. Angle-bracket targets (`<a b.md>`), targets containing parentheses, single-quoted titles, reference definitions (`[x]: page.md`) and HTML `<a href>` pass through unchanged and unchecked; OpenWiki does not produce them today. |
| Extras | `_Sidebar.md` lists Home, the root pages and every section with its pages; `_Footer.md` says the wiki is generated, with the source commit. |

Exit code `0` after writing the pages, `1` on errors (one `ERROR <source>: <message>` line each, and
nothing written), `2` on a usage error or a non-empty `--out`. The tests are in
`test/wiki-publish.test.mjs`. Setting up the wiki and the token: see
`oms-knowledge-base/tools/knowledge-server.md` → "openwiki on GitHub".
