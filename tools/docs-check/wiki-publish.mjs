#!/usr/bin/env node
// Converts the generated OpenWiki (openwiki/) into flat GitHub wiki pages (SPEC-0152).
// A GitHub wiki names a page by its file name and links pages by name, so nested pages are renamed
// (<section>-<page>, the root index becomes Home), links between them are rewritten to page names,
// links into the rest of the repository become GitHub URLs, and front matter is removed.
// Run by .github/workflows/openwiki-wiki-publish.yml; see README.md → "Publishing the OpenWiki".
import { existsSync, mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import yaml from 'js-yaml';

const toPosix = (p) => p.split(sep).join('/');

/** Published pages under srcDir, sorted: every *.md except INSTRUCTIONS.md at the root and anything
 *  under a dot-folder or named with a leading dot. */
export function listPages(srcDir) {
  return readdirSync(srcDir, { recursive: true })
    .map((f) => toPosix(String(f)))
    .filter((rel) => rel.endsWith('.md') && rel !== 'INSTRUCTIONS.md' && !rel.split('/').some((s) => s.startsWith('.')))
    .filter((rel) => statSync(join(srcDir, rel)).isFile())
    .sort()
    .map((rel) => ({ rel }));
}

/** 'index.md' → 'Home'; '<dir>/index.md' → '<dir>'; '<dir>/<name>.md' → '<dir>-<name>'. */
export function pageName(rel) {
  if (rel === 'index.md') return 'Home';
  const parts = rel.replace(/\.md$/, '').split('/');
  if (parts.length > 1 && parts.at(-1) === 'index') parts.pop();
  return parts.join('-');
}

/** Splits leading YAML front matter from the body: { meta, body }. Blank lines after it go too. */
function splitFrontMatter(text) {
  const m = text.match(/^---\r?\n([\s\S]*?)\r?\n---[ \t]*(?:\r?\n|$)/);
  if (!m) return { meta: {}, body: text };
  let meta = {};
  try { meta = yaml.load(m[1]) ?? {}; } catch { meta = {}; }
  return { meta: typeof meta === 'object' ? meta : {}, body: text.slice(m[0].length).replace(/^(?:[ \t]*\r?\n)+/, '') };
}

/** Applies fn(line) to every line outside fenced code blocks; the rest is kept as is. */
function mapProse(text, fn) {
  let fence = null;
  return text.split('\n').map((line) => {
    const open = line.match(/^\s*(`{3,}|~{3,})/);
    if (fence) {
      // A closing fence has no info string (```mermaid inside a fence is content).
      const close = line.match(/^\s*(`{3,}|~{3,})\s*$/);
      if (close && close[1][0] === fence[0] && close[1].length >= fence.length) fence = null;
      return line;
    }
    if (open) { fence = open[1]; return line; }
    // Inline code spans are text, not links.
    return line.split(/((`+)[\s\S]*?\2)/).map((part, i, all) => {
      if (i % 3 === 2) return '';            // the captured backtick run, already part of the span
      if (i % 3 === 1) return part;           // an inline code span
      return fn(part);
    }).join('');
  }).join('\n');
}

const LINK = /\]\(([^()\s]*)(\s+"[^"]*")?\)/g;

/** Link targets in markdown text, outside code. */
export function wikiLinks(text) {
  const out = [];
  mapProse(text, (s) => { for (const m of s.matchAll(LINK)) out.push(m[1]); return s; });
  return out;
}

function hasH1(body) {
  let found = false;
  mapProse(body, (s) => { if (/^# /.test(s)) found = true; return s; });
  return found;
}

const safeDecode = (s) => { try { return decodeURIComponent(s); } catch { return s; } };
const isDir = (p) => { try { return statSync(p).isDirectory(); } catch { return false; } };

/** The new target for one link of page `rel`, or { error }. */
function rewriteTarget(target, rel, ctx) {
  if (target === '' || target.startsWith('#') || /^[a-z][a-z0-9+.-]*:/i.test(target)) return { target };
  const hash = target.indexOf('#');
  const path = hash < 0 ? target : target.slice(0, hash);
  const anchor = hash < 0 ? '' : target.slice(hash);
  // A root-relative link ('/oms-core/README.md') is relative to the repository root, as on GitHub.
  const abs = path.startsWith('/')
    ? resolve(ctx.repoRoot, `.${safeDecode(path)}`)
    : resolve(ctx.srcDir, dirname(rel), safeDecode(path));
  const folder = path.endsWith('/') || isDir(abs);

  const inSrc = toPosix(relative(ctx.srcDir, abs));
  if (!inSrc.startsWith('..') && !/^[a-z]:/i.test(inSrc)) {
    const candidate = folder ? (inSrc ? `${inSrc}/index.md` : 'index.md') : inSrc;
    if (ctx.names.has(candidate)) return { target: ctx.wikiUrl + ctx.names.get(candidate) + anchor };
    return { error: `broken link ${target}` };
  }
  const inRepo = toPosix(relative(ctx.repoRoot, abs));
  if (inRepo.startsWith('..') || /^[a-z]:/i.test(inRepo)) return { error: `link ${target} leaves the repository` };
  return { target: `${ctx.repoUrl}/${folder ? 'tree' : 'blob'}/${ctx.branch}/${inRepo.replace(/\/$/, '')}${anchor}` };
}

/** One page: front matter removed, '# <title>' added if the body has no H1, links rewritten.
 *  Returns { text, title, errors }. */
export function convertPage(rel, text, ctx) {
  const { meta, body } = splitFrontMatter(text);
  const errors = [];
  let out = mapProse(body, (s) => s.replace(LINK, (whole, target, title = '') => {
    const r = rewriteTarget(target, rel, ctx);
    if (r.error) { errors.push(`${rel}: ${r.error}`); return whole; }
    return `](${r.target}${title})`;
  }));
  const metaTitle = typeof meta.title === 'string' ? meta.title.trim() : '';
  if (metaTitle && !hasH1(out)) out = `# ${metaTitle}\n\n${out}`;
  const h1 = out.match(/^# (.+?)\s*$/m)?.[1];
  return { text: out, title: metaTitle || h1 || pageName(rel), errors };
}

function sidebar(entries, wikiUrl) {
  const link = (text, name) => `[${text}](${wikiUrl}${name})`;
  const lines = [`- ${link('Home', 'Home')}`];
  const root = entries.filter((e) => !e.rel.includes('/') && e.rel !== 'index.md');
  for (const e of byTitle(root)) lines.push(`- ${link(e.title, e.name)}`);
  lines.push('');
  const sections = [...new Set(entries.filter((e) => e.rel.includes('/')).map((e) => e.rel.split('/')[0]))].sort();
  for (const section of sections) {
    const index = entries.find((e) => e.rel === `${section}/index.md`);
    lines.push(index ? `**${link(section, index.name)}**` : `**${section}**`);
    for (const e of byTitle(entries.filter((e) => e.rel.startsWith(`${section}/`) && e !== index))) lines.push(`- ${link(e.title, e.name)}`);
    lines.push('');
  }
  return lines.join('\n');
}

const byTitle = (list) => [...list].sort((a, b) => a.title.localeCompare(b.title) || a.name.localeCompare(b.name));

function footer({ repoUrl, branch, commit }) {
  const at = commit ? ` at commit \`${commit.slice(0, 7)}\`` : '';
  return `Generated from [\`openwiki/\`](${repoUrl}/tree/${branch}/openwiki)${at}. Do not edit here: changes are overwritten by the next publish.\n`;
}

/** The whole wiki for srcDir: { pages: Map<pageName, markdown>, errors: string[] }. */
export function convertWiki(srcDir, { repoUrl = 'https://github.com/tbaderts/oms', branch = 'main', commit, repoRoot } = {}) {
  srcDir = resolve(srcDir);
  repoUrl = repoUrl.replace(/\/$/, '');
  // Wiki links are absolute: the wiki home is served at <repo>/wiki, with no page segment, so a bare
  // relative page name would resolve outside the wiki there.
  const ctx = { srcDir, repoRoot: resolve(repoRoot ?? dirname(srcDir)), repoUrl, wikiUrl: `${repoUrl}/wiki/`, branch, names: new Map() };
  const errors = [];
  const sources = listPages(srcDir).map((p) => p.rel);

  const owner = new Map();
  for (const rel of sources) {
    const name = pageName(rel);
    if (owner.has(name)) errors.push(`${owner.get(name)} and ${rel} both get page name ${name}`);
    else owner.set(name, rel);
    ctx.names.set(rel, name);
  }

  const entries = [];
  for (const rel of sources) {
    const page = convertPage(rel, readFileSync(join(srcDir, rel), 'utf8'), ctx);
    errors.push(...page.errors);
    entries.push({ rel, name: ctx.names.get(rel), title: page.title, text: page.text });
  }

  const pages = new Map(entries.map((e) => [e.name, e.text]));
  pages.set('_Sidebar', sidebar(entries, ctx.wikiUrl));
  pages.set('_Footer', footer({ repoUrl: ctx.repoUrl, branch, commit }));

  // Every internal link of the output must name an output page.
  if (!errors.length) {
    for (const [name, text] of pages) {
      for (const target of wikiLinks(text)) {
        if (target === '' || target.startsWith('#')) continue;
        const page = target.startsWith(ctx.wikiUrl) ? target.slice(ctx.wikiUrl.length).split('#')[0] : null;
        if (page !== null ? !pages.has(page) : !/^[a-z][a-z0-9+.-]*:/i.test(target)) errors.push(`output ${name}: unresolved link ${target}`);
      }
    }
  }
  return { pages, errors };
}

// ---------------------------------------------------------------- CLI

function main(argv) {
  const opts = { repoUrl: 'https://github.com/tbaderts/oms', branch: 'main' };
  const flags = { '--src': 'src', '--out': 'out', '--repo-url': 'repoUrl', '--branch': 'branch', '--commit': 'commit' };
  for (let i = 0; i < argv.length; i++) {
    const key = flags[argv[i]];
    if (!key || i + 1 >= argv.length) { console.error(`wiki-publish: unknown or incomplete argument ${argv[i]}`); return 2; }
    opts[key] = argv[++i];
  }
  if (!opts.src || !opts.out) { console.error('usage: wiki-publish.mjs --src <openwiki dir> --out <empty dir> [--repo-url URL] [--branch B] [--commit SHA]'); return 2; }
  const src = resolve(opts.src);
  if (!isDir(src)) { console.error(`wiki-publish: no such directory ${src}`); return 2; }
  const out = resolve(opts.out);
  if (existsSync(out) && (!isDir(out) || readdirSync(out).length)) { console.error(`wiki-publish: ${out} is not an empty directory`); return 2; }

  const { pages, errors } = convertWiki(src, { repoUrl: opts.repoUrl, branch: opts.branch, commit: opts.commit });
  if (errors.length) {
    for (const e of errors) console.log(`ERROR ${e}`);
    console.log(`wiki-publish: ${errors.length} error(s), nothing written`);
    return 1;
  }
  mkdirSync(out, { recursive: true });
  for (const [name, text] of pages) writeFileSync(join(out, `${name}.md`), text);
  console.log(`wiki-publish: wrote ${pages.size} pages to ${out}`);
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exitCode = main(process.argv.slice(2));
}
