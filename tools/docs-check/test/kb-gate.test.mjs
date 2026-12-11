// Tests for the knowledge-base gate (SPEC-0121, TD-14): `spec verify` must run the knowledge base
// and documentation checks for the oms-knowledge-base module, they must pass from the module's
// folder as verify runs them, a broken knowledge base must fail them, and the design template's
// example must name classes that exist.
//
// It lives with docs-check rather than in specs/tools because agents on autopilot may not change the
// spec tooling; `npm --prefix ../tools/docs-check test` is itself one of the gated commands, so
// `spec verify` runs it. The checks need `npm ci --prefix tools/okf-check` and
// `npm ci --prefix tools/docs-check` (for js-yaml).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const OMS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../..');
const CONFIG = path.join(OMS, 'specs', 'config.json');
const KB = path.join(OMS, 'oms-knowledge-base');
const TEMPLATES = path.join(OMS, 'specs', 'templates');
const OMS_CORE_JAVA = path.join(OMS, 'oms-core', 'src', 'main', 'java');

/** The commands `spec verify` runs for oms-knowledge-base, in its folder (no `cwd`: the module's). */
const KB_CHECKS = [
  'node ../tools/okf-check/okf-check.mjs .',
  'npm --prefix ../tools/okf-check test',
  'node ../tools/okf-check/check-kb-refs.mjs ..',
  'node ../tools/docs-check/docs-check.mjs --root ..',
  'npm --prefix ../tools/docs-check test',
];

/** The checks quick enough to run here; the two npm test suites run in `spec verify` (this file is in one). */
const FAST = KB_CHECKS.filter((c) => c.startsWith('node '));

const run = (cmd, cwd) => spawnSync(cmd, { cwd, shell: true, encoding: 'utf8' });

const kbModule = () => JSON.parse(fs.readFileSync(CONFIG, 'utf8')).modules?.['oms-knowledge-base'];

test('the knowledge base module verifies with the KB checks', () => {
  const mod = kbModule();
  assert.ok(mod, 'specs/config.json has no oms-knowledge-base module');
  assert.equal(mod.cwd, undefined, 'oms-knowledge-base runs in its own folder; the commands are relative to it');
  assert.deepEqual(mod.verify, KB_CHECKS,
    'apply specs/changes/SPEC-0121-run-the-kb-checks-in-spec-verify-td-14/gate-config.patch');
});

test('the fast KB checks pass from the module folder', () => {
  for (const cmd of FAST) {
    const r = run(cmd, KB);
    assert.equal(r.status, 0,
      `${cmd} exited ${r.status} (missing js-yaml? npm ci --prefix tools/okf-check and tools/docs-check)\n${r.stdout}${r.stderr}`);
  }
});

test('a broken knowledge base fails the configured okf-check', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'kb-gate-'));
  try {
    const copy = path.join(dir, 'oms-knowledge-base');
    fs.cpSync(KB, copy, { recursive: true });
    fs.appendFileSync(path.join(copy, 'index.md'), '\n\nSee [the missing page](does-not-exist.md).\n');
    // The configured command, with ../tools/ pointing at this repository's tools.
    const tools = path.join(OMS, 'tools').replace(/\\/g, '/');
    const cmd = KB_CHECKS[0].replace('node ../tools/okf-check/okf-check.mjs', `node "${tools}/okf-check/okf-check.mjs"`);
    const r = run(cmd, copy);
    assert.notEqual(r.status, 0, `okf-check passed a knowledge base with a broken link:\n${r.stdout}${r.stderr}`);
    assert.match(r.stdout + r.stderr, /OKF-LINK/);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('the design template names classes that exist', () => {
  const classes = new Set();
  const visit = (dir) => {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) visit(p);
      else if (e.name.endsWith('.java')) classes.add(e.name.slice(0, -5));
    }
  };
  visit(OMS_CORE_JAVA);

  for (const file of fs.readdirSync(TEMPLATES).filter((f) => f.endsWith('.md'))) {
    const text = fs.readFileSync(path.join(TEMPLATES, file), 'utf8');
    assert.doesNotMatch(text, /OrderAcceptCommandProcessor/,
      `specs/templates/${file} names the removed OrderAcceptCommandProcessor`);
    for (const m of text.matchAll(/oms-core\/src\/main\/java\/\S*?(\w+)\.java/g)) {
      assert.ok(classes.has(m[1]), `specs/templates/${file} names ${m[1]}.java, which is not in oms-core`);
    }
  }
});
