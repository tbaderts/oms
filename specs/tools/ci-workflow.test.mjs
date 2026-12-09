// Tests for the build-and-test workflow (SPEC-0096): .github/workflows/build.yml must run on push,
// nightly, manually and on labelled pull requests, cover every module in specs/config.json, and let
// modules fail independently. OMS-only: `spec install` does not copy this file.
// Run with `node --test` in specs/tools. Needs `npm ci --prefix tools/okf-check` (for js-yaml).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const TOOLS = path.dirname(fileURLToPath(import.meta.url));
const OMS = path.dirname(path.dirname(TOOLS));
const WORKFLOWS = path.join(OMS, '.github', 'workflows');
const WORKFLOW = path.join(WORKFLOWS, 'build.yml');
const CONFIG = path.join(OMS, 'specs', 'config.json');
const KB = path.join(OMS, 'oms-knowledge-base');
const INTEGRATION_STEP = 'Integration tests (oms-core integrationTest)';

/** js-yaml from okf-check's dependencies: the repository's only YAML parser. */
function yaml() {
  const okfCheck = path.join(OMS, 'tools', 'okf-check', 'package.json');
  try {
    return createRequire(okfCheck)('js-yaml');
  } catch {
    throw new Error('js-yaml not found: run npm ci --prefix tools/okf-check');
  }
}

function workflow(file = 'build.yml') {
  const p = path.join(WORKFLOWS, file);
  assert.ok(fs.existsSync(p), `${path.relative(OMS, p)} does not exist`);
  return yaml().load(fs.readFileSync(p, 'utf8'));
}

/** The major each action must be pinned at (SPEC-0115): the Node 24 versions. setup-gradle stays
 *  on v5, whose caching is MIT-licensed (v6 caching comes with the Gradle Terms of Use). */
const REQUIRED_PINS = {
  'actions/checkout': 'v7',
  'actions/setup-java': 'v6',
  'actions/setup-node': 'v7',
  'actions/upload-artifact': 'v7',
  'gradle/actions/setup-gradle': 'v5',
};
const PINNED_WORKFLOWS = ['build.yml', 'spec-gates.yml'];

/** Every step in `wf` that uses an action of REQUIRED_PINS at another ref, as "<file>: <uses>, expected @<major>". */
function pinViolations(file, wf) {
  const out = [];
  for (const job of Object.values(wf.jobs ?? {})) {
    for (const step of job.steps ?? []) {
      if (typeof step.uses !== 'string') continue;
      const at = step.uses.lastIndexOf('@');
      const action = at < 0 ? step.uses : step.uses.slice(0, at);
      const ref = at < 0 ? '' : step.uses.slice(at + 1);
      const want = REQUIRED_PINS[action];
      if (want && ref !== want) out.push(`${file}: ${step.uses}, expected @${want}`);
    }
  }
  return out;
}

const config = () => JSON.parse(fs.readFileSync(CONFIG, 'utf8'));

/** YAML 1.1 reads the bare key `on` as true; js-yaml (YAML 1.2) keeps it a string. Accept both. */
const triggers = (wf) => wf.on ?? wf[true];

/** Every module a job names in its matrix. */
function coveredModules(wf) {
  const out = new Set();
  for (const job of Object.values(wf.jobs ?? {})) {
    for (const entry of job.strategy?.matrix?.include ?? []) if (entry.module) out.add(entry.module);
  }
  return out;
}

/** Each module with something to verify, plus the knowledge base, whose check is okf-check (TD-14). */
function requiredModules(cfg) {
  const names = Object.entries(cfg.modules).filter(([, m]) => (m.verify ?? []).length > 0).map(([n]) => n);
  return [...new Set([...names, 'oms-knowledge-base'])].sort();
}

const missing = (cfg, wf) => requiredModules(cfg).filter((m) => !coveredModules(wf).has(m));

test('triggers on push to main, nightly, manually and on labelled pull requests (SPEC-0096 AC-1)', () => {
  const on = triggers(workflow());
  assert.deepEqual(on.push?.branches, ['main']);
  assert.ok(on.schedule?.[0]?.cron, 'a nightly schedule');
  assert.ok('workflow_dispatch' in on, 'workflow_dispatch');
  assert.ok(on.pull_request?.types?.includes('labeled'), 'pull_request types include labeled');
});

test('integration job runs only nightly, manually or with the run-integration label (SPEC-0096 AC-1)', () => {
  const { jobs } = workflow();
  // Exactly these three disjuncts, so a looser condition (`|| true`, an unlabelled pull_request) fails.
  const cond = (jobs.integration?.if ?? '').replace(/\s+/g, ' ').trim();
  assert.equal(
    cond,
    "github.event_name == 'schedule' || github.event_name == 'workflow_dispatch' || " +
      "(github.event_name == 'pull_request' && contains(github.event.pull_request.labels.*.name, 'run-integration'))",
    'integration.if is exactly: schedule, workflow_dispatch, or a pull request labelled run-integration',
  );
  assert.ok(
    jobs.integration.steps.some((s) => s.name === INTEGRATION_STEP && /gradlew integrationTest\b/.test(s.run ?? '')),
    `integration job has the step "${INTEGRATION_STEP}"`,
  );
  for (const [name, job] of Object.entries(jobs)) {
    if (name !== 'integration') assert.equal(job.if, undefined, `${name} runs on every event`);
  }
  assert.ok(!JSON.stringify(jobs.gradle ?? {}).includes('integrationTest'), 'no unit job runs integrationTest');
});

test('every module in specs/config.json has a job (SPEC-0096 AC-2)', () => {
  assert.deepEqual(missing(config(), workflow()), []);
});

test('a module missing from the workflow is reported (SPEC-0096 AC-2)', () => {
  const cfg = config();
  cfg.modules['extra-module'] = { verify: ['x'] };
  cfg.modules['no-checks'] = { verify: [] };
  assert.deepEqual(missing(cfg, workflow()), ['extra-module']);
});

test('modules fail independently (SPEC-0096 AC-3)', () => {
  for (const [name, job] of Object.entries(workflow().jobs)) {
    if (job.strategy?.matrix) assert.equal(job.strategy['fail-fast'], false, `${name} has fail-fast: false`);
    assert.equal(job.needs, undefined, `${name} has no needs`);
  }
});

test('every gradlew is executable in git (SPEC-0096 AC-7)', () => {
  const r = spawnSync('git', ['ls-files', '-s', '--', 'gradlew', '*/gradlew'], { cwd: OMS, encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const rows = r.stdout.trim().split('\n').filter(Boolean);
  assert.ok(rows.length >= 6, `found ${rows.length} gradlew files`);
  const notExecutable = rows.filter((l) => !l.startsWith('100755')).map((l) => l.split('\t')[1]);
  assert.deepEqual(notExecutable, []);
});

test('ci-cd page lists the build workflow and TD-13 is gone (SPEC-0096 AC-8)', () => {
  const ciCd = fs.readFileSync(path.join(KB, 'delivery', 'ci-cd.md'), 'utf8');
  assert.ok(ciCd.includes('build.yml'), 'delivery/ci-cd.md names build.yml');
  const register = fs.readFileSync(path.join(KB, 'architecture', 'technical-debt', 'technical-debt-register.md'), 'utf8');
  assert.ok(!/^\| TD-13 \|/m.test(register), 'the TD-13 row is deleted');
});

test('build and spec-gates pin the current action majors (SPEC-0115 AC-1)', () => {
  const found = PINNED_WORKFLOWS.flatMap((f) => pinViolations(f, workflow(f)));
  assert.deepEqual(found, []);
});

test('an old action pin is reported (SPEC-0115 AC-1)', () => {
  // Every pinned workflow, every required action it uses: a copy with every pin current, then one
  // step put back to @v4.
  let cases = 0;
  for (const file of PINNED_WORKFLOWS) {
    for (const action of Object.keys(REQUIRED_PINS)) {
      const wf = structuredClone(workflow(file));
      const steps = Object.values(wf.jobs).flatMap((j) => j.steps ?? []).filter((s) => typeof s.uses === 'string');
      for (const s of steps) {
        const a = s.uses.slice(0, s.uses.lastIndexOf('@'));
        if (REQUIRED_PINS[a]) s.uses = `${a}@${REQUIRED_PINS[a]}`;
      }
      const step = steps.find((s) => s.uses.startsWith(`${action}@`));
      if (!step) continue;
      const old = `${action}@v4`;
      step.uses = old;
      assert.deepEqual(pinViolations(file, wf), [`${file}: ${old}, expected @${REQUIRED_PINS[action]}`]);
      cases++;
    }
  }
  // all five actions appear in build.yml, and spec-gates.yml adds at least one more case
  assert.ok(cases > Object.keys(REQUIRED_PINS).length, `${cases} reverted-pin cases`);
});
