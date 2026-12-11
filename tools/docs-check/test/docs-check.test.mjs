import { test } from 'node:test';
import assert from 'node:assert/strict';
import { cpSync, mkdtempSync, readFileSync, rmSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { checkRepo } from '../docs-check.mjs';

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
  has(check({ 'README.md': replaceIn('| [kb](kb/) | docs |\n', '') }), 'README.md', 'MODULE-LINKS', 'kb');
  has(check({ 'README.md': replaceIn('| [svc-a](svc-a/) | service |\n', '') }), 'README.md', 'MODULE-LINKS', 'svc-a');
  // a link to the module outside the Modules section does not count
  has(check({ 'README.md': (s) => s.replace('| [kb](kb/) | docs |\n', '').replace('## Observability', '## Observability\n[kb](kb/)') }), 'README.md', 'MODULE-LINKS', 'kb');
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
