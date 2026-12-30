// Checks that the spec workflow's Claude Code hooks are registered and behave (SPEC-0081).
//
//   node --test tools/spec-hooks/check-hooks.test.mjs   (from the repository root, Node 22+)
//
// The command lines are read from .claude/settings.json, so this proves what Claude Code will
// actually run. They are run through Git Bash, as Claude Code runs hook commands on Windows.
// Read-only PreToolUse cases use the real repository; cases that depend on ticket state, or that
// write it (the Stop hook), use a fixture holding a byte-for-byte copy of specs/tools/spec.mjs.

import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync, execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const SETTINGS = path.join(ROOT, '.claude', 'settings.json');
const REFERENCE = path.join(ROOT, 'specs', 'tools', 'settings-hooks.json');
// The permission settings.json held before SPEC-0081, which the merge must keep.
const PREVIOUS_ALLOW = ['Bash(curl:*)'];
const PREVIOUS_KEYS = ['permissions'];

const readJson = (file) => JSON.parse(fs.readFileSync(file, 'utf8'));

/** Git for Windows' bash (not WSL's), or plain bash elsewhere; CLAUDE_CODE_GIT_BASH_PATH wins. */
function bashPath() {
  if (process.env.CLAUDE_CODE_GIT_BASH_PATH) return process.env.CLAUDE_CODE_GIT_BASH_PATH;
  if (process.platform !== 'win32') return 'bash';
  // git --exec-path is <git root>/mingw64/libexec/git-core (or similar): three levels up is the root.
  const execPath = execFileSync('git', ['--exec-path'], { encoding: 'utf8' }).trim();
  const gitRoot = path.resolve(execPath, '..', '..', '..');
  for (const candidate of [path.join(gitRoot, 'bin', 'bash.exe'), path.join(gitRoot, 'usr', 'bin', 'bash.exe')]) {
    if (fs.existsSync(candidate)) return candidate;
  }
  throw new Error(`Git Bash not found under ${gitRoot}; set CLAUDE_CODE_GIT_BASH_PATH`);
}
const BASH = bashPath();

/** The command of the single hook registered for an event in .claude/settings.json. */
function registeredCommand(event) {
  const entries = readJson(SETTINGS).hooks?.[event];
  assert.ok(Array.isArray(entries) && entries.length > 0, `.claude/settings.json registers no ${event} hook`);
  const command = entries[0].hooks?.[0]?.command;
  assert.equal(typeof command, 'string', `${event} hook has no command`);
  return command;
}

/** Runs a registered hook command through bash, as Claude Code does, with a JSON payload on stdin. */
function runHook(event, projectDir, payload, env = {}) {
  const r = spawnSync(BASH, ['-c', registeredCommand(event)], {
    cwd: projectDir,
    env: { ...process.env, CLAUDE_PROJECT_DIR: projectDir, ...env },
    input: JSON.stringify(payload),
    encoding: 'utf8',
  });
  if (r.error) throw r.error;
  return { status: r.status, stdout: r.stdout, stderr: r.stderr };
}

const edit = (file) => ({ hook_event_name: 'PreToolUse', tool_name: 'Edit', tool_input: { file_path: file, old_string: 'a', new_string: 'b' } });
const bash = (command) => ({ hook_event_name: 'PreToolUse', tool_name: 'Bash', tool_input: { command } });

// --- fixture: a repository root holding only what spec.mjs reads, with one ticket --------------

const fixtures = [];
after(() => fixtures.forEach((dir) => fs.rmSync(dir, { recursive: true, force: true })));

function fixture({ status, autopilot, awaiting = '' }) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'spec-hooks-'));
  fixtures.push(dir);
  fs.mkdirSync(path.join(dir, 'specs', 'tools'), { recursive: true });
  fs.copyFileSync(path.join(ROOT, 'specs', 'tools', 'spec.mjs'), path.join(dir, 'specs', 'tools', 'spec.mjs'));
  fs.copyFileSync(path.join(ROOT, 'specs', 'config.json'), path.join(dir, 'specs', 'config.json'));
  const ticketDir = path.join(dir, 'specs', 'changes', 'SPEC-9999-fixture');
  fs.mkdirSync(ticketDir, { recursive: true });
  fs.writeFileSync(path.join(ticketDir, 'ticket.md'), [
    '---',
    'id: SPEC-9999',
    'title: Fixture ticket',
    'type: chore',
    `status: ${status}`,
    `awaiting:${awaiting ? ' ' + awaiting : ''}`,
    `autopilot: ${autopilot}`,
    'modules: []',
    'approvals: []',
    'owner: test',
    'created: 2026-11-29',
    'blocked_from:',
    'blocked_reason:',
    '---',
    '',
    '# SPEC-9999 — Fixture ticket',
    '',
    '## Goal',
    '',
    'Fixture.',
    '',
    '## Log',
    '',
    '- 2026-11-29 created',
    '',
  ].join('\n'));
  return dir;
}

// --- AC-1 ------------------------------------------------------------------------------------

test('settings.json registers the reference hooks and keeps existing permissions', () => {
  const settings = readJson(SETTINGS); // throws if not valid JSON
  const reference = readJson(REFERENCE);
  // SessionStart belongs to oms alone (SPEC-0187); every other event is the shared block.
  const { SessionStart, ...shared } = settings.hooks;
  assert.deepEqual(shared, reference.hooks, 'hooks must equal specs/tools/settings-hooks.json');
  assert.equal(reference.hooks.SessionStart, undefined, 'the shared block has no SessionStart hook');
  for (const entry of [...reference.permissions.allow, ...PREVIOUS_ALLOW]) {
    assert.ok(settings.permissions?.allow?.includes(entry), `permissions.allow lacks ${entry}`);
  }
  assert.deepEqual(Object.keys(settings).sort(), [...PREVIOUS_KEYS, 'hooks'].sort(), 'no other top-level keys added or removed');
});

// --- AC-2 to AC-4: the real repository ---------------------------------------------------------

test('pre-tool denies editing a ticket.md', () => {
  const ticket = path.join(ROOT, 'specs', 'changes', 'SPEC-0081-activate-the-spec-workflow-hooks', 'ticket.md');
  const r = runHook('PreToolUse', ROOT, edit(ticket));
  assert.equal(r.status, 2);
  assert.match(r.stderr, /ticket\.md belongs to the requester/);
});

test('pre-tool denies spec approve and spec withdraw', () => {
  const approve = runHook('PreToolUse', ROOT, bash('node specs/tools/spec.mjs approve SPEC-0081'));
  assert.equal(approve.status, 2);
  assert.match(approve.stderr, /Approvals are a human gate/);
  const withdraw = runHook('PreToolUse', ROOT, bash('node specs/tools/spec.mjs withdraw SPEC-0081 x'));
  assert.equal(withdraw.status, 2);
  assert.match(withdraw.stderr, /Withdrawing a ticket is the requester's decision/);
});

test('pre-tool denies spec request-changes', () => {
  const r = runHook('PreToolUse', ROOT, bash('node specs/tools/spec.mjs request-changes SPEC-0081 x'));
  assert.equal(r.status, 2);
  assert.match(r.stderr, /Requesting changes is the requester's action/);
});

test('pre-tool denies ticking a box and advancing in one line', () => {
  const tick = "sed -i 's/^- \\[ \\] /- [x] /' specs/changes/SPEC-0081-activate-the-spec-workflow-hooks/tasks.md";
  const r = runHook('PreToolUse', ROOT, bash(`${tick} && node specs/tools/spec.mjs advance SPEC-0081`));
  assert.equal(r.status, 2);
  assert.match(r.stderr, /ticks a box in tasks\.md and runs `spec advance`/);
  assert.equal(runHook('PreToolUse', ROOT, bash(tick)).status, 0);
});

test('pre-tool allows an unguarded edit', () => {
  const r = runHook('PreToolUse', ROOT, edit(path.join(ROOT, 'README.md')));
  assert.equal(r.status, 0);
  assert.equal(r.stderr, '');
});

// --- AC-5, AC-6: ticket state from a fixture ---------------------------------------------------

test('pre-tool blocks code edits before the plan gate on autopilot', () => {
  const dir = fixture({ status: 'design', autopilot: true });
  const r = runHook('PreToolUse', dir, edit(path.join(dir, 'oms-core', 'X.java')));
  assert.equal(r.status, 2);
  assert.match(r.stderr, /implementation edits are blocked until the plan gate passes/);
});

test('stop blocks an unfinished autopilot ticket and allows otherwise', () => {
  const running = fixture({ status: 'implement', autopilot: true });
  const blocked = runHook('Stop', running, { hook_event_name: 'Stop', stop_hook_active: false });
  assert.equal(blocked.status, 2);
  assert.match(blocked.stderr, /Autopilot:/);
  assert.match(blocked.stderr, /SPEC-9999/);

  const idle = fixture({ status: 'implement', autopilot: false });
  const allowed = runHook('Stop', idle, { hook_event_name: 'Stop', stop_hook_active: false });
  assert.equal(allowed.status, 0);
});

test('stop lets an autopilot session end while its ticket awaits approval or is blocked', () => {
  // The cases that keep the Stop hook from trapping a session (proposal, Open Questions).
  for (const state of [{ status: 'proposal', awaiting: 'proposal' }, { status: 'blocked' }, { status: 'done' }]) {
    const dir = fixture({ autopilot: true, ...state });
    const r = runHook('Stop', dir, { hook_event_name: 'Stop', stop_hook_active: false });
    assert.equal(r.status, 0, `Stop must allow ${JSON.stringify(state)}: ${r.stderr}`);
  }
});

// --- SPEC-0187: the nightly at session start ----------------------------------------------------

test('session start reports the nightly (SPEC-0187 AC-4, AC-5)', () => {
  const [entry, ...more] = readJson(SETTINGS).hooks.SessionStart ?? [];
  assert.deepEqual(more, []);
  assert.equal(entry?.matcher, 'startup|resume|clear', 'not after a compaction');
  assert.equal(entry.hooks[0].timeout, 10);

  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'spec-hooks-'));
  fixtures.push(dir);
  const start = (gh) => {
    fs.writeFileSync(path.join(dir, 'gh'), `#!/bin/sh\n${gh}\n`, { mode: 0o755 });
    return runHook('SessionStart', ROOT, { hook_event_name: 'SessionStart', source: 'startup' }, { PATH: `${dir}${path.delimiter}${process.env.PATH}` });
  };
  const nightly = (conclusion) => `case "$2" in
    view) echo '{"jobs":[{"name":"docs","conclusion":"failure","steps":[]}]}';;
    *) echo '[{"databaseId":7,"conclusion":"${conclusion}","createdAt":"2026-12-25T08:30:26Z","headSha":"a9b3babb55","url":"https://github.com/o/r/actions/runs/7"}]';;
  esac`;

  const failed = start(nightly('failure'));
  assert.equal(failed.status, 0);
  assert.match(failed.stdout, /FAILED \(2026-12-25, commit a9b3babb\): docs\.\nhttps:\/\/github\.com\/o\/r\/actions\/runs\/7\n/);
  assert.deepEqual(start(nightly('success')), { status: 0, stdout: '', stderr: '' });
  const signedOut = start('exit 4');
  assert.equal(signedOut.status, 0);
  assert.match(signedOut.stdout, /^The last nightly build could not be read: [^\n]+\n$/);
});
