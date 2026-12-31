import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cpSync, mkdtempSync, readFileSync, rmSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { checkRepo, svgProblems } from '../docs-check.mjs';

const here = (p) => fileURLToPath(new URL(p, import.meta.url));
const VALID = here('./fixtures/valid/');
const CLI = here('../docs-check.mjs');

/** Copy the valid fixture to a temp dir and apply edits ({ path: content | fn(old) | null }). */
function tree(edits = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'docs-check-'));
  cpSync(VALID, dir, { recursive: true });
  for (const [rel, edit] of Object.entries(edits)) {
    const p = join(dir, rel);
    if (edit === null) { rmSync(p, { recursive: true, force: true }); continue; }
    mkdirSync(dirname(p), { recursive: true });
    const old = (() => { try { return readFileSync(p, 'utf8'); } catch { return ''; } })();
    writeFileSync(p, typeof edit === 'function' ? edit(old) : edit);
  }
  return dir;
}

function check(edits) {
  const dir = tree(edits);
  try {
    return checkRepo(dir, JSON.parse(readFileSync(join(dir, 'docs-check.config.json'), 'utf8')));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

const replaceIn = (from, to) => (s) => {
  assert.ok(s.includes(from), `fixture lacks "${from}"`);
  return s.replace(from, to);
};
const has = (r, file, rule, text) =>
  assert.ok(r.errors.some((e) => e.file === file && e.rule === rule && (!text || e.message.includes(text))),
    `expected ${rule} on ${file}${text ? ` mentioning "${text}"` : ''}, got ${JSON.stringify(r.errors, null, 1)}`);
const none = (r, rule) =>
  assert.deepEqual(r.errors.filter((e) => !rule || e.rule === rule), [], `unexpected findings`);

const SVG_OK = readFileSync(join(VALID, '.github/readme/one.svg'), 'utf8');
const svgWith = (inner, open = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10">') =>
  `${open}<rect width="10" height="10" fill="#fff"/>${inner}</svg>`;

test('valid fixture has no findings', () => {
  none(check());
});

test('exit code is 1 on findings and 0 when clean', () => {
  const ok = tree();
  const bad = tree({ 'README.md': replaceIn('## Observability', '## Telemetry') });
  try {
    const run = (dir) => spawnSync(process.execPath, [CLI, '--root', dir, '--config', join(dir, 'docs-check.config.json')], { encoding: 'utf8' });
    const clean = run(ok);
    assert.equal(clean.status, 0, clean.stdout + clean.stderr);
    const failing = run(bad);
    assert.equal(failing.status, 1);
    assert.match(failing.stdout, /^ERROR README\.md \[SECTIONS\]: .*Observability/m);
    const usage = spawnSync(process.execPath, [CLI, '--root', join(ok, 'nope')], { encoding: 'utf8' });
    assert.equal(usage.status, 2);
  } finally {
    rmSync(ok, { recursive: true, force: true });
    rmSync(bad, { recursive: true, force: true });
  }
});

test('broken links are reported with file and rule', () => {
  const r = check({
    'README.md': (s) => s + '\nSee [missing](missing.md), [anchor only](#modules), [web](http://x.y) and [mail](mailto:a@b.c).\n',
    'CLAUDE.md': (s) => s + '\n![img](kb/nope.svg)\n',
    'lib-a/README.md': (s) => s + '\n[up](../specs/project.md#project) [bad](../nowhere/)\n',
  });
  has(r, 'README.md', 'LINKS', 'missing.md');
  has(r, 'CLAUDE.md', 'LINKS', 'kb/nope.svg');
  has(r, 'lib-a/README.md', 'LINKS', '../nowhere/');
  assert.equal(r.errors.filter((e) => e.rule === 'LINKS').length, 3, JSON.stringify(r.errors));
});

test('links inside code are not checked', () => {
  none(check({ 'README.md': (s) => s + '\n```\n[x](not-there.md)\n```\nand `[y](nor-this.md)`\n' }), 'LINKS');
});

test('root README: sections, module links and two SVGs', () => {
  has(check({ 'README.md': replaceIn('## Development workflow', '## Contributing') }), 'README.md', 'SECTIONS', 'Development workflow');
  has(check({ 'README.md': replaceIn('| [kb](kb/) | docs | — |\n', '') }), 'README.md', 'MODULE-LINKS', 'kb');
  has(check({ 'README.md': replaceIn('| [svc-a](svc-a/) | service | 8091 |\n', '') }), 'README.md', 'MODULE-LINKS', 'svc-a');
  // a link to the module outside the Modules section does not count
  has(check({ 'README.md': (s) => s.replace('| [kb](kb/) | docs | — |\n', '').replace('## Observability', '## Observability\n[kb](kb/)') }), 'README.md', 'MODULE-LINKS', 'kb');
  has(check({ 'README.md': replaceIn('<img src=".github/readme/two.svg" alt="arch">', '') }), 'README.md', 'SVG-COUNT');
  // a remote SVG does not count
  has(check({ 'README.md': replaceIn('.github/readme/two.svg', 'https://example.com/x.svg') }), 'README.md', 'SVG-COUNT');
  // a heading with more words still matches, case-insensitively
  none(check({ 'README.md': replaceIn('## Overview', '## overview of the system') }));
});

test('svg rules', () => {
  const svg = (content) => check({ '.github/readme/two.svg': content });
  const rule = (content, text) => has(svg(content), '.github/readme/two.svg', 'SVG-RULES', text);
  rule(svgWith('<script>alert(1)</script>'), 'script');
  rule(svgWith('<s:script xmlns:s="http://www.w3.org/2000/svg">alert(1)</s:script>'), 'script');
  rule(svgWith('<foreignObject><div/></foreignObject>'), 'foreignObject');
  rule(svgWith('<rect width="1" height="1" onclick="alert(1)"/>'), 'event-handler');
  rule(svgWith('<a href="https://evil.example/">x</a>'), 'href');
  rule(svgWith('<use xlink:href="other.svg#x"/>'), 'href');
  rule(svgWith('<image href="data:image/png;base64,AAAA"/>'), 'image');
  rule(svgWith('', '<svg xmlns="http://www.w3.org/2000/svg" width="10">'), 'viewBox');
  rule(svgWith('<g><text>unclosed</g>'), 'well-formed');
  rule('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="#fff"/>', 'well-formed');
  rule('<html><svg viewBox="0 0 1 1"/></html>', 'root');
  rule('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><g><text>x</text></g></svg>', 'background');
  rule('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="none"/></svg>', 'background');
  rule('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="5" height="10" fill="#fff"/></svg>', 'background');
  // passing: dark-mode media query instead of a background, and a percentage background
  none(svg('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><style>text{fill:#000} @media (prefers-color-scheme: dark) { text { fill: #fff } }</style><text>x</text></svg>'));
  none(svg('<?xml version="1.0"?>\n<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="100%" height="100%" fill="#0B1220"/><![CDATA[ <not a tag> ]]></svg>'));
  none(svg(SVG_OK));
});

/** Runs `body` and fails when it takes 2 seconds or more: the fixed code needs milliseconds. */
function fast(what, body) {
  const start = performance.now();
  const result = body();
  const ms = performance.now() - start;
  assert.ok(ms < 2000, `${what} took ${Math.round(ms)} ms`);
  return result;
}

test('an SVG cannot hide content between CDATA sections (SPEC-0195 AC-1)', () => {
  const script = '<script>alert(1)</script>';
  const problems = (inner) => svgProblems(svgWith(inner));
  assert.deepEqual(problems(`<text><![CDATA[<!--]]></text>${script}<text><![CDATA[-->]]></text>`), ['contains <script>']);
  // the other way round, and with a processing instruction
  assert.deepEqual(problems(`<!-- <![CDATA[ -->${script}<!-- ]]> -->`), ['contains <script>']);
  assert.deepEqual(problems(`<!-- <? -->${script}<!-- ?> -->`), ['contains <script>']);
  // a comment start in an attribute value is only text too
  assert.deepEqual(problems(`<g id="<!--"/>${script}<g id="-->"/>`), ['contains <script>']);
  assert.deepEqual(problems(`<g id='<!--'></g>${script}<g id='-->'/>`), ['contains <script>']);
  // XML knows CDATA in upper case only
  assert.match(problems(`<![cdata[ > ${script} ]]>`)[0], /not well-formed/);
  // what really is a comment or character data does not count
  assert.deepEqual(problems(`<!-- ${script} --><![CDATA[ ${script} ]]><?pi ${script} ?>`), []);
  assert.deepEqual(svgProblems(`<!doctype svg>\n${svgWith('')}`), []);
  assert.deepEqual(svgProblems(`<!DOCTYPE svg PUBLIC "a > b" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">${svgWith('')}`), []);
  // a DOCTYPE with definitions of its own can add attributes and content, so it is refused
  for (const subset of ['<!-- a -->', '<!ENTITY a "><!--"><!ATTLIST svg onload CDATA #FIXED "alert(1)">']) {
    assert.ok(svgProblems(`<!DOCTYPE svg [${subset}]><!-- -->${svgWith('')}`).includes('has a DOCTYPE with an internal subset ([…]) or without an end'), subset);
  }
  // without an end it is no XML
  for (const open of ['<!-- ', '<![CDATA[ ', '<?pi ']) assert.match(problems(open)[0], /not well-formed/, open);
});

test('svg checks are fast on repeated markup (SPEC-0195 AC-2)', () => {
  for (const part of ['<?', '<!--', '<![CDATA[', '<!DOCTYPE', '@media', '<a', '<a "']) {
    const text = part.repeat(100_000);
    assert.match(fast(part, () => svgProblems(text))[0], /not well-formed/, part);
    fast(`${part} in an SVG`, () => svgProblems(svgWith(text)));
  }
});

test('dark-mode styles are found as before (SPEC-0195 AC-2)', () => {
  const before = /@media[^{]*prefers-color-scheme\s*:\s*dark/i;
  const samples = [
    '@media (prefers-color-scheme: dark) { a { fill: #fff } }',
    '@MEDIA screen and (Prefers-Color-Scheme :\n dark){}',
    'a{} @media print { b{} } @media (prefers-color-scheme:dark) {}',
    '@media @media (prefers-color-scheme:dark)',
    '@media (prefers-color-scheme: light) {}',
    '@media print { /* prefers-color-scheme: dark */ }',
    'prefers-color-scheme: dark @media print {}',
    'prefers-color-scheme: dark',
    '@media (prefers-color-scheme { : dark)',
  ];
  const seen = new Set();
  for (const css of samples) {
    const light = svgProblems(`<svg viewBox="0 0 1 1"><style>${css}</style><text>x</text></svg>`).some((p) => p.startsWith('no background'));
    assert.equal(!light, before.test(css), css);
    seen.add(light);
  }
  assert.equal(seen.size, 2, 'samples of both kinds');
});

test('service README needs sections, an SVG and the configured port', () => {
  has(check({ 'svc-a/README.md': replaceIn('## Core features', '## Features') }), 'svc-a/README.md', 'SECTIONS', 'Core features');
  has(check({ 'svc-a/README.md': replaceIn('![arch](docs/images/arch.svg)', '') }), 'svc-a/README.md', 'SVG-COUNT');
  has(check({ 'svc-a/README.md': replaceIn('`8091`', '`8090`') }), 'svc-a/README.md', 'PORT', '8091');
  has(check({ 'svc-a/README.md': replaceIn('| HTTP port | `8091` |\n', '') }), 'svc-a/README.md', 'PORT', 'HTTP port');
  // a literal port works too
  none(check({ 'svc-a/src/main/resources/application.yml': replaceIn('${SERVER_PORT:8091}', '8091') }));
  has(check({ 'svc-a/README.md': null }), 'svc-a/README.md', 'MISSING');
});

test('library README needs purpose and usage', () => {
  has(check({ 'lib-a/README.md': replaceIn('## Usage', '## How to') }), 'lib-a/README.md', 'SECTIONS', 'Usage');
  has(check({ 'lib-a/README.md': null }), 'lib-a/README.md', 'MISSING');
});

test('retired terms in live docs, not in excluded or point-in-time docs', () => {
  has(check({ 'README.md': (s) => s + '\nTraces go to Jaeger.\n' }), 'README.md', 'RETIRED', 'Jaeger');
  has(check({ 'kb/capabilities/svc-a.md': (s) => s + '\nBuilt on Spring Boot 4.0.3.\n' }), 'kb/capabilities/svc-a.md', 'RETIRED', 'Spring Boot 4.0');
  // word-bounded: "Jaegerish" is not the term
  none(check({ 'README.md': (s) => s + '\nJaegerish\n' }), 'RETIRED');
  // kb/log.md (excluded) and kb/capabilities/history.md (point_in_time) already mention Jaeger
  none(check(), 'RETIRED');
});

test('kb coverage needs a concept with repo source linked from its index', () => {
  has(check({ 'kb/capabilities/svc-a.md': replaceIn('repo:svc-a/', 'repo:lib-a/') }), 'kb', 'KB-COVERAGE', 'svc-a');
  has(check({ 'kb/capabilities/index.md': replaceIn('- [Service A](svc-a.md)', '') }), 'kb', 'KB-COVERAGE', 'index');
});

test('port clashes and module default ports', () => {
  // The valid fixture states svc-a 8091 and tool-a 8096, reserves 8097 for ext-ui, and checks
  // tool-a's stated port against DEFAULT_PORT in tool-a/src/config.ts.
  none(check(), 'PORT-CLASH');

  const dup = check({ 'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |', '| [tool-a](tool-a/) | tool | 8091 |') });
  has(dup, 'README.md', 'PORT-CLASH', 'port 8091');
  has(dup, 'README.md', 'PORT-CLASH', 'svc-a');
  has(dup, 'README.md', 'PORT-CLASH', 'tool-a');

  const reserved = check({
    'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |', '| [tool-a](tool-a/) | tool | 8097 |'),
    'tool-a/src/config.ts': 'export const DEFAULT_PORT = 8097;\n',
  });
  has(reserved, 'README.md', 'PORT-CLASH', 'ext-ui');
  none(reserved, 'PORT');

  // One owner may state a port more than once, alongside its variants.
  none(check({ 'README.md': replaceIn('| [svc-a](svc-a/) | service | 8091 |', '| [svc-a](svc-a/) | service | 8091 (8093 as `svc-a-query`, actuator 8091) |') }), 'PORT-CLASH');

  const drift = check({ 'tool-a/src/config.ts': 'export const DEFAULT_PORT = 8099;\n' });
  has(drift, 'README.md', 'PORT', 'tool-a/src/config.ts defaults to 8099');
  none(drift, 'PORT-CLASH');

  // A formatted owner link still counts, and a digit group that is not a plain port is reported.
  has(check({ 'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |', '| **[tool-a](tool-a/)** | tool | 8091 |') }), 'README.md', 'PORT-CLASH', 'tool-a');
  has(check({ 'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |', '| [tool-a](tool-a/) | tool | 8096-8100 |') }), 'README.md', 'PORT', '8096-8100');
  has(check({ 'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |', '| [tool-a](tool-a/) | tool | 8,096 |') }), 'README.md', 'PORT', '8,096');

  has(check({ 'tool-a/src/config.ts': null }), 'README.md', 'PORT', 'tool-a/src/config.ts');
  has(check({ 'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |\n', '') }), 'README.md', 'PORT', 'no port for tool-a');

  const bad = tree({ 'README.md': replaceIn('| [tool-a](tool-a/) | tool | 8096 |', '| [tool-a](tool-a/) | tool | 8091 |') });
  try {
    const run = spawnSync(process.execPath, [CLI, '--root', bad, '--config', join(bad, 'docs-check.config.json')], { encoding: 'utf8' });
    assert.equal(run.status, 1);
    assert.match(run.stdout + run.stderr, /\[PORT-CLASH\]/);
  } finally {
    rmSync(bad, { recursive: true, force: true });
  }
});

test('licence: missing, altered, unlinked or undeclared', () => {
  const noFile = check({ LICENSE: null });
  has(noFile, 'LICENSE', 'LICENSE', 'does not exist');

  const altered = check({ LICENSE: replaceIn('free of charge', 'for a fee') });
  has(altered, 'LICENSE', 'LICENSE', 'at line 5');

  const crlf = check({ LICENSE: (s) => s.replace(/\n/g, '\r\n') + '\r\n' });
  none(crlf, 'LICENSE');

  const unlinked = check({ 'README.md': replaceIn('[MIT](LICENSE)', 'MIT') });
  has(unlinked, 'README.md', 'SECTIONS', 'does not link LICENSE');

  const undeclared = check({ 'pkg/package.json': (s) => s.replace('  "license": "MIT",\n', '') });
  has(undeclared, 'pkg/package.json', 'LICENSE', 'expected MIT');

  const other = check({ 'pkg/package.json': (s) => s.replace('"MIT"', '"ISC"') });
  has(other, 'pkg/package.json', 'LICENSE', 'ISC');

  const stale = check({ 'docs-check.config.json': (s) => s.replace('"*/package.json"]', '"*/package.json", "gone/package.json"]') });
  has(stale, 'LICENSE', 'LICENSE', 'gone/package.json matches no file');

  const broken = check({ 'pkg/package.json': '{ not json' });
  has(broken, 'pkg/package.json', 'LICENSE', 'not valid JSON');

  const dir = tree({ LICENSE: null });
  try {
    const run = spawnSync(process.execPath, [CLI, '--root', dir, '--config', join(dir, 'docs-check.config.json')], { encoding: 'utf8' });
    assert.equal(run.status, 1);
    assert.match(run.stdout, /^ERROR LICENSE \[LICENSE\]: /m);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('licence: only MIT is supported', () => {
  const dir = tree({ 'docs-check.config.json': (s) => s.replace('"spdx": "MIT"', '"spdx": "Apache-2.0"') });
  try {
    const run = spawnSync(process.execPath, [CLI, '--root', dir, '--config', join(dir, 'docs-check.config.json')], { encoding: 'utf8' });
    assert.equal(run.status, 2, run.stdout + run.stderr);
    assert.match(run.stderr, /license\.spdx/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
  const noHolder = tree({ 'docs-check.config.json': (s) => s.replace('"copyright": "Copyright (c) 2026 Fixture Holder", ', '') });
  try {
    const run = spawnSync(process.execPath, [CLI, '--root', noHolder, '--config', join(noHolder, 'docs-check.config.json')], { encoding: 'utf8' });
    assert.equal(run.status, 2, run.stdout + run.stderr);
    assert.match(run.stderr, /license\.copyright is missing/);
  } finally {
    rmSync(noHolder, { recursive: true, force: true });
  }
});
