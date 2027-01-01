// Tests for the release check, and for what a release of this repository needs (SPEC-0199).
//
//   node --test tools/release-check/release-check.test.mjs   (from the repository root, Node 22+)
//
// No test names the current version: it changes with every release, and the check holds the rule.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '..', '..');
const SCRIPT = path.join(HERE, 'release-check.mjs');
const SERVICES = ['oms-core', 'oms-streaming-service', 'oms-exchange-simulator', 'oms-price-service', 'oms-ui'];

const read = (file) => fs.readFileSync(path.join(ROOT, file), 'utf8');
const temp = fs.mkdtempSync(path.join(os.tmpdir(), 'release-check-'));
after(() => fs.rmSync(temp, { recursive: true, force: true }));

/** A small repository: `versions` maps each module to its version, or to null for a build file without one. */
function repository(versions, changelog) {
  const root = fs.mkdtempSync(path.join(temp, 'repo-'));
  const modules = Object.keys(versions);
  fs.writeFileSync(path.join(root, 'settings.gradle'), ["rootProject.name = 'x'", ...modules.map((m) => `includeBuild('${m}')`)].join('\n'));
  for (const m of modules) {
    fs.mkdirSync(path.join(root, m));
    const own = versions[m] === null ? '' : `version = '${versions[m]}'\n`;
    fs.writeFileSync(path.join(root, m, 'build.gradle'), `plugins {\n    id 'org.springframework.boot' version '4.1.0'\n}\n${own}node {\n    version = '22.20.0'\n}\n`);
  }
  if (changelog !== undefined) fs.writeFileSync(path.join(root, 'CHANGELOG.md'), changelog);
  return root;
}

function check(root) {
  const r = spawnSync(process.execPath, [SCRIPT, ...(root ? [root] : [])], { encoding: 'utf8', cwd: temp });
  return { code: r.status, out: r.stdout.trim(), err: r.stderr.trim() };
}

test('the modules of this repository have one version (SPEC-0199 AC-1)', () => {
  const r = check();
  assert.equal(r.code, 0, r.err);
  const modules = [...read('settings.gradle').matchAll(/^includeBuild\('(.+)'\)/gm)].length;
  assert.match(r.out, new RegExp(`^${modules} modules at \\d+\\.\\d+\\.\\d+(-SNAPSHOT)?$`));
});

test('a module with another version is reported (SPEC-0199 AC-2)', () => {
  const r = check(repository({ a: '0.1.0-SNAPSHOT', b: '0.2.0-SNAPSHOT', c: '0.1.0-SNAPSHOT' }));
  assert.equal(r.code, 1);
  assert.equal(r.err, 'b: version 0.2.0-SNAPSHOT, the other modules have 0.1.0-SNAPSHOT');
});

test('a module without a version is reported (SPEC-0199 AC-2)', () => {
  const r = check(repository({ a: '0.1.0-SNAPSHOT', b: null }));
  assert.equal(r.code, 1);
  assert.equal(r.err, 'b: build.gradle has no version');
});

test('a repository without modules is not a success (SPEC-0199 AC-2)', () => {
  const r = check(repository({}));
  assert.equal(r.code, 1);
  assert.match(r.err, /settings\.gradle/);
});

test('a release version needs a changelog entry (SPEC-0199 AC-3)', () => {
  const missing = 'CHANGELOG.md has no entry for 0.1.0';
  const at = (version, changelog) => check(repository({ a: version, b: version }, changelog));
  for (const changelog of [
    undefined,
    '# Changelog\n',
    '# Changelog\n\n## 0.1.01 — 2027-01-01\n\n## 10.1.0 — 2027-01-01\n\n## 0x1.0 — 2027-01-01\n',
    '# Changelog\n\n## 0.1.0\n', // no date
    '# Changelog\n\nSee 0.1.0 — 2027-01-01\n',
  ]) {
    const r = at('0.1.0', changelog);
    assert.equal(r.code, 1, changelog);
    assert.equal(r.err, missing, changelog);
  }
  assert.deepEqual(at('0.1.0', '# Changelog\n\n## 0.1.0 — 2027-01-01\n\n- x\n'), { code: 0, out: '2 modules at 0.1.0', err: '' });
  assert.equal(at('0.1.0', '# Changelog\r\n\r\n## 0.1.0 — 2027-01-01\r\n').code, 0, 'Windows line ends');
  assert.deepEqual(at('0.2.0-SNAPSHOT', undefined), { code: 0, out: '2 modules at 0.2.0-SNAPSHOT', err: '' });
});

/** The lines below a heading, up to the next one of the same or a higher level. A single # is a shell comment here. */
function linesBelow(text, heading) {
  const lines = text.split(/\r?\n/);
  const start = lines.findIndex((l) => l.startsWith(heading));
  assert.ok(start >= 0, `no heading "${heading}"`);
  const level = heading.match(/^#+/)[0].length;
  const end = lines.findIndex((l, i) => i > start && /^##+ /.test(l) && l.match(/^#+/)[0].length <= level);
  return lines.slice(start + 1, end < 0 ? undefined : end);
}

test('the changelog describes 0.1.0 (SPEC-0199 AC-4)', () => {
  const entry = linesBelow(read('CHANGELOG.md'), '## 0.1.0 — ');
  assert.match(read('CHANGELOG.md'), /^## 0\.1\.0 — \d{4}-\d\d-\d\d\r?$/m);
  for (const heading of ['### What it contains', '### Known limits']) {
    assert.ok(linesBelow(entry.join('\n'), heading).some((l) => /^- \S/.test(l)), `${heading} has a list`);
  }
});

test('a changelog entry has no relative link (SPEC-0199 AC-4)', () => {
  // The entry becomes the text of the GitHub release, where a relative link leads nowhere.
  const changelog = read('CHANGELOG.md');
  const entries = changelog.slice(changelog.indexOf('\n## '));
  const relative = [...entries.matchAll(/\]\(([^)]+)\)/g)].map(([, target]) => target).filter((t) => !t.startsWith('https://'));
  assert.deepEqual(relative, []);
});

test('the README says what OMSLab is not (SPEC-0199 AC-5)', () => {
  const readme = read('README.md');
  const overview = readme.indexOf('\n## Overview');
  const status = readme.indexOf('\n> **Status');
  assert.ok(status >= 0 && status < overview, 'a status note stands before the overview');
  const note = readme.slice(status, overview).replace(/\n> ?/g, ' ');
  for (const phrase of ['experimental', 'simulated venue', 'not for live trading']) assert.ok(note.includes(phrase), phrase);
});

test('the quick start builds the jars before the stack (SPEC-0199 AC-6)', () => {
  const quickStart = linesBelow(read('README.md'), '## Quick start').filter((l) => !l.startsWith('#')).join('\n');
  const jars = quickStart.indexOf('./gradlew bootJarAll');
  const stack = quickStart.indexOf('docker compose up');
  assert.ok(jars >= 0, 'the quick start builds the jars');
  assert.ok(jars < stack, 'before it starts the stack');
});

test('every image copies the jar that bootJar writes (SPEC-0199 AC-7)', () => {
  for (const service of SERVICES) {
    assert.match(read(`${service}/build.gradle`), /^tasks\.named\('bootJar'\) \{\s*archiveFileName = 'application\.jar'\s*\}/m, `${service}/build.gradle`);
    const jars = read(`${service}/Dockerfile`).split('\n').filter((l) => l.includes('build/libs/') && !l.startsWith('#'));
    assert.equal(jars.length, 1, `${service}/Dockerfile copies one jar`);
    assert.match(jars[0], /build\/libs\/application\.jar /, `${service}/Dockerfile`);
  }
});
