// Checks on the real repository (SPEC-0117): the documentation rules hold, the legacy locations are
// gone, the knowledge base is clean, and CI runs docs-check.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import yaml from 'js-yaml';
import { checkRepo, mitDifference, svgProblems } from '../docs-check.mjs';

const REPO = fileURLToPath(new URL('../../../', import.meta.url));
const CONFIG = JSON.parse(readFileSync(fileURLToPath(new URL('../docs-check.config.json', import.meta.url)), 'utf8'));
const at = (rel) => join(REPO, rel);

test('the repository passes docs-check', () => {
  const { errors } = checkRepo(REPO, CONFIG);
  assert.deepEqual(errors.map((e) => `${e.file} [${e.rule}]: ${e.message}`), []);
});

test('legacy locations are gone and mission-control docs moved', () => {
  assert.equal(existsSync(at('docs')), false, 'docs/ still exists');
  assert.equal(existsSync(at('ARCHITECTURE-REVIEW.md')), false, 'ARCHITECTURE-REVIEW.md still exists');
  for (const f of ['mission-control/docs/design.md', 'mission-control/docs/implementation-plan.md']) {
    assert.ok(existsSync(at(f)), `${f} is missing`);
  }
  const readme = readFileSync(at('mission-control/README.md'), 'utf8');
  assert.match(readme, /\]\(docs\/design\.md\)/);
  assert.match(readme, /\]\(docs\/implementation-plan\.md\)/);
});

test('knowledge base has no errors, deprecated documents or archive', () => {
  const run = spawnSync(process.execPath, [at('tools/okf-check/okf-check.mjs'), at('oms-knowledge-base'), '--json'], { encoding: 'utf8', maxBuffer: 64 << 20 });
  assert.ok(run.stdout, run.stderr);
  const report = JSON.parse(run.stdout);
  assert.deepEqual(report.errors, []);
  assert.deepEqual(report.warnings.filter((w) => w.rule === 'OMS-DEPRECATED'), []);
  assert.equal(existsSync(at('oms-knowledge-base/archive')), false, 'oms-knowledge-base/archive still exists');
  assert.equal(report.stats?.byStatus?.deprecated ?? 0, 0, 'a document still has status: deprecated');
});

test('CI runs docs-check', () => {
  const wf = yaml.load(readFileSync(at('.github/workflows/build.yml'), 'utf8'));
  const job = wf.jobs.node;
  const entry = job.strategy.matrix.include.find((e) => String(e.run).includes('tools/docs-check/docs-check.mjs'));
  assert.ok(entry, 'no node matrix entry runs tools/docs-check/docs-check.mjs');
  assert.match(entry.run, /npm --prefix tools\/docs-check test/, 'the docs entry does not run the docs-check tests');
  const step = job.steps.find((s) => s.run === '${{ matrix.run }}');
  assert.ok(step, 'no step runs ${{ matrix.run }}');
  assert.notEqual(step['continue-on-error'], true);
  assert.notEqual(job['continue-on-error'], true);
});

test('the repository is MIT licensed', () => {
  const lic = CONFIG.license;
  assert.equal(lic?.spdx, 'MIT');
  assert.equal(lic.copyright, 'Copyright (c) 2026 Toni Badertscher');
  assert.ok(existsSync(at('LICENSE')), 'LICENSE is missing');
  assert.equal(mitDifference(readFileSync(at('LICENSE'), 'utf8'), lic.copyright), 0, 'LICENSE differs from the MIT text');
  assert.deepEqual(CONFIG.root.sectionLinks, { License: 'LICENSE' });
  assert.ok(CONFIG.root.sections.includes('License'));
  assert.match(readFileSync(at('README.md'), 'utf8'), /^## License\r?\n[\s\S]*\]\(LICENSE\)/m);
  const { errors } = checkRepo(REPO, CONFIG);
  assert.deepEqual(errors.filter((e) => e.rule === 'LICENSE' || e.message.includes('License')), []);
});

test('every package.json declares MIT', () => {
  const tracked = spawnSync('git', ['ls-files', '--', 'package.json', '*/package.json'], { cwd: REPO, encoding: 'utf8' })
    .stdout.split('\n').filter((f) => /(^|\/)package\.json$/.test(f) && !f.includes('/test/fixtures/'));
  assert.ok(tracked.length >= 5, `found only ${tracked}`);
  const globs = CONFIG.license.packages.map((g) => new RegExp(`^${g.replace(/[.]/g, '\\.').replace(/\*/g, '[^/]*')}$`));
  for (const f of tracked) {
    assert.ok(globs.some((re) => re.test(f)), `${f} is not covered by license.packages`);
    assert.equal(JSON.parse(readFileSync(at(f), 'utf8')).license, 'MIT', `${f} does not declare MIT`);
  }
});

// ---- The project's brand (SPEC-0179) ----

test('the README presents OMSLab', () => {
  const readme = readFileSync(at('README.md'), 'utf8');
  const banner = readme.match(/<img src="([^"]+)" alt="([^"]+)"/);
  assert.equal(banner?.[1], '.github/readme/omslab-banner.svg');
  assert.match(banner[2], /OMSLab/);
  const first = readme.split(/^## Overview\r?\n/m)[1].trim().split(/\r?\n\r?\n/)[0].replace(/\s+/g, ' ');
  for (const words of ['OMSLab', 'open-source order management system', 'AI-augmented development']) {
    assert.ok(first.includes(words), `the first paragraph does not say "${words}"`);
  }
});

// ---- The logo files (SPEC-0179, SPEC-0181) ----

const FLASK = ['M23 8H41M26 8V20.97A19 19 0 1 0 38 20.97V8', 'M20.46 46H26V40H37V34H44.54A13.5 13.5 0 0 1 20.46 46Z'];
const SMALL_FLASK = ['M22 7H42M26 8V20A20 20 0 1 0 38 20V8', 'M17.5 44H32V34H46.5A15.6 15.6 0 0 1 17.5 44Z'];
const FAVICON = 'oms-ui/frontend/public/favicon.svg';
const AVATAR = '.github/readme/omslab-avatar.svg';
const PREVIEW = '.github/readme/omslab-link-preview.svg';
const BANNER = '.github/readme/omslab-banner.svg';
const WITH_NAME = [
  'oms-ui/frontend/src/components/OmsLabLogo.tsx', BANNER, PREVIEW,
  '.github/readme/omslab-logo-dark.svg', '.github/readme/omslab-logo-light.svg',
];
const drawn = (f) => [...readFileSync(at(f), 'utf8').matchAll(/<path\s[^>]*?\bd="([^"]+)"/g)].map((m) => m[1]);
const attr = (tag, name) => tag.match(new RegExp(`\\s${name}="([^"]*)"`))?.[1];

test('the flask is the same drawing everywhere, and simplified in the favicon', () => {
  for (const f of [...WITH_NAME, AVATAR]) assert.deepEqual(drawn(f).slice(0, 2), FLASK, `${f} draws another flask`);
  assert.equal(drawn(AVATAR).length, 2);
  assert.deepEqual(drawn(FAVICON), SMALL_FLASK);
});

test('the name is the same lettering everywhere', () => {
  const [oms, lab] = drawn('.github/readme/omslab-logo-dark.svg').slice(2);
  assert.ok(oms?.length > 1000 && lab?.length > 1000, 'the logo has no outlined name');
  for (const f of WITH_NAME) {
    const paths = drawn(f);
    assert.deepEqual(paths.slice(2, 4), [oms, lab], `${f} has other lettering`);
    assert.equal(paths.length, f === PREVIEW ? 5 : 4, `${f} draws something else`); // the preview's tagline
    const texts = [...readFileSync(at(f), 'utf8').matchAll(/<text\b[^>]*>([\s\S]*?)<\/text>/g)].map((m) => m[1]);
    assert.ok(!texts.some((t) => /OMS\s*Lab/i.test(t.replace(/<[^>]*>/g, ''))), `${f} writes the name as text`);
  }
});

test('the logo files are complete and load nothing', () => {
  for (const f of [FAVICON, AVATAR, ...WITH_NAME.filter((n) => n.endsWith('.svg'))]) {
    const svg = readFileSync(at(f), 'utf8');
    // The two logo files are transparent on purpose, so the rule on backgrounds is not for them.
    assert.deepEqual(svgProblems(svg).filter((p) => !p.startsWith('no background')), [], f);
    assert.match(svg, /<title>[^<]*OMSLab[^<]*<\/title>/, `${f} has no title with the name`);
    assert.doesNotMatch(svg, /\b(href|src|on\w+)\s*=|url\(|@import|<(image|script|style|foreignObject|use)\b/i, `${f} loads something`);
  }
  for (const f of [BANNER, AVATAR, PREVIEW, FAVICON]) {
    const svg = readFileSync(at(f), 'utf8');
    const [, , width, height] = attr(svg.match(/<svg\b[^>]*>/)[0], 'viewBox').split(' ');
    const rect = svg.match(/<rect\b[^>]*>/)[0];
    assert.deepEqual([attr(rect, 'width'), attr(rect, 'height'), attr(rect, 'fill')], [width, height, '#0e1318'], f);
  }
});

test('the avatar is square and the link preview is 1280 x 640', () => {
  const size = (f) => {
    const root = readFileSync(at(f), 'utf8').match(/<svg\b[^>]*>/)[0];
    return [attr(root, 'width'), attr(root, 'height'), attr(root, 'viewBox')];
  };
  assert.deepEqual(size(AVATAR), ['1024', '1024', '0 0 1024 1024']);
  assert.deepEqual(size(PREVIEW), ['1280', '640', '0 0 1280 640']);
});

test('nothing of the old brand is left', () => {
  // Joined here, so that this file does not match. Untracked files count, so a leftover shows before the commit.
  const old = [['Acme', 'Capital'].join(' '), ['Acme', 'Logo'].join('')];
  const found = spawnSync('git', ['grep', '--untracked', '-liF', ...old.flatMap((o) => ['-e', o]), '--', '.',
    ':!specs', ':!openwiki', ':!oms-knowledge-base/log.md'], { cwd: REPO, encoding: 'utf8' });
  assert.ok(found.status === 0 || found.status === 1, found.stderr); // 1: no match
  assert.deepEqual(found.stdout.split('\n').filter(Boolean), []);
});

test('the placeholder package name is gone', () => {
  // SPEC-0180. Joined here, so that this file does not match. The excluded folders are records of the past, and
  // openwiki/ is generated. Untracked files count, so a leftover shows before the commit.
  // In any case and also escaped, as in a regular expression: a pattern left behind matches nothing, without a word.
  const old = ['org', 'example'].join('[./\\\\]+');
  const past = ['specs/archive', 'specs/changes', 'specs/evals', 'openwiki', 'oms-knowledge-base/log.md',
    'oms-knowledge-base/architecture/assessments', 'oms-knowledge-base/delivery/reviewer-eval-reports'];
  const git = (...args) => {
    const run = spawnSync('git', [...args, '--', '.', ...past.map((p) => `:!${p}`)], { cwd: REPO, encoding: 'utf8', maxBuffer: 64 << 20 });
    assert.ok(run.status === 0 || (args[0] === 'grep' && run.status === 1), run.stderr); // grep: 1 is no match
    return run.stdout.split('\n').filter(Boolean);
  };
  const files = git('ls-files', '--cached', '--others', '--exclude-standard').filter((f) => existsSync(at(f)));
  const found = [...git('grep', '--untracked', '-lIiE', '-e', old), ...files.filter((f) => new RegExp(old, 'i').test(f))];
  assert.deepEqual([...new Set(found)].sort().slice(0, 20), []);
});
