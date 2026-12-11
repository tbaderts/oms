// Checks on the real repository (SPEC-0117): the documentation rules hold, the legacy locations are
// gone, the knowledge base is clean, and CI runs docs-check.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import yaml from 'js-yaml';
import { checkRepo, mitDifference } from '../docs-check.mjs';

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
