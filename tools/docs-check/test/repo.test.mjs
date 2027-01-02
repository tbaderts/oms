// Checks on the real repository (SPEC-0117): the documentation rules hold, the legacy locations are
// gone, the knowledge base is clean, and CI runs docs-check.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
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

test('legacy locations are gone', () => {
  for (const gone of ['docs', 'ARCHITECTURE-REVIEW.md']) {
    assert.equal(existsSync(at(gone)), false, `${gone} still exists`);
  }
  // Its documents are in the knowledge base. Only the images of the README are here (SPEC-0207).
  const left = readdirSync(at('mission-control/docs'), { recursive: true }).map((f) => f.replaceAll('\\', '/'));
  assert.deepEqual(left.filter((f) => !/^images(\/[\w-]+\.svg)?$/.test(f)), []);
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
    'oms-knowledge-base/delivery/reviewer-eval-reports'];
  const git = (...args) => {
    const run = spawnSync('git', [...args, '--', '.', ...past.map((p) => `:!${p}`)], { cwd: REPO, encoding: 'utf8', maxBuffer: 64 << 20 });
    assert.ok(run.status === 0 || (args[0] === 'grep' && run.status === 1), run.stderr); // grep: 1 is no match
    return run.stdout.split('\n').filter(Boolean);
  };
  const files = git('ls-files', '--cached', '--others', '--exclude-standard').filter((f) => existsSync(at(f)));
  const found = [...git('grep', '--untracked', '-lIiE', '-e', old), ...files.filter((f) => new RegExp(old, 'i').test(f))];
  assert.deepEqual([...new Set(found)].sort().slice(0, 20), []);
});

// ---- Mission Control (SPEC-0207) ----

const MC = 'mission-control';
const MC_IMAGES = `${MC}/docs/images`;
const MC_MARK = [
  'M15 10H49A7 7 0 0 1 56 17V39A7 7 0 0 1 49 46H15A7 7 0 0 1 8 39V17A7 7 0 0 1 15 10ZM23 56H41',
  'M18 36H27V28H37V20H46',
];
const MC_SMALL_MARK = [
  'M15 13H49A5 5 0 0 1 54 18V39A5 5 0 0 1 49 44H15A5 5 0 0 1 10 39V18A5 5 0 0 1 15 13ZM23 54H41',
  'M20 34H32V24H44',
];
const MC_LOGOS = [`${MC_IMAGES}/logo-dark.svg`, `${MC_IMAGES}/logo-light.svg`]; // one per page colour, so transparent
const MC_FAVICON = `${MC}/public/favicon.svg`;

test('the Mission Control logo is the same drawing everywhere, and simplified in the favicon', () => {
  const name = drawn(MC_LOGOS[0]).slice(2);
  assert.ok(name.length === 2 && name.every((d) => d.length > 1000), 'the logo has no outlined name');
  for (const f of [`${MC}/src/ui/components/MissionControlLogo.tsx`, `${MC_IMAGES}/banner.svg`, ...MC_LOGOS]) {
    assert.deepEqual(drawn(f), [...MC_MARK, ...name], `${f} draws another logo`);
  }
  assert.deepEqual(drawn(MC_FAVICON), MC_SMALL_MARK);
});

const completeImage = (f) => {
  const svg = readFileSync(at(f), 'utf8');
  const problems = svgProblems(svg).filter((p) => !MC_LOGOS.includes(f) || !p.startsWith('no background'));
  assert.deepEqual(problems, [], f);
  assert.match(svg, /<title>[^<]+<\/title>|<svg\b[^>]*\saria-label="[^"]+"/, `${f} has no title or label`);
  assert.doesNotMatch(svg, /\b(href|src|on\w+)\s*=|url\((?!#)|@import|<(image|script|foreignObject)\b/i, `${f} loads something`);
};

test('the Mission Control brand files are complete and load nothing', () => {
  for (const f of [`${MC_IMAGES}/banner.svg`, ...MC_LOGOS, MC_FAVICON]) completeImage(f);
});

test('the Mission Control images are complete and load nothing', () => {
  for (const f of ['mission-control-architecture', 'load-run-timeline', 'scenario-suite']) completeImage(`${MC_IMAGES}/${f}.svg`);
});

test('the Mission Control README opens with its banner and has three illustrations', () => {
  const readme = readFileSync(at(`${MC}/README.md`), 'utf8');
  const images = [
    ...[...readme.matchAll(/<img\b[^>]*>/g)].map((m) => ({ at: m.index, src: attr(m[0], 'src'), alt: attr(m[0], 'alt') })),
    ...[...readme.matchAll(/!\[([^\]]*)\]\(([^)]+)\)/g)].map((m) => ({ at: m.index, src: m[2], alt: m[1] })),
  ].sort((a, b) => a.at - b.at);
  assert.equal(images[0]?.src, 'docs/images/banner.svg');
  assert.ok(new Set(images.slice(1).map((i) => i.src).filter((s) => s.endsWith('.svg'))).size >= 3, 'fewer than three illustrations');
  for (const { src, alt } of images) {
    assert.ok(alt?.trim().length > 10, `${src} has no alternative text`);
    assert.ok(existsSync(at(`${MC}/${src}`)), `${src} does not exist`);
  }
});
