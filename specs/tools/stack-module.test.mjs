// Tests for the module `stack` of specs/config.json (SPEC-0198): which tickets run the scenarios on the
// running stack, and that nothing runs beside them. OMS-only: `spec install` does not copy this file.
// The real engine runs in a throwaway repository with this repository's module settings; only the verify
// commands are replaced, by one that writes down when it ran.
// Run with `node --test` in specs/tools (the `spec-tooling` module's verify command).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const TOOLS = path.dirname(fileURLToPath(import.meta.url));
const SPECS = path.dirname(TOOLS);
const CONFIG = JSON.parse(fs.readFileSync(path.join(SPECS, 'config.json'), 'utf8'));
const LIMIT = { timeout: 90000 };

/** The services of the order flow, what they are built from, and the home of the scenarios. */
const FLOW = ['mission-control', 'oms-contracts', 'oms-core', 'oms-exchange-simulator', 'oms-kafka-errors', 'oms-price-service'];
const GRADLE = Object.keys(CONFIG.modules).filter(m => CONFIG.modules[m].verify.some(c => c.startsWith('./gradlew')));

const tmpDirs = [];
process.on('exit', () => tmpDirs.forEach(d => fs.rmSync(d, { recursive: true, force: true })));

// Appends `<run> <module> <start> <end>`; a module named in FAIL exits with 1.
const WORK_MJS = `import fs from 'node:fs';
const [log, module] = process.argv.slice(2);
const start = Date.now();
setTimeout(() => {
  fs.appendFileSync(log, [process.env.RUN, module, start, Date.now()].join(' ') + '\\n');
  process.exit(process.env.FAIL === module ? 1 : 0);
}, Number(process.env.MS || 50));
`;

function git(cwd, ...args) {
  const r = spawnSync('git', args, { cwd, encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  return r.stdout;
}

/** A repository with this repository's modules and one ticket for each list of modules. */
function omsRepo(tickets) {
  const base = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'spec-stack-')));
  tmpDirs.push(base);
  const repo = path.join(base, 'main'), log = path.join(base, 'log.txt'), work = path.join(base, 'work.mjs');
  const write = (file, text) => {
    fs.mkdirSync(path.dirname(path.join(repo, file)), { recursive: true });
    fs.writeFileSync(path.join(repo, file), text);
  };
  fs.writeFileSync(log, '');
  fs.writeFileSync(work, WORK_MJS);
  for (const dir of ['templates', 'policies']) fs.cpSync(path.join(SPECS, dir), path.join(repo, 'specs', dir), { recursive: true });
  const { reviews, ...config } = structuredClone(CONFIG);
  config.hooks = { deny: [] };
  for (const [name, m] of Object.entries(config.modules)) {
    m.verify = [`node "${work}" "${log}" ${name}`];
    write(`${m.cwd ?? name}/main.txt`, `${name}\n`);
  }
  write('specs/config.json', JSON.stringify(config, null, 2));
  write('docker-compose.yml', 'services: {}\n');
  write('mission-control/test/stack/fills.scenario.ts', 'export {};\n');
  write('oms-core/src/main/java/A.java', 'class A {}\n');
  write('.gitignore', 'specs/*/*/evidence/*.log\nspecs/*/*/evidence/progress.json\n');
  fs.mkdirSync(path.join(repo, 'specs', 'tools'), { recursive: true });
  fs.copyFileSync(path.join(TOOLS, 'spec.mjs'), path.join(repo, 'specs', 'tools', 'spec.mjs'));
  git(repo, 'init', '-q', '-b', 'main');
  git(repo, 'config', 'user.name', 'Spec Test');
  git(repo, 'config', 'user.email', 'spec-test@example.invalid');
  tickets.forEach((mods, i) => {
    const r = spawnSync(process.execPath, [cli(repo), 'new', `Ticket ${i + 1}`, '--modules', mods.join(','), '--goal', 'g'], { cwd: repo, encoding: 'utf8' });
    assert.equal(r.status, 0, r.stderr);
  });
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  return { repo, log, write, worktree(name) { const dir = path.join(base, name); git(repo, 'worktree', 'add', '-q', '-b', name, dir); return dir; } };
}
const cli = repo => path.join(repo, 'specs', 'tools', 'spec.mjs');

/** Runs `spec verify <n>` and resolves to its exit code and output. */
function verify(repo, n, { run = 'A', ms = 50, fail = '' } = {}) {
  return new Promise(done => {
    const child = spawn(process.execPath, [cli(repo), 'verify', String(n)], { cwd: repo, env: { ...process.env, RUN: run, MS: String(ms), FAIL: fail } });
    let out = '';
    child.stdout.on('data', d => { out += d; });
    child.stderr.on('data', d => { out += d; });
    child.on('close', code => done({ code, out }));
  });
}
const executions = log => fs.readFileSync(log, 'utf8').split('\n').filter(Boolean).map(l => {
  const [run, module, from, to] = l.split(' ');
  return { run, module, from: Number(from), to: Number(to) };
});
function lastRun(repo, n) {
  const changes = path.join(repo, 'specs', 'changes');
  const dir = fs.readdirSync(changes).find(d => d.startsWith(`SPEC-000${n}`));
  return JSON.parse(fs.readFileSync(path.join(changes, dir, 'evidence', 'last-run.json'), 'utf8'));
}
/** The executions that ran beside one of the stack, as `<run> <module>`. */
function besideTheStack(log) {
  const all = executions(log), stack = all.filter(e => e.module === 'stack');
  assert.ok(stack.length, 'the stack ran');
  return all.filter(e => stack.some(s => s !== e && s.from < e.to && e.from < s.to)).map(e => `${e.run} ${e.module}`);
}

test('the modules of the order flow bring in the stack, the others do not (SPEC-0198 AC-1)', LIMIT, async () => {
  const names = Object.keys(CONFIG.modules).filter(m => m !== 'stack');
  const { repo } = omsRepo(names.slice(0, 9).map(m => [m]));
  const rest = names.slice(9);
  const other = omsRepo(rest.map(m => [m]));
  const withStack = [];
  for (const [i, m] of names.entries()) {
    const [where, n] = i < 9 ? [repo, i + 1] : [other.repo, i - 8];
    const { code, out } = await verify(where, n, { ms: 0 });
    assert.equal(code, 0, out);
    if (lastRun(where, n).modules.includes('stack')) withStack.push(m);
  }
  assert.deepEqual(withStack.sort(), FLOW);
});

test('a failing stack fails the run (SPEC-0198 AC-2)', LIMIT, async () => {
  const { repo } = omsRepo([['oms-exchange-simulator']]);
  const { code } = await verify(repo, 1, { fail: 'stack' });
  assert.equal(code, 1);
  const { result, moduleRuns } = lastRun(repo, 1);
  assert.deepEqual([result, moduleRuns.stack.result, moduleRuns['oms-exchange-simulator'].result], ['fail', 'fail', 'pass']);
});

test('the stack runs alone, after the modules that bring it in (SPEC-0198 AC-6)', LIMIT, async () => {
  const { repo, log } = omsRepo([['mission-control', ...GRADLE]]);
  const { code, out } = await verify(repo, 1, { ms: 300 });
  assert.equal(code, 0, out);
  assert.deepEqual(besideTheStack(log), []);
  const ran = executions(log).map(e => e.module);
  for (const m of FLOW) assert.ok(ran.indexOf(m) < ran.indexOf('stack'), `${m} before the stack: ${ran}`);
});

test('in one checkout a second run waits for the stack (SPEC-0198 AC-6)', LIMIT, async () => {
  const { repo, log } = omsRepo([['oms-price-service'], ['mission-control'], ['oms-streaming-service']]);
  const runs = await Promise.all([verify(repo, 1, { run: 'A', ms: 1200 }), verify(repo, 2, { run: 'B', ms: 1200 }), verify(repo, 3, { run: 'C', ms: 1200 })]);
  for (const { code, out } of runs) assert.equal(code, 0, out);
  assert.equal(executions(log).length, 5);
  assert.deepEqual(besideTheStack(log), []);
});

test('two worktrees take turns with the stack (SPEC-0198 AC-6)', LIMIT, async () => {
  const { repo, log, worktree } = omsRepo([['oms-price-service'], ['oms-exchange-simulator']]);
  const other = worktree('other');
  const runs = await Promise.all([verify(repo, 1, { run: 'A', ms: 1200 }), verify(other, 2, { run: 'B', ms: 1200 })]);
  for (const { code, out } of runs) assert.equal(code, 0, out);
  const [first, second] = executions(log).filter(e => e.module === 'stack').sort((a, b) => a.from - b.from);
  assert.ok(first.to <= second.from, 'the second stack starts when the first has ended');
});

test('an unchanged stack is reused, a changed one runs again (SPEC-0198 AC-7)', LIMIT, async () => {
  const { repo, log, write } = omsRepo([['oms-price-service']]);
  const stackRuns = async () => {
    fs.writeFileSync(log, '');
    const { code, out } = await verify(repo, 1);
    assert.equal(code, 0, out);
    return executions(log).filter(e => e.module === 'stack').length;
  };
  assert.equal(await stackRuns(), 1);
  assert.equal(await stackRuns(), 0, 'nothing changed');
  // None of these is a file of the ticket's own module, so only the stack's `inputs` and folder can tell.
  write('oms-core/src/main/java/A.java', 'class A { int changed; }\n');
  assert.equal(await stackRuns(), 1, 'a service changed');
  write('mission-control/test/stack/fills.scenario.ts', 'export const changed = 1;\n');
  assert.equal(await stackRuns(), 1, 'a scenario changed');
  write('docker-compose.yml', 'services: { changed: {} }\n');
  assert.equal(await stackRuns(), 1, 'docker-compose.yml changed');
  write('settings.gradle', '// changed\n');
  assert.equal(await stackRuns(), 1, 'the root build, which builds the jars, changed');
  write('oms-ui/main.txt', 'changed\n');
  assert.equal(await stackRuns(), 0, 'oms-ui is not part of the stack');
});
