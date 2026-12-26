// Tests for `spec stats` (SPEC-0160): process metrics from the ticket logs and the evidence files.
// Run with `node --test` in specs/tools (the `spec-tooling` module's verify command).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const TOOLS = path.dirname(fileURLToPath(import.meta.url));
const SPECS = path.dirname(TOOLS);

const tmpDirs = [];
process.on('exit', () => tmpDirs.forEach(d => fs.rmSync(d, { recursive: true, force: true })));

function git(cwd, ...args) {
  const r = spawnSync('git', args, { cwd, encoding: 'utf8', maxBuffer: 1 << 26 });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')}: ${r.stderr}`);
  return r.stdout;
}

/** A throwaway repository with this engine; with this repository's own tickets when `copyTickets`. */
function repoWith({ copyTickets = false } = {}) {
  const repo = fs.mkdtempSync(path.join(os.tmpdir(), 'spec-stats-'));
  tmpDirs.push(repo);
  git(repo, 'init', '-q', '-b', 'main');
  git(repo, 'config', 'user.name', 'Spec Test');
  git(repo, 'config', 'user.email', 'spec-test@example.invalid');
  for (const dir of ['templates', 'policies', ...(copyTickets ? ['changes', 'archive'] : [])]) {
    fs.cpSync(path.join(SPECS, dir), path.join(repo, 'specs', dir), { recursive: true });
  }
  fs.mkdirSync(path.join(repo, 'specs', 'changes'), { recursive: true });
  fs.mkdirSync(path.join(repo, 'specs', 'tools'));
  fs.copyFileSync(path.join(TOOLS, 'spec.mjs'), path.join(repo, 'specs', 'tools', 'spec.mjs'));
  const config = JSON.parse(fs.readFileSync(path.join(SPECS, 'config.json'), 'utf8'));
  if (!copyTickets) Object.assign(config, { hooks: { deny: [] }, modules: { app: { verify: [] } } });
  fs.writeFileSync(path.join(repo, 'specs', 'config.json'), JSON.stringify(config));
  return repo;
}
function spec(repo, ...args) {
  const r = spawnSync(process.execPath, [path.join(repo, 'specs', 'tools', 'spec.mjs'), ...args], { cwd: repo, encoding: 'utf8', maxBuffer: 1 << 26 });
  return { code: r.status, out: r.stdout, err: r.stderr };
}
function stats(repo, ...args) {
  const r = spec(repo, 'stats', ...args, '--json');
  assert.equal(r.code, 0, r.err);
  return JSON.parse(r.out);
}

/**
 * Writes ticket `n`. `log`: one entry per line, `'HH:MM message'` on 2026-03-02, or a whole line that
 * starts with `- `. `commands`: the commands of its last-run.json.
 */
function ticket(repo, n, log, { created = '2026-03-02', status = 'done', archive = false, commands, evidence } = {}) {
  const id = `SPEC-${String(n).padStart(4, '0')}`;
  const dir = path.join(repo, 'specs', archive ? 'archive' : 'changes', `${id}-x`);
  fs.mkdirSync(path.join(dir, 'evidence'), { recursive: true });
  const lines = log.map(l => (l.startsWith('- ') ? l : `- 2026-03-02 ${l.slice(0, 5)} — ${l.slice(6)}`));
  fs.writeFileSync(path.join(dir, 'ticket.md'), `---\nid: ${id}\ntitle: Ticket ${n}\ntype: feature\nstatus: ${status}\nmodules: [app]\ncreated: ${created}\n---\n\n`
    + `# ${id}\n\n## Goal\n\n- 2026-03-02 09:00 — verify run: fail\n\n## Log\n\n- ${created} created\n${lines.join('\n')}\n`);
  if (commands) evidence = JSON.stringify({ commands });
  if (evidence !== undefined) fs.writeFileSync(path.join(dir, 'evidence', 'last-run.json'), evidence);
}
const COMPLETE = ['10:00 set modules = app', '10:07 proposal → design', '10:20 design → plan', '10:22 plan → implement',
  '11:02 implement → verify', '11:13 verify → done', '23:00 archived'];
const one = (repo, ...args) => stats(repo, ...args).tickets[0];

test('stage and ticket lead times are the differences of the log times (SPEC-0160 AC-1)', () => {
  const repo = repoWith();
  ticket(repo, 1, COMPLETE, { archive: true });
  ticket(repo, 2, ['10:00 plan → implement', '10:10 implement → verify', '10:15 reopened at implement: a bug', '10:35 implement → verify',
    '10:36 verify → done']);
  const t = one(repo, '1');
  assert.equal(t.leadMinutes, 73);
  assert.deepEqual(t.stages, {
    proposal: { entries: 1, minutes: 7 }, design: { entries: 1, minutes: 13 }, plan: { entries: 1, minutes: 2 },
    implement: { entries: 1, minutes: 40 }, verify: { entries: 1, minutes: 11 },
  });
  assert.deepEqual([t.id, t.title, t.type, t.created, t.outcome, t.timed], ['SPEC-0001', 'Ticket 1', 'feature', '2026-03-02', 'done', true]);
  assert.deepEqual([t.waitMinutes, t.blockedMinutes], [0, 0]);
  // A stage that was entered twice has the sum.
  assert.deepEqual(one(repo, 'SPEC-0002').stages.implement, { entries: 2, minutes: 30 });
  for (const args of [['9'], ['1', 'nothing-like-it']]) {
    const r = spec(repo, 'stats', ...args);
    assert.equal(r.code, 1);
    assert.match(r.err, /no ticket .*usage: .* stats/is);
  }
});

const WAITS = ['10:00 set modules = app', '10:02 proposal gate passed; awaiting human approval', '10:19 proposal approved by A Person',
  '10:19 proposal → design', '10:22 design gate passed; awaiting human approval (policy exceptions: P-02)', '10:27 design approved by A Person',
  '10:27 design → plan', '10:28 plan → implement', '10:40 implement → verify', '10:45 verify → done'];

test('time awaiting approval is the human wait, apart from the stages (SPEC-0160 AC-2)', () => {
  const repo = repoWith();
  ticket(repo, 1, WAITS);
  const t = one(repo);
  assert.equal(t.waitMinutes, 22);
  assert.deepEqual(t.waits, { proposal: 17, design: 5 });
  assert.deepEqual([t.stages.proposal.minutes, t.stages.design.minutes], [2, 3]);
  assert.equal(t.leadMinutes, 45);
  assert.equal(Object.values(t.stages).reduce((a, s) => a + s.minutes, 0) + t.waitMinutes + t.blockedMinutes, t.leadMinutes);
});

test("blocked time and the block's class (SPEC-0160 AC-3)", () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 plan → implement', '10:05 blocked: Docker has no free space', '10:09 unblocked → implement',
    '10:10 blocked: Design ready for review', '10:20 reopened at design: x', '10:21 blocked: another session edits the same file',
    '10:22 unblocked → design', '10:23 blocked: needs a decision by the maintainer', '10:24 unblocked → design', '10:25 blocked: waiting for spring'],
  { status: 'blocked' });
  const { tickets: [t], totals } = stats(repo);
  assert.equal(t.blockedMinutes, 16);
  assert.deepEqual(t.blocks[0], { class: 'environment', minutes: 4, reason: 'Docker has no free space' });
  assert.deepEqual(t.blocks.map(b => [b.class, b.minutes]), [['environment', 4], ['review', 10], ['session', 1], ['decision', 1], ['other', null]]);
  assert.deepEqual(t.stages.implement, { entries: 1, minutes: 6 });
  assert.deepEqual(totals.blocks, { review: 1, session: 1, environment: 1, decision: 1, other: 1 });
});

test('withdrawn and unfinished tickets are not done (SPEC-0160 AC-10)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 set modules = app', '10:04 proposal → design', '10:10 withdrawn: not needed'], { status: 'withdrawn', archive: true });
  ticket(repo, 2, ['10:00 set modules = app', '10:03 proposal → design', '10:08 design → plan', '10:09 plan → implement', '10:30 verify run: pass'], { status: 'implement' });
  ticket(repo, 3, [...COMPLETE.slice(0, 6), '12:00 reopened at implement: a gap'], { status: 'implement' });
  const { tickets, totals } = stats(repo);
  const [withdrawn, open, again] = ['SPEC-0001', 'SPEC-0002', 'SPEC-0003'].map(id => tickets.find(t => t.id === id));
  assert.deepEqual([withdrawn.outcome, open.outcome, again.outcome], ['withdrawn', 'open', 'open']);
  assert.deepEqual([withdrawn.leadMinutes, open.leadMinutes, again.leadMinutes], [null, null, null]);
  assert.deepEqual([withdrawn.stages.proposal.minutes, withdrawn.stages.design.minutes], [4, 6]);
  assert.deepEqual([open.stages.proposal.minutes, open.stages.design.minutes, open.stages.plan.minutes], [3, 5, 1]);
  assert.deepEqual(open.stages.implement, { entries: 1, minutes: 0 }, 'the running stage is not counted');
  assert.deepEqual([totals.tickets, totals.done, totals.withdrawn, totals.open], [3, 0, 1, 2]);
  assert.equal(totals.times.lead.count, 0);
  assert.equal(totals.times.lead.medianMinutes, null);
  // A stage counts the tickets that left it: withdrawing at design is not completing it.
  assert.deepEqual([totals.times.proposal.count, totals.times.design.count, totals.times.implement.count], [3, 2, 1]);
});

test('verify runs and failed runs (SPEC-0160 AC-4)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 implement → verify', '10:10 verify run: pass', '10:20 verify run: fail', '10:30 verify run: pass', '10:31 verify → done']);
  ticket(repo, 2, COMPLETE);
  const { tickets, totals } = stats(repo);
  assert.deepEqual([tickets[0].verifyRuns, tickets[0].failedVerifyRuns], [3, 1]);
  assert.deepEqual([totals.verifyRuns, totals.failedVerifyRuns, totals.withFailedVerifyPercent], [3, 1, 50]);
});

test('reopens by cause (SPEC-0160 AC-5)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 implement → verify', '10:10 verify run: fail', '10:11 reopened at implement: a test fails',
    '10:20 implement → verify', '10:30 verify run: pass', '10:40 reopened at design: the review found two gaps',
    '10:50 design gate passed; awaiting human approval', '10:55 changes requested on design by A Person: smaller', '10:56 reopened at proposal: scope',
    '10:58 autopilot switched off: no progress after 3 continuation prompts at stage proposal']);
  const { tickets: [t], totals } = stats(repo);
  assert.deepEqual(t.reopens, { review: 1, 'failed-verify': 1, 'requested-changes': 1, other: 0 });
  assert.equal(t.changesRequested, 1);
  assert.deepEqual(t.waits, { design: 5 });
  assert.deepEqual(t.autopilotStalls, { proposal: 1 });
  // A failed run before the previous reopen, or with a passing one after it, is not the cause.
  ticket(repo, 2, ['10:00 implement → verify', '10:01 verify run: fail', '10:02 reopened at implement: x', '10:03 implement → verify', '10:04 reopened at implement: y',
    '10:05 implement → verify', '10:06 verify run: fail', '10:07 verify run: pass', '10:08 reopened at plan: z']);
  assert.deepEqual(one(repo, '2').reopens, { review: 0, 'failed-verify': 1, 'requested-changes': 0, other: 2 });
  assert.deepEqual([totals.reopens, totals.withReopenPercent], [t.reopens, 100]);
});

test('a log it cannot time is left out and counted (SPEC-0160 AC-9)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 set modules = app', '- 2026-03-02 — proposal → design', '10:10 verify run: fail', '10:11 verify → done']);
  ticket(repo, 2, ['10:00 set modules = app', '10:01 something nobody wrote before', '- 2026-03-02 a note without a time', '- not even a date', '10:05 proposal → design', '10:09 design → plan']);
  ticket(repo, 3, ['10:09 proposal → design', '10:05 design → plan']);
  ticket(repo, 4, COMPLETE, { evidence: '{"commands":' });
  fs.mkdirSync(path.join(repo, 'specs', 'changes', 'SPEC-0005-broken'));
  const { tickets, totals } = stats(repo);
  const by = n => tickets.find(t => t.id === `SPEC-000${n}`);
  for (const n of [1, 3]) {
    assert.equal(by(n).timed, false);
    assert.deepEqual([by(n).leadMinutes, by(n).waitMinutes, by(n).blockedMinutes, by(n).stages.proposal.minutes], [null, null, null, null]);
  }
  assert.deepEqual([by(1).failedVerifyRuns, by(1).outcome], [1, 'done']);
  assert.equal(by(2).timed, true);
  assert.deepEqual([by(2).stages.proposal.minutes, by(2).stages.design.minutes], [5, 4]);
  assert.equal(totals.failedVerifyRuns, 1);
  for (const [name, figure] of Object.entries(totals.times)) assert.equal(figure.leftOut, 2, name);
  assert.equal(totals.withoutEvidence, 4, 'an unreadable file is no evidence');
  assert.equal(totals.unreadable, 1);
  const text = spec(repo, 'stats');
  assert.equal(text.code, 0, text.err);
  assert.match(text.out, /ticket lead time +1 +73 +73 +2$/m);
  assert.match(text.out, /Tickets without evidence: 4/);
  assert.match(text.out, /Ticket folders that cannot be read: 1/);
});

test('verify command durations per module (SPEC-0160 AC-6)', () => {
  const repo = repoWith();
  const run = (module, command, seconds, extra) => ({ module, command, exitCode: 0, seconds, ...extra });
  ticket(repo, 1, COMPLETE, { commands: [run('app', 'test', 10), run('app', 'lint', 3), run('ui', 'test', 7)] });
  ticket(repo, 2, COMPLETE, { commands: [run('app', 'test', 30), run('ui', 'test', 700, { reused: true })] });
  ticket(repo, 3, COMPLETE, { archive: true, commands: [run('app', 'test', 20), run('ui', 'test', null)] });
  ticket(repo, 4, COMPLETE);
  const { tickets, totals } = stats(repo);
  assert.deepEqual(totals.commands, [
    { module: 'app', command: 'lint', runs: 1, medianSeconds: 3, maxSeconds: 3 },
    { module: 'app', command: 'test', runs: 3, medianSeconds: 20, maxSeconds: 30 },
    { module: 'ui', command: 'test', runs: 1, medianSeconds: 7, maxSeconds: 7 },
  ]);
  assert.equal(totals.withoutEvidence, 1);
  assert.deepEqual(tickets.map(t => t.evidence).sort(), [false, true, true, true]);
});

test('since and until select by created date (SPEC-0160 AC-7)', () => {
  const repo = repoWith();
  ['2026-03-01', '2026-03-02', '2026-03-03', '2026-03-04', ''].forEach((created, i) => ticket(repo, i + 1, COMPLETE, { created }));
  const ids = (...args) => stats(repo, ...args).tickets.map(t => Number(t.id.slice(-1)));
  assert.deepEqual(ids('--since', '2026-03-02', '--until', '2026-03-03'), [2, 3]);
  assert.deepEqual(ids('--since', '2026-03-03'), [3, 4]);
  assert.deepEqual(ids('--until', '2026-03-01'), [1]);
  assert.deepEqual(ids('--since', '2026-03-02', '1', '4'), [4]);
  assert.deepEqual(ids(), [1, 2, 3, 4, 5]);
  const { filter, totals } = stats(repo, '3', '--since', '2026-03-02');
  assert.deepEqual(filter, { since: '2026-03-02', until: null, ids: ['SPEC-0003'] });
  assert.equal(totals.tickets, 1);
  for (const args of [['--since', '02.03.2026'], ['--until', '2026-02-30'], ['--since']]) {
    const r = spec(repo, 'stats', ...args);
    assert.equal(r.code, 1, args.join(' '));
    assert.match(r.err, /YYYY-MM-DD/);
  }
});

test('median and p90 are nearest-rank (SPEC-0160 AC-7)', () => {
  const repo = repoWith();
  [50, 10, 30, 20, 40, 9, 8, 7, 6, 5].forEach((m, i) => ticket(repo, i + 1, ['10:00 implement → verify', `10:${String(m).padStart(2, '0')} verify → done`]));
  const { times } = stats(repo).totals;
  assert.deepEqual(times.lead, { count: 10, medianMinutes: 9, p90Minutes: 40, leftOut: 0 });
  assert.deepEqual(times.wait, { count: 10, medianMinutes: 0, p90Minutes: 0, leftOut: 0 });
});

/** Every number in a JSON value, as text. */
const numbersIn = v => (typeof v === 'number' ? [String(v)] : v && typeof v === 'object' ? Object.values(v).flatMap(numbersIn) : []);

test('every number of the text form is in the JSON (SPEC-0160 AC-8)', () => {
  const repo = repoWith();
  ticket(repo, 1, WAITS, { commands: [{ module: 'app', command: 'test', exitCode: 0, seconds: 641 }] });
  ticket(repo, 2, ['10:00 implement → verify', '10:10 verify run: fail', '10:11 reopened at implement: a test fails', '10:13 blocked: Docker is down',
    '10:36 unblocked → implement', '10:41 autopilot switched off: no progress after 3 continuation prompts at stage implement', '11:20 implement → verify', '11:21 reopened at implement: review',
    '11:23 blocked: x'], { status: 'blocked' });
  ticket(repo, 3, ['- 2026-03-02 — proposal → design']);
  for (const args of [[], ['--tickets'], ['1', '2']]) {
    const text = spec(repo, 'stats', ...args);
    assert.equal(text.code, 0, text.err);
    const known = new Set(numbersIn(stats(repo, ...args)));
    const shown = text.out.replace(/SPEC-\d+/g, '').replace(/\bp90\b/g, '').match(/\d+(\.\d+)?/g);
    assert.ok(shown.length > 40);
    for (const n of shown) assert.ok(known.has(n), `${n} (${args.join(' ')})\n${text.out}`);
    assert.equal(/^ *SPEC-0001 /m.test(text.out), args.length > 0, 'one line per ticket only when asked');
  }
  // An option without a value does not swallow a ticket.
  assert.match(spec(repo, 'stats', '--tickets', '1').out, /^spec stats: 1 ticket /);
});

test("reads this repository's tickets within 5 seconds and changes nothing (SPEC-0160 AC-11)", () => {
  const repo = repoWith({ copyTickets: true });
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'tickets');
  const from = Date.now();
  const r = spec(repo, 'stats', '--json');
  const ms = Date.now() - from;
  assert.equal(r.code, 0, r.err);
  assert.ok(ms < 5000, `${ms} ms`);
  assert.ok(JSON.parse(r.out).tickets.length > 100);
  assert.equal(git(repo, 'status', '--porcelain', '--ignored'), '');
});

test('reads every line the engine writes (SPEC-0160)', () => {
  const repo = repoWith();
  const run = (...args) => { const r = spec(repo, ...args); assert.equal(r.code, 0, `${args.join(' ')}: ${r.err}`); };
  run('new', 'Driven', '--type', 'chore', '--modules', 'app', '--goal', 'g');
  const dir = path.join(repo, 'specs', 'changes', 'SPEC-0001-driven');
  const status = s => fs.writeFileSync(path.join(dir, 'ticket.md'), fs.readFileSync(path.join(dir, 'ticket.md'), 'utf8').replace(/^status: .*$/m, `status: ${s}`));
  run('set', '1', 'title', 'Driven through');
  run('block', '1', 'Docker is down');
  run('unblock', '1');
  run('autopilot', '1', 'on');
  run('autopilot', '1', 'off');
  status('verify');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  run('verify', '1');
  run('reopen', '1', 'implement', 'the review found a gap');
  run('note', '1', 'a remark');
  const t = one(repo);
  assert.deepEqual([t.blocks.length, t.blocks[0].class, t.verifyRuns, t.reopens.review, t.timed], [1, 'environment', 1, 1, true]);
  // Every message the engine can write is one that the stats know: each `logTo` of the engine by its first words.
  const source = fs.readFileSync(path.join(TOOLS, 'spec.mjs'), 'utf8');
  const written = [...source.matchAll(/\blogTo\(\w+, [`']([^`']*)/g)].map(m => m[1]);
  assert.equal(written.length, 13, 'a new log message: does `spec stats` need it?');
  // The approval path, whose documents would need a full proposal: the messages as the source has them.
  const fill = m => m.replace(/\$\{stage\}/g, 'design').replace(/\$\{next\}/, 'plan').replace(/\$\{[\s\S]*$/, 'x');
  const lines = written.filter(m => /gate passed|approved by|changes requested|\$\{next\}/.test(m)).map(fill);
  assert.equal(lines.length, 4);
  ticket(repo, 2, lines.sort((a, b) => ['gate', 'changes', 'approved', '→'].findIndex(w => a.includes(w)) - ['gate', 'changes', 'approved', '→'].findIndex(w => b.includes(w)))
    .map((m, i) => `10:0${i * 2} ${m}`), { status: 'plan' });
  const u = one(repo, '2');
  assert.deepEqual([u.waits, u.changesRequested, u.stages.plan.entries], [{ design: 2 }, 1, 1]);
  const stalled = written.find(m => m.includes('switched off')).replace('${state.strikes}', '3').replace('${t.meta.status}', 'design');
  ticket(repo, 3, ['10:00 proposal → design', `10:01 ${stalled}`, `10:02 ${written.find(m => m.startsWith('withdrawn')).replace('${oneLine}', 'x')}`], { status: 'withdrawn' });
  const w = one(repo, '3');
  assert.deepEqual([w.autopilotStalls, w.outcome, w.stages.design.minutes], [{ design: 1 }, 'withdrawn', 2]);
});

test('a failed run before the move to verify is still the cause of a reopen (SPEC-0160 AC-5)', () => {
  const repo = repoWith();
  // The full run used to be the last task of implement.
  ticket(repo, 1, ['10:00 plan → implement', '10:10 verify run: fail', '10:11 implement → verify', '10:12 reopened at implement: two suites could not start',
    '10:20 implement → verify', '10:21 reopened at implement: a gap']);
  assert.deepEqual(one(repo).reopens, { review: 0, 'failed-verify': 1, 'requested-changes': 0, other: 1 });
});

test('a block during an approval wait does not end the wait (SPEC-0160 AC-2)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 proposal → design', '10:05 design gate passed; awaiting human approval', '10:10 blocked: x', '10:15 unblocked → design', '12:15 design approved by A',
    '12:16 design → plan']);
  let t = one(repo, '1');
  assert.deepEqual([t.waits, t.blockedMinutes, t.stages.design.minutes], [{ design: 125 }, 5, 6]);
  // Approved while blocked: the block goes on, the wait does not.
  ticket(repo, 2, ['10:00 proposal → design', '10:05 design gate passed; awaiting human approval', '10:10 blocked: x', '10:12 design approved by A', '10:20 unblocked → design',
    '10:23 design → plan']);
  t = one(repo, '2');
  assert.deepEqual([t.waits, t.blockedMinutes, t.stages.design.minutes], [{ design: 5 }, 10, 8]);
  // An early approval of another stage moves no clock.
  ticket(repo, 3, ['10:00 set modules = app', '10:01 design approved by A', '10:09 proposal → design', '10:10 design → plan']);
  assert.deepEqual([one(repo, '3').stages.proposal.minutes, one(repo, '3').stages.design.minutes], [9, 1]);
});

test('time spent at done is not lead time (SPEC-0160 AC-1)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:00 implement → verify', '10:10 verify → done', '20:00 reopened at implement: a gap', '20:05 implement → verify', '20:06 verify → done']);
  const t = one(repo);
  assert.deepEqual([t.leadMinutes, t.stages.verify.minutes, t.stages.implement.minutes], [16, 11, 5]);
});

test('notes and long reasons do not disturb the figures (SPEC-0160 AC-9)', () => {
  const repo = repoWith();
  ticket(repo, 1, ['10:10 set modules = app', '10:05 proposal → design', '10:20 design → plan']);
  assert.equal(one(repo, '1').timed, false, 'out of order from the first line on');
  ticket(repo, 2, ['10:00 plan → implement', '10:05 red → green', '10:30 implement → verify']);
  assert.equal(one(repo, '2').stages.implement.minutes, 30);
  // The engine writes the line breaks of a reason as they are.
  ticket(repo, 3, ['10:00 plan → implement', '10:05 blocked: needs input\n## Options\n- a\n- b', '10:09 unblocked → implement', '10:10 reopened at design: three findings\n- from the review']);
  const t = one(repo, '3');
  assert.deepEqual(t.blocks, [{ class: 'other', minutes: 4, reason: 'needs input ## Options - a - b' }]);
  assert.equal(t.reopens.review, 1);
});

test('the first keyword of a reason names the class of a block (SPEC-0160 AC-3)', () => {
  const repo = repoWith();
  const reasons = ['Docker is not running; the session ended in the middle of the run', 'Decision needed (review finding 1)', 'Design ready for review by the maintainer',
    'design ready for human review', 'Design passed its gate; held for the requester to review design.md', 'the maintainer has to edit a file'];
  ticket(repo, 1, reasons.flatMap((r, i) => [`10:${i}0 blocked: ${r}`, `10:${i}1 unblocked → design`]));
  assert.deepEqual(one(repo).blocks.map(b => b.class), ['environment', 'decision', 'review', 'review', 'review', 'decision']);
});

test('the text form puts each figure in its place (SPEC-0160 AC-8)', () => {
  const repo = repoWith();
  ticket(repo, 1, WAITS, { commands: [{ module: 'app', command: 'test', exitCode: 0, seconds: 641 }, { module: 'app', command: 'test', exitCode: 0, seconds: 9 }] });
  ticket(repo, 2, ['10:00 implement → verify', '10:10 verify run: fail', '10:11 reopened at implement: x', '10:12 blocked: Docker', '10:15 unblocked → implement'], { status: 'implement' });
  const { out } = spec(repo, 'stats', '--tickets');
  for (const re of [/^  ticket lead time +1 +45 +45 +0$/m, /^  design +1 +3 +3 +0$/m, /^  awaiting approval +2 +0 +22 +0$/m, /^  blocked +2 +0 +3 +0$/m,
    /^Verify runs: 1, failed 1\. Tickets with a failed run: 50%$/m, /^Reopens: 1\. Tickets with a reopen: 50%\n  review 0, failed-verify 1, requested-changes 0, other 0$/m,
    /^Blocks: 1\n  review 0, session 0, environment 1, decision 0, other 0$/m, /^  app +test +2 +9 +641$/m,
    /^  SPEC-0001 +done +45 +2 +3 +1 +12 +5 +22 +0 +0 +0 +0$/m, /^  SPEC-0002 +open +- +0 +0 +0 +1 +11 +0 +3 +1 +1 +1$/m]) assert.match(out, re);
});
