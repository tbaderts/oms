#!/usr/bin/env node
/**
 * docs-check: structural rules for the repository's human-facing documentation (SPEC-0117).
 *
 * Rules (each finding is printed as `ERROR <file> [<RULE>]: <message>`):
 * - MISSING       a required README does not exist
 * - SECTIONS      a required `##` section is missing (case-insensitive prefix match)
 * - MODULE-LINKS  the root README's Modules section does not link every module
 * - SVG-COUNT     a README embeds fewer repository-local SVGs than required
 * - SVG-RULES     an embedded SVG is malformed, scriptable, references outside itself, embeds
 *                 raster data or would be unreadable in a dark theme
 * - PORT          a service README's "HTTP port" differs from server.port in its application.yml,
 *                 or a ports.modules entry's Modules-table port differs from its configured default
 * - PORT-CLASH    the root README's Modules table gives one port to two owners, or to a reserved
 *                 tool (ports.reserved) that runs beside the OMS (SPEC-0118)
 * - LINKS         a relative link or image target does not exist
 * - RETIRED       a retired term appears in live documentation
 * - KB-COVERAGE   a deployable module has no knowledge-base concept, or it is not indexed
 * - LICENSE       the licence file is missing or differs from the MIT text, or a configured
 *                 package.json does not declare the licence (SPEC-0122)
 *
 * A `root.sectionLinks` entry ({ "License": "LICENSE" }) also requires that README section to link
 * the file; otherwise it is a SECTIONS finding.
 *
 * Usage: node tools/docs-check/docs-check.mjs [--root <dir>] [--config <file>]
 * Exit codes: 0 clean, 1 findings, 2 usage or configuration error.
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, posix, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import yaml from 'js-yaml';

/** Modules of specs/config.json that only name verify commands: the README has no folder to link. */
const VERIFY_ONLY = ['spec-tooling', 'stack'];

const SKIP_DIRS = new Set(['node_modules', '.git', 'build', '.gradle', 'bin', 'dist', 'media', '__pycache__', 'openwiki']);

/** All repository-relative file paths (posix separators), excluding generated and vendored folders. */
function walk(root) {
  const out = [];
  const visit = (rel) => {
    for (const entry of readdirSync(join(root, rel), { withFileTypes: true })) {
      const p = rel ? `${rel}/${entry.name}` : entry.name;
      if (entry.isDirectory()) {
        if (!SKIP_DIRS.has(entry.name)) visit(p);
      } else if (entry.isFile()) {
        out.push(p);
      }
    }
  };
  visit('');
  return out;
}

/** Glob to RegExp: `**​/` any number of directories, `*` anything but a slash. */
function globRe(glob) {
  let re = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*' && glob[i + 1] === '*') {
      if (glob[i + 2] === '/') { re += '(?:.*/)?'; i += 2; } else { re += '.*'; i += 1; }
    } else if (c === '*') {
      re += '[^/]*';
    } else {
      re += c.replace(/[.+?^${}()|[\]\\]/g, '\\$&');
    }
  }
  return new RegExp(`^${re}$`);
}

const matchAny = (globs, p) => globs.some((g) => globRe(g).test(p));

/** Markdown with fenced code blocks and inline code blanked out (line numbers kept). */
function stripCode(md) {
  return md
    .replace(/^(```|~~~)[^\n]*\n[\s\S]*?^\1[^\n]*$/gm, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/`[^`\n]*`/g, (m) => ' '.repeat(m.length));
}

/** Link and image targets in markdown: [{ target, image }]. */
function linksOf(md) {
  const text = stripCode(md);
  const out = [];
  for (const m of text.matchAll(/(!?)\[(?:[^\[\]]|\[[^\]]*\])*\]\(\s*<?([^)\s>]+)>?(?:\s+["'][^"']*["'])?\s*\)/g)) {
    out.push({ target: m[2], image: m[1] === '!' });
  }
  for (const m of text.matchAll(/<img\b[^>]*?\ssrc=["']([^"']+)["']/gi)) out.push({ target: m[1], image: true });
  for (const m of text.matchAll(/<a\b[^>]*?\shref=["']([^"']+)["']/gi)) out.push({ target: m[1], image: false });
  return out;
}

const isExternal = (t) => /^[a-z][a-z0-9+.-]*:/i.test(t) || t.startsWith('//');

/** Repository-relative posix path a relative link resolves to, or null for external or anchor-only links. */
function resolveLink(fromFile, target) {
  if (isExternal(target) || target.startsWith('#')) return null;
  let t = target.split('#')[0].split('?')[0];
  try { t = decodeURIComponent(t); } catch { /* keep as written */ }
  if (!t) return null;
  const base = t.startsWith('/') ? '' : posix.dirname(fromFile);
  return posix.normalize(posix.join(base, t.replace(/^\/+/, ''))).replace(/\/$/, '');
}

/** `##` headings, outside code. */
const headingsOf = (md) => [...stripCode(md).matchAll(/^##[ \t]+(.+?)[ \t]*#*[ \t]*$/gm)].map((m) => m[1].trim());

/** Text of the `## <name>` section, up to the next `##` heading. */
function sectionText(md, name) {
  const lines = md.split('\n');
  const start = lines.findIndex((l) => /^##\s/.test(l) && l.replace(/^##\s+/, '').toLowerCase().startsWith(name.toLowerCase()));
  if (start < 0) return '';
  const rest = lines.slice(start + 1);
  const end = rest.findIndex((l) => /^##\s/.test(l));
  return (end < 0 ? rest : rest.slice(0, end)).join('\n');
}

function frontMatter(md) {
  const m = md.match(/^---\r?\n([\s\S]*?)\r?\n---/);
  if (!m) return null;
  try { return yaml.load(m[1]) ?? {}; } catch { return null; }
}

// ---------------------------------------------------------------- SVG

const SKIP_BEFORE_DRAWING = new Set(['defs', 'style', 'title', 'desc', 'metadata']);

const DOCTYPE = /<!DOCTYPE/i;

/** What else holds no elements: how it starts, and its end. */
const NO_ELEMENTS = [[/<\?/y, '?>'], [/<!--/y, '-->'], [/<!\[CDATA\[/y, ']]>']];

/**
 * The text without comments, CDATA sections, processing instructions and the DOCTYPE. One pass, so
 * that what starts first wins, as in XML: a comment start inside a CDATA section or an attribute
 * value is only text (SPEC-0195). One without an end stays, and its '<' then makes the file not
 * well-formed. So does a DOCTYPE with an internal subset, which could define any content.
 */
function elementsAndText(text) {
  let out = '';
  let from = 0;
  for (let at = text.indexOf('<'); at >= 0; at = text.indexOf('<', at)) {
    const kind = NO_ELEMENTS.find(([start]) => { start.lastIndex = at; return start.test(text); });
    const close = kind ? text.indexOf(kind[1], kind[0].lastIndex) : tagEnd(text, at);
    if (close < 0) break;
    const end = kind ? close + kind[1].length : close;
    const doctype = !kind && DOCTYPE.test(text.slice(at, at + 9));
    if (doctype && text.slice(at, end).includes('[')) break;
    if (kind || doctype) {
      out += text.slice(from, at);
      from = end;
    }
    at = end;
  }
  return out + text.slice(from);
}

/** Where the tag that starts at `at` ends, past its quoted attribute values; -1 without an end. */
function tagEnd(text, at) {
  const stop = /[>"']/g;
  stop.lastIndex = at;
  for (let m; (m = stop.exec(text)); ) {
    if (m[0] === '>') return stop.lastIndex;
    const close = text.indexOf(m[0], stop.lastIndex);
    if (close < 0) return -1;
    stop.lastIndex = close + 1;
  }
  return -1;
}

/** Is there an @media rule for the dark colour scheme? Looks at the text before each '{'. */
function hasDarkStyles(text) {
  return text.split('{').some((part) => {
    const at = part.search(/@media/i);
    return at >= 0 && /prefers-color-scheme\s*:\s*dark/i.test(part.slice(at));
  });
}

/** Problems with one SVG file's text; empty when it passes every rule. */
export function svgProblems(text) {
  const problems = [];
  const body = elementsAndText(text);

  // Well-formedness: balanced tags, quoted attributes, a single root, no stray '<'.
  const tags = [];
  const tagRe = /<(\/?)([A-Za-z_][\w:.-]*)((?:\s+[^\s=/>]+\s*=\s*(?:"[^"]*"|'[^']*'))*)\s*(\/?)>/g;
  let last = 0;
  let wellFormed = true;
  const stack = [];
  let roots = 0;
  for (const m of body.matchAll(tagRe)) {
    const between = body.slice(last, m.index);
    if (between.includes('<') || (stack.length === 0 && between.trim())) wellFormed = false;
    last = m.index + m[0].length;
    const [, close, name, attrText, selfClose] = m;
    if (close) {
      if (attrText.trim() || selfClose || stack.pop() !== name) wellFormed = false;
      continue;
    }
    const attrs = {};
    for (const a of attrText.matchAll(/\s([^\s=/>]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g)) attrs[a[1]] = a[2] ?? a[3];
    tags.push({ name, attrs, depth: stack.length });
    if (stack.length === 0) roots++;
    if (!selfClose) stack.push(name);
  }
  if (body.slice(last).includes('<') || body.slice(last).trim()) wellFormed = false;
  if (stack.length || roots !== 1) wellFormed = false;
  if (!wellFormed) problems.push('not well-formed XML (unbalanced tags, unquoted attributes or stray "<")');
  if (DOCTYPE.test(body)) problems.push('has a DOCTYPE with an internal subset ([…]) or without an end');
  if (!tags.length) return problems.length ? problems : ['not well-formed XML (no elements)'];

  const root = tags[0];
  if (root.name !== 'svg') problems.push(`root element is <${root.name}>, not <svg>`);
  if (!root.attrs.viewBox) problems.push('the <svg> root has no viewBox');

  for (const t of tags) {
    const name = t.name.replace(/^[^:]*:/, ''); // <svg:script> is a script too
    if (name === 'script') problems.push('contains <script>');
    if (name === 'foreignObject') problems.push('contains <foreignObject>');
    if (name === 'image') problems.push('contains <image> (raster or external content)');
    for (const key of ['href', 'xlink:href']) {
      if (key in t.attrs && !t.attrs[key].startsWith('#')) problems.push(`${key}="${t.attrs[key]}" points outside the file`);
    }
  }
  if (/\son[a-z]+\s*=/i.test(body)) problems.push('contains an event-handler attribute (on…=)');

  // Theme legibility: an opaque full-size background first, or explicit dark-mode styles.
  if (!hasDarkStyles(text) && root.name === 'svg') {
    const vb = (root.attrs.viewBox ?? '').trim().split(/[\s,]+/).map(Number);
    let skipDepth = -1;
    let first = null;
    for (const t of tags.slice(1)) {
      if (skipDepth >= 0 && t.depth > skipDepth) continue;
      skipDepth = -1;
      if (t.depth === 1 && SKIP_BEFORE_DRAWING.has(t.name)) { skipDepth = 1; continue; }
      first = t;
      break;
    }
    const a = first?.attrs ?? {};
    const fill = (a.fill ?? '').trim().toLowerCase();
    const full = (v, size) => v === '100%' || Number(v) >= size;
    const at0 = (v) => v === undefined || Number(v) === 0 || v === '0%';
    const opaque = fill && fill !== 'none' && fill !== 'transparent' && !/^rgba\(.*,\s*0(\.\d+)?\)$/.test(fill)
      && !/^#([0-9a-f]{4}|[0-9a-f]{8})$/.test(fill) && !(Number(a['fill-opacity'] ?? 1) < 1) && !(Number(a.opacity ?? 1) < 1);
    const ok = first?.name === 'rect' && opaque && at0(a.x) && at0(a.y)
      && vb.length === 4 && full(a.width, vb[2]) && full(a.height, vb[3]);
    if (!ok) {
      problems.push('no background: the first drawn element must be an opaque full-size <rect>, or the file needs @media (prefers-color-scheme: dark) styles');
    }
  }
  return [...new Set(problems)];
}

// ---------------------------------------------------------------- licence

/** The MIT License as published by choosealicense.com and SPDX (the text GitHub detects); `<copyright>` is the holder line. */
const MIT_TEMPLATE = `MIT License

<copyright>

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.`;

/** Lines without line-ending or trailing-whitespace differences, and without leading or trailing blank lines. */
const normalisedLines = (text) => text.replace(/\r\n?/g, '\n').split('\n').map((l) => l.trimEnd()).join('\n').trim().split('\n');

/** A configuration problem: the CLI exits 2. */
export class ConfigError extends Error {}

/** The first differing line (1-based) between `text` and the MIT text for `copyright`, or 0 when equal. */
export function mitDifference(text, copyright) {
  const want = normalisedLines(MIT_TEMPLATE.replace('<copyright>', copyright));
  const got = normalisedLines(text);
  for (let i = 0; i < Math.max(want.length, got.length); i++) {
    if (want[i] !== got[i]) return i + 1;
  }
  return 0;
}

// ---------------------------------------------------------------- repository check

/** Run every rule over the repository at `root` with the given configuration. */
export function checkRepo(root, config) {
  const errors = [];
  const err = (file, rule, message) => errors.push({ file, rule, message });
  const files = walk(root);
  const fileSet = new Set(files);
  const exists = (rel) => rel === '' || fileSet.has(rel) || (existsSync(join(root, rel)));
  const read = (rel) => readFileSync(join(root, rel), 'utf8');
  const checkedSvgs = new Set();

  const localSvgs = (file, md) => [...new Set(linksOf(md)
    .filter((l) => l.image)
    .map((l) => resolveLink(file, l.target))
    .filter((p) => p && p.toLowerCase().endsWith('.svg') && exists(p)))];

  const checkSvgs = (svgs) => {
    for (const svg of svgs) {
      if (checkedSvgs.has(svg)) continue;
      checkedSvgs.add(svg);
      for (const p of svgProblems(read(svg))) err(svg, 'SVG-RULES', p);
    }
  };

  const checkSections = (file, md, sections) => {
    const heads = headingsOf(md).map((h) => h.toLowerCase());
    for (const s of sections) {
      if (!heads.some((h) => h.startsWith(s.toLowerCase()))) err(file, 'SECTIONS', `missing section "## ${s}"`);
    }
  };

  const checkSvgCount = (file, md, min) => {
    const svgs = localSvgs(file, md);
    if (svgs.length < min) err(file, 'SVG-COUNT', `embeds ${svgs.length} repository-local SVG(s), needs at least ${min}`);
    checkSvgs(svgs);
  };

  /**
   * PORT-CLASH and the module-default PORT check on the root README's Modules table: the owner is
   * the first cell's link text, its ports every standalone 2-5 digit number in the last cell.
   */
  const checkPorts = (file, section) => {
    const ports = config.ports;
    if (!ports) return;
    const owners = new Map(); // port -> Set of owners
    const add = (port, owner) => {
      if (!owners.has(port)) owners.set(port, new Set());
      owners.get(port).add(owner);
    };
    const firstPort = new Map(); // owner -> first stated port
    for (const line of section.split(/\r?\n/)) {
      const cells = line.trim().replace(/^\||\|$/g, '').split('|').map((c) => c.trim());
      if (cells.length < 2) continue;
      const owner = cells[0].match(/^[*_`\s]*\[([^\]]+)\]/)?.[1];
      if (!owner) continue;
      const last = cells[cells.length - 1];
      // A range or a grouped number (8096-8100, 8,096) is not a port this rule can compare: say so.
      for (const m of last.matchAll(/\d+(?:[.,-]\d+)+/g)) err(file, 'PORT', `cannot read "${m[0]}" as a port of ${owner}; state each port as a plain number`);
      const nums = [...last.matchAll(/(?<![\w.-])(\d{2,5})(?![\w.-])/g)].map((m) => m[1]);
      if (nums.length && !firstPort.has(owner)) firstPort.set(owner, nums[0]);
      for (const n of nums) add(n, owner);
    }
    for (const [owner, port] of Object.entries(ports.reserved ?? {})) add(String(port), owner);
    for (const [port, set] of [...owners].sort(([a], [b]) => a - b)) {
      if (set.size > 1) err(file, 'PORT-CLASH', `port ${port} is stated for ${[...set].join(' and ')}`);
    }
    for (const [mod, { file: src, pattern }] of Object.entries(ports.modules ?? {})) {
      const stated = firstPort.get(mod);
      if (!stated) { err(file, 'PORT', `the Modules table states no port for ${mod}`); continue; }
      if (!exists(src)) { err(file, 'PORT', `${src} (the default port of ${mod}) does not exist`); continue; }
      const configured = read(src).match(new RegExp(pattern))?.[1];
      if (!configured) err(file, 'PORT', `${src} has no default port matching /${pattern}/`);
      else if (configured !== stated) err(file, 'PORT', `the Modules table states ${stated} for ${mod}, but ${src} defaults to ${configured}`);
    }
  };

  // Root README.
  const rootCfg = config.root;
  if (rootCfg) {
    const file = rootCfg.file;
    if (!exists(file)) {
      err(file, 'MISSING', 'the root README does not exist');
    } else {
      const md = read(file);
      checkSections(file, md, rootCfg.sections ?? []);
      checkSvgCount(file, md, rootCfg.minSvg ?? 0);
      const modules = new Set();
      if (exists('settings.gradle')) {
        for (const m of read('settings.gradle').matchAll(/^\s*includeBuild\(\s*['"]([^'"]+)['"]\s*\)/gm)) modules.add(m[1]);
      }
      if (exists('specs/config.json')) {
        for (const k of Object.keys(JSON.parse(read('specs/config.json')).modules ?? {})) {
          if (!VERIFY_ONLY.includes(k)) modules.add(k);
        }
      }
      const section = sectionText(md, 'Modules');
      const linked = linksOf(section).map((l) => resolveLink(file, l.target)).filter(Boolean);
      for (const mod of [...modules].sort()) {
        if (!linked.some((p) => p === mod || p.startsWith(`${mod}/`))) {
          err(file, 'MODULE-LINKS', `the Modules section does not link ${mod}/`);
        }
      }
      checkPorts(file, section);
      for (const [name, target] of Object.entries(rootCfg.sectionLinks ?? {})) {
        if (!headingsOf(md).some((h) => h.toLowerCase().startsWith(name.toLowerCase()))) {
          if (!(rootCfg.sections ?? []).some((s) => s.toLowerCase() === name.toLowerCase())) {
            err(file, 'SECTIONS', `missing section "## ${name}"`);
          }
          continue; // otherwise the sections check already reports it
        }
        if (!linksOf(sectionText(md, name)).some((l) => resolveLink(file, l.target) === target)) {
          err(file, 'SECTIONS', `the "## ${name}" section does not link ${target}`);
        }
      }
    }
  }

  // Service READMEs.
  for (const mod of config.services?.modules ?? []) {
    const file = `${mod}/README.md`;
    if (!exists(file)) { err(file, 'MISSING', `${mod} has no README.md`); continue; }
    const md = read(file);
    checkSections(file, md, config.services.sections ?? []);
    checkSvgCount(file, md, config.services.minSvg ?? 0);
    const stated = md.match(/^\|\s*HTTP port\s*\|\s*`?(\d+)`?\s*\|/m);
    const appYml = `${mod}/src/main/resources/application.yml`;
    const configured = exists(appYml) ? serverPort(read(appYml)) : null;
    if (!stated) {
      err(file, 'PORT', 'no "| HTTP port | `NNNN` |" row in the At a glance table');
    } else if (configured === null) {
      err(file, 'PORT', `no server.port in ${appYml}`);
    } else if (stated[1] !== configured) {
      err(file, 'PORT', `states HTTP port ${stated[1]}, but ${appYml} configures ${configured}`);
    }
  }

  // Library READMEs.
  for (const mod of config.libraries?.modules ?? []) {
    const file = `${mod}/README.md`;
    if (!exists(file)) { err(file, 'MISSING', `${mod} has no README.md`); continue; }
    const md = read(file);
    checkSections(file, md, config.libraries.sections ?? []);
    checkSvgs(localSvgs(file, md));
  }

  // Links.
  for (const file of files.filter((f) => matchAny(config.linkChecked ?? [], f))) {
    for (const { target } of linksOf(read(file))) {
      const p = resolveLink(file, target);
      if (p !== null && !exists(p)) err(file, 'LINKS', `broken link: ${target}`);
    }
  }

  // Retired terms.
  const terms = (config.retiredTerms ?? []).map((t) => ({
    term: t,
    re: new RegExp(`(?<![\\w-])${t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}(?![\\w])`),
  }));
  for (const file of files) {
    if (!matchAny(config.liveDocs ?? [], file) || matchAny(config.liveDocsExclude ?? [], file)) continue;
    const md = read(file);
    if (frontMatter(md)?.point_in_time === true) continue;
    md.split('\n').forEach((line, i) => {
      for (const { term, re } of terms) {
        if (re.test(line)) err(file, 'RETIRED', `line ${i + 1} mentions retired term "${term}"`);
      }
    });
  }

  // Knowledge-base coverage.
  const cov = config.kbCoverage;
  if (cov) {
    const concepts = files.filter((f) => f.startsWith(`${cov.bundle}/`) && f.endsWith('.md') && !f.endsWith('/index.md'));
    for (const mod of cov.modules ?? []) {
      const covering = concepts.filter((f) => {
        const fm = frontMatter(read(f));
        return fm && JSON.stringify(fm).includes(`repo:${mod}/`);
      });
      if (!covering.length) {
        err(cov.bundle, 'KB-COVERAGE', `no concept has a repo:${mod}/ source`);
        continue;
      }
      const indexed = covering.some((f) => {
        const index = `${posix.dirname(f)}/index.md`;
        return exists(index) && linksOf(read(index)).some((l) => resolveLink(index, l.target) === f);
      });
      if (!indexed) err(cov.bundle, 'KB-COVERAGE', `concepts for ${mod} (${covering.join(', ')}) are not linked from their folder index`);
    }
  }

  // Licence file and package.json declarations.
  const lic = config.license;
  if (lic) {
    if (lic.spdx !== 'MIT') throw new ConfigError(`license.spdx "${lic.spdx}" is not supported; only MIT is`);
    if (!lic.copyright) throw new ConfigError('license.copyright is missing');
    if (!exists(lic.file)) {
      err(lic.file, 'LICENSE', `${lic.file} does not exist`);
    } else {
      const line = mitDifference(read(lic.file), lic.copyright);
      if (line) err(lic.file, 'LICENSE', `${lic.file} differs from the MIT text at line ${line}`);
    }
    for (const glob of lic.packages ?? []) {
      if (!files.some((f) => matchAny([glob], f))) err(lic.file, 'LICENSE', `license.packages entry ${glob} matches no file`);
    }
    for (const pkg of files.filter((f) => matchAny(lic.packages ?? [], f))) {
      let declared;
      try { declared = JSON.parse(read(pkg)).license; } catch { err(pkg, 'LICENSE', `${pkg} is not valid JSON`); continue; }
      if (declared !== lic.spdx) err(pkg, 'LICENSE', `${pkg} declares license ${declared ?? 'none'}, expected ${lic.spdx}`);
    }
  }

  errors.sort((a, b) => a.file.localeCompare(b.file) || a.rule.localeCompare(b.rule) || a.message.localeCompare(b.message));
  return { errors };
}

/** The default server.port of the first non-profile document of an application.yml, as a string. */
export function serverPort(text) {
  let docs;
  try { docs = yaml.loadAll(text); } catch { return null; }
  const base = docs.find((d) => d && !d.spring?.config?.activate);
  const port = base?.server?.port;
  if (port === undefined || port === null) return null;
  const s = String(port).trim();
  const placeholder = s.match(/^\$\{[^:}]+:([^}]+)\}$/);
  return placeholder ? placeholder[1].trim() : s;
}

// ---------------------------------------------------------------- CLI

function main(argv) {
  const opts = { root: process.cwd(), config: join(dirname(fileURLToPath(import.meta.url)), 'docs-check.config.json') };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--root') opts.root = argv[++i];
    else if (argv[i] === '--config') opts.config = argv[++i];
    else { console.error(`docs-check: unknown argument ${argv[i]}`); return 2; }
  }
  const root = resolve(opts.root ?? '');
  if (!existsSync(root) || !statSync(root).isDirectory()) { console.error(`docs-check: no such directory ${root}`); return 2; }
  let config;
  try { config = JSON.parse(readFileSync(opts.config, 'utf8')); } catch (e) { console.error(`docs-check: cannot read config ${opts.config}: ${e.message}`); return 2; }
  let errors;
  try {
    ({ errors } = checkRepo(root, config));
  } catch (e) {
    if (e instanceof ConfigError) { console.error(`docs-check: ${e.message}`); return 2; }
    throw e;
  }
  for (const e of errors) console.log(`ERROR ${e.file} [${e.rule}]: ${e.message}`);
  console.log(`docs-check: ${errors.length} error(s)`);
  return errors.length ? 1 : 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = main(process.argv.slice(2));
}
