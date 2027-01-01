// Tests for the build-and-test workflow (SPEC-0096): .github/workflows/build.yml must run on push,
// nightly, manually and on labelled pull requests, cover every module in specs/config.json, and let
// modules fail independently. Every verify command of specs/config.json must run in it too (SPEC-0187), except LOCAL_ONLY. OMS-only: `spec install` does not copy this file.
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

/** Modules that CI does not run, each with the reason. The documentation names them: delivery/ci-cd.md. */
const LOCAL_ONLY = {
  stack: 'the scenarios need the whole stack; whether CI runs them is an open decision of the Software Factory (SPEC-0198)',
};

/** Each module with something to verify, plus the knowledge base, whose check is okf-check (TD-14). */
function requiredModules(cfg) {
  const names = Object.entries(cfg.modules).filter(([n, m]) => (m.verify ?? []).length > 0 && !Object.hasOwn(LOCAL_ONLY, n)).map(([n]) => n);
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

// --- every workflow limits its token (SPEC-0195) ------------------------------------------------------

/** The jobs of `wf` whose GITHUB_TOKEN gets the repository's default permissions, or all of them. */
const unlimitedJobs = (wf) => {
  const limits = (permissions) => permissions && permissions !== 'write-all';
  return Object.entries(wf.jobs ?? {}).filter(([, j]) => !limits(j.permissions ?? wf.permissions)).map(([name]) => name);
};

test('every workflow limits its token (SPEC-0195 AC-6)', () => {
  const files = fs.readdirSync(WORKFLOWS).filter((f) => /\.ya?ml$/.test(f));
  assert.ok(files.includes('build.yml') && files.includes('spec-gates.yml'), `${files}`);
  for (const f of files) assert.deepEqual(unlimitedJobs(workflow(f)), [], `${f}: jobs without permissions`);
  const gates = workflow('spec-gates.yml');
  assert.deepEqual(gates.permissions, { contents: 'read' });
  assert.ok(Object.values(gates.jobs).every((j) => !j.permissions), 'no job of spec-gates widens it');
});

test('a workflow without permissions is reported (SPEC-0195 AC-6)', () => {
  const { permissions, ...wf } = structuredClone(workflow());
  assert.ok(permissions);
  assert.deepEqual(unlimitedJobs(wf), Object.keys(wf.jobs));
  const [first, ...others] = Object.keys(wf.jobs);
  wf.jobs[first].permissions = { contents: 'read' };
  assert.deepEqual(unlimitedJobs(wf), others);
  wf.permissions = { contents: 'read' };
  wf.jobs[first].permissions = 'write-all';
  assert.deepEqual(unlimitedJobs(wf), [first]);
});

// --- every verify command runs in CI (SPEC-0187) ------------------------------------------------------

/** oms-core's `check` is split: its unit tests run on every push, its integration tests nightly. */
const SPLIT = {
  'oms-core: ./gradlew check': { push: 'oms-core: ./gradlew test', integration: 'oms-core: ./gradlew integrationTest' },
};

/**
 * The commands of a shell line in one form, so that the same check compares equal from any folder:
 * `<folder>: npm test`, `<folder>: ./gradlew check`, or `node <paths from the repository root>`.
 * What it does not know (`|| true`, a pipe, `-x test`) stays in the text, and then matches nothing.
 */
function canonical(line, folder) {
  const out = [];
  let dir = folder;
  for (const part of line.split(/&&|\n/)) {
    const [program, ...args] = part.trim().split(/\s+/).map((w) => w.replace(/^(["'])(.*)\1$/, '$2'));
    const at = (p) => path.posix.join(dir, p);
    if (!program) continue;
    if (program === 'cd') {
      dir = at(args[0]);
    } else if (program === 'npm') {
      const k = args.indexOf('--prefix');
      const where = k < 0 ? dir : at(args.splice(k, 2)[1]);
      if (args[0] === 'run' && args[1] === 'test') args.shift();
      out.push(`${path.posix.normalize(where)}: npm ${args.join(' ')}`);
    } else if (program === './gradlew' && args.every((a) => a === '--no-daemon' || /^\w+$/.test(a))) {
      out.push(...args.filter((a) => a !== '--no-daemon').map((task) => `${dir}: ./gradlew ${task}`));
    } else if (program === 'node' && args.some((a) => !a.startsWith('-'))) {
      out.push(`node ${args.map((a) => (a.startsWith('-') ? a : at(a))).join(' ')}`);
    } else {
      out.push(`${dir}: ${[program, ...args].join(' ')}`);
    }
  }
  return out;
}

/** The commands of a job that can fail it, for each entry of its matrix. */
function jobCommands(job) {
  return (job.strategy?.matrix?.include ?? [{}]).flatMap((entry) => {
    const fill = (text) => text.replace(/\$\{\{ matrix\.(\w+) \}\}/g, (_, key) => entry[key] ?? '');
    return (job.steps ?? []).filter((s) => s.run && !s.if && !s['continue-on-error'])
      .flatMap((s) => canonical(fill(s.run), fill(s['working-directory'] ?? '.')));
  });
}
/** What every push runs: the jobs without a condition. */
const pushCommands = (wf) => new Set(Object.values(wf.jobs).filter((j) => !j.if && !j['continue-on-error']).flatMap(jobCommands));

/** Every verify command that the workflow does not run, as "<module>: <command>". */
function uncoveredCommands(cfg, wf) {
  const onPush = pushCommands(wf), integration = new Set(jobCommands(wf.jobs.integration ?? {}));
  const covered = (c) => onPush.has(c) || (Object.hasOwn(SPLIT, c) && onPush.has(SPLIT[c].push) && integration.has(SPLIT[c].integration));
  return Object.entries(cfg.modules).filter(([name]) => !Object.hasOwn(LOCAL_ONLY, name)).flatMap(([name, m]) => (m.verify ?? [])
    .filter((command) => !canonical(command, m.cwd ?? name).every(covered)).map((command) => `${name}: ${command}`));
}
/** A copy of the workflow in which `from` is replaced by `to`; fails when it has no `from`. */
function edited(from, to) {
  const text = JSON.stringify(workflow());
  assert.ok(text.includes(from), `build.yml contains ${from}`);
  return JSON.parse(text.replaceAll(from, to));
}

test('every verify command runs in CI (SPEC-0187 AC-7)', () => {
  assert.deepEqual(uncoveredCommands(config(), workflow()), []);
});

test('a verify command missing from CI is reported (SPEC-0187 AC-7)', () => {
  const lint = ['oms-ui: npm --prefix frontend run lint'];
  assert.deepEqual(uncoveredCommands(config(), edited(' && npm run lint', '')), lint, 'removed');
  assert.deepEqual(uncoveredCommands(config(), edited('npm run lint', 'npm run lint || true')), lint, 'its failure ignored');
  const skipped = workflow();
  skipped.jobs.npm['continue-on-error'] = true;
  assert.ok(uncoveredCommands(config(), skipped).includes(lint[0]), 'the job may fail');

  const cfg = config();
  cfg.modules['mission-control'].verify.push('npm run extra');
  assert.deepEqual(uncoveredCommands(cfg, workflow()), ['mission-control: npm run extra']);

  const core = ['oms-core: ./gradlew check'];
  assert.deepEqual(uncoveredCommands(config(), edited('./gradlew integrationTest', './gradlew other')), core, 'no integration tests');
  assert.deepEqual(uncoveredCommands(config(), edited('assemble test', 'assemble')), core, 'no unit tests');
  assert.deepEqual(uncoveredCommands(config(), edited('integrationTest --no-daemon', 'integrationTest --no-daemon || true')), core, 'their failure ignored');
  assert.ok(uncoveredCommands(config(), edited('assemble check', 'assemble check -x test')).includes('oms-contracts: ./gradlew check'), 'tests left out');
  assert.ok(uncoveredCommands(config(), edited('matrix.tasks }}', 'matrix.tasks }} || true')).includes('oms-ui: ./gradlew check'), 'a failed build ignored');
});

test('only the stack is left out of CI, and its tests are not (SPEC-0198)', () => {
  assert.deepEqual(Object.keys(LOCAL_ONLY), ['stack']);
  assert.deepEqual(config().modules.stack.verify, ['npm run verify:stack'], 'nothing else hides behind the exception');
  assert.ok(pushCommands(workflow()).has('mission-control: npm test'), 'the tests of the command run on every push');
  const ciCd = fs.readFileSync(path.join(OMS, 'oms-knowledge-base', 'delivery', 'ci-cd.md'), 'utf8');
  assert.match(ciCd, /^\| stack \| `npm run verify:stack`/m, 'the page names the command');
});

test('the added checks run on every push (SPEC-0187 AC-6)', () => {
  const onPush = pushCommands(workflow());
  for (const command of ['oms-ui/frontend: npm run lint', 'tools/okf-check: npm test', 'node tools/okf-check/check-kb-refs.mjs .']) {
    assert.ok(onPush.has(command), command);
  }
});

test('the release check runs on every push (SPEC-0199 AC-8)', () => {
  const command = 'node --test tools/release-check/release-check.test.mjs';
  assert.ok(pushCommands(workflow()).has(command), command);
});
