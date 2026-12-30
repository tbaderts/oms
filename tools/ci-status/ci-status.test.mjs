// Tests for the CI status command (SPEC-0187).
//
//   node --test tools/ci-status/ci-status.test.mjs   (from the repository root, Node 22+)
//
// The logic runs with a stand-in for `gh` and for the clock, so nothing waits or uses the network.
// The process tests start the real script with a shell script named `gh` on the PATH.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync, execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { nightly, push } from './ci-status.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '..', '..');
const SCRIPT = path.join(HERE, 'ci-status.mjs');
const SHA = '3395ec9b00000000000000000000000000000000';

const ok = (value) => ({ status: 0, stdout: JSON.stringify(value), stderr: '' });
const bad = (stderr, status = 1) => ({ status, stdout: '', stderr });
const run = (databaseId, conclusion, more = {}) => ({
  databaseId, conclusion, status: conclusion ? 'completed' : 'in_progress', workflowName: `flow-${databaseId}`,
  url: `https://github.com/o/r/actions/runs/${databaseId}`, ...more,
});
const JOBS = { jobs: [
  { name: 'docs', conclusion: 'failure', steps: [{ name: 'Set up', conclusion: 'success' }, { name: 'Check', conclusion: 'failure' }] },
  { name: 'oms-core', conclusion: 'success', steps: [{ name: 'Build', conclusion: 'success' }] },
  { name: 'oms-ui', conclusion: 'timed_out', steps: [{ name: 'Test', conclusion: 'cancelled' }] },
] };

/** Runs `push` with one answer per `gh run list` call (the last one repeats) and a clock that only sleeping moves. */
async function pushWith(lists, { view = ok(JOBS), ...limits } = {}) {
  const calls = [], lines = [];
  let clock = 0, polls = 0;
  const code = await push(SHA, {
    startLimit: 120, timeLimit: 1800, interval: 15, ...limits,
    gh: (args) => {
      calls.push(args);
      return args[1] === 'view' ? view : lists[Math.min(polls++, lists.length - 1)];
    },
    now: () => clock,
    sleep: async (ms) => { clock += ms; },
    print: (line) => lines.push(line),
  });
  return { code, calls, text: lines.join('\n'), polls, seconds: clock / 1000 };
}

// --- a stand-in `gh` for the process tests ------------------------------------------------------

const folders = [];
after(() => folders.forEach((dir) => fs.rmSync(dir, { recursive: true, force: true })));

/** A folder with only `node`, `git` and, when a script is given, `gh`. */
function binWith(ghScript) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'ci-status-'));
  folders.push(dir);
  fs.symlinkSync(process.execPath, path.join(dir, 'node'));
  fs.symlinkSync(execFileSync('which', ['git'], { encoding: 'utf8' }).trim(), path.join(dir, 'git'));
  if (ghScript) fs.writeFileSync(path.join(dir, 'gh'), `#!/bin/sh\n${ghScript}\n`, { mode: 0o755 });
  return dir;
}
function runScript(args, ghScript) {
  const started = Date.now();
  const r = spawnSync(process.execPath, [SCRIPT, ...args], { cwd: os.tmpdir(), env: { ...process.env, PATH: binWith(ghScript) }, encoding: 'utf8' });
  return { code: r.status, out: r.stdout, err: r.stderr, seconds: (Date.now() - started) / 1000 };
}
const answers = (list, view = JOBS) => `case "$2" in view) echo '${JSON.stringify(view)}';; *) echo '${JSON.stringify(list)}';; esac`;
const SIGNED_OUT = 'echo "To get started with GitHub CLI, please run:  gh auth login" >&2; exit 4';

// --- push ---------------------------------------------------------------------------------------

test('push waits for every run and exits 0 (AC-1)', async () => {
  const r = await pushWith([
    ok([]),
    ok([run(1, '')]),
    ok([run(1, 'success'), run(2, '')]),
    ok([run(1, 'success'), run(2, 'success')]),
  ]);
  assert.equal(r.code, 0);
  assert.equal(r.polls, 4, 'polls until both runs are complete');
  assert.equal(r.seconds, 45, 'one interval between two polls');
  for (const id of [1, 2]) assert.match(r.text, new RegExp(`^passed +flow-${id} +https://github.com/o/r/actions/runs/${id}$`, 'm'));
  assert.match(r.text, /CI passed for 3395ec9b/);
  const list = r.calls[0].join(' ');
  assert.ok(list.includes(`--commit ${SHA}`), 'asks with the full SHA');
  assert.ok(list.includes('--event push'), 'leaves out the nightly of the same commit');
});

test('push names the failed jobs and steps (AC-2)', async () => {
  const failed = run(1, 'failure');
  for (const [what, others] of Object.entries({
    alone: [], 'next to a passed run': [run(2, 'success')], 'next to a cancelled run': [run(2, 'cancelled')], 'next to an unfinished run': [run(2, '')],
  })) {
    const r = await pushWith([ok([...others, failed])]);
    assert.equal(r.code, 1, what);
    assert.match(r.text, /^FAILED +flow-1 +https:\/\/github\.com\/o\/r\/actions\/runs\/1$/m, what);
    assert.match(r.text, /^ {2}docs: Check$/m, what);
    assert.match(r.text, /^ {2}oms-ui$/m, 'a failed job without a failed step');
    assert.ok(!r.text.includes('oms-core'), 'a passed job is not named');
    assert.match(r.text, /^ {2}log: gh run view 1 --log-failed$/m, what);
    assert.match(r.text, /CI failed for 3395ec9b/);
  }
  for (const conclusion of ['timed_out', 'startup_failure']) {
    assert.equal((await pushWith([ok([run(1, conclusion)])])).code, 1, conclusion);
  }
  const unread = await pushWith([ok([failed])], { view: bad('HTTP 502') });
  assert.equal(unread.code, 1, 'still a failure when its jobs cannot be read');
  assert.match(unread.text, /jobs could not be read: HTTP 502/);
});

test('push exits 2 when the result is unknown (AC-3)', async () => {
  const cases = {
    'gh missing': [[{ error: Object.assign(new Error('spawn gh ENOENT'), { code: 'ENOENT' }) }], /gh is not installed/, 1],
    'not signed in': [[bad('To get started with GitHub CLI, please run:  gh auth login', 4)], /gh is not signed in/, 1],
    'three errors in a row': [[ok([run(1, '')]), bad('HTTP 502')], /HTTP 502/, 4],
    'no JSON': [[{ status: 0, stdout: 'oops', stderr: '' }], /unreadable answer/, 3],
    'no run': [[ok([])], /no run .* within 120 s/],
    'time limit': [[ok([run(1, 'success'), run(2, '')])], /not finished after 1800 s/],
    cancelled: [[ok([run(1, 'success'), run(2, 'cancelled')])], /cancelled/, 1],
    'unknown conclusion': [[ok([run(1, 'new_kind')])], /new_kind/, 1],
  };
  for (const [what, [lists, reason, polls]] of Object.entries(cases)) {
    const r = await pushWith(lists);
    assert.equal(r.code, 2, what);
    assert.match(r.text, reason, what);
    assert.ok(!/CI passed/.test(r.text), `${what}: no success`);
    if (polls) assert.equal(r.polls, polls, `${what}: polls`);
  }
  // A time limit below the start limit must not end as a pass without a run.
  for (const lists of [[ok([])], [bad('HTTP 502'), ok([])]]) {
    const r = await pushWith(lists, { timeLimit: 10 });
    assert.equal(r.code, 2);
    assert.match(r.text, /no run started within 10 s/);
  }
  const recovered = await pushWith([bad('HTTP 502'), bad('HTTP 502'), ok([run(1, 'success')])]);
  assert.equal(recovered.code, 0, 'two errors and then an answer');
});

test('push prints no control characters from GitHub', async () => {
  const r = await pushWith([ok([run(1, 'failure', { workflowName: 'a\u001b[31mb\nc' })])]);
  assert.ok(!/[\u0000-\u0009\u000b-\u001f\u007f-\u009f]/.test(r.text));
  assert.match(r.text, /^FAILED +a.*b.*c +https/m, 'on one line');
});

test('the script also runs through a symlinked folder (AC-3, AC-5)', () => {
  const link = path.join(binWith(), 'repo');
  fs.symlinkSync(ROOT, link);
  const r = spawnSync(process.execPath, [path.join(link, 'tools/ci-status/ci-status.mjs'), 'bogus'], { encoding: 'utf8' });
  assert.equal(r.status, 2);
  assert.match(r.stderr, /Usage/);
});

test('push as a process: exit codes, missing gh, unknown commit, wrong arguments (AC-1, AC-2, AC-3)', () => {
  const passed = runScript(['push'], answers([run(1, 'success')]));
  assert.equal(passed.code, 0, passed.out + passed.err);
  assert.match(passed.out, /CI passed/);
  assert.equal(runScript(['push', 'HEAD'], answers([run(1, 'failure')])).code, 1);
  const missing = runScript(['push']);
  assert.equal(missing.code, 2);
  assert.match(missing.out, /gh is not installed/);
  assert.equal(runScript(['push'], SIGNED_OUT).code, 2);
  const unknown = runScript(['push', 'no-such-commit'], answers([run(1, 'success')]));
  assert.equal(unknown.code, 2);
  assert.match(unknown.out, /no-such-commit is not a commit/);
  for (const args of [[], ['pull'], ['push', '--time-limit', 'x'], ['push', '--time-limit', '0'], ['push', '--unknown'], ['push', 'HEAD', 'HEAD'], ['push', '--time-limit']]) {
    const r = runScript(args, answers([run(1, 'success')]));
    assert.equal(r.code, 2, args.join(' '));
    assert.match(r.err, /Usage/, args.join(' '));
  }
});

// --- nightly ------------------------------------------------------------------------------------

const NIGHTLY = run(7, 'failure', { workflowName: 'build', createdAt: '2026-12-25T08:30:26Z', headSha: 'a9b3babb5547dd07a70c0595bc78e8f406aa00db' });

function nightlyWith(list, { hook = false, view = ok(JOBS) } = {}) {
  const calls = [], lines = [];
  const code = nightly({ hook, gh: (args) => { calls.push(args); return args[1] === 'view' ? view : list; }, print: (line) => lines.push(line) });
  return { code, calls, text: lines.join('\n') };
}

test('nightly hook reports a failure and is silent on success (AC-4)', () => {
  const failed = nightlyWith(ok([NIGHTLY]), { hook: true });
  assert.equal(failed.code, 0, 'the hook never fails the session');
  assert.match(failed.text, /last nightly build of main FAILED \(2026-12-25, commit a9b3babb\): docs, oms-ui\./);
  assert.ok(failed.text.includes(NIGHTLY.url));
  assert.match(failed.text, /Tell the maintainer/);
  const asked = failed.calls[0].join(' ');
  for (const part of ['--workflow build.yml', '--event schedule', '--branch main', '--status completed', '--limit 1']) assert.ok(asked.includes(part), part);

  assert.deepEqual(nightlyWith(ok([{ ...NIGHTLY, conclusion: 'success' }]), { hook: true }).text, '');
  const unread = nightlyWith(ok([NIGHTLY]), { hook: true, view: bad('HTTP 502') });
  assert.match(unread.text, /FAILED .*jobs could not be read: HTTP 502/, 'the failure is reported without its jobs');
});

test('nightly without --hook tells the result by its exit code (AC-4)', () => {
  assert.equal(nightlyWith(ok([NIGHTLY])).code, 1);
  const passed = nightlyWith(ok([{ ...NIGHTLY, conclusion: 'success' }]));
  assert.equal(passed.code, 0);
  assert.match(passed.text, /last nightly build of main passed \(2026-12-25/);
  for (const [answer, reason] of [[ok([]), /no completed nightly/], [bad('HTTP 502'), /HTTP 502/], [ok([{ ...NIGHTLY, conclusion: 'cancelled' }]), /cancelled/]]) {
    const r = nightlyWith(answer);
    assert.equal(r.code, 2);
    assert.match(r.text, reason);
    assert.match(nightlyWith(answer, { hook: true }).text, /^The last nightly build could not be read: [^\n]+\.$/, 'one line in the hook');
  }
});

test('nightly hook never fails a session (AC-5)', () => {
  const cases = {
    missing: [undefined, /gh is not installed/],
    'signed out': [SIGNED_OUT, /gh is not signed in/],
    hanging: ['exec node -e "setTimeout(() => {}, 30000)"', /gh did not answer in time/],
    'hanging at the jobs': [`case "$2" in view) exec node -e "setTimeout(() => {}, 30000)";; *) echo '${JSON.stringify([NIGHTLY])}';; esac`, /FAILED .*jobs could not be read/],
  };
  for (const [what, [gh, reason]] of Object.entries(cases)) {
    const r = runScript(['nightly', '--hook'], gh);
    assert.equal(r.code, 0, what);
    assert.match(r.out, reason, what);
    assert.equal(r.err, '', what);
    assert.ok(r.seconds < 10, `${what}: ${r.seconds} s`);
    if (!what.includes('jobs')) assert.equal(r.out.trim().split('\n').length, 1, `${what}: one line`);
  }
  const wrong = runScript(['nightly', '--hok'], answers([NIGHTLY]));
  assert.equal(wrong.code, 2);
  assert.match(wrong.err, /Usage/);
});

// --- the documents ------------------------------------------------------------------------------

/** The text of a `## ` section of a Markdown file, on one line. */
function section(file, title) {
  const text = fs.readFileSync(path.join(ROOT, file), 'utf8').split(/^## /m).find((s) => s.startsWith(`${title}\n`));
  assert.ok(text, `${file} has no section "${title}"`);
  return text.replace(/\s+/g, ' ');
}

test('CLAUDE.md tells how to check a push (AC-8)', () => {
  const text = section('CLAUDE.md', 'Git Workflow');
  const command = /`node (\S+) push <commit>`/.exec(text);
  assert.ok(command, 'names the command');
  assert.equal(path.resolve(ROOT, command[1]), SCRIPT, 'and the script is this one');
  assert.match(text, /After each push/);
  assert.match(text, /do not start the next ticket before it exits 0/);
  assert.match(text, /Exit 1, caused by your push:/);
  assert.match(text, /exit 2 \(no result\)/);
});

test('the CI page describes the check and no longer lists the closed gaps (AC-9)', () => {
  const page = 'oms-knowledge-base/delivery/ci-cd.md';
  const text = section(page, 'After a push');
  assert.ok(text.includes('node tools/ci-status/ci-status.mjs push'), 'the command');
  assert.match(text, /session starts/, 'the check at session start');
  const jobs = section(page, 'Build workflow jobs');
  for (const check of ['`npm test` and `npm run lint`', '`check-kb-refs`']) assert.ok(jobs.includes(check), check);
  const gaps = section(page, 'Known gaps');
  assert.ok(!/lint|okf-check|check-kb-refs/.test(gaps));
});
