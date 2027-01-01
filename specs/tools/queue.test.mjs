// Tests for the queue of verify runs (SPEC-0158): runs that share a module wait for each other in one
// checkout, heavy modules in every worktree, and a dead run holds nothing.
// Run with `node --test` in specs/tools (the `spec-tooling` module's verify command).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';

const TOOLS = path.dirname(fileURLToPath(import.meta.url));
const SPECS = path.dirname(TOOLS);
const WINDOWS = process.platform === 'win32';
const LIMIT = { timeout: 90000 };

const tmpDirs = [], started = [];
process.on('exit', () => {
  started.filter(c => c.exitCode === null && c.signalCode === null).forEach(killTree);
  tmpDirs.forEach(d => { try { fs.rmSync(d, { recursive: true, force: true }); } catch { /* still open on Windows */ } });
});

function git(cwd, ...args) {
  const r = spawnSync('git', args, { cwd, encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')}: ${r.stderr}`);
  return r.stdout;
}
const cli = repo => path.join(repo, 'specs', 'tools', 'spec.mjs');
function spec(repo, ...args) {
  const r = spawnSync(process.execPath, [cli(repo), ...args], { cwd: repo, encoding: 'utf8' });
  return { code: r.status, out: r.stdout, err: r.stderr };
}
const pause = ms => new Promise(r => setTimeout(r, ms));
async function until(fn, what, ms = 30000) {
  for (const end = Date.now() + ms; Date.now() < end; await pause(50)) { const v = fn(); if (v) return v; }
  return assert.fail(`timed out waiting for ${what}`);
}

// The verify command of every module: `start` and `end` lines in one log, and time in between.
const WORK_MJS = `import fs from 'node:fs';
const [log, module] = process.argv.slice(2);
const line = what => fs.appendFileSync(log, [what, process.env.RUN, module, Date.now(), process.pid].join(' ') + '\\n');
line('start');
setTimeout(() => { line('end'); process.exit(process.env.FAIL ? 1 : 0); }, Number(process.env.MS || 1200));
`;

/**
 * A throwaway repository. `modules`: name → extra settings; `tickets`: the module list of ticket 1, 2, ….
 * Everything is committed, so that a worktree has the tickets too.
 */
function queueRepo(modules, tickets) {
  const base = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'spec-queue-')));
  tmpDirs.push(base);
  const repo = path.join(base, 'main');
  fs.mkdirSync(path.join(repo, 'specs', 'tools'), { recursive: true });
  git(repo, 'init', '-q', '-b', 'main');
  git(repo, 'config', 'user.name', 'Spec Test');
  git(repo, 'config', 'user.email', 'spec-test@example.invalid');
  for (const dir of ['templates', 'policies']) fs.cpSync(path.join(SPECS, dir), path.join(repo, 'specs', dir), { recursive: true });
  fs.mkdirSync(path.join(repo, 'specs', 'changes'));
  fs.copyFileSync(path.join(TOOLS, 'spec.mjs'), cli(repo));
  const log = path.join(base, 'log.txt'), work = path.join(base, 'work.mjs');
  fs.writeFileSync(log, '');
  fs.writeFileSync(work, WORK_MJS);
  const { reviews, ...config } = JSON.parse(fs.readFileSync(path.join(SPECS, 'config.json'), 'utf8'));
  config.hooks = { deny: [] };
  config.modules = Object.fromEntries(Object.entries(modules).map(([name, extra]) => [name, { verify: [`node "${work}" "${log}" ${name}`], ...extra }]));
  fs.writeFileSync(path.join(repo, 'specs', 'config.json'), JSON.stringify(config, null, 2));
  for (const name of Object.keys(modules)) {
    fs.mkdirSync(path.join(repo, name));
    fs.writeFileSync(path.join(repo, name, 'main.txt'), `${name}\n`);
  }
  fs.writeFileSync(path.join(repo, '.gitignore'), 'specs/*/*/evidence/*.log\nspecs/*/*/evidence/progress.json\n');
  tickets.forEach((mods, i) => {
    const r = spec(repo, 'new', `Ticket ${i + 1}`, '--modules', mods, '--goal', 'g');
    assert.equal(r.code, 0, r.err);
  });
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  return { repo, log, worktree(name) { const dir = path.join(base, name); git(repo, 'worktree', 'add', '-q', '-b', name, dir); return dir; } };
}

/** Starts `spec verify <n>` as run `name`; `done` resolves to its exit code. */
function verify(repo, n, name, { ms = 1200, fail = false, args = [], faults = null } = {}) {
  const child = spawn(process.execPath, [...(faults ? ['--import', pathToFileURL(faults).href] : []), cli(repo), 'verify', String(n), ...args], {
    cwd: repo, detached: !WINDOWS, stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, RUN: name, MS: String(ms), FAIL: fail ? '1' : '' },
  });
  started.push(child);
  const run = { child, name, out: '' };
  child.stdout.on('data', d => { run.out += d; });
  child.stderr.on('data', d => { run.out += d; });
  run.done = new Promise(res => child.on('close', code => res(code)));
  run.exited = new Promise(res => child.on('exit', res));
  return run;
}
/** Kills a run together with its commands; its own process alone with `killOnly`. */
function killTree(child) {
  try {
    if (WINDOWS) spawnSync('taskkill', ['/PID', String(child.pid), '/T', '/F']);
    else process.kill(-child.pid, 'SIGKILL');
  } catch { /* already gone */ }
}
const killOnly = (child) => process.kill(child.pid, 'SIGKILL');

const lines = log => fs.readFileSync(log, 'utf8').split('\n').filter(Boolean).map(l => {
  const [what, run, module, at, pid] = l.split(' ');
  return { what, run, module, at: Number(at), pid: Number(pid) };
});
const has = (log, what, run) => lines(log).some(l => l.what === what && l.run === run);
/** When the commands of a run were going: from its first start to its last end. */
function interval(log, run) {
  const own = lines(log).filter(l => l.run === run);
  return { from: Math.min(...own.filter(l => l.what === 'start').map(l => l.at)), to: Math.max(...own.filter(l => l.what === 'end').map(l => l.at)) };
}
const overlap = (a, b) => a.from < b.to && b.from < a.to;
const evidenceDir = (repo, n) => {
  const changes = path.join(repo, 'specs', 'changes');
  return path.join(changes, fs.readdirSync(changes).find(d => d.startsWith(`SPEC-000${n}`)), 'evidence');
};
const json = file => JSON.parse(fs.readFileSync(file, 'utf8'));
const lastRun = (repo, n) => json(path.join(evidenceDir(repo, n), 'last-run.json'));
const verifyOf = (repo, n) => JSON.parse(spec(repo, 'status', String(n), '--json').out).verify;
const queued = (repo, n) => until(() => { const v = verifyOf(repo, n); return v?.state === 'queued' && v; }, `ticket ${n} to be queued`);
const queueFolder = repo => path.join(path.resolve(repo, git(repo, 'rev-parse', '--git-common-dir').trim()), 'spec-verify-queue');
const entries = repo => (fs.existsSync(queueFolder(repo)) ? fs.readdirSync(queueFolder(repo)).filter(f => f.endsWith('.json')) : [])
  .map(f => { try { return json(path.join(queueFolder(repo), f)); } catch { return null; } }).filter(Boolean);

test('two runs started one after the other do not see each other (SPEC-0158 AC-12)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  assert.equal(await verify(repo, 1, 'A', { ms: 200 }).done, 0);
  assert.equal(await verify(repo, 2, 'B', { ms: 200 }).done, 0);
  assert.ok(!overlap(interval(log, 'A'), interval(log, 'B')));
  assert.deepEqual(entries(repo), [], 'a finished run leaves the queue');
  assert.equal(lastRun(repo, 2).queuedSeconds, 0);
});

test('a second run of the same module waits in one checkout (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 2500, fail: true });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 200 });
  assert.deepEqual([await a.done, await b.done], [1, 0]);
  assert.ok(interval(log, 'B').from >= interval(log, 'A').to);
  assert.deepEqual([lastRun(repo, 1).result, lastRun(repo, 2).result], ['fail', 'pass']);
});

test('modules with the same lock wait for each other between runs (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ x: { lock: 'gradle' }, y: { lock: 'gradle' } }, ['x', 'y']);
  const a = verify(repo, 1, 'A');
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B');
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.ok(!overlap(interval(log, 'A'), interval(log, 'B')));
});

test('runs with different modules run at the same time (SPEC-0158 AC-2)', LIMIT, async () => {
  const { repo, log } = queueRepo({ x: {}, y: {} }, ['x', 'y']);
  const a = verify(repo, 1, 'A', { ms: 4000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 200 });
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.ok(overlap(interval(log, 'A'), interval(log, 'B')));
  assert.ok(!/waiting behind/.test(a.out + b.out), 'neither was queued');
});

test('waiting runs start in the order they arrived (SPEC-0158 AC-6)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 3500 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 300 });
  await queued(repo, 2);
  const c = verify(repo, 3, 'C', { ms: 300 });
  assert.deepEqual([await a.done, await b.done, await c.done], [0, 0, 0]);
  assert.deepEqual(lines(log).filter(l => l.what === 'start').map(l => l.run), ['A', 'B', 'C']);
  assert.ok(interval(log, 'C').from >= interval(log, 'B').to);
});

test('a queued run shows what it waits behind (SPEC-0158 AC-5)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 5000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 200 });
  const v = await queued(repo, 2);
  assert.deepEqual(v.queue, { behind: 'SPEC-0001', module: 'app' });
  assert.equal(typeof v.waitedSeconds, 'number');
  assert.equal(v.step, null);
  assert.match(spec(repo, 'status', '2').out, /^ {2}verify: {4}queued behind SPEC-0001 \(app\), \d+s$/m);
  const listed = JSON.parse(spec(repo, 'list', '--json').out).tickets.map(t => t.verify);
  assert.deepEqual(listed.map(x => [x.state, x.queue]), [['running', null], ['queued', { behind: 'SPEC-0001', module: 'app' }]]);
  assert.equal(listed[0].waitedSeconds, null);
  // No verify step can be announced while the run waits.
  const ticket = path.join(path.dirname(evidenceDir(repo, 2)), 'ticket.md');
  fs.writeFileSync(ticket, fs.readFileSync(ticket, 'utf8').replace(/^status: .*$/m, 'status: verify'));
  assert.match(spec(repo, 'step', '2', 'code-review').err, /a verify run is in progress/);
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.match(b.out, /waiting behind SPEC-0001 \(app\)[\s\S]*started after waiting \d+s/);
  assert.equal(verifyOf(repo, 2).queue, null);
});

test('a second run of the same ticket does not hide the running one (SPEC-0158 AC-5)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  const a = verify(repo, 1, 'A', { ms: 4000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 1, 'B', { ms: 200, args: ['--all'] });
  await until(() => /waiting behind/.test(b.out), 'B to wait');
  assert.equal(verifyOf(repo, 1).state, 'running');
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.ok(!overlap(interval(log, 'A'), interval(log, 'B')));
});

test('waiting is not part of a duration (SPEC-0158 AC-10)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 6000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 200 });
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  const run = lastRun(repo, 2);
  for (const c of run.commands) assert.ok(c.seconds < 3, `${c.seconds}s`);
  assert.ok(run.queuedSeconds >= 4, `${run.queuedSeconds}s`);
  assert.ok(Date.parse(json(path.join(evidenceDir(repo, 2), 'progress.json')).startedAt) >= interval(log, 'A').to);
});

test('a run plans again after the wait (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ x: {}, y: {} }, ['x', 'x,y']);
  assert.equal(await verify(repo, 2, 'B0', { ms: 100 }).done, 0);
  fs.appendFileSync(path.join(repo, 'x', 'main.txt'), 'changed\n');
  const a = verify(repo, 1, 'A', { ms: 3000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 100 });
  await queued(repo, 2);
  fs.appendFileSync(path.join(repo, 'y', 'main.txt'), 'changed too\n');
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.deepEqual(lines(log).filter(l => l.run === 'B' && l.what === 'start').map(l => l.module).sort(), ['x', 'y']);
  assert.equal(JSON.parse(spec(repo, 'status', '2', '--json').out).evidence.fresh, true);
});

test('a killed run frees its module (SPEC-0158 AC-7)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 60000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B', { ms: 100 });
  await queued(repo, 2);
  killTree(a.child);
  const killedAt = Date.now();
  assert.equal(await b.done, 0);
  assert.ok(interval(log, 'B').from - killedAt < 10000, `${interval(log, 'B').from - killedAt} ms`);
  assert.deepEqual(entries(repo), []);
});

for (const signal of WINDOWS ? ['SIGKILL'] : ['SIGKILL', 'SIGTERM']) {
  test(`a killed run's living command keeps the module, ${signal} (SPEC-0158 AC-7)`, LIMIT, async () => {
    const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
    const a = verify(repo, 1, 'A', { ms: 5000 });
    await until(() => has(log, 'start', 'A'), 'A to start');
    const b = verify(repo, 2, 'B', { ms: 100 });
    await queued(repo, 2);
    process.kill(a.child.pid, signal);
    await a.exited;
    assert.equal(await b.done, 0);
    assert.ok(has(log, 'end', 'A'), 'the command of A went on');
    assert.ok(interval(log, 'B').from >= interval(log, 'A').to);
    assert.deepEqual(entries(repo), []);
  });
}

test('a killed waiting run does not hold its place (SPEC-0158 AC-8)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 4500 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(repo, 2, 'B');
  await queued(repo, 2);
  const c = verify(repo, 3, 'C', { ms: 100 });
  await queued(repo, 3);
  killOnly(b.child);
  await b.exited;
  assert.equal(verifyOf(repo, 2).state, 'interrupted');
  assert.match(spec(repo, 'status', '2').out, /interrupted while queued behind SPEC-0001 \(app\); the run's process is gone/);
  assert.deepEqual([await a.done, await c.done], [0, 0]);
  assert.ok(!has(log, 'start', 'B'));
  assert.deepEqual(entries(repo), []);
});

/** How the engine spells a checkout. */
const rootOf = repo => { const r = fs.realpathSync.native(repo); return WINDOWS ? r.toLowerCase() : r; };
/** An entry as another run would have written it. */
function writeEntry(repo, name, fields) {
  fs.mkdirSync(queueFolder(repo), { recursive: true });
  fs.writeFileSync(path.join(queueFolder(repo), name), typeof fields === 'string' ? fields : JSON.stringify({
    seq: 1, choosing: false, pid: process.pid, ticket: 'SPEC-0099', root: rootOf(repo), modules: ['app'], resources: [`checkout:${rootOf(repo)}:app`],
    state: 'running', enqueuedAt: new Date().toISOString(), beat: new Date().toISOString(), children: [], ...fields,
  }));
}
const ago = minutes => new Date(Date.now() - minutes * 60000).toISOString();

test('an entry with an old beat and a living foreign process stops counting (SPEC-0158 AC-7)', LIMIT, async () => {
  for (const args of [[], ['--no-wait']]) {
    const { repo, log } = queueRepo({ app: {} }, ['app']);
    writeEntry(repo, '0-stale.json', { beat: ago(3) });
    const b = verify(repo, 1, 'B', { ms: 100, args });
    assert.equal(await b.done, 0, b.out);
    assert.ok(has(log, 'end', 'B'));
    assert.deepEqual(entries(repo), []);
  }
});

test('a young beat counts, and an entry that cannot be read blocks only for a while (SPEC-0158 AC-7)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-young.json', { beat: ago(1) });
  writeEntry(repo, '0-broken.json', '{"seq":');
  const old = new Date(Date.now() - 5 * 60000);
  fs.utimesSync(path.join(queueFolder(repo), '0-broken.json'), old, old);
  const b = verify(repo, 1, 'B', { ms: 100 });
  await until(() => !fs.existsSync(path.join(queueFolder(repo), '0-broken.json')), 'the broken entry to go');
  await pause(2500);
  assert.ok(!has(log, 'start', 'B'), 'still behind the living run');
  fs.rmSync(path.join(queueFolder(repo), '0-young.json'));
  assert.equal(await b.done, 0);
});

test('a heavy module is exclusive across worktrees (SPEC-0158 AC-3)', LIMIT, async () => {
  const { repo, log, worktree } = queueRepo({ core: { heavy: true } }, ['core', 'core']);
  const other = worktree('other');
  const a = verify(repo, 1, 'A', { ms: 2500 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(other, 2, 'B', { ms: 200 });
  assert.deepEqual((await queued(other, 2)).queue, { behind: 'SPEC-0001', module: 'core' });
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.ok(interval(log, 'B').from >= interval(log, 'A').to);
});

test('a module that is not heavy runs in two worktrees at once (SPEC-0158 AC-4)', LIMIT, async () => {
  const { repo, log, worktree } = queueRepo({ core: {} }, ['core', 'core']);
  const other = worktree('other');
  const a = verify(repo, 1, 'A', { ms: 4000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const b = verify(other, 2, 'B', { ms: 200 });
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.ok(overlap(interval(log, 'A'), interval(log, 'B')));
});

test('oms-core and the stack are heavy in this repository (SPEC-0158 AC-3, SPEC-0198 AC-6)', () => {
  const { modules } = json(path.join(SPECS, 'config.json'));
  assert.deepEqual(Object.keys(modules).filter(m => modules[m].heavy === true), ['oms-core', 'stack']);
});

test('--no-wait exits 4 without running (SPEC-0158 AC-11)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  const a = verify(repo, 1, 'A', { ms: 3500 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  for (const args of [['verify', '2', '--no-wait'], ['verify', '--no-wait', '2']]) {
    const r = spec(repo, ...args);
    assert.equal(r.code, 4, r.out + r.err);
    assert.match(r.err, /SPEC-0002: verify would wait behind SPEC-0001 \(app\); not started \(--no-wait\)/);
  }
  assert.ok(!fs.existsSync(path.join(evidenceDir(repo, 2), 'last-run.json')));
  assert.ok(!fs.existsSync(path.join(evidenceDir(repo, 2), 'progress.json')));
  assert.deepEqual(entries(repo).map(e => e.ticket), ['SPEC-0001']);
  assert.equal(await a.done, 0);
  assert.deepEqual(lines(log).filter(l => l.what === 'start').length, 1);
});

test('--no-wait runs when nothing is in the way (SPEC-0158 AC-11)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  assert.equal(await verify(repo, 1, 'A', { ms: 100, args: ['--no-wait'] }).done, 0);
  assert.ok(has(log, 'end', 'A'));
});

test('two runs that need the same two modules in opposite order both complete (SPEC-0158 AC-9)', LIMIT, async () => {
  const { repo, log } = queueRepo({ x: {}, y: {} }, ['x,y', 'y,x']);
  const a = verify(repo, 1, 'A', { ms: 500 }), b = verify(repo, 2, 'B', { ms: 500 });
  assert.deepEqual([await a.done, await b.done], [0, 0]);
  assert.ok(!overlap(interval(log, 'A'), interval(log, 'B')));
});

test('a run that reuses all its modules does not queue (SPEC-0158 AC-2)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app', 'app']);
  assert.equal(await verify(repo, 2, 'B', { ms: 100 }).done, 0);
  const a = verify(repo, 1, 'A', { ms: 4000 });
  await until(() => has(log, 'start', 'A'), 'A to start');
  const again = spec(repo, 'verify', '2');
  assert.equal(again.code, 0, again.err);
  assert.match(again.out, /\[app\] reused: passed at/);
  assert.ok(!has(log, 'end', 'A'), 'it did not wait for A');
  assert.equal(await a.done, 0);
});

test('runs that arrive at the same moment never overlap (SPEC-0158 AC-1, AC-6)', LIMIT, async () => {
  const names = ['A', 'B', 'C', 'D', 'E'];
  const { repo, log } = queueRepo({ app: {} }, names.map(() => 'app'));
  const runs = names.map((name, i) => verify(repo, i + 1, name, { ms: 400 }));
  assert.deepEqual(await Promise.all(runs.map(r => r.done)), names.map(() => 0));
  // One start, then its own end, five times over.
  const events = lines(log);
  assert.equal(events.length, 10);
  for (let i = 0; i < 10; i += 2) assert.deepEqual([events[i].what, events[i + 1].what, events[i + 1].run], ['start', 'end', events[i].run]);
  assert.deepEqual(entries(repo), []);
});

/** A process that lives until it is killed, as the command of a dead run. */
function sleeper() {
  const c = spawn(process.execPath, ['-e', 'setTimeout(() => {}, 80000)'], { detached: !WINDOWS, stdio: 'ignore' });
  started.push(c);
  c.gone = new Promise(res => c.on('exit', res));
  return c;
}
/** That many minutes ago, or a little after the machine started: a new CI machine is only minutes old. */
const sinceBoot = minutes => ago(Math.min(minutes, os.uptime() / 60 - 0.5));
const DEAD_PID = spawnSync(process.execPath, ['-e', '']).pid;
const entryFile = (repo, name) => path.join(queueFolder(repo), name);
const entryOf = (repo, ticket) => entries(repo).find(e => e.ticket === ticket);
const waitingBehind = run => until(() => /waiting behind/.test(run.out), `${run.name} to wait`);

test('a running run blocks whatever its number is (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-first.json', { seq: 1 });
  const b = verify(repo, 1, 'B', { ms: 100 });
  await waitingBehind(b);
  writeEntry(repo, '0-late.json', { seq: 99, ticket: 'SPEC-0098' });
  fs.rmSync(entryFile(repo, '0-first.json'));
  await pause(3000);
  assert.ok(!has(log, 'start', 'B'), 'B waits for the running run with the higher number');
  fs.rmSync(entryFile(repo, '0-late.json'));
  assert.equal(await b.done, 0);
});

test('a waiting run whose entry was removed takes a new number (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-first.json', { seq: 1 });
  const b = verify(repo, 1, 'B', { ms: 100 });
  await waitingBehind(b);
  writeEntry(repo, '0-next.json', { seq: 5, state: 'waiting', ticket: 'SPEC-0098' });
  for (const f of fs.readdirSync(queueFolder(repo)).filter(f => !f.startsWith('0-'))) fs.rmSync(entryFile(repo, f));
  await until(() => entryOf(repo, 'SPEC-0001')?.seq === 6, 'B to take number 6');
  fs.rmSync(entryFile(repo, '0-first.json'));
  await pause(2500);
  assert.ok(!has(log, 'start', 'B'));
  fs.rmSync(entryFile(repo, '0-next.json'));
  assert.equal(await b.done, 0);
  assert.deepEqual(entries(repo), []);
});

test('a number is taken only when every entry could be read (SPEC-0158 AC-6)', LIMIT, async () => {
  const { repo } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-busy.json', '{"seq":');
  const b = verify(repo, 1, 'B', { ms: 100 });
  await until(() => entryOf(repo, 'SPEC-0001'), 'B to join');
  await pause(500);
  writeEntry(repo, '0-busy.json', { seq: 5, state: 'waiting' });
  await until(() => entryOf(repo, 'SPEC-0001')?.choosing === false, 'B to have a number');
  assert.equal(entryOf(repo, 'SPEC-0001').seq, 6);
  fs.rmSync(entryFile(repo, '0-busy.json'));
  assert.equal(await b.done, 0);
});

test('a living command holds the module however old the beat is (SPEC-0158 AC-7)', LIMIT, async () => {
  // The engine alone stalled (its console is blocked), and a dead run after a long sleep of the machine.
  for (const fields of [{ beat: sinceBoot(3) }, { beat: sinceBoot(300), pid: DEAD_PID }]) {
    const { repo, log } = queueRepo({ app: {} }, ['app']);
    const command = sleeper();
    writeEntry(repo, '0-stalled.json', { ...fields, children: [command.pid] });
    const b = verify(repo, 1, 'B', { ms: 100 });
    await waitingBehind(b);
    await pause(9000);   // longer than it takes before ages are judged
    assert.ok(!has(log, 'start', 'B'), 'the command is still going');
    killTree(command);
    await command.gone;
    assert.equal(await b.done, 0);
  }
});

test('the build of a killed run gets a moment to stop (SPEC-0158 AC-7)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-killed.json', { pid: DEAD_PID, children: [DEAD_PID] });
  const at = Date.now();
  const b = verify(repo, 1, 'B', { ms: 100 });
  assert.equal(await b.done, 0);
  const waited = interval(log, 'B').from - at;
  assert.ok(waited >= 4000 && waited < 10000, `${waited} ms`);
});

/** Makes the queue files of a run answer as on Windows while another process has them open. `n`: the renames so far. */
function heldOpen(repo, renameFails, rmFails) {
  const faults = path.join(path.dirname(repo), 'faults.mjs');
  fs.writeFileSync(faults, `import fs from 'node:fs';
const busy = () => { throw Object.assign(new Error('EPERM: held open'), { code: 'EPERM' }); };
const { renameSync, rmSync } = fs;
let n = 0;
fs.renameSync = (a, b) => (String(b).includes('spec-verify-queue') && (${renameFails}) ? busy() : renameSync(a, b));
fs.rmSync = (f, o) => (String(f).includes('spec-verify-queue') && (${rmFails}) ? busy() : rmSync(f, o));
`);
  return faults;
}

test('a queue file that is held open does not end the run (SPEC-0158 AC-12)', LIMIT, async () => {
  const { repo } = queueRepo({ app: {} }, ['app']);
  const faults = heldOpen(repo, '++n > 1 && n < 5', 'true');
  const a = verify(repo, 1, 'A', { ms: 100, faults });
  assert.equal(await a.done, 0, a.out);
  assert.match(a.out, /verify: PASS/);
  assert.doesNotMatch(a.out, /held open/);
});

test('a run uses the ticket as it is after the wait (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ x: {}, y: {} }, ['x']);
  writeEntry(repo, '0-first.json', { modules: ['x'], resources: [`checkout:${rootOf(repo)}:x`] });
  const b = verify(repo, 1, 'B', { ms: 100 });
  await waitingBehind(b);
  assert.equal(spec(repo, 'set', '1', 'modules', 'x,y').code, 0);
  fs.rmSync(entryFile(repo, '0-first.json'));
  assert.equal(await b.done, 0, b.out);
  assert.deepEqual(lines(log).filter(l => l.what === 'end').map(l => l.module).sort(), ['x', 'y']);
});

test('a run whose ticket has left during the wait stops (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-first.json', {});
  const b = verify(repo, 1, 'B', { ms: 100 });
  await waitingBehind(b);
  const dir = path.dirname(evidenceDir(repo, 1));
  fs.renameSync(dir, path.join(path.dirname(repo), 'gone'));
  fs.rmSync(entryFile(repo, '0-first.json'));
  assert.equal(await b.done, 1);
  assert.match(b.out, /SPEC-0001: the ticket is no longer in .*; not verified/);
  assert.ok(!fs.existsSync(dir), 'its folder is not made again');
  assert.ok(!has(log, 'start', 'B'));
  assert.deepEqual(entries(repo), []);
});

test('--no-wait does not wait for an entry that cannot be read (SPEC-0158 AC-11)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-broken.json', '{');
  const at = Date.now();
  const r = spec(repo, 'verify', '1', '--no-wait');
  assert.equal(r.code, 4, r.out + r.err);
  assert.ok(Date.now() - at < 10000);
  assert.match(r.err, /not started \(--no-wait\)/);
  assert.ok(!has(log, 'start', 'undefined'));
});

test('a run that lost its place starts no further command (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  const file = path.join(repo, 'specs', 'config.json'), config = json(file);
  config.modules.app.verify.push(...config.modules.app.verify);
  fs.writeFileSync(file, JSON.stringify(config));
  const a = verify(repo, 1, 'A', { ms: 7000 });   // longer than a beat, which must not bring the entry back
  await until(() => has(log, 'start', 'A'), 'A to start');
  for (const f of fs.readdirSync(queueFolder(repo))) fs.rmSync(entryFile(repo, f));
  assert.equal(await a.done, 1);
  assert.match(a.out, /\[app\] error: this run lost its place in the queue/);
  assert.equal(lines(log).filter(l => l.what === 'start').length, 1);
  assert.equal(lastRun(repo, 1).result, 'fail');
});

test('a queued run does not make the folder of a ticket that has left again (SPEC-0158 AC-5)', LIMIT, async () => {
  const { repo } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-first.json', { seq: 1 });
  writeEntry(repo, '0-next.json', { seq: 2, state: 'waiting', ticket: 'SPEC-0098' });
  const b = verify(repo, 1, 'B', { ms: 100 });
  await waitingBehind(b);
  const dir = path.dirname(evidenceDir(repo, 1));
  fs.renameSync(dir, path.join(path.dirname(repo), 'gone'));
  fs.rmSync(entryFile(repo, '0-first.json'));
  assert.equal(await b.done, 1);
  assert.match(b.out, /the ticket is no longer in/);
  assert.ok(!fs.existsSync(dir));
});

test('--no-wait gets past an old entry that cannot be read (SPEC-0158 AC-11)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  writeEntry(repo, '0-broken.json', '');
  const old = new Date(Date.now() - 5 * 60000);
  fs.utimesSync(entryFile(repo, '0-broken.json'), old, old);
  const a = verify(repo, 1, 'A', { ms: 100, args: ['--no-wait'] });
  assert.equal(await a.done, 0, a.out);
  assert.ok(has(log, 'end', 'A'));
});

test('an entry from before the machine started holds nothing (SPEC-0158 AC-7)', LIMIT, async () => {
  const { repo } = queueRepo({ app: {} }, ['app']);
  const other = sleeper();   // a program that got the id of the old command
  writeEntry(repo, '0-before.json', { pid: DEAD_PID, children: [other.pid], beat: ago(os.uptime() / 60 + 1) });
  const a = verify(repo, 1, 'A', { ms: 100, args: ['--no-wait'] });
  assert.equal(await a.done, 0, a.out);
  killTree(other);
});

test('a run does not queue behind its own old entry (SPEC-0158 AC-1)', LIMIT, async () => {
  const { repo, log } = queueRepo({ x: {}, y: {} }, ['x']);
  writeEntry(repo, '0-first.json', { modules: ['x'], resources: [`checkout:${rootOf(repo)}:x`] });
  const b = verify(repo, 1, 'B', { ms: 100, faults: heldOpen(repo, 'false', '!globalThis.freed && (globalThis.freed = true)') });
  await waitingBehind(b);
  assert.equal(spec(repo, 'set', '1', 'modules', 'x,y').code, 0);
  fs.rmSync(entryFile(repo, '0-first.json'));
  assert.equal(await b.done, 0, b.out);
  assert.doesNotMatch(b.out, /waiting behind SPEC-0001/);
  assert.deepEqual(lines(log).filter(l => l.what === 'end').map(l => l.module).sort(), ['x', 'y']);
});

test('the moment to stop counts from the end of the command (SPEC-0158 AC-7)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  const command = sleeper();
  writeEntry(repo, '0-killed.json', { pid: DEAD_PID, beat: sinceBoot(1), children: [command.pid] });
  const b = verify(repo, 1, 'B', { ms: 100 });
  await waitingBehind(b);
  killTree(command);
  await command.gone;
  const at = Date.now();
  assert.equal(await b.done, 0);
  const waited = interval(log, 'B').from - at;
  assert.ok(waited >= 4000 && waited < 10000, `${waited} ms`);
});

test('a started command is in the entry at once, also after a failed write (SPEC-0158 AC-7)', LIMIT, async () => {
  const { repo, log } = queueRepo({ app: {} }, ['app']);
  const withChild = '/"children":\\[\\d/.test(fs.readFileSync(a, "utf8")) && ++n < 3';
  const a = verify(repo, 1, 'A', { ms: 4000, faults: heldOpen(repo, withChild, 'false') });
  await until(() => has(log, 'start', 'A'), 'A to start');
  await until(() => entryOf(repo, 'SPEC-0001')?.children.length, 'the command in the entry', 1500);
  assert.equal(await a.done, 0, a.out);
});
