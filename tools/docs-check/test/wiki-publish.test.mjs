// Tests for the OpenWiki → GitHub wiki converter and its publish workflow (SPEC-0152).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import yaml from 'js-yaml';
import { convertWiki, listPages, pageName, wikiLinks } from '../wiki-publish.mjs';

const here = (p) => fileURLToPath(new URL(p, import.meta.url));
const REPO = here('../../../');
const OPENWIKI = join(REPO, 'openwiki');
const CLI = here('../wiki-publish.mjs');
const WORKFLOW = join(REPO, '.github', 'workflows', 'openwiki-wiki-publish.yml');
const REPO_URL = 'https://github.com/tbaderts/oms';
const OPTS = { repoUrl: REPO_URL, branch: 'main', commit: '0123456789abcdef' };
const WIKI = `${REPO_URL}/wiki/`;
const W = (page) => WIKI + page;

const MERMAID = '```mermaid\nflowchart LR\n  A[one.md] --> B["[x](two.md)"]\n```\n';

/** A small repository with an openwiki/ folder: { 'openwiki/x.md': text, … }. Returns its root. */
function repo(files) {
  const root = mkdtempSync(join(tmpdir(), 'wiki-publish-'));
  for (const [rel, text] of Object.entries(files)) {
    const p = join(root, rel);
    mkdirSync(dirname(p), { recursive: true });
    writeFileSync(p, text);
  }
  return root;
}

const FIXTURE = {
  'README.md': '# Repo\n',
  'tools/keep.txt': 'x\n',
  'openwiki/index.md': '---\nokf_version: "0.2"\n---\n\n# Files\n\n- [Quick Start](quickstart.md) - start\n\n# Directories\n\n- [alpha](alpha/)\n- [beta](beta/)\n',
  'openwiki/quickstart.md': [
    '---', 'type: guide', 'title: Quick Start', 'sources:', '  - id: s1', '    resource: repo://README.md', '---', '',
    'Read [one](alpha/one.md#setup) and [two](./beta/two.md).',
    'See [the readme](../README.md), [tools](../tools/), [tools dir](../tools) and [the web](https://example.com/a.md).',
    'Mail [us](mailto:team@example.com), jump to [below](#below), `[not a link](nope.md)`.',
    '',
    '```text',
    '[inside a fence](missing.md)',
    '```not-a-closing-fence',
    '[still inside](missing2.md)',
    '```',
    '',
    '## Below',
    '',
  ].join('\n'),
  'openwiki/INSTRUCTIONS.md': '# Instructions for the generator\n',
  'openwiki/.page-manifest.json': '{}\n',
  'openwiki/.last-update.json': '{}\n',
  'openwiki/.claims/quickstart.json': '{}\n',
  'openwiki/alpha/index.md': '---\nokf_version: "0.2"\n---\n\n# Files\n\n- [One](one.md) - first\n',
  'openwiki/alpha/one.md': `---\ntitle: Page One\n---\n\n# Page One\n\nSee [two](../beta/two.md#details), [alpha](./index.md), [home](../index.md).\n\n${MERMAID}\n## Setup\n`,
  'openwiki/alpha/sub/deep.md': '---\ntitle: Deep\n---\n\nUp to [two](../../beta/two.md#details) and the [root readme](/README.md).\n',
  'openwiki/beta/index.md': '---\nokf_version: "0.2"\n---\n\n# Files\n\n- [Two](two.md) - second\n',
  'openwiki/beta/two.md': '---\ntitle: Page Two\n---\n\n# Page Two\n\nBack to [one](../alpha/one.md#setup) and [alpha](../alpha/).\n\n## Details\n',
};

function fixture(edits = {}) {
  const root = repo({ ...FIXTURE, ...edits });
  return { root, src: join(root, 'openwiki') };
}

function convert(src, opts = OPTS) {
  return convertWiki(src, { ...opts, repoRoot: dirname(src) });
}

/** The CLI on a source folder; returns { status, stdout, stderr, out }. */
function cli(src, extra = []) {
  const out = join(mkdtempSync(join(tmpdir(), 'wiki-out-')), 'wiki');
  const run = spawnSync(process.execPath, [CLI, '--src', src, '--out', out, '--repo-url', REPO_URL, ...extra], { encoding: 'utf8' });
  return { ...run, out };
}

const published = (src) => listPages(src).map((p) => p.rel).sort();

// ---------------------------------------------------------------- AC-1

test('publishes one page per openwiki page with unique names (AC-1)', () => {
  assert.equal(pageName('index.md'), 'Home');
  assert.equal(pageName('quickstart.md'), 'quickstart');
  assert.equal(pageName('oms-core/index.md'), 'oms-core');
  assert.equal(pageName('oms-core/command-processing.md'), 'oms-core-command-processing');

  const { src } = fixture();
  assert.deepEqual(published(src), ['alpha/index.md', 'alpha/one.md', 'alpha/sub/deep.md', 'beta/index.md', 'beta/two.md', 'index.md', 'quickstart.md']);
  const { pages, errors } = convert(src);
  assert.deepEqual(errors, []);
  assert.deepEqual([...pages.keys()].sort(), ['Home', '_Footer', '_Sidebar', 'alpha', 'alpha-one', 'alpha-sub-deep', 'beta', 'beta-two', 'quickstart']);

  // The real openwiki/: every *.md but INSTRUCTIONS.md and dot-folders, unique names, Home present.
  const real = convert(OPENWIKI);
  assert.deepEqual(real.errors, []);
  const expected = readdirSync(OPENWIKI, { recursive: true })
    .map((f) => String(f).replace(/\\/g, '/'))
    .filter((f) => f.endsWith('.md') && f !== 'INSTRUCTIONS.md' && !f.split('/').some((s) => s.startsWith('.')));
  assert.equal(real.pages.size, expected.length + 2, 'one page per source page, plus _Sidebar and _Footer');
  assert.ok(real.pages.has('Home'));
  for (const name of real.pages.keys()) {
    assert.doesNotMatch(name, /claims|manifest|last-update|INSTRUCTIONS/i, `${name} must not be published`);
  }
});

test('two sources with the same wiki page name are an error (AC-1)', () => {
  const { src } = fixture({ 'openwiki/alpha-one.md': '# Clash\n' });
  const { errors } = convert(src);
  assert.equal(errors.length, 1);
  assert.match(errors[0], /alpha-one\.md.*alpha\/one\.md|alpha\/one\.md.*alpha-one\.md/);
  assert.match(errors[0], /page name alpha-one/);
});

// ---------------------------------------------------------------- AC-2

test('rewrites links between pages to wiki page names (AC-2)', () => {
  const { src } = fixture();
  const { pages } = convert(src);
  const has = (page, link) => assert.ok(pages.get(page).includes(link), `${page} lacks ${link}`);
  has('quickstart', `[one](${W('alpha-one#setup')})`);
  has('quickstart', `[two](${W('beta-two')})`);
  has('alpha-one', `[two](${W('beta-two#details')})`);
  has('alpha-one', `[alpha](${W('alpha')})`);
  has('alpha-one', `[home](${W('Home')})`);
  has('beta-two', `[one](${W('alpha-one#setup')})`);
  has('beta-two', `[alpha](${W('alpha')})`);
  has('Home', `[Quick Start](${W('quickstart')})`);
  has('Home', `[alpha](${W('alpha')})`);
  // Two folders deep.
  has('alpha-sub-deep', `[two](${W('beta-two#details')})`);

  // No converted link on the real openwiki ends in .md, except links to GitHub.
  for (const [name, text] of convert(OPENWIKI).pages) {
    for (const target of wikiLinks(text)) {
      if (target.startsWith('#')) continue;
      assert.match(target, /^[a-z]+:/, `${name}: relative link ${target} left in the output`);
      if (target.startsWith(WIKI)) assert.doesNotMatch(target.split('#')[0], /\.md$/, `${name}: ${target}`);
    }
  }
});

// ---------------------------------------------------------------- AC-3

test('links repository files outside openwiki on GitHub (AC-3)', () => {
  const { src } = fixture();
  const quick = convert(src).pages.get('quickstart');
  assert.match(quick, /\[the readme\]\(https:\/\/github\.com\/tbaderts\/oms\/blob\/main\/README\.md\)/);
  assert.match(quick, /\[tools\]\(https:\/\/github\.com\/tbaderts\/oms\/tree\/main\/tools\)/);
  assert.match(quick, /\[tools dir\]\(https:\/\/github\.com\/tbaderts\/oms\/tree\/main\/tools\)/);
  assert.match(quick, /\[the web\]\(https:\/\/example\.com\/a\.md\)/);
  assert.match(quick, /\[us\]\(mailto:team@example\.com\)/);
  assert.match(quick, /\[below\]\(#below\)/);
  // Links in inline code and fenced blocks are text, not links.
  assert.match(quick, /`\[not a link\]\(nope\.md\)`/);
  assert.match(quick, /\n\[inside a fence\]\(missing\.md\)\n/);
  assert.match(quick, /\n\[still inside\]\(missing2\.md\)\n/, 'a fence line with an info string does not close the fence');
  // A root-relative link is relative to the repository root.
  assert.ok(convert(src).pages.get('alpha-sub-deep').includes('[root readme](https://github.com/tbaderts/oms/blob/main/README.md)'));

  const real = convert(OPENWIKI).pages;
  const all = [...real.values()].join('\n');
  assert.match(all, /\(https:\/\/github\.com\/tbaderts\/oms\/blob\/main\/build\.gradle\)/);
  assert.match(all, /\(https:\/\/github\.com\/tbaderts\/oms\/blob\/main\/oms-knowledge-base\/architecture\/context\/c4-model\.md\)/);
});

test('a link that leaves the repository is an error (AC-3)', () => {
  const { src } = fixture({ 'openwiki/beta/two.md': '# Two\n\n[out](../../../elsewhere.md)\n' });
  const { errors } = convert(src);
  assert.equal(errors.length, 1);
  assert.match(errors[0], /^beta\/two\.md: link \.\.\/\.\.\/\.\.\/elsewhere\.md leaves the repository/);
});

// ---------------------------------------------------------------- AC-4

test('strips front matter and keeps the body (AC-4)', () => {
  const { src } = fixture();
  const { pages } = convert(src);
  for (const [name, text] of pages) assert.doesNotMatch(text, /^---/, `${name} still has front matter`);

  // No H1 in the body: the front-matter title becomes one.
  assert.match(pages.get('quickstart'), /^# Quick Start\n\nRead \[one\]/);
  // An H1 already there: nothing is added.
  const one = pages.get('alpha-one');
  assert.match(one, /^# Page One\n\nSee /);
  assert.equal(one.match(/^# /gm).length, 1);
  // The body, mermaid included, is unchanged apart from rewritten links.
  const source = FIXTURE['openwiki/alpha/one.md'].replace(/^---\n[\s\S]*?\n---\n\n/, '');
  assert.equal(one, source.replace('../beta/two.md#details', W('beta-two#details')).replace('./index.md', W('alpha')).replace('../index.md', W('Home')));
  assert.ok(one.includes(MERMAID));

  // CRLF sources (a Windows checkout) lose their front matter too.
  const crlf = fixture({ 'openwiki/beta/two.md': '---\r\ntitle: Page Two\r\n---\r\n\r\nNo heading.\r\n' });
  assert.equal(convert(crlf.src).pages.get('beta-two'), '# Page Two\n\nNo heading.\r\n');
});

// ---------------------------------------------------------------- AC-5

test('the converted openwiki has no broken internal links (AC-5)', () => {
  const { pages, errors } = convert(OPENWIKI);
  assert.deepEqual(errors, []);
  const names = new Set(pages.keys());
  let internal = 0;
  for (const [name, text] of pages) {
    for (const target of wikiLinks(text)) {
      if (target.startsWith('#')) continue;
      assert.ok(target.includes(':'), `${name}: relative link ${target}`);
      if (!target.startsWith(WIKI)) continue;
      internal++;
      assert.ok(names.has(target.slice(WIKI.length).split('#')[0]), `${name}: link ${target} has no page`);
    }
  }
  assert.ok(internal > 50, `only ${internal} internal links found`);

  // The sidebar lists every published page.
  const sidebar = wikiLinks(pages.get('_Sidebar'));
  for (const name of names) {
    if (name.startsWith('_')) continue;
    assert.ok(sidebar.includes(W(name)), `_Sidebar does not list ${name}`);
  }
  assert.match(pages.get('_Footer'), /Generated from \[`openwiki\/`\]\(https:\/\/github\.com\/tbaderts\/oms\/tree\/main\/openwiki\) at commit `0123456`/);
});

test('the sidebar groups pages under their section (AC-5)', () => {
  const { src } = fixture();
  assert.equal(convert(src).pages.get('_Sidebar'), [
    `- [Home](${W('Home')})`,
    `- [Quick Start](${W('quickstart')})`,
    '',
    `**[alpha](${W('alpha')})**`,
    `- [Deep](${W('alpha-sub-deep')})`,
    `- [Page One](${W('alpha-one')})`,
    '',
    `**[beta](${W('beta')})**`,
    `- [Page Two](${W('beta-two')})`,
    '',
  ].join('\n'));
});

// ---------------------------------------------------------------- AC-6

test('a broken internal link fails the conversion (AC-6)', () => {
  const { src } = fixture({ 'openwiki/alpha/one.md': '# One\n\nSee [gone](../beta/gone.md) and [no section](../gamma/).\n' });
  const run = cli(src);
  assert.equal(run.status, 1, run.stdout + run.stderr);
  assert.match(run.stdout, /^ERROR alpha\/one\.md: broken link \.\.\/beta\/gone\.md$/m);
  assert.match(run.stdout, /^ERROR alpha\/one\.md: broken link \.\.\/gamma\/$/m);
  assert.equal(existsSync(run.out), false, 'nothing is written on error');
});

test('the CLI writes every page and reports the count (AC-6)', () => {
  const { src } = fixture();
  const run = cli(src, ['--commit', 'abcdef0123']);
  assert.equal(run.status, 0, run.stdout + run.stderr);
  assert.match(run.stdout, /wrote 9 pages/);
  assert.deepEqual(readdirSync(run.out).sort(), ['Home.md', '_Footer.md', '_Sidebar.md', 'alpha-one.md', 'alpha-sub-deep.md', 'alpha.md', 'beta-two.md', 'beta.md', 'quickstart.md']);
  assert.match(readFileSync(join(run.out, '_Footer.md'), 'utf8'), /commit `abcdef0`/);

  assert.equal(cli(src, ['--bogus']).status, 2);
  assert.equal(spawnSync(process.execPath, [CLI, '--out', run.out], { encoding: 'utf8' }).status, 2, '--src is required');
  const again = spawnSync(process.execPath, [CLI, '--src', src, '--out', run.out], { encoding: 'utf8' });
  assert.equal(again.status, 2, 'a non-empty --out is refused');
});

// ---------------------------------------------------------------- AC-7

test('the publish workflow is wired as specified (AC-7)', () => {
  assert.ok(existsSync(WORKFLOW), '.github/workflows/openwiki-wiki-publish.yml is missing');
  const text = readFileSync(WORKFLOW, 'utf8');
  const wf = yaml.load(text);
  const on = wf.on ?? wf[true]; // YAML 1.1 reads a bare `on` as true

  assert.deepEqual(on.push.branches, ['main']);
  assert.ok(on.push.paths.includes('openwiki/**'), 'push is not filtered to openwiki/**');
  assert.ok('workflow_dispatch' in on, 'no manual trigger');
  assert.deepEqual(Object.keys(on).sort(), ['push', 'workflow_dispatch']);
  assert.deepEqual(wf.permissions, { contents: 'write' });
  assert.ok(wf.concurrency?.group, 'runs are not serialised');

  // Only the workflow's own token.
  assert.deepEqual([...new Set(text.match(/secrets\.[A-Za-z_]+/g))], ['secrets.GITHUB_TOKEN']);

  const steps = Object.values(wf.jobs).flatMap((j) => j.steps);
  for (const s of steps.filter((s) => s.uses)) {
    assert.match(s.uses, /^actions\/(checkout|setup-node)@v7$/, `unexpected action ${s.uses}`);
  }
  const convertAt = steps.findIndex((s) => /tools\/docs-check\/wiki-publish\.mjs/.test(s.run ?? '') && /--src openwiki/.test(s.run));
  const publishAt = steps.findIndex((s) => /\.wiki\.git/.test(s.run ?? '') && /push origin/.test(s.run));
  assert.ok(convertAt >= 0, 'no step runs the converter on openwiki');
  assert.ok(publishAt > convertAt, 'the push step does not come after the converter');

  const push = steps[publishAt].run;
  assert.match(push, /\.wiki\.git/);
  assert.match(push, /GH_TOKEN/);
  assert.match(push, /http\.extraheader/, 'the token is not passed as a header');
  assert.doesNotMatch(push, /https:\/\/[^\s"]*@github\.com/, 'the token must not be part of the clone URL');
  assert.match(push, /! -name \.git -exec rm -rf/, 'old wiki pages are not removed');
  const quiet = push.indexOf('git diff --cached --quiet');
  assert.ok(quiet >= 0, 'no "nothing changed" check');
  assert.match(push.slice(quiet).split('\n')[0], /exit 0/, 'an unchanged wiki does not end the step successfully');
  assert.ok(quiet < push.indexOf('commit -m') && quiet < push.indexOf('push origin'), 'the check must come before commit and push');
});
