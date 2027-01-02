// Tests for the project-neutral spec CLI (SPEC-0086): ticket id prefixes, hook rules from config,
// `install` / `install --check`, generic skills, and the installed copies in the sibling repositories.
// Run with `node --test` in specs/tools (the `spec-tooling` module's verify command).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const TOOLS = path.dirname(fileURLToPath(import.meta.url));
const SPECS = path.dirname(TOOLS);
const OMS = path.dirname(SPECS);
const SPEC_MJS = path.join(TOOLS, 'spec.mjs');
const WORKSPACE = path.dirname(OMS);

const tmpDirs = [];
process.on('exit', () => tmpDirs.forEach(d => fs.rmSync(d, { recursive: true, force: true })));

function git(cwd, ...args) {
  const r = spawnSync('git', args, { cwd, encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')}: ${r.stderr}`);
  return r.stdout;
}

/** A fresh git repository in the temp dir. */
function gitRepo() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'spec-test-'));
  tmpDirs.push(dir);
  git(dir, 'init', '-q', '-b', 'main');
  git(dir, 'config', 'user.name', 'Spec Test');
  git(dir, 'config', 'user.email', 'spec-test@example.invalid');
  return dir;
}

/** Runs a repository's own copy of the CLI there. */
function spec(repo, args, input) {
  const r = spawnSync(process.execPath, [path.join(repo, 'specs', 'tools', 'spec.mjs'), ...args], { cwd: repo, encoding: 'utf8', input });
  return { code: r.status, out: r.stdout, err: r.stderr };
}

/** Runs oms's own CLI (the engine source) from the oms checkout. */
function omsSpec(args) {
  const r = spawnSync(process.execPath, [SPEC_MJS, ...args], { cwd: OMS, encoding: 'utf8' });
  return { code: r.status, out: r.stdout, err: r.stderr };
}

/** A repository with `specs/` holding the given engine source and config, plus oms's templates and policies. */
function repoWith({ engine, config, copyTickets = false }) {
  const repo = gitRepo();
  fs.mkdirSync(path.join(repo, 'specs', 'tools'), { recursive: true });
  fs.writeFileSync(path.join(repo, 'specs', 'tools', 'spec.mjs'), engine);
  fs.writeFileSync(path.join(repo, 'specs', 'config.json'), typeof config === 'string' ? config : JSON.stringify(config, null, 2));
  for (const dir of ['templates', 'policies', ...(copyTickets ? ['changes', 'archive'] : [])]) {
    fs.cpSync(path.join(SPECS, dir), path.join(repo, 'specs', dir), { recursive: true });
  }
  fs.mkdirSync(path.join(repo, 'specs', 'changes'), { recursive: true });
  return repo;
}

const NEW_ENGINE = () => fs.readFileSync(SPEC_MJS, 'utf8');
const OLD_ENGINE = () => git(OMS, 'show', 'HEAD:specs/tools/spec.mjs');
const OLD_CONFIG = () => git(OMS, 'show', 'HEAD:specs/config.json');
const NEW_CONFIG = () => fs.readFileSync(path.join(SPECS, 'config.json'), 'utf8');
const baseConfig = (extra) => ({ ...JSON.parse(NEW_CONFIG()), hooks: { deny: [] }, modules: { app: { verify: [] } }, ...extra });

const hookInput = (file) => JSON.stringify({ tool_input: { file_path: file } });

// --- AC-1: ticket id prefix -----------------------------------------------------------------

test('new uses idPrefix (SPEC-0086 AC-1)', () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig({ project: 'Cockpit', idPrefix: 'DC' }) });
  const first = spec(repo, ['new', 'First thing', '--type', 'feature', '--modules', 'app']);
  assert.equal(first.code, 0, first.err);
  assert.match(first.out, /Created DC-0001 in specs\/changes\/DC-0001-first-thing/);
  assert.match(spec(repo, ['new', 'Second', '--modules', 'app']).out, /Created DC-0002/);
  assert.match(spec(repo, ['status', '1']).out, /^DC-0001 — First thing/);
  assert.match(spec(repo, ['status', 'DC-0002']).out, /^DC-0002 — Second/);
  assert.match(spec(repo, ['list']).out, /DC-0001[\s\S]*DC-0002/);
  assert.match(spec(repo, ['help']).out, /^Cockpit spec workflow/);
});

test('an invalid idPrefix is refused (SPEC-0086 AC-1)', () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig({ idPrefix: 'dc-1' }) });
  const r = spec(repo, ['list']);
  assert.equal(r.code, 1);
  assert.match(r.err, /idPrefix must be/);
});

test('oms config keeps SPEC ids and an unchanged list (SPEC-0086 AC-1)', () => {
  const before = repoWith({ engine: OLD_ENGINE(), config: OLD_CONFIG(), copyTickets: true });
  const after = repoWith({ engine: NEW_ENGINE(), config: NEW_CONFIG(), copyTickets: true });
  const listed = (repo) => {
    const r = spec(repo, ['list', '--all', '--json']);
    assert.equal(r.code, 0, r.err);
    return JSON.parse(r.out);
  };
  // SPEC-0153 added `changesRequested` to each ticket (null unless feedback is outstanding); the
  // rest of the listing must be what the committed engine prints.
  // SPEC-0157 added `autopilotSession` (null unless a session drives the ticket on autopilot).
  // SPEC-0154 added `verify` (null unless the ticket has a progress file).
  const withoutFeedback = (l) => ({ ...l, tickets: l.tickets.map(({ changesRequested, autopilotSession, verify, ...rest }) => rest) });
  const now = listed(after);
  // Null exactly when the ticket has no feedback outstanding: a live ticket may have some (review).
  now.tickets.forEach(t => assert.equal(t.changesRequested === null, !t.meta.changes_requested_stage, t.id));
  // A live ticket may be on autopilot with an owner; one that is off or done never has one.
  now.tickets.forEach(t => assert.ok(t.autopilotSession === null || (typeof t.autopilotSession === 'string' && t.meta.autopilot === true && t.meta.status !== 'done'), t.id));
  now.tickets.forEach(t => assert.ok(t.verify === null || ['running', 'interrupted', 'passed', 'failed', 'none'].includes(t.verify.state), t.id));
  assert.deepEqual(withoutFeedback(now), withoutFeedback(listed(before)));
  // oms states no idPrefix: the SPEC default applies (review)
  assert.equal(JSON.parse(NEW_CONFIG()).idPrefix, undefined);
  const next = spec(after, ['new', 'Next one', '--modules', 'oms-core']);
  assert.match(next.out, /Created SPEC-\d{4}/);
  assert.match(spec(after, ['help']).out, /^OMS spec workflow/);
});

// --- AC-2: hook rules -----------------------------------------------------------------------

const OMS_PATHS = [
  'oms-core/build/generated/src/main/java/X.java',
  'oms-core/src/main/openapi/extra.yml',
  'oms-streaming-service/src/main/avro/x.avsc',
  'oms-contracts/src/main/openapi/schema.yml',
  'oms-core/src/main/java/A.java',
  'oms-knowledge-base/index.md',
  'specs/changes/SPEC-0001-x/ticket.md',
  'specs/changes/SPEC-0001-x/evidence/last-run.json',
];

test('OMS hook rules come from config and deny as before (SPEC-0086 AC-2)', () => {
  const before = repoWith({ engine: OLD_ENGINE(), config: OLD_CONFIG() });
  const after = repoWith({ engine: NEW_ENGINE(), config: NEW_CONFIG() });
  const decisions = (repo) => OMS_PATHS.map((p) => {
    const r = spec(repo, ['hook', 'pre-tool'], hookInput(p));
    return [p, r.code, r.err.trim()];
  });
  // SPEC-0154 reworded the evidence/ denial (spec step writes there too); a no-op once committed.
  const old = decisions(before).map(([p, code, err]) => [p, code,
    err.replace('evidence/ is written only by `spec verify`.', 'evidence/ is written only by the spec CLI (`spec verify`, and `spec step` for the progress).')]);
  assert.deepEqual(decisions(after), old);
  // and they really are denials with the P-03/P-01 messages
  assert.equal(old[0][1], 2);
  assert.match(old[0][2], /^\[P-03\] oms-core\/build\/generated\/.* is generated/);
  assert.match(old[1][2], /^\[P-01\] Contracts live only in oms-contracts/);
  assert.equal(old[3][1], 0);

  // the early rule, with an autopilot ticket before its plan gate
  for (const repo of [before, after]) {
    assert.equal(spec(repo, ['new', 'Early', '--modules', 'oms-core']).code, 0);
    assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  }
  const early = (repo, p) => spec(repo, ['hook', 'pre-tool'], hookInput(p));
  for (const p of ['oms-core/src/main/java/A.java', 'oms-knowledge-base/index.md']) {
    const o = early(before, p), n = early(after, p);
    assert.deepEqual([n.code, n.err.trim()], [o.code, o.err.trim()]);
  }
  assert.match(early(after, 'oms-core/src/main/java/A.java').err, /^SPEC-0001 is in the proposal stage on autopilot, so implementation edits are blocked/);
});

test('a repo without hook rules allows those edits (SPEC-0086 AC-2)', () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig({ idPrefix: 'DC' }) });
  for (const p of OMS_PATHS.slice(0, 6)) assert.equal(spec(repo, ['hook', 'pre-tool'], hookInput(p)).code, 0, p);
});

test('process rules hold everywhere (SPEC-0086 AC-2)', () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig({ idPrefix: 'DC' }) });
  for (const p of ['specs/changes/DC-0001-x/ticket.md', 'specs/archive/DC-0001-x/evidence/last-run.json']) {
    assert.equal(spec(repo, ['hook', 'pre-tool'], hookInput(p)).code, 2, p);
  }
  assert.equal(spec(repo, ['new', 'Auto', '--modules', 'app']).code, 0);
  assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  const tooling = spec(repo, ['hook', 'pre-tool'], hookInput('specs/config.json'));
  assert.equal(tooling.code, 2);
  assert.match(tooling.err, /cannot change while DC-0001 is on autopilot/);
  const approve = spec(repo, ['hook', 'pre-tool'], JSON.stringify({ tool_input: { command: 'node specs/tools/spec.mjs approve DC-0001' } }));
  assert.equal(approve.code, 2);
});

// --- AC-3: install / install --check --------------------------------------------------------

test('install copies the engine and starter files once (SPEC-0086 AC-3)', () => {
  const target = gitRepo();
  const r = omsSpec(['install', target, '--prefix', 'DC', '--project', 'Developer Cockpit']);
  assert.equal(r.code, 0, r.err);
  for (const f of ['specs/tools/spec.mjs', 'specs/tools/settings-hooks.json', 'specs/templates/proposal.md',
    '.claude/skills/spec-run/SKILL.md', '.claude/agents/spec-reviewer.md', '.claude/settings.json',
    'specs/config.json', 'specs/policies/architecture-policies.md', 'specs/policies/rules.json',
    'specs/project.md', 'specs/README.md', 'specs/tools/.spec-tooling']) {
    assert.ok(fs.existsSync(path.join(target, f)), f);
  }
  const config = JSON.parse(fs.readFileSync(path.join(target, 'specs/config.json'), 'utf8'));
  assert.equal(config.idPrefix, 'DC');
  assert.equal(config.project, 'Developer Cockpit');
  assert.deepEqual(config.hooks, { deny: [] });
  // the installed CLI works there, and its policies parse
  assert.equal(spec(target, ['list']).code, 0);
  const settings = JSON.parse(fs.readFileSync(path.join(target, '.claude/settings.json'), 'utf8'));
  assert.ok(settings.permissions.allow.includes('Bash(node specs/tools/spec.mjs:*)'));
  assert.match(JSON.stringify(settings.hooks.PreToolUse), /hook pre-tool/);
  assert.match(JSON.stringify(settings.hooks.Stop), /hook stop/);
  // the stamp names the source commit, marked dirty when the engine has uncommitted changes (review)
  // The same files the engine stamps from (engineFiles), not the whole folders: an uncommitted file
  // of this repository's own next to the engine (e.g. ci-workflow.test.mjs) is not engine drift.
  const dirty = git(OMS, 'status', '--porcelain', '--', 'specs/tools/spec.mjs', 'specs/tools/settings-hooks.json',
    'specs/templates/*.md', '.claude/skills/spec-*/SKILL.md', '.claude/agents/spec-reviewer.md').trim() !== '';
  const stamp = fs.readFileSync(path.join(target, 'specs/tools/.spec-tooling'), 'utf8');
  assert.match(stamp, dirty ? /^installed from \S+ [0-9a-f]+-dirty on \d{4}-\d{2}-\d{2}/ : /^installed from \S+ [0-9a-f]+ on \d{4}-\d{2}-\d{2}/);
});

test('install keeps an existing config, policies and settings keys (SPEC-0086 AC-3)', () => {
  const target = gitRepo();
  assert.equal(omsSpec(['install', target, '--prefix', 'KS']).code, 0);
  const own = { config: path.join(target, 'specs/config.json'), policies: path.join(target, 'specs/policies/architecture-policies.md'), settings: path.join(target, '.claude/settings.json') };
  const config = JSON.parse(fs.readFileSync(own.config, 'utf8'));
  config.modules = { 'kb-explorer': { cwd: 'kb-explorer', verify: ['npm test'] } };
  fs.writeFileSync(own.config, JSON.stringify(config));
  fs.writeFileSync(own.policies, '# Own\n\n### P-01 — Own rule\n');
  const settings = JSON.parse(fs.readFileSync(own.settings, 'utf8'));
  settings.env = { KEEP: '1' };
  settings.permissions.allow.push('Bash(npm test:*)');
  fs.writeFileSync(own.settings, JSON.stringify(settings));

  assert.equal(omsSpec(['install', target, '--prefix', 'XX']).code, 0);

  assert.deepEqual(JSON.parse(fs.readFileSync(own.config, 'utf8')).modules, config.modules);
  assert.equal(JSON.parse(fs.readFileSync(own.config, 'utf8')).idPrefix, 'KS');
  assert.equal(fs.readFileSync(own.policies, 'utf8'), '# Own\n\n### P-01 — Own rule\n');
  const merged = JSON.parse(fs.readFileSync(own.settings, 'utf8'));
  assert.deepEqual(merged.env, { KEEP: '1' });
  assert.ok(merged.permissions.allow.includes('Bash(npm test:*)'));
  // the spec hooks are there once, not twice
  assert.equal(merged.hooks.PreToolUse.filter(e => JSON.stringify(e).includes('hook pre-tool')).length, 1);
});

test('install --check reports drift (SPEC-0086 AC-3)', () => {
  const target = gitRepo();
  assert.equal(omsSpec(['install', target]).code, 0);
  const ok = omsSpec(['install', target, '--check']);
  assert.equal(ok.code, 0, ok.out + ok.err);
  assert.match(ok.out, /up to date/);
  // line endings alone are not drift
  const engine = path.join(target, 'specs/tools/spec.mjs');
  fs.writeFileSync(engine, fs.readFileSync(engine, 'utf8').replace(/\n/g, '\r\n'));
  assert.equal(omsSpec(['install', target, '--check']).code, 0);
  fs.appendFileSync(engine, '// local change\n');
  const drift = omsSpec(['install', target, '--check']);
  assert.equal(drift.code, 1);
  assert.match(drift.out, /specs\/tools\/spec\.mjs/);
});

// The files the engine writes for one checkout only (SPEC-0167).
const IGNORED = ['specs/*/*/.autopilot.json', 'specs/*/*/evidence/progress.json', 'specs/*/*/evidence/*.log'];
const gitignoreOf = repo => path.join(repo, '.gitignore');
const linesOf = repo => fs.readFileSync(gitignoreOf(repo), 'utf8').split(/\r?\n/);

test("install ignores the engine's local files (SPEC-0167 AC-1)", () => {
  const target = gitRepo();
  const r = omsSpec(['install', target]);
  assert.equal(r.code, 0, r.err);
  assert.match(r.out, /^ {2}\.gitignore$/m, 'listed with the written files');
  assert.equal(fs.readFileSync(gitignoreOf(target), 'utf8'), IGNORED.map(l => `${l}\n`).join(''));
  const ticket = path.join(target, 'specs', 'changes', 'SPEC-0001-x');
  fs.mkdirSync(path.join(ticket, 'evidence'), { recursive: true });
  for (const f of ['ticket.md', '.autopilot.json', 'evidence/progress.json', 'evidence/app-1.log', 'evidence/last-run.json']) fs.writeFileSync(path.join(ticket, f), 'x');
  const listed = git(target, 'status', '--porcelain', '-uall').split('\n').filter(l => l.includes('SPEC-0001')).map(l => l.split('SPEC-0001-x/')[1]).sort();
  assert.deepEqual(listed, ['evidence/last-run.json', 'ticket.md']);
});

test('install keeps what .gitignore holds (SPEC-0167 AC-2)', () => {
  const target = gitRepo();
  // Also bytes that are no UTF-8, blank lines and a pattern of the repository's own.
  const before = Buffer.concat([Buffer.from('# own\n\nnode_modules/\nspecs/**/.autopilot.json\n'), Buffer.from([0xe4, 0xff, 0x0a])]);
  fs.writeFileSync(gitignoreOf(target), before);
  assert.equal(omsSpec(['install', target]).code, 0);
  assert.deepEqual(fs.readFileSync(gitignoreOf(target)), Buffer.concat([before, Buffer.from(IGNORED.map(l => `${l}\n`).join(''))]));
});

test('install adds only the missing ignore line (SPEC-0167 AC-3)', () => {
  for (const missing of IGNORED) {
    const target = gitRepo();
    const before = ['build/', ...IGNORED.filter(l => l !== missing), 'dist/', ''].join('\n');
    fs.writeFileSync(gitignoreOf(target), before);
    assert.equal(omsSpec(['install', target]).code, 0);
    assert.equal(fs.readFileSync(gitignoreOf(target), 'utf8'), `${before}${missing}\n`);
    for (const line of IGNORED) assert.equal(linesOf(target).filter(l => l === line).length, 1, line);
  }
});

test('a second install leaves .gitignore alone (SPEC-0167 AC-4)', () => {
  const complete = IGNORED.join('\n');
  for (const [name, before, after] of [
    ['LF', 'a\n', `a\n${complete}\n`],
    ['CRLF', 'a\r\nb\r\n', `a\r\nb\r\n${IGNORED.join('\r\n')}\r\n`],
    ['no final line break', 'a\nb', `a\nb\n${complete}\n`],
    ['one line without a break', 'a', `a\n${complete}\n`],
    ['CRLF without a final line break', 'a\r\nb', `a\r\nb\r\n${IGNORED.join('\r\n')}\r\n`],
    ['complete, no final line break', complete, complete],
    ['complete, CRLF', `${IGNORED.join('\r\n')}\r\n`, `${IGNORED.join('\r\n')}\r\n`],
    ['complete, trailing blanks', IGNORED.map(l => `${l}  \n`).join(''), IGNORED.map(l => `${l}  \n`).join('')],
  ]) {
    const target = gitRepo();
    fs.writeFileSync(gitignoreOf(target), before);
    for (const run of ['first', 'second']) {
      const r = omsSpec(['install', target]);
      assert.equal(r.code, 0, r.err);
      assert.equal(fs.readFileSync(gitignoreOf(target), 'utf8'), after, `${name}, ${run} install`);
      if (run === 'second') assert.doesNotMatch(r.out, /\.gitignore/, name);
    }
    assert.equal(omsSpec(['install', target, '--check']).code, 0, name);
  }
});

test('install --check names a missing ignore line (SPEC-0167 AC-5)', () => {
  const target = gitRepo();
  assert.equal(omsSpec(['install', target]).code, 0);
  const before = `x\n${IGNORED[0]}\n${IGNORED[2]}\n`;
  fs.writeFileSync(gitignoreOf(target), before);
  const files = () => fs.readdirSync(target, { recursive: true, withFileTypes: true }).filter(e => e.isFile() && !e.parentPath.includes(`${path.sep}.git${path.sep}`))
    .map(e => path.join(e.parentPath, e.name)).sort().map(f => [f, fs.readFileSync(f, 'latin1'), fs.statSync(f).mtimeMs]);
  const all = files();
  const r = omsSpec(['install', target, '--check']);
  assert.deepEqual(files(), all, 'no file of the target changed');
  assert.equal(r.code, 1);
  assert.ok(r.out.includes(`  ${IGNORED[1]}\n`), r.out);
  assert.ok(!r.out.includes(IGNORED[0]) && !r.out.includes('engine file(s) differ'), r.out);
  assert.ok(r.out.includes(`install ${target}\``), 'the command that adds it');
  // Both kinds of drift are named in one run.
  fs.appendFileSync(path.join(target, 'specs/tools/spec.mjs'), '// local change\n');
  const both = omsSpec(['install', target, '--check']);
  assert.equal(both.code, 1);
  assert.ok(both.out.includes(IGNORED[1]) && both.out.includes('  specs/tools/spec.mjs\n'), both.out);
  // Without a .gitignore all three are missing.
  fs.rmSync(gitignoreOf(target));
  const none = omsSpec(['install', target, '--check']);
  assert.equal(none.code, 1);
  for (const line of IGNORED) assert.ok(none.out.includes(line), line);
  assert.ok(!fs.existsSync(gitignoreOf(target)));
});

test('a .gitignore that git does not read is refused before anything is written (SPEC-0167, review)', { skip: process.platform === 'win32' && 'links need rights on Windows' }, () => {
  const shared = path.join(gitRepo(), 'shared-ignore');
  fs.writeFileSync(shared, `${IGNORED.join('\n')}\n`);
  for (const make of [f => fs.symlinkSync(shared, f), f => fs.symlinkSync(`${shared}-gone`, f), f => fs.mkdirSync(f)]) {
    const target = gitRepo();
    make(gitignoreOf(target));
    for (const args of [['install', target], ['install', target, '--check']]) {
      const r = omsSpec(args);
      assert.equal(r.code, 1, r.out);
      assert.match(r.err, /\.gitignore is not a regular file/);
    }
    assert.deepEqual(fs.readdirSync(target).sort(), ['.git', '.gitignore']);
  }
  assert.equal(fs.readFileSync(shared, 'utf8'), `${IGNORED.join('\n')}\n`);
});

test('the help of install names the ignore lines (SPEC-0167, review)', () => {
  const help = omsSpec(['help']).out.split(/^ {2}install /m).slice(1);
  assert.equal(help.length, 2);
  for (const text of help) assert.match(text.split('\n\n')[0], /ignore lines?/);
});

test('a commented or negated ignore line does not count (SPEC-0167 AC-7)', () => {
  const target = gitRepo();
  assert.equal(omsSpec(['install', target]).code, 0);
  for (const written of [`# ${IGNORED[0]}`, `#${IGNORED[0]}`, `!${IGNORED[0]}`, ` ${IGNORED[0]}`, `${IGNORED[0]}.bak`]) {
    fs.writeFileSync(gitignoreOf(target), [written, IGNORED[1], IGNORED[2], ''].join('\n'));
    const r = omsSpec(['install', target, '--check']);
    assert.equal(r.code, 1, written);
    assert.match(r.out, /^1 line\(s\)/m, written);
  }
});

test('install refuses a target that is not a git repository (SPEC-0086 AC-3)', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'spec-test-nogit-'));
  tmpDirs.push(dir);
  const r = omsSpec(['install', dir]);
  assert.equal(r.code, 1);
  assert.match(r.err, /not a git repository/);
  assert.deepEqual(fs.readdirSync(dir), []);
});

// --- generic skills -------------------------------------------------------------------------

test('the installed skills and reviewer name no OMS paths (SPEC-0086 AC-3)', () => {
  const files = fs.readdirSync(path.join(OMS, '.claude/skills')).filter(d => d.startsWith('spec-'))
    .map(d => path.join(OMS, '.claude/skills', d, 'SKILL.md'))
    .concat(path.join(OMS, '.claude/agents/spec-reviewer.md'));
  for (const f of files) {
    const text = fs.readFileSync(f, 'utf8');
    assert.doesNotMatch(text, /\boms-[a-z]|\bOMS\b|gradlew/, path.relative(OMS, f));
  }
  assert.ok(fs.existsSync(path.join(SPECS, 'project.md')), 'oms keeps its guidance in specs/project.md');
});

// --- AC-4 / AC-5: the sibling repositories ----------------------------------------------------

function siblingRepoChecks(name, prefix, modules) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} install is current and its config is valid (SPEC-0086 ${prefix === 'DC' ? 'AC-4' : 'AC-5'})`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    for (const line of IGNORED) assert.equal(linesOf(repo).filter(l => l === line).length, 1, `${line} in .gitignore (SPEC-0167 AC-8)`);
    const config = JSON.parse(fs.readFileSync(path.join(repo, 'specs/config.json'), 'utf8'));
    assert.equal(config.idPrefix, prefix);
    for (const [module, verify] of Object.entries(modules)) assert.deepEqual(config.modules[module].verify, verify, module);
    const policies = fs.readFileSync(path.join(repo, 'specs/policies/architecture-policies.md'), 'utf8');
    assert.ok([...policies.matchAll(/^###\s+P-\d+\s+[—–-]\s+.+$/gm)].length >= 5, 'its own policies');
    assert.doesNotMatch(policies, /oms-contracts|Liquibase|outbox/i, 'not the OMS policies');
    assert.ok(fs.existsSync(path.join(repo, 'specs/project.md')));
    assert.ok(fs.existsSync(path.join(repo, 'cockpit.yaml')));
    // A ticket made in a copy of the repository's specs/ gets this repository's id and policies,
    // its check reports that repository's own diff, and verify runs each module's commands in that
    // module's folder (the real commands ran in the T-9 runs; here they are replaced by markers).
    const repoConfig = JSON.parse(fs.readFileSync(path.join(repo, 'specs/config.json'), 'utf8'));
    const marker = (m) => `node -e "require('fs').writeFileSync('verify-ran-${m}.txt', process.cwd())"`;
    const copyConfig = { ...repoConfig, modules: Object.fromEntries(Object.entries(repoConfig.modules).map(([m, c]) => [m, { ...c, verify: [marker(m)] }])) };
    const copy = repoWith({ engine: fs.readFileSync(path.join(repo, 'specs/tools/spec.mjs'), 'utf8'), config: copyConfig });
    fs.rmSync(path.join(copy, 'specs/policies'), { recursive: true, force: true });
    fs.cpSync(path.join(repo, 'specs/policies'), path.join(copy, 'specs/policies'), { recursive: true });
    for (const c of Object.values(repoConfig.modules)) fs.mkdirSync(path.join(copy, c.cwd ?? '.'), { recursive: true });
    git(copy, 'add', '-A');
    git(copy, 'commit', '-q', '-m', 'base');

    const created = spec(copy, ['new', 'Probe', '--modules', Object.keys(modules).join(',')]);
    assert.match(created.out, new RegExp(`Created ${prefix}-0001`));
    const design = fs.readFileSync(path.join(copy, 'specs/changes', fs.readdirSync(path.join(copy, 'specs/changes')).find(d => d.startsWith(prefix)), 'design.md'), 'utf8');
    const titles = [...policies.matchAll(/^###\s+(P-\d+)\s+[—–-]\s+(.+?)\s*$/gm)].map(m => [m[1], m[2]]);
    for (const [id, title] of titles) assert.ok(design.includes(`| ${id} | ${title} |`), `design lists ${id} ${title}`);
    assert.doesNotMatch(design, /Contracts live only in oms-contracts/);

    const policyCheck = spec(copy, ['check']);
    assert.equal(policyCheck.code, 0, policyCheck.out + policyCheck.err);
    assert.match(policyCheck.out, /changes since main \(merge-base [0-9a-f]{8}\)/);

    const verify = spec(copy, ['verify', `${prefix}-0001`]);
    assert.equal(verify.code, 0, verify.out + verify.err);
    assert.match(verify.out, /verify: PASS/);
    for (const [m, c] of Object.entries(repoConfig.modules)) {
      const ran = path.join(copy, c.cwd ?? '.', `verify-ran-${m}.txt`);
      assert.ok(fs.existsSync(ran), `${m}'s verify ran in ${c.cwd}`);
    }
  });
}
siblingRepoChecks('developer-cockpit', 'DC', { 'developer-cockpit': ['npm run typecheck', 'npm test'] });
siblingRepoChecks('knowledge-server', 'KS', { 'kb-server': ['./gradlew check'], 'kb-explorer': ['npm test'] });

// --- AC-9: documentation --------------------------------------------------------------------

test('README documents per-repository tickets and install (SPEC-0086 AC-9)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  assert.match(readme, /^## Tickets in several repositories$/m);
  for (const s of ['developer-cockpit', 'knowledge-server', 'DC-', 'KS-', 'spec install', 'install <repo> --check', 'specs/project.md', 'idPrefix', 'hooks']) {
    assert.ok(readme.includes(s), s);
  }
  // `install` adds the ignore lines; nobody is asked to add one by hand (SPEC-0167).
  assert.match(readme, /`spec install` adds/);
  assert.doesNotMatch(readme, /needs (the line\s+)?`specs\/\*\/\*\//);
  assert.match(readme, /git rm --cached/);
});

// --- evidence freshness follows each module's folder (review) ----------------------------------

test('evidence goes stale when a module folder changes, inside or outside the repository (SPEC-0086 review)', () => {
  const outside = gitRepo(); // a sibling checkout, like ../developer-cockpit
  fs.writeFileSync(path.join(outside, 'main.ts'), 'export const a = 1;\n');
  const repo = repoWith({
    engine: NEW_ENGINE(),
    config: baseConfig({
      idPrefix: 'DC',
      modules: {
        app: { cwd: 'code/app', verify: ['node -e "0"'] },   // name differs from its folder
        sibling: { cwd: 'set-below', verify: ['node -e "0"'] },
        here: { cwd: '.', verify: ['node -e "0"'] },
        ui: { cwd: 'ui/frontend', verify: ['node -e "0"'] },   // like oms-ui: cwd is a subfolder of the module
      },
    }),
  });
  // point `sibling` at the other checkout relative to this repository
  const cfgFile = path.join(repo, 'specs', 'config.json');
  const cfg = JSON.parse(fs.readFileSync(cfgFile, 'utf8'));
  cfg.modules.sibling.cwd = path.relative(repo, outside).split(path.sep).join('/');
  fs.writeFileSync(cfgFile, JSON.stringify(cfg, null, 2));
  fs.mkdirSync(path.join(repo, 'code', 'app'), { recursive: true });
  fs.writeFileSync(path.join(repo, 'code', 'app', 'index.ts'), 'export const b = 1;\n');
  fs.writeFileSync(path.join(repo, 'root.txt'), 'x\n');
  fs.mkdirSync(path.join(repo, 'ui', 'frontend'), { recursive: true });
  fs.mkdirSync(path.join(repo, 'ui', 'src'), { recursive: true });
  fs.writeFileSync(path.join(repo, 'ui', 'frontend', 'app.tsx'), 'export {};\n');
  fs.writeFileSync(path.join(repo, 'ui', 'src', 'Backend.java'), 'class Backend {}\n');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-q', '-m', 'base');

  const fresh = (id) => JSON.parse(spec(repo, ['status', id, '--json']).out).evidence.fresh;
  const verified = (mods) => {
    const created = spec(repo, ['new', `Probe ${mods}`, '--modules', mods]);
    const id = created.out.match(/Created (DC-\d{4})/)[1];
    const v = spec(repo, ['verify', id]);
    assert.equal(v.code, 0, v.out + v.err);
    assert.equal(fresh(id), true, `${id} fresh right after verify`);
    return id;
  };

  const app = verified('app');
  fs.appendFileSync(path.join(repo, 'code', 'app', 'index.ts'), 'export const c = 2;\n');
  assert.equal(fresh(app), false, 'a change in code/app makes the app evidence stale');

  const sibling = verified('sibling');
  fs.appendFileSync(path.join(outside, 'main.ts'), 'export const d = 3;\n');
  assert.equal(fresh(sibling), false, 'a change in the sibling checkout makes its evidence stale');

  // a module whose cwd is a subfolder still covers its whole folder (oms-ui: frontend + Java backend)
  const ui = verified('ui');
  fs.appendFileSync(path.join(repo, 'ui', 'src', 'Backend.java'), '// changed\n');
  assert.equal(fresh(ui), false, 'a change in ui/src makes the ui evidence stale');

  const here = verified('here');
  fs.appendFileSync(path.join(repo, 'root.txt'), 'y\n');
  assert.equal(fresh(here), false, 'cwd "." covers the repository');
});

// --- SPEC-0112: the early rule is scoped to the early ticket's modules ------------------------

/** Moves fixture ticket n of a temp repository to `status` (stages past proposal need approvals). */
function setStatus(repo, n, status) {
  const id = `SPEC-${String(n).padStart(4, '0')}`;
  const dir = fs.readdirSync(path.join(repo, 'specs', 'changes')).find(d => d.startsWith(id));
  const file = path.join(repo, 'specs', 'changes', dir, 'ticket.md');
  fs.writeFileSync(file, fs.readFileSync(file, 'utf8').replace(/^status: .*$/m, `status: ${status}`));
}

/** A temp repository with oms's config and one autopilot ticket per entry: [modules, status]. */
function earlyRepo(tickets, engine = NEW_ENGINE()) {
  const repo = repoWith({ engine, config: NEW_CONFIG() });
  tickets.forEach(([mods, status], i) => {
    const created = spec(repo, ['new', `Ticket ${i + 1}`, ...(mods ? ['--modules', mods] : [])]);
    assert.equal(created.code, 0, created.err);
    assert.equal(spec(repo, ['autopilot', String(i + 1), 'on']).code, 0);
    if (status !== 'proposal') setStatus(repo, i + 1, status);
  });
  return repo;
}

const hook = (repo, p) => { const r = spec(repo, ['hook', 'pre-tool'], hookInput(p)); return { code: r.code, err: r.err.trim() }; };
const blockedBy = (id, stage) => new RegExp(`^${id} is in the ${stage} stage on autopilot, so implementation edits are blocked`);

test('early rule spares other modules (SPEC-0112 AC-1)', () => {
  const repo = earlyRepo([['oms-core', 'proposal']]);
  assert.deepEqual(hook(repo, 'oms-price-service/src/main/java/A.java'), { code: 0, err: '' });
});

test("early rule still blocks the ticket's own module (SPEC-0112 AC-2)", () => {
  const repo = earlyRepo([['oms-core', 'proposal']]);
  const r = hook(repo, 'oms-core/src/main/java/A.java');
  assert.equal(r.code, 2);
  assert.match(r.err, blockedBy('SPEC-0001', 'proposal'));
});

test('early rule covers every module of the ticket at design and plan (SPEC-0112 AC-3)', () => {
  const repo = earlyRepo([['oms-contracts,oms-core', 'design']]);
  for (const p of ['oms-contracts/src/main/avro/X.avsc', 'oms-core/src/main/java/A.java']) {
    const r = hook(repo, p);
    assert.equal(r.code, 2, p);
    assert.match(r.err, blockedBy('SPEC-0001', 'design'), p);
  }
  setStatus(repo, 1, 'plan');
  const r = hook(repo, 'oms-core/src/main/java/A.java');
  assert.equal(r.code, 2);
  assert.match(r.err, blockedBy('SPEC-0001', 'plan'));
});

test("early rule covers a module's name and cwd folders (SPEC-0112 AC-4)", () => {
  const repo = earlyRepo([['oms-ui', 'proposal']]);
  for (const p of ['oms-ui/frontend/src/App.tsx', 'oms-ui/src/main/java/A.java']) {
    const r = hook(repo, p);
    assert.equal(r.code, 2, p);
    assert.match(r.err, blockedBy('SPEC-0001', 'proposal'), p);
  }
});

test('the message names the ticket that owns the module (SPEC-0112 AC-5)', () => {
  const repo = earlyRepo([['oms-core', 'proposal'], ['oms-streaming-service', 'design']]);
  const r = hook(repo, 'oms-streaming-service/src/main/java/A.java');
  assert.equal(r.code, 2);
  assert.match(r.err, blockedBy('SPEC-0002', 'design'));
  assert.deepEqual(hook(repo, 'oms-exchange-simulator/src/main/java/A.java'), { code: 0, err: '' });
});

test('an early ticket without modules blocks every early path (SPEC-0112 AC-6)', () => {
  const repo = earlyRepo([[null, 'proposal']]);
  const r = hook(repo, 'oms-price-service/src/main/java/A.java');
  assert.equal(r.code, 2);
  assert.match(r.err, blockedBy('SPEC-0001', 'proposal'));
});

test('other rules are unchanged and the block ends at the plan gate (SPEC-0112 AC-7)', () => {
  const done = earlyRepo([['oms-core', 'implement']]);
  assert.deepEqual(hook(done, 'oms-core/src/main/java/A.java'), { code: 0, err: '' });

  const before = earlyRepo([['oms-core', 'proposal']], OLD_ENGINE());
  const after = earlyRepo([['oms-core', 'proposal']]);
  const expected = { 'oms-core/build/generated/X.java': 2, 'specs/tools/spec.mjs': 2, 'oms-knowledge-base/index.md': 0 };
  for (const [p, code] of Object.entries(expected)) {
    assert.deepEqual(hook(after, p), hook(before, p), p);
    assert.equal(hook(after, p).code, code, p);
  }
  // pinned prefixes: once this change is committed, HEAD is the new engine, so the comparison above
  // no longer guards the messages on its own
  assert.match(hook(after, 'oms-core/build/generated/X.java').err, /^\[P-03\] oms-core\/build\/generated\/X\.java is generated\./);
  assert.match(hook(after, 'specs/tools/spec.mjs').err, /^Policies, templates, tooling and gate config cannot change while SPEC-0001 is on autopilot\./);
  assert.equal(hook(after, 'oms-knowledge-base/index.md').err, '');
});

// --- SPEC-0126: lint is part of oms-ui's verify ---------------------------------------------

test("oms-ui's verify runs its tests, lint and the gradle check (SPEC-0126 AC-1)", () => {
  const ui = JSON.parse(NEW_CONFIG()).modules['oms-ui'];
  assert.equal(ui.cwd, 'oms-ui');
  assert.deepEqual(ui.verify, ['npm --prefix frontend test', 'npm --prefix frontend run lint', './gradlew check']);
});

test('a failing verify command fails verify and is recorded (SPEC-0126 AC-3)', () => {
  const repo = repoWith({
    engine: NEW_ENGINE(),
    config: baseConfig({ modules: { app: { cwd: '.', verify: ['node -e "process.exit(0)"', 'node -e "process.exit(3)"'] } } }),
  });
  fs.writeFileSync(path.join(repo, 'app.txt'), 'x\n');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-q', '-m', 'base');
  const id = spec(repo, ['new', 'Probe a failing check', '--modules', 'app']).out.match(/Created (SPEC-\d{4})/)[1];

  const v = spec(repo, ['verify', id]);

  assert.notEqual(v.code, 0, v.out + v.err);
  const dir = fs.readdirSync(path.join(repo, 'specs', 'changes')).find(d => d.startsWith(id));
  const evidence = path.join(repo, 'specs', 'changes', dir, 'evidence');
  const run = JSON.parse(fs.readFileSync(path.join(evidence, 'last-run.json'), 'utf8'));
  assert.equal(run.result, 'fail');
  assert.deepEqual(run.commands.map(c => c.exitCode), [0, 3]);
  run.commands.forEach(c => assert.ok(fs.existsSync(path.join(evidence, '..', c.log)), c.log));
});

const OMS_UI_FRONTEND = path.join(OMS, 'oms-ui', 'frontend');

/** Runs a command in oms-ui/frontend through the shell, as `spec verify` does. */
const inFrontend = (cmd, input) => spawnSync(cmd, { cwd: OMS_UI_FRONTEND, shell: true, encoding: 'utf8', input });

test('oms-ui lint fails on an error and passes on warnings (SPEC-0126 AC-3, AC-4)', {
  skip: !fs.existsSync(path.join(OMS_UI_FRONTEND, 'node_modules')) && 'oms-ui/frontend has no node_modules (run npm install there)',
}, () => {
  // The probes below run ESLint itself; this pins that the verify command, npm run lint, is the
  // same ESLint over src, so a probe's exit code is the command's (review finding 1).
  const pkg = JSON.parse(fs.readFileSync(path.join(OMS_UI_FRONTEND, 'package.json'), 'utf8'));
  assert.equal(pkg.scripts.lint, 'eslint src');
  // Through stdin with the project's config, so no file is written into oms-ui.
  const eslint = (code) => inFrontend('npx eslint --stdin --stdin-filename src/__lintProbe.tsx', code);

  const hookInACondition = [
    "import { useState } from 'react';",
    'export function Probe({ on }: { on: boolean }) {',
    '  if (on) { useState(0); }',
    '  return null;',
    '}',
  ].join('\n');
  const error = eslint(hookInACondition);
  assert.notEqual(error.status, 0, 'a rules-of-hooks error fails lint');
  assert.match(error.stdout, /react-hooks\/rules-of-hooks/);

  const missingDependency = [
    "import { useEffect } from 'react';",
    'export function Probe({ id }: { id: string }) {',
    '  useEffect(() => { console.log(id); }, []);',
    '  return null;',
    '}',
  ].join('\n');
  const warning = eslint(missingDependency);
  assert.equal(warning.status, 0, warning.stdout + warning.stderr);
  assert.match(warning.stdout, /react-hooks\/exhaustive-deps/);

  const tree = inFrontend('npm run lint');
  assert.equal(tree.status, 0, tree.stdout + tree.stderr);
});

// --- SPEC-0153: design approval and request-changes -------------------------------------------

const ticketFile = (repo) => {
  const dir = fs.readdirSync(path.join(repo, 'specs', 'changes')).find(d => d.startsWith('SPEC-0001'));
  return path.join(repo, 'specs', 'changes', dir, 'ticket.md');
};
const ticketText = (repo) => fs.readFileSync(ticketFile(repo), 'utf8');
/** The fixture ticket's front-matter as strings. */
const meta = (repo) => Object.fromEntries(
  [...ticketText(repo).split(/\r?\n---\r?\n/)[0].matchAll(/^([\w-]+):[ \t]*(.*)$/gm)].map(m => [m[1], m[2].trim()]));

/** Fills a fixture ticket's document so that its gate passes: one AC, every policy ruled n/a. */
function fillDoc(repo, file) {
  const p = path.join(path.dirname(ticketFile(repo)), file);
  const filled = fs.readFileSync(p, 'utf8')
    .replace(/<!-- FILL --> \| \|/g, 'n/a | fixture |')
    .replace(/<!--\s*FILL[\s\S]*?-->/g, 'Fixture: AC-1, given a, when b, then c.')
    .replace(/(## Open Questions\r?\n)/, '$1\nNone.\n');
  fs.writeFileSync(p, filled);
}

/** A temp repository with oms's approvals whose only ticket awaits approval of `stage`. */
function awaitingTicket(stage) {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  const created = spec(repo, ['new', 'T', '--modules', 'app', '--goal', 'g']);
  assert.equal(created.code, 0, created.err);
  fillDoc(repo, 'proposal.md');
  const proposal = spec(repo, ['advance', '1']);
  assert.equal(proposal.code, 3, proposal.out + proposal.err);
  if (stage === 'design') {
    const approved = spec(repo, ['approve', '1', '--by', 'Tester']);
    assert.equal(approved.code, 0, approved.out + approved.err);
    fillDoc(repo, 'design.md');
    const design = spec(repo, ['advance', '1']);
    assert.equal(design.code, 3, design.out + design.err);
  }
  return repo;
}

test('the design stage stops for approval (SPEC-0153 AC-1)', () => {
  assert.equal(JSON.parse(NEW_CONFIG()).approvals.design, true);
  const repo = awaitingTicket('proposal');
  assert.equal(spec(repo, ['approve', '1', '--by', 'Tester']).code, 0);
  fillDoc(repo, 'design.md');

  const advance = spec(repo, ['advance', '1']);

  assert.equal(advance.code, 3, advance.out + advance.err);
  assert.equal(meta(repo).status, 'design');
  assert.equal(meta(repo).awaiting, 'design');
  assert.match(ticketText(repo), /^- .* — design gate passed; awaiting human approval$/m);

  const approve = spec(repo, ['approve', '1', '--by', 'Tester']);
  assert.equal(approve.code, 0, approve.out + approve.err);
  assert.equal(meta(repo).status, 'plan');
});

test('request-changes clears the wait and keeps the stage (SPEC-0153 AC-2)', () => {
  for (const stage of ['proposal', 'design']) {
    const repo = awaitingTicket(stage);

    const r = spec(repo, ['request-changes', '1', 'Use one table']);

    assert.equal(r.code, 0, r.out + r.err);
    const m = meta(repo);
    assert.equal(m.awaiting, '', stage);
    assert.equal(m.status, stage);
    assert.ok(!m.approvals.includes(stage), m.approvals);
    assert.match(ticketText(repo), new RegExp(`^- .* — changes requested on ${stage} by Spec Test: Use one table$`, 'm'));
  }
  // --by names the requester, as for approve; a bare --by falls back to the git user.
  const named = awaitingTicket('design');
  assert.equal(spec(named, ['request-changes', '1', 'Rename it', '--by', 'Reviewer']).code, 0);
  assert.match(ticketText(named), /changes requested on design by Reviewer: Rename it$/m);
  const bare = awaitingTicket('design');
  assert.equal(spec(bare, ['request-changes', '1', 'Rename it', '--by']).code, 0);
  assert.match(ticketText(bare), /changes requested on design by Spec Test: Rename it$/m);
});

test('status and json show the feedback until the stage is resubmitted (SPEC-0153 AC-3)', () => {
  const repo = awaitingTicket('design');
  assert.equal(spec(repo, ['request-changes', '1', 'Use one table']).code, 0);
  const expected = { stage: 'design', feedback: 'Use one table', by: 'Spec Test' };
  const statusJson = () => JSON.parse(spec(repo, ['status', '1', '--json']).out);
  const listJson = () => JSON.parse(spec(repo, ['list', '--json']).out).tickets[0];

  const text = spec(repo, ['status', '1']).out;
  assert.match(text, /status:\s+design \(changes requested\)/);
  assert.match(text, /Next: Changes were requested on design by Spec Test: Use one table Revise design\.md, then `spec advance`\./);
  assert.deepEqual(statusJson().changesRequested, expected);
  assert.deepEqual(listJson().changesRequested, expected);
  assert.match(spec(repo, ['list']).out, /design \(changes requested\)/);

  const again = spec(repo, ['advance', '1']);

  assert.equal(again.code, 3, again.out + again.err);
  assert.equal(statusJson().changesRequested, null);
  assert.equal(listJson().changesRequested, null);
  assert.ok(!spec(repo, ['status', '1']).out.includes('Use one table'));
  assert.doesNotMatch(ticketText(repo), /^changes_requested/m);
  assert.equal(meta(repo).awaiting, 'design');
});

test('feedback text survives the front-matter (SPEC-0153 AC-3, review)', () => {
  // Values that the front-matter parser reads as a boolean or a list, a colon, a leading dash, and
  // line separators, which would break the one-line value.
  const cases = [['true', 'true'], ['[a, b]', '[a, b]'], ['key: value - and more', 'key: value - and more'],
    ['- drop the index', '- drop the index'], ['one\u2028two\rthree\nfour', 'one two three four']];
  for (const [given, shown] of cases) {
    const repo = awaitingTicket('proposal');
    assert.equal(spec(repo, ['request-changes', '1', given]).code, 0, given);
    const got = JSON.parse(spec(repo, ['status', '1', '--json']).out).changesRequested;
    assert.deepEqual(got, { stage: 'proposal', feedback: shown, by: 'Spec Test' }, given);
    assert.equal(spec(repo, ['note', '1', 'another command rewrites the file']).code, 0);
    assert.deepEqual(JSON.parse(spec(repo, ['status', '1', '--json']).out).changesRequested, got, `${given} after a rewrite`);
  }
});

test('reopen and withdraw drop outstanding feedback (SPEC-0153 AC-3, review)', () => {
  const reopened = awaitingTicket('design');
  assert.equal(spec(reopened, ['request-changes', '1', 'Wrong scope']).code, 0);
  assert.equal(spec(reopened, ['reopen', '1', 'proposal', 'scope']).code, 0);
  assert.doesNotMatch(ticketText(reopened), /^changes_requested/m);
  assert.equal(JSON.parse(spec(reopened, ['status', '1', '--json']).out).changesRequested, null);

  const withdrawn = awaitingTicket('design');
  assert.equal(spec(withdrawn, ['request-changes', '1', 'Not needed']).code, 0);
  assert.equal(spec(withdrawn, ['withdraw', '1', 'dropped']).code, 0);
  const archived = fs.readdirSync(path.join(withdrawn, 'specs', 'archive')).find(d => d.startsWith('SPEC-0001'));
  assert.doesNotMatch(fs.readFileSync(path.join(withdrawn, 'specs', 'archive', archived, 'ticket.md'), 'utf8'), /^changes_requested/m);
});

test('feedback on a blocked ticket shows the block, and a resubmission always clears it (SPEC-0153 AC-3, review)', () => {
  const repo = awaitingTicket('design');
  assert.equal(spec(repo, ['request-changes', '1', 'Use one table']).code, 0);
  assert.equal(spec(repo, ['block', '1', 'waiting for the DBA']).code, 0);
  const blocked = JSON.parse(spec(repo, ['status', '1', '--json']).out);
  assert.match(blocked.next, /^Blocked\./);
  assert.equal(blocked.changesRequested.feedback, 'Use one table');
  assert.equal(spec(repo, ['unblock', '1']).code, 0);
  // A hand-edited ticket that is awaiting and still carries feedback: advance clears and saves it.
  fs.writeFileSync(ticketFile(repo), ticketText(repo).replace(/^awaiting:.*$/m, 'awaiting: design'));
  assert.equal(spec(repo, ['advance', '1']).code, 3);
  assert.doesNotMatch(ticketText(repo), /^changes_requested/m);
});

test('a stage without a document is named without "undefined" (SPEC-0153 AC-2, review)', () => {
  const repo = awaitingTicket('proposal');
  // The implement gate runs the policy check, which diffs against the base branch: give it a commit.
  git(repo, 'add', '-A');
  git(repo, 'commit', '-q', '-m', 'base');
  fs.writeFileSync(ticketFile(repo), ticketText(repo).replace(/^status:.*$/m, 'status: implement').replace(/^awaiting:.*$/m, 'awaiting: implement'));
  const r = spec(repo, ['request-changes', '1', 'Split the commit']);
  assert.equal(r.code, 0, r.err);
  const status = spec(repo, ['status', '1']).out;
  for (const text of [r.out, status]) assert.doesNotMatch(text, /undefined/);
  assert.match(status, /Changes were requested on implement by Spec Test: Split the commit Revise the implement work, then/);
});

test('a reopened design needs approval again (SPEC-0153 AC-1, review)', () => {
  const repo = awaitingTicket('design');
  assert.equal(spec(repo, ['approve', '1', '--by', 'Tester']).code, 0);
  assert.equal(meta(repo).status, 'plan');
  assert.equal(spec(repo, ['reopen', '1', 'design', 'the index is missing']).code, 0);
  assert.ok(!meta(repo).approvals.includes('design'), meta(repo).approvals);
  assert.equal(spec(repo, ['advance', '1']).code, 3);
  assert.equal(meta(repo).awaiting, 'design');
});

test('a running wait returns with the feedback (SPEC-0153 AC-4)', { timeout: 30000 }, async () => {
  const repo = awaitingTicket('design');
  const child = spawn(process.execPath, [path.join(repo, 'specs', 'tools', 'spec.mjs'), 'wait', '1', '--interval', '1'], { cwd: repo });
  let out = '';
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', d => { out += d; });
  const exited = new Promise(resolve => child.on('close', resolve));
  try {
    for (let i = 0; i < 100 && !out.includes('waiting for a human'); i++) await new Promise(r => setTimeout(r, 100));
    assert.match(out, /waiting for a human/);

    assert.equal(spec(repo, ['request-changes', '1', 'Split AC-2']).code, 0);

    const code = await Promise.race([exited, new Promise(r => setTimeout(() => r('timeout'), 20000))]);
    assert.equal(code, 0, out);
    assert.match(out, /now design \(changes requested\)\./);
    assert.match(out, /changes requested on design by Spec Test: Split AC-2/);
  } finally {
    child.kill();
  }
});

test('request-changes refuses a ticket that is not awaiting, and empty feedback (SPEC-0153 AC-5)', () => {
  const refused = (repo, args, reason) => {
    const before = ticketText(repo);
    const r = spec(repo, args);
    assert.equal(r.code, 1, r.out + r.err);
    assert.match(r.err, reason);
    assert.equal(ticketText(repo), before, 'ticket.md is unchanged');
  };
  const inProgress = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  assert.equal(spec(inProgress, ['new', 'T', '--modules', 'app', '--goal', 'g']).code, 0);
  refused(inProgress, ['request-changes', '1', 'x'], /not awaiting approval[\s\S]*reopen/);

  setStatus(inProgress, 1, 'done');
  refused(inProgress, ['request-changes', '1', 'x'], /not awaiting approval \(status done\)/);

  const blocked = awaitingTicket('proposal');
  assert.equal(spec(blocked, ['block', '1', 'why']).code, 0);
  refused(blocked, ['request-changes', '1', 'x'], /is blocked/);

  const awaiting = awaitingTicket('design');
  refused(awaiting, ['request-changes', '1'], /usage: .*request-changes <id> "<feedback>"/);
  refused(awaiting, ['request-changes', '1', '   '], /usage: .*request-changes/);
  assert.equal(meta(awaiting).awaiting, 'design');
});

test('the hook reserves request-changes for humans (SPEC-0153 AC-6)', () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  const run = (command) => spec(repo, ['hook', 'pre-tool'], JSON.stringify({ tool_input: { command } }));

  for (const command of ['node specs/tools/spec.mjs request-changes SPEC-0001 "x"', 'node "specs/tools/spec.mjs" request-changes 1 x']) {
    const denied = run(command);
    assert.equal(denied.code, 2, command);
    assert.match(denied.err, /Requesting changes is the requester's action/);
  }
  for (const allowed of ['note SPEC-0001 "request-changes was discussed"', 'status SPEC-0001', 'advance SPEC-0001']) {
    assert.equal(run(`node specs/tools/spec.mjs ${allowed}`).code, 0, allowed);
  }
});

test('the stop hook holds a ticket again after changes were requested (SPEC-0153 AC-7)', () => {
  const repo = awaitingTicket('design');
  assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  const stop = () => spec(repo, ['hook', 'stop'], '{}');

  assert.equal(stop().code, 0, 'awaiting approval: the agent may stop');

  assert.equal(spec(repo, ['request-changes', '1', 'Name the index']).code, 0);
  const held = stop();
  assert.equal(held.code, 2, held.err);
  for (const s of ['SPEC-0001', 'design', 'Name the index']) assert.ok(held.err.includes(s), s);

  assert.equal(spec(repo, ['advance', '1']).code, 3);
  assert.equal(stop().code, 0, 'awaiting approval again');
});

test('README and skills describe design approval and request-changes (SPEC-0153 AC-8)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  assert.ok(readme.includes('spec.mjs request-changes'), 'the command in the commands block');
  assert.match(readme, /^## Requesting changes$/m);
  const hookRow = readme.split(/\r?\n/).find(l => l.startsWith('| PreToolUse'));
  assert.ok(hookRow.includes('`spec request-changes`'), 'hook table');
  assert.ok(readme.includes('asks for **proposal** and **design** approval'), 'the default approvals');
  const skill = (name) => fs.readFileSync(path.join(OMS, '.claude', 'skills', name, 'SKILL.md'), 'utf8');
  for (const name of ['spec-run', 'spec-design']) {
    assert.ok(skill(name).includes('request-changes'), `${name}: request-changes`);
  }
  // Each stage skill says what the author does with the feedback: revise the document and advance again.
  for (const name of ['spec-run', 'spec-design', 'spec-propose']) {
    assert.match(skill(name), /changes requested on[\s\S]{0,200}revise[\s\S]{0,200}advance/i, `${name}: revise and advance`);
  }
  assert.match(skill('spec-new'), /proposal and the design approval/, 'spec-new names both approval stops');
});

for (const name of ['developer-cockpit', 'knowledge-server']) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} asks for design approval and has the current engine (SPEC-0153 AC-9)`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    assert.equal(JSON.parse(fs.readFileSync(path.join(repo, 'specs/config.json'), 'utf8')).approvals.design, true);
  });
}

// --- SPEC-0157: session-owned autopilot --------------------------------------------------------

const A = 'aaaaaaaa-0000-4000-8000-000000000001';
const B = 'bbbbbbbb-0000-4000-8000-000000000002';
const EARLY_PATH = 'oms-core/src/main/java/A.java';
const AUTOPILOT_ON = (n = 1) => `node specs/tools/spec.mjs autopilot ${n} on`;

/** The hook input Claude Code sends for a session; without `session_id` when `id` is null. */
const asInput = (id, rest) => JSON.stringify({ ...(id ? { session_id: id } : {}), ...rest });
/** An agent's shell call as Claude Code makes it: the PreToolUse hook first, then the command itself. */
function asSession(repo, id, command) {
  const hooked = spec(repo, ['hook', 'pre-tool'], asInput(id, { tool_input: { command } }));
  assert.deepEqual([hooked.code, hooked.out, hooked.err], [0, '', ''], 'the hook lets the command through silently');
  const args = command.replace(/^.*?spec\.mjs["']?\s+/, '').split(/\s+/).map(a => a.replace(/^["']|["']$/g, ''));
  const ran = spec(repo, args);
  assert.equal(ran.code, 0, ran.err);
  return ran;
}
const stopAs = (repo, id, active = true) => spec(repo, ['hook', 'stop'], asInput(id, { stop_hook_active: active }));
const editAs = (repo, id, file, extra = {}) => spec(repo, ['hook', 'pre-tool'], asInput(id, { tool_input: { file_path: file }, ...extra }));
const ticketDirOf = (repo, n) => {
  const dir = fs.readdirSync(path.join(repo, 'specs', 'changes')).find(d => d.startsWith(`SPEC-${String(n).padStart(4, '0')}`));
  return path.join(repo, 'specs', 'changes', dir);
};
const statusOf = (repo, n) => JSON.parse(spec(repo, ['status', String(n), '--json']).out);
const owner = (repo, n) => statusOf(repo, n).autopilotSession;
const stateFile = (repo, n) => path.join(ticketDirOf(repo, n), '.autopilot.json');
const state = (repo, n) => JSON.parse(fs.readFileSync(stateFile(repo, n), 'utf8'));
const ticketOf = (repo, n) => fs.readFileSync(path.join(ticketDirOf(repo, n), 'ticket.md'), 'utf8');
/**
 * A temp repository with one oms-core ticket per entry [stage, session], each on autopilot and bound to
 * that session; without a session it is switched on as from a terminal, so it has no owner. The
 * fixture is committed: `status` runs the implement gate, whose policy check diffs against main.
 */
function ownedRepo(...tickets) {
  const repo = earlyRepo(tickets.map(([status]) => ['oms-core', status]));
  // As in the real repositories: the hook state is not part of the tree the Stop hook fingerprints.
  fs.writeFileSync(path.join(repo, '.gitignore'), 'specs/*/*/.autopilot.json\n');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  tickets.forEach(([, session], i) => { if (session) asSession(repo, session, AUTOPILOT_ON(i + 1)); });
  return repo;
}

test('autopilot on binds the ticket to the session that runs it (SPEC-0157 AC-1)', () => {
  const commands = [AUTOPILOT_ON(), 'node "C:/work/repo/specs/tools/spec.mjs" autopilot SPEC-0001 on', "cd . && node 'specs/tools/spec.mjs' autopilot \"SPEC-0001\" on"];
  for (const command of commands) {
    const repo = repoWith({ engine: NEW_ENGINE(), config: NEW_CONFIG() });
    assert.equal(spec(repo, ['new', 'Ticket 1', '--modules', 'oms-core']).code, 0);
    assert.equal(owner(repo, 1), null, 'autopilot off: no owner');

    const ran = asSession(repo, A, command);
    assert.match(ran.out, /SPEC-0001: autopilot on \(session aaaaaaaa\)\./, command);
    assert.equal(statusOf(repo, 1).meta.autopilot, true, command);
    assert.equal(owner(repo, 1), A, command);
    assert.match(spec(repo, ['status', '1']).out, /^ {2}autopilot: on \(session aaaaaaaa\)$/m, command);
    assert.match(ticketOf(repo, 1), /^- .* — autopilot on \(session aaaaaaaa\)$/m, command);
    const listed = JSON.parse(spec(repo, ['list', '--json']).out).tickets.find(t => t.id === 'SPEC-0001');
    assert.equal(listed.autopilotSession, A, command);
  }
});

test('the stop hook holds the owner and counts its idle stops (SPEC-0157 AC-2)', () => {
  const repo = ownedRepo(['implement', A]);
  const idleStops = JSON.parse(NEW_CONFIG()).autopilot.maxIdleStops;

  const first = stopAs(repo, A, false);
  assert.equal(first.code, 2, first.err);
  assert.match(first.err, /^Autopilot: SPEC-0001 "Ticket 1" is at stage "implement" and not finished\. Work through tasks\.md/);
  for (let i = 1; i < idleStops; i++) assert.equal(stopAs(repo, A).code, 2, `idle stop ${i}`);
  assert.equal(statusOf(repo, 1).meta.autopilot, true);

  const last = stopAs(repo, A);
  assert.deepEqual([last.code, last.err], [0, '']);
  assert.equal(statusOf(repo, 1).meta.autopilot, false);
  assert.match(ticketOf(repo, 1), new RegExp(`autopilot switched off: no progress after ${idleStops} continuation prompts at stage implement`));
  assert.equal(owner(repo, 1), null, 'a ticket whose autopilot was switched off has no owner');
});

test('stops of another session pass and leave the ticket alone (SPEC-0157 AC-3)', () => {
  const repo = ownedRepo(['implement', A]);
  assert.equal(stopAs(repo, A, false).code, 2);
  assert.equal(stopAs(repo, A).code, 2);
  assert.equal(state(repo, 1).strikes, 1, "the owner's first idle stop");
  const before = [ticketOf(repo, 1), fs.readFileSync(stateFile(repo, 1), 'utf8')];

  for (const active of [false, true, true, true, true]) {
    const r = stopAs(repo, B, active);
    assert.deepEqual([r.code, r.out, r.err], [0, '', ''], `session B, stop_hook_active ${active}`);
  }
  assert.deepEqual([ticketOf(repo, 1), fs.readFileSync(stateFile(repo, 1), 'utf8')], before);
  assert.equal(statusOf(repo, 1).meta.autopilot, true);
  assert.equal(owner(repo, 1), A);

  // Five foreign stops later the owner is still at its first idle stop, not past the limit.
  const fresh = ownedRepo(['implement', A]);
  for (let i = 0; i < 5; i++) assert.equal(stopAs(fresh, B).code, 0);
  assert.equal(stopAs(fresh, A, false).code, 2);
  assert.equal(state(fresh, 1).strikes, 0);
  assert.equal(stopAs(fresh, A).code, 2);
  assert.equal(state(fresh, 1).strikes, 1, 'counted as the first idle stop of session A');
});

test('the early rule blocks the owner only (SPEC-0157 AC-4)', () => {
  const repo = ownedRepo(['design', A]);
  const mine = editAs(repo, A, EARLY_PATH);
  assert.equal(mine.code, 2);
  assert.match(mine.err, blockedBy('SPEC-0001', 'design'));
  const theirs = editAs(repo, B, EARLY_PATH);
  assert.deepEqual([theirs.code, theirs.err], [0, '']);
});

test('each session is held by its own ticket (SPEC-0157 AC-5)', () => {
  const repo = ownedRepo(['implement', A], ['implement', B]);
  const before = [ticketOf(repo, 1), fs.readFileSync(stateFile(repo, 1), 'utf8')];

  const held = stopAs(repo, B);
  assert.equal(held.code, 2, held.err);
  assert.match(held.err, /^Autopilot: SPEC-0002 /);
  assert.ok(!held.err.includes('SPEC-0001'), held.err);
  assert.deepEqual([ticketOf(repo, 1), fs.readFileSync(stateFile(repo, 1), 'utf8')], before);

  assert.match(stopAs(repo, A).err, /^Autopilot: SPEC-0001 /);
  // Each early ticket also blocks only its own session's edits.
  const early = ownedRepo(['design', A], ['design', B]);
  assert.match(editAs(early, B, EARLY_PATH).err, blockedBy('SPEC-0002', 'design'));
  assert.match(editAs(early, A, EARLY_PATH).err, blockedBy('SPEC-0001', 'design'));
});

test('a ticket without an owner holds every session (SPEC-0157 AC-6)', () => {
  const repo = ownedRepo(['design', null]);   // `spec autopilot 1 on` with no hook call
  assert.equal(statusOf(repo, 1).meta.autopilot, true);
  assert.equal(owner(repo, 1), null);
  assert.match(spec(repo, ['status', '1']).out, /^ {2}autopilot: on \(no session bound; the hooks hold every session\)$/m);
  assert.match(ticketOf(repo, 1), /^- .* — autopilot on$/m);

  for (const id of [A, B]) {
    const edit = editAs(repo, id, EARLY_PATH);
    assert.equal(edit.code, 2, id);
    assert.match(edit.err, blockedBy('SPEC-0001', 'design'), id);
  }
  // Strikes are shared, as before: the stops of two sessions add up and switch autopilot off.
  assert.equal(stopAs(repo, A, false).code, 2);
  assert.equal(stopAs(repo, B).code, 2);
  assert.equal(state(repo, 1).strikes, 1);
  assert.equal(stopAs(repo, A).code, 0);
  assert.equal(statusOf(repo, 1).meta.autopilot, false);
});

test('autopilot on from another session takes the ticket over (SPEC-0157 AC-7)', () => {
  const repo = ownedRepo(['implement', A]);
  assert.equal(stopAs(repo, A, false).code, 2);
  assert.equal(stopAs(repo, A).code, 2);
  assert.equal(state(repo, 1).strikes, 1);

  asSession(repo, B, AUTOPILOT_ON());
  assert.equal(owner(repo, 1), B);
  assert.deepEqual(state(repo, 1), { strikes: 0, session: B });
  assert.match(ticketOf(repo, 1), /^- .* — autopilot on \(session bbbbbbbb\)$/m);
  assert.equal(stopAs(repo, B).code, 2);
  assert.deepEqual([stopAs(repo, A).code, stopAs(repo, A).err], [0, '']);

  // Switching it on again where no hook sees it (a terminal, the cockpit) keeps the owner.
  assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  assert.equal(owner(repo, 1), B);
  // An unowned ticket is bound by the first session that runs autopilot on for it.
  const unowned = ownedRepo(['implement', null]);
  asSession(unowned, A, AUTOPILOT_ON());
  assert.equal(owner(unowned, 1), A);
  assert.equal(stopAs(unowned, B).code, 0);
});

test('autopilot off and done release the session (SPEC-0157 AC-8)', () => {
  const repo = ownedRepo(['design', A], ['implement', A]);
  assert.equal(editAs(repo, A, EARLY_PATH).code, 2);
  assert.equal(stopAs(repo, A).code, 2);

  assert.equal(spec(repo, ['autopilot', '1', 'off']).code, 0);
  assert.equal(owner(repo, 1), null);
  assert.ok(!fs.existsSync(stateFile(repo, 1)));
  assert.equal(editAs(repo, A, EARLY_PATH).code, 0, 'the early rule no longer holds session A');
  assert.match(stopAs(repo, A).err, /^Autopilot: SPEC-0002 /, 'only the second ticket still holds session A');

  setStatus(repo, 2, 'done');
  assert.equal(owner(repo, 2), null, 'a done ticket reports no owner');
  const stop = stopAs(repo, A);
  assert.deepEqual([stop.code, stop.err], [0, '']);

  // Switching it on from a terminal after it was off leaves it without an owner.
  assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  assert.equal(owner(repo, 1), null);
});

test('a subagent of the owner is held like the owner (SPEC-0157 AC-9)', () => {
  const repo = ownedRepo(['design', A]);
  const agent = { agent_id: 'agent-1', agent_type: 'general-purpose' };
  const mine = editAs(repo, A, EARLY_PATH, agent);
  assert.equal(mine.code, 2);
  assert.match(mine.err, blockedBy('SPEC-0001', 'design'));
  assert.equal(editAs(repo, B, EARLY_PATH, agent).code, 0);
});

test('an input without a session id is held as before (SPEC-0157 AC-10)', () => {
  const repo = ownedRepo(['design', A]);
  const edit = editAs(repo, null, EARLY_PATH);
  assert.equal(edit.code, 2);
  assert.match(edit.err, blockedBy('SPEC-0001', 'design'));
  setStatus(repo, 1, 'implement');
  assert.match(stopAs(repo, null).err, /^Autopilot: SPEC-0001 /);
  assert.equal(spec(repo, ['hook', 'stop'], '{}').code, 2);

  // A client that sends no session id cannot bind: an owned ticket keeps its owner, …
  asSession(repo, null, AUTOPILOT_ON());
  assert.equal(owner(repo, 1), A);
  // … a ticket that was off gets none, even when an earlier claim was left behind.
  assert.equal(spec(repo, ['autopilot', '1', 'off']).code, 0);
  assert.equal(spec(repo, ['hook', 'pre-tool'], asInput(B, { tool_input: { command: AUTOPILOT_ON() } })).code, 0);
  asSession(repo, null, AUTOPILOT_ON());
  assert.equal(owner(repo, 1), null);
});

test('policies, tools, templates and config stay blocked for every session (SPEC-0157 AC-11)', () => {
  const guarded = ['specs/policies/architecture-policies.md', 'specs/tools/spec.mjs', 'specs/templates/design.md', 'specs/config.json'];
  for (const [label, repo] of [['owned by A', ownedRepo(['implement', A])], ['no owner', ownedRepo(['implement', null])]]) {
    for (const p of guarded) {
      for (const id of [B, A, null]) {
        const r = editAs(repo, id, p);
        assert.equal(r.code, 2, `${label}: ${p} as ${id}`);
        assert.match(r.err, /cannot change while SPEC-0001 is on autopilot/, `${label}: ${p} as ${id}`);
      }
    }
    assert.equal(spec(repo, ['autopilot', '1', 'off']).code, 0);
    for (const p of guarded) assert.equal(editAs(repo, B, p).code, 0, `${label}: ${p} with no ticket on autopilot`);
  }
});

test('a claim needs a known ticket and a command that is let through (SPEC-0157 AC-1, AC-7)', () => {
  const repo = ownedRepo(['implement', A]);
  // An unknown reference writes nothing; the command reports its own error.
  const unknown = spec(repo, ['hook', 'pre-tool'], asInput(B, { tool_input: { command: AUTOPILOT_ON(99) } }));
  assert.deepEqual([unknown.code, unknown.err], [0, '']);
  assert.deepEqual(state(repo, 1), { strikes: 0, session: A });
  // A line the hook denies leaves no claim, so the ticket stays with session A.
  const denied = spec(repo, ['hook', 'pre-tool'], asInput(B, { tool_input: { command: `${AUTOPILOT_ON()} && node specs/tools/spec.mjs approve 1` } }));
  assert.equal(denied.code, 2);
  assert.deepEqual(state(repo, 1), { strikes: 0, session: A });
  assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  assert.equal(owner(repo, 1), A);
  // `autopilot off`, status and other commands are not claims.
  for (const command of ['node specs/tools/spec.mjs autopilot 1 off', 'node specs/tools/spec.mjs status 1', 'echo autopilot 1 on']) {
    assert.equal(spec(repo, ['hook', 'pre-tool'], asInput(B, { tool_input: { command } })).code, 0, command);
    assert.equal(state(repo, 1).claim, undefined, command);
  }
});

/** Makes the claim in ticket n's hook state `minutes` old. */
function ageClaim(repo, n, minutes) {
  const st = state(repo, n);
  st.claim.at -= minutes * 60000;
  fs.writeFileSync(stateFile(repo, n), JSON.stringify(st));
}

test('a claim expires, so a command that never ran cannot bind a session later (SPEC-0157 AC-1, AC-7, review)', () => {
  // Session B's command passed the hook and then did not run, for example because the user declined it.
  const claimed = asInput(B, { tool_input: { command: AUTOPILOT_ON() } });

  const owned = ownedRepo(['implement', A]);
  assert.equal(spec(owned, ['hook', 'pre-tool'], claimed).code, 0);
  assert.equal(state(owned, 1).claim.session, B);
  assert.equal(typeof state(owned, 1).claim.at, 'number');
  assert.equal(owner(owned, 1), A, 'a claim alone moves nothing');
  // The owner's stops keep counting with the claim in the file, and are not B's.
  assert.equal(stopAs(owned, A, false).code, 2);
  assert.equal(stopAs(owned, B).code, 0);
  ageClaim(owned, 1, 3);
  const again = spec(owned, ['autopilot', '1', 'on']);   // from a terminal, three minutes later
  assert.match(again.out, /autopilot on \(session aaaaaaaa\)\./);
  assert.equal(owner(owned, 1), A);
  assert.equal(state(owned, 1).claim, undefined, 'the stale claim is gone');
  assert.equal(stopAs(owned, A).code, 2);
  assert.equal(stopAs(owned, B).code, 0);

  // After a strike-off, a terminal `on` leaves the ticket without an owner, not with the bystander.
  const struck = ownedRepo(['implement', A]);
  assert.equal(spec(struck, ['hook', 'pre-tool'], claimed).code, 0);
  ageClaim(struck, 1, 3);
  assert.equal(stopAs(struck, A, false).code, 2);
  assert.equal(stopAs(struck, A).code, 2);
  assert.equal(stopAs(struck, A).code, 0);
  assert.equal(statusOf(struck, 1).meta.autopilot, false);
  assert.equal(spec(struck, ['autopilot', '1', 'on']).code, 0);
  assert.equal(owner(struck, 1), null);

  // A claim that is still fresh binds: one second old, as when the command runs right after its hook.
  const fresh = ownedRepo(['implement', A]);
  assert.equal(spec(fresh, ['hook', 'pre-tool'], asInput(B, { tool_input: { command: AUTOPILOT_ON() } })).code, 0);
  ageClaim(fresh, 1, 1 / 60);
  assert.equal(spec(fresh, ['autopilot', '1', 'on']).code, 0);
  assert.equal(owner(fresh, 1), B);
});

test('a session is held by its own ticket before one without an owner (SPEC-0157 AC-5, AC-6, review)', () => {
  const repo = ownedRepo(['implement', null], ['implement', B]);
  const before = ticketOf(repo, 1);
  for (let i = 0; i < 2; i++) {
    const held = stopAs(repo, B);
    assert.equal(held.code, 2, held.err);
    assert.match(held.err, /^Autopilot: SPEC-0002 /, "session B is prompted about the ticket it drives");
  }
  assert.equal(ticketOf(repo, 1), before, "B's stops count no strike against the unowned ticket");
  assert.ok(!fs.existsSync(stateFile(repo, 1)));
  assert.match(stopAs(repo, A).err, /^Autopilot: SPEC-0001 /, 'a session that owns nothing is held by the unowned ticket');
  // Once B's own ticket no longer holds it, the unowned ticket does.
  assert.equal(spec(repo, ['block', '2', 'waiting']).code, 0);
  assert.match(stopAs(repo, B, false).err, /^Autopilot: SPEC-0001 /);
});

test('the hook state file cannot be edited (SPEC-0157 AC-3, review)', () => {
  const repo = ownedRepo(['design', A]);
  const file = path.relative(repo, stateFile(repo, 1)).replace(/\\/g, '/');
  for (const id of [A, B, null]) {
    const r = editAs(repo, id, file);
    assert.equal(r.code, 2, String(id));
    assert.match(r.err, /\.autopilot\.json is the hooks' own state/, String(id));
  }
  assert.equal(spec(repo, ['autopilot', '1', 'off']).code, 0);
  assert.equal(editAs(repo, A, file).code, 2, 'also with autopilot off');
  assert.equal(editAs(repo, A, 'specs/archive/SPEC-0009-x/.autopilot.json').code, 2);
});

test('withdraw and archive release the session, a reopen restores it (SPEC-0157 AC-8, review)', () => {
  const repo = ownedRepo(['implement', A], ['implement', A], ['implement', A]);
  const archived = (n) => fs.readdirSync(path.join(repo, 'specs', 'archive')).find(d => d.startsWith(`SPEC-000${n}`));

  assert.equal(spec(repo, ['withdraw', '1', 'Dropped']).code, 0);
  assert.ok(!fs.existsSync(path.join(repo, 'specs', 'archive', archived(1), '.autopilot.json')));
  assert.equal(statusOf(repo, 1).autopilotSession, null);

  setStatus(repo, 2, 'done');
  assert.equal(owner(repo, 2), null);
  assert.equal(spec(repo, ['archive', '2']).code, 0);
  assert.ok(!fs.existsSync(path.join(repo, 'specs', 'archive', archived(2), '.autopilot.json')));
  assert.equal(statusOf(repo, 2).autopilotSession, null);

  // A done ticket only hides its owner: the session that drove it holds it again when it is reopened.
  setStatus(repo, 3, 'done');
  assert.equal(owner(repo, 3), null);
  assert.equal(stopAs(repo, A).code, 0);
  assert.equal(spec(repo, ['reopen', '3', 'implement', 'review finding']).code, 0);
  assert.equal(owner(repo, 3), A);
  assert.match(stopAs(repo, A).err, /^Autopilot: SPEC-0003 /);
  assert.equal(stopAs(repo, B).code, 0);
});

test('a blocked or awaiting ticket keeps its owner (SPEC-0157 AC-8, review)', () => {
  const repo = ownedRepo(['implement', A]);
  assert.equal(spec(repo, ['block', '1', 'needs a decision']).code, 0);
  assert.equal(owner(repo, 1), A);
  assert.equal(stopAs(repo, A).code, 0, 'a blocked ticket lets its session stop');
  assert.equal(spec(repo, ['unblock', '1']).code, 0);
  assert.match(stopAs(repo, A, false).err, /^Autopilot: SPEC-0001 /);
  assert.equal(stopAs(repo, B).code, 0);

  const awaiting = awaitingTicket('proposal');
  asSession(awaiting, A, AUTOPILOT_ON());
  assert.equal(owner(awaiting, 1), A);
  assert.equal(stopAs(awaiting, A).code, 0, 'awaiting approval lets its session stop');
  assert.equal(spec(awaiting, ['approve', '1', '--by', 'Tester']).code, 0);
  assert.match(stopAs(awaiting, A, false).err, /^Autopilot: SPEC-0001 /);
  assert.equal(stopAs(awaiting, B).code, 0);
});

test('README, skill and knowledge base describe the owning session (SPEC-0157 AC-12)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  const docs = {
    'specs/README.md': readme,
    'spec-run skill': fs.readFileSync(path.join(OMS, '.claude', 'skills', 'spec-run', 'SKILL.md'), 'utf8'),
    'knowledge base': fs.readFileSync(path.join(OMS, 'oms-knowledge-base', 'delivery', 'spec-driven-development.md'), 'utf8'),
  };
  for (const [name, text] of Object.entries(docs)) {
    assert.match(text, /owning session/, `${name}: names the owning session`);
    assert.match(text, /\/spec-run[\s\S]{0,200}takes? (it|the ticket) over|takes? (it|the ticket) over[\s\S]{0,200}\/spec-run/, `${name}: /spec-run takes a ticket over`);
  }
  const rows = readme.split(/\r?\n/);
  // The hook table says whom each autopilot rule applies to.
  assert.match(rows.find(l => l.startsWith('| PreToolUse')), /for the owning session: blocks the `early` rules.*for every session: blocks edits to policies/, 'PreToolUse row');
  assert.match(rows.find(l => l.startsWith('| Stop')), /refuses to let the owning session stop/, 'Stop row');
  assert.match(readme, /no session bound/, 'README explains a ticket without an owner');
  assert.match(readme, /reopen[\s\S]{0,120}holds (it|that session) again/, 'README: a reopened ticket holds its session again');
  const processDoc = fs.readFileSync(path.join(SPECS, 'docs', '01-spec-driven-process.md'), 'utf8').split(/\r?\n/);
  assert.match(processDoc.find(l => l.startsWith('| **PreToolUse**')), /for the owning session: blocks code edits before the plan gate passes; for every session: blocks edits to policies/, 'process doc, PreToolUse row');
  assert.match(processDoc.find(l => l.startsWith('| **Stop**')), /refuses to let the owning session end its turn/, 'process doc, Stop row');
  const skill = docs['spec-run skill'];
  assert.match(skill, /every session/, 'the skill says which rules are not bound to the session');
  assert.match(skill, /`autopilot: on \(session …\)`[\s\S]{0,120}run the\s+command again/, 'the skill has the agent confirm that status names its session');
});

for (const name of ['developer-cockpit', 'knowledge-server']) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} has the session-aware engine (SPEC-0157 AC-12)`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    assert.ok(fs.readFileSync(path.join(repo, 'specs/tools/spec.mjs'), 'utf8').includes('autopilotSession'));
    // The owner's session id is local state: git must not offer it for a commit there either (review).
    assert.equal(spawnSync('git', ['check-ignore', '-q', 'specs/changes/X-1-a/.autopilot.json'], { cwd: repo }).status, 0, '.autopilot.json is ignored');
    assert.equal(fs.readFileSync(path.join(repo, 'specs/README.md'), 'utf8').replace(/\r/g, ''), fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8').replace(/\r/g, ''));
  });
}

// --- SPEC-0154: live verify progress -------------------------------------------------------------

const ISO = /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z$/;
const ZERO = 'node -e "process.exit(0)"';
// A verify command that holds the run open until the test writes tmp/release.
const WAIT_MJS = `import fs from 'node:fs';
fs.mkdirSync('tmp', { recursive: true });
fs.writeFileSync('tmp/started', '');
const end = Date.now() + 60000;
const tick = () => {
  if (fs.existsSync('tmp/release') || Date.now() > end) { fs.writeFileSync('tmp/released', ''); process.exit(0); }
  setTimeout(tick, 100);
};
tick();
`;

/** A temp repository whose module \`app\` (the repository root) has the given verify commands, and ticket 1 for it. */
function verifyRepo(commands) {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig({ modules: { app: { cwd: '.', verify: commands } } }) });
  fs.writeFileSync(path.join(repo, 'wait.mjs'), WAIT_MJS);
  fs.writeFileSync(path.join(repo, '.gitignore'), 'tmp/\nspecs/*/*/evidence/*.log\nspecs/*/*/evidence/progress.json\n');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  const created = spec(repo, ['new', 'T', '--modules', 'app', '--goal', 'g']);
  assert.equal(created.code, 0, created.err);
  return repo;
}
/** Starts `spec verify <n>` without waiting for it. */
function startVerify(repo, n = 1) {
  const child = spawn(process.execPath, [path.join(repo, 'specs', 'tools', 'spec.mjs'), 'verify', String(n)], { cwd: repo, stdio: 'ignore' });
  return { child, done: new Promise(res => child.on('exit', code => res(code))) };
}
const pause = ms => new Promise(r => setTimeout(r, ms));
async function until(fn, what) {
  const end = Date.now() + 30000;
  while (Date.now() < end) { const v = fn(); if (v) return v; await pause(100); }
  assert.fail(`timed out waiting for ${what}`);
}
const verifyOf = (repo, n = 1) => statusOf(repo, n).verify;
const verifyLines = (repo, n = 1) => spec(repo, ['status', String(n)]).out.split(/\r?\n/).filter(l => l.startsWith('  verify:'));
/** Waits until the run of ticket n is on command \`index\` and that command has started. */
const onCommand = (repo, index) => until(() => {
  const v = verifyOf(repo);
  return v?.command?.index === index && fs.existsSync(path.join(repo, 'tmp', 'started')) && v;
}, `command ${index}`);
/** Lets wait.mjs end and waits until it has. */
async function release(repo) {
  fs.mkdirSync(path.join(repo, 'tmp'), { recursive: true });
  fs.writeFileSync(path.join(repo, 'tmp', 'release'), '');
  await until(() => fs.existsSync(path.join(repo, 'tmp', 'released')), 'the held command to end');
}
/** A further ticket whose evidence says it ran these [command, seconds, exitCode?] of module app. */
function seedRun(repo, ranAt, commands, { archive = false } = {}) {
  const created = spec(repo, ['new', `Seed ${ranAt}`, '--modules', 'app']);
  const n = Number(created.out.match(/Created SPEC-(\d{4})/)[1]);
  const dir = ticketDirOf(repo, n);
  fs.mkdirSync(path.join(dir, 'evidence'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'evidence', 'last-run.json'), JSON.stringify({
    ranAt, result: 'pass', modules: ['app'], fingerprint: 'seed', policy: { errors: [], warnings: [] },
    commands: commands.map(([command, seconds, exitCode = 0]) => ({ module: 'app', command, exitCode, seconds, log: 'evidence/app-1.log' })),
  }));
  if (archive) {
    fs.mkdirSync(path.join(repo, 'specs', 'archive'), { recursive: true });
    fs.renameSync(dir, path.join(repo, 'specs', 'archive', path.basename(dir)));
  }
}
const withoutElapsed = v => ({
  ...v, stepElapsedSeconds: null, command: v.command && { ...v.command, elapsedSeconds: null },
  running: (v.running || []).map(c => ({ ...c, elapsedSeconds: null })),   // SPEC-0155: every running command
});
const progressPath = (repo, n = 1) => path.join(ticketDirOf(repo, n), 'evidence', 'progress.json');
/** A verification.md that passes the verify gate for a fixture ticket with AC-1. */
function writeVerification(repo, n = 1) {
  const ids = [...fs.readFileSync(path.join(repo, 'specs', 'policies', 'architecture-policies.md'), 'utf8').matchAll(/^###\s+(P-\d+)\s+[—–-]/gm)].map(m => m[1]);
  fs.writeFileSync(path.join(ticketDirOf(repo, n), 'verification.md'), [
    '# Verification', '', '## Acceptance Criteria Results', '', '| AC | Criterion | Evidence | Result |', '|---|---|---|---|',
    '| AC-1 | c | fixture test | PASS |', '', '## Goal Assessment', '', 'Met.', '', '## Policy Review', '',
    '| Policy | Title | Result | Notes |', '|---|---|---|---|', ...ids.map(p => `| ${p} | t | N/A | fixture |`), '',
    '## Reviews', '', '| Review | Ran | Findings |', '|---|---|---|', '| code-review | yes | 0 |', '| security-review | n/a — fixture | 0 |',
    '| acceptance-review | yes | 0 |', '', '## Automated Evidence', '', 'Passed.', '', '## Verdict', '', 'Verdict: GOAL MET', '',
  ].join('\n'));
}

test('status shows the command a running verify is on (SPEC-0154 AC-1)', { timeout: 90000 }, async () => {
  const repo = verifyRepo([ZERO, 'node wait.mjs']);
  const run = startVerify(repo);
  try {
    const v = await onCommand(repo, 2);
    assert.equal(v.state, 'running');
    assert.equal(v.step, 'commands');
    const c = v.command;
    assert.deepEqual([c.index, c.total, c.module, c.command, c.log], [2, 2, 'app', 'node wait.mjs', 'evidence/app-2.log']);
    assert.match(c.startedAt, ISO);
    assert.match(v.startedAt, ISO);
    assert.ok(Date.parse(v.startedAt) <= Date.parse(c.startedAt), 'the run started before its second command');
    assert.ok(fs.existsSync(path.join(ticketDirOf(repo, 1), c.log)), 'the log file it names');
    assert.equal(v.commands[0].exitCode, 0, 'the first command is done');
    assert.equal(v.commands[1].exitCode, null);
    const listed = JSON.parse(spec(repo, ['list', '--json']).out).tickets.find(t => t.id === 'SPEC-0001').verify;
    assert.deepEqual(withoutElapsed(listed), withoutElapsed(v));
  } finally {
    await release(repo);
  }
  assert.equal(await run.done, 0);
});

test('the status line names command, position, elapsed and expected time (SPEC-0154 AC-2)', { timeout: 120000 }, async () => {
  for (const history of [true, false]) {
    const repo = verifyRepo([ZERO, 'node wait.mjs']);
    if (history) seedRun(repo, '2026-12-01T00:00:00.000Z', [['node wait.mjs', 20]]);
    const run = startVerify(repo);
    try {
      await onCommand(repo, 2);
      const lines = verifyLines(repo);
      assert.equal(lines.length, 1, lines.join('\n'));
      assert.match(lines[0], history
        ? /^ {2}verify: {4}running, step 4 of 7 — command 2 of 2: \[app\] node wait\.mjs, \d+s of about 20s \(evidence\/app-2\.log\)$/
        : /^ {2}verify: {4}running, step 4 of 7 — command 2 of 2: \[app\] node wait\.mjs, \d+s, no earlier run to estimate from \(evidence\/app-2\.log\)$/);
    } finally {
      await release(repo);
    }
    assert.equal(await run.done, 0);
  }
});

test('the expected duration is the median of earlier successful runs (SPEC-0154 AC-3)', () => {
  const repo = verifyRepo([ZERO, 'node -e "1"']);
  seedRun(repo, '2026-12-01T00:00:00.000Z', [[ZERO, 10], [ZERO, 300, 1]]);
  seedRun(repo, '2026-12-02T00:00:00.000Z', [[ZERO, 20]]);
  seedRun(repo, '2026-12-03T00:00:00.000Z', [[ZERO, 60]], { archive: true });
  // Malformed evidence of another ticket does not stop the run (review).
  seedRun(repo, '2026-12-04T00:00:00.000Z', []);
  const broken = path.join(ticketDirOf(repo, 5), 'evidence', 'last-run.json');
  fs.writeFileSync(broken, JSON.stringify({ ...JSON.parse(fs.readFileSync(broken, 'utf8')), commands: [null, 'x'] }));
  const v = spec(repo, ['verify', '1']);
  assert.equal(v.code, 0, v.out + v.err);
  const commands = verifyOf(repo).commands;
  assert.equal(commands[0].expectedSeconds, 20, 'median of 10, 20 and 60; the failed run does not count');
  assert.equal(commands[1].expectedSeconds, null, 'no earlier run of this command');
});

test('a finished run reports its result and nothing running (SPEC-0154 AC-4)', () => {
  for (const [commands, state, code] of [[[ZERO], 'passed', 0], [[ZERO, 'node -e "process.exit(3)"'], 'failed', 1]]) {
    const repo = verifyRepo(commands);
    const r = spec(repo, ['verify', '1']);
    assert.equal(r.code, code, r.out + r.err);
    const v = verifyOf(repo);
    assert.equal(v.state, state);
    assert.equal(v.command, null);
    assert.match(v.endedAt, ISO);
    assert.equal(v.step, null);
    v.commands.forEach(c => assert.notEqual(c.exitCode, null, c.command));
    assert.deepEqual(verifyLines(repo), []);
    const run = JSON.parse(fs.readFileSync(path.join(ticketDirOf(repo, 1), 'evidence', 'last-run.json'), 'utf8'));
    // SPEC-0155 replaced the one fingerprint with per-module records; SPEC-0158 added queuedSeconds.
    assert.deepEqual(Object.keys(run), ['ranAt', 'result', 'queuedSeconds', 'modules', 'policy', 'commands', 'moduleRuns']);
    run.commands.forEach(c => assert.deepEqual(Object.keys(c), ['module', 'command', 'exitCode', 'seconds', 'log', 'ranAt']));
  }
});

test('a killed run shows as interrupted (SPEC-0154 AC-5)', { timeout: 90000 }, async () => {
  const repo = verifyRepo([ZERO, 'node wait.mjs']);
  const run = startVerify(repo);
  try {
    await onCommand(repo, 2);
    run.child.kill();
    await run.done;
    const v = verifyOf(repo);
    assert.equal(v.state, 'interrupted');
    assert.equal(v.command.index, 2);
    assert.equal(v.command.command, 'node wait.mjs');
    const lines = verifyLines(repo);
    assert.equal(lines.length, 1, lines.join('\n'));
    assert.match(lines[0], /^ {2}verify: {4}interrupted at command 2 of 2: \[app\] node wait\.mjs, started \d\d:\d\d UTC; the run's process is gone$/);
    assert.ok(!/running/.test(spec(repo, ['status', '1']).out));
    // A step cannot be announced over an interrupted run: it would never be shown (review).
    setStatus(repo, 1, 'verify');
    const before = fs.readFileSync(progressPath(repo));
    const step = spec(repo, ['step', '1', 'trace']);
    assert.equal(step.code, 1);
    assert.match(step.err, /interrupted; run `.*verify SPEC-0001` again/);
    assert.deepEqual(fs.readFileSync(progressPath(repo)), before);
  } finally {
    await release(repo);   // the orphaned command
  }
});

test("spec step shows the agent's verify step (SPEC-0154 AC-6)", () => {
  const repo = verifyRepo([ZERO]);
  assert.equal(spec(repo, ['verify', '1']).code, 0);
  setStatus(repo, 1, 'verify');
  const r = spec(repo, ['step', '1', 'review', 'second round']);
  assert.equal(r.code, 0, r.err);
  assert.match(r.out, /SPEC-0001: verify step 3 of 7 — acceptance review\./);
  const v = verifyOf(repo);
  assert.deepEqual([v.step, v.stepIndex, v.stepTotal, v.note, v.state], ['acceptance-review', 3, 7, 'second round', 'passed']);
  assert.match(v.stepStartedAt, ISO);
  assert.deepEqual(verifyLines(repo).length, 1);
  assert.match(verifyLines(repo)[0], /^ {2}verify: {4}step 3 of 7 — acceptance review: second round, \d+s \(run passed\)$/);
  for (const [step, index] of [['trace', 5], ['policy', 6], ['write-up', 7]]) {
    assert.equal(spec(repo, ['step', '1', step]).code, 0, step);
    assert.deepEqual([verifyOf(repo).step, verifyOf(repo).stepIndex, verifyOf(repo).note], [step, index, ''], step);
  }

  const before = fs.readFileSync(progressPath(repo));
  // Inherited property names are not steps either (review).
  for (const name of ['bogus', 'constructor', 'toString', '__proto__', 'evidence']) {
    const bogus = spec(repo, ['step', '1', name]);
    assert.equal(bogus.code, 1, name);
    assert.ok(bogus.err.includes('code-review|security-review|acceptance-review|trace|policy|write-up'), `${name}: ${bogus.err}`);
    assert.deepEqual(fs.readFileSync(progressPath(repo)), before, name);
  }
  setStatus(repo, 1, 'implement');
  const early = spec(repo, ['step', '1', 'trace']);
  assert.equal(early.code, 1);
  assert.match(early.err, /verify steps are announced at the verify stage/);
  assert.deepEqual(fs.readFileSync(progressPath(repo)), before);
});

test('an announced step ends with the verify stage or a new run (SPEC-0154 AC-7)', () => {
  const repo = verifyRepo([ZERO]);
  assert.equal(spec(repo, ['verify', '1']).code, 0);
  setStatus(repo, 1, 'verify');
  assert.equal(spec(repo, ['step', '1', 'review']).code, 0);
  assert.equal(verifyOf(repo).step, 'acceptance-review');

  assert.equal(spec(repo, ['reopen', '1', 'implement', 'review finding']).code, 0);
  assert.equal(verifyOf(repo).step, null);
  assert.deepEqual(verifyLines(repo), []);
  setStatus(repo, 1, 'verify');
  assert.equal(verifyOf(repo).step, null, 'the reopen ended the step, not only hid it');

  assert.equal(spec(repo, ['step', '1', 'review']).code, 0);
  assert.equal(spec(repo, ['verify', '1']).code, 0);
  assert.equal(verifyOf(repo).step, null, 'a new run replaces the announced step');

  assert.equal(spec(repo, ['step', '1', 'write-up']).code, 0);
  writeVerification(repo);
  const done = spec(repo, ['advance', '1']);
  assert.equal(done.code, 0, done.out + done.err);
  assert.equal(statusOf(repo, 1).meta.status, 'done');
  assert.equal(verifyOf(repo).step, null);
  assert.equal(spec(repo, ['reopen', '1', 'verify', 'one more look']).code, 0);
  assert.equal(verifyOf(repo).step, null, 'reaching done ended the step');
});

test('the progress file is local, protected and removed at archive (SPEC-0154 AC-8)', () => {
  const repo = verifyRepo([ZERO]);
  assert.equal(spec(repo, ['verify', '1']).code, 0);
  assert.ok(fs.existsSync(progressPath(repo)));
  assert.equal(statusOf(repo, 1).evidence.fresh, true);
  const rel = path.relative(repo, progressPath(repo)).replace(/\\/g, '/');
  assert.equal(spec(repo, ['hook', 'pre-tool'], hookInput(rel)).code, 2);
  // The ignore rule as this repository has it.
  assert.equal(spawnSync('git', ['check-ignore', '-q', 'specs/changes/X-1-a/evidence/progress.json'], { cwd: OMS }).status, 0);

  setStatus(repo, 1, 'done');
  assert.equal(spec(repo, ['archive', '1']).code, 0);
  const archived = path.join(repo, 'specs', 'archive', fs.readdirSync(path.join(repo, 'specs', 'archive')).find(d => d.startsWith('SPEC-0001')));
  assert.ok(!fs.existsSync(path.join(archived, 'evidence', 'progress.json')));
  assert.ok(fs.existsSync(path.join(archived, 'evidence', 'last-run.json')));
});

test('spec step waits for a live run, and a half-written progress file is ignored (SPEC-0154 AC-6, AC-1)', { timeout: 90000 }, async () => {
  const repo = verifyRepo(['node wait.mjs']);
  setStatus(repo, 1, 'verify');
  const run = startVerify(repo);
  try {
    await onCommand(repo, 1);
    const r = spec(repo, ['step', '1', 'trace']);
    assert.equal(r.code, 1);
    assert.match(r.err, /a verify run is in progress/);
  } finally {
    await release(repo);
  }
  assert.equal(await run.done, 0);

  fs.writeFileSync(progressPath(repo), '{"pid":');
  const s = spec(repo, ['status', '1', '--json']);
  assert.equal(s.code, 0, s.err);
  assert.equal(JSON.parse(s.out).verify, null);
  assert.equal(spec(repo, ['status', '1']).code, 0);
});

test('README, skill and knowledge base describe following a verification (SPEC-0154 AC-9)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  assert.ok(readme.includes('node specs/tools/spec.mjs step '), 'spec step in the commands block');
  assert.match(readme.split(/\r?\n/).find(l => l.includes('status SPEC-0003 --json')), /verify/, 'the status --json comment names verify');
  assert.match(readme, /^## Following a verification$/m);
  const skill = fs.readFileSync(path.join(OMS, '.claude', 'skills', 'spec-verify', 'SKILL.md'), 'utf8');
  for (const step of ['code-review', 'security-review', 'acceptance-review', 'trace', 'policy', 'write-up']) assert.ok(skill.includes(`spec step <id> ${step}`), `skill: ${step}`);
  const kb = fs.readFileSync(path.join(OMS, 'oms-knowledge-base', 'delivery', 'spec-driven-development.md'), 'utf8');
  assert.match(kb, /followed with `spec status`/);
  // The cockpit shows the progress since DC-0012; no document may call that a plan.
  assert.match(readme, /The\s+developer cockpit reads it there/);
  assert.match(skill, /`spec status` and the developer cockpit show/);
  assert.match(kb, /The\s+developer cockpit shows the same/);
  for (const [name, text] of [['README', readme], ['skill', skill], ['knowledge base', kb]]) assert.ok(!text.includes('DC-0012'), name);
  assert.ok(!readme.includes('written only by `spec verify` and `spec step`'), 'README: who writes the file');
});

for (const name of ['developer-cockpit', 'knowledge-server']) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} has the progress-aware engine (SPEC-0154 AC-9)`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    assert.ok(fs.readFileSync(path.join(repo, 'specs/tools/spec.mjs'), 'utf8').includes('progress.json'));
    assert.equal(spawnSync('git', ['check-ignore', '-q', 'specs/changes/X-1-a/evidence/progress.json'], { cwd: repo }).status, 0, 'progress.json is ignored');
  });
}

// --- SPEC-0155: verify evidence per module ---------------------------------------------------------

// A module's verify command: records `start|end <module> <ms>` in tmp/runs.log (run from the module's
// folder), sleeps the given milliseconds or holds until tmp/release, and fails while tmp/fail-<module> exists.
const MARK_MJS = `import fs from 'node:fs';
const [mod, arg = '0'] = process.argv.slice(2);
fs.mkdirSync('../tmp', { recursive: true });
const mark = kind => fs.appendFileSync('../tmp/runs.log', kind + ' ' + mod + ' ' + Date.now() + '\\n');
mark('start');
const fail = fs.existsSync('../tmp/fail-' + mod);
const done = () => { mark('end'); process.exit(fail ? 1 : 0); };
if (arg === 'hold') {
  const end = Date.now() + 60000;
  const tick = () => (fs.existsSync('../tmp/release') || Date.now() > end ? done() : setTimeout(tick, 100));
  tick();
} else setTimeout(done, Number(arg));
`;
const markCmd = (m, arg = 0) => `node ../mark.mjs ${m} ${arg}`;
/** A temp repository with one folder per module (each with x.txt) and ticket 1 for `ticket` (default: all of them).
 *  modules: { a: { arg, impacts, lock, verify } }; extra: further config keys. */
function modulesRepo(modules, { ticket = Object.keys(modules), extra = {} } = {}) {
  const cfgModules = Object.fromEntries(Object.entries(modules).map(([m, o]) => [m, {
    verify: o.verify || [markCmd(m, o.arg)], ...(o.impacts && { impacts: o.impacts }), ...(o.lock && { lock: o.lock }),
  }]));
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig({ modules: cfgModules, ...extra }) });
  fs.writeFileSync(path.join(repo, 'mark.mjs'), MARK_MJS);
  for (const m of Object.keys(modules)) {
    fs.mkdirSync(path.join(repo, m));
    fs.writeFileSync(path.join(repo, m, 'x.txt'), 'v1\n');
  }
  fs.writeFileSync(path.join(repo, '.gitignore'), 'tmp/\nspecs/*/*/evidence/*.log\nspecs/*/*/evidence/progress.json\n');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  const created = spec(repo, ['new', 'T', '--modules', ticket.join(','), '--goal', 'g']);
  assert.equal(created.code, 0, created.err);
  return repo;
}
/** The markers of the runs since the last clearRuns: [{ kind, mod, at }]. */
function runMarks(repo) {
  const f = path.join(repo, 'tmp', 'runs.log');
  if (!fs.existsSync(f)) return [];
  return fs.readFileSync(f, 'utf8').split(/\r?\n/).filter(Boolean).map(l => { const [kind, mod, at] = l.split(' '); return { kind, mod, at: Number(at) }; });
}
const startedModules = repo => [...new Set(runMarks(repo).filter(r => r.kind === 'start').map(r => r.mod))].sort();
const clearRuns = repo => fs.rmSync(path.join(repo, 'tmp', 'runs.log'), { force: true });
const touch = (repo, m) => fs.appendFileSync(path.join(repo, m, 'x.txt'), 'changed\n');
const verifyRun = (repo, ...flags) => spec(repo, ['verify', '1', ...flags]);
const lastRun = repo => JSON.parse(fs.readFileSync(path.join(ticketDirOf(repo, 1), 'evidence', 'last-run.json'), 'utf8'));
function setConfig(repo, change) {
  const f = path.join(repo, 'specs', 'config.json');
  const c = JSON.parse(fs.readFileSync(f, 'utf8'));
  change(c);
  fs.writeFileSync(f, JSON.stringify(c, null, 2));
}
/** The [start, end] of a module's (single) command in the marks. */
function interval(repo, m) {
  const marks = runMarks(repo);
  return [marks.find(r => r.kind === 'start' && r.mod === m)?.at, marks.find(r => r.kind === 'end' && r.mod === m)?.at];
}
const overlap = ([s1, e1], [s2, e2]) => s1 < e2 && s2 < e1;
// The engine as committed before SPEC-0155: it writes evidence with one fingerprint and no per-module records.
const LEGACY_ENGINE = () => git(OMS, 'show', 'deb2027:specs/tools/spec.mjs');

test('a first verify runs every module and records each (SPEC-0155)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  const r = verifyRun(repo);
  assert.equal(r.code, 0, r.out + r.err);
  assert.deepEqual(startedModules(repo), ['a', 'b']);
  assert.equal(lastRun(repo).result, 'pass');
});

test('only the changed module runs again (SPEC-0155 AC-1)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  assert.equal(verifyRun(repo).code, 0);
  const first = lastRun(repo);
  clearRuns(repo);
  touch(repo, 'b');
  const r = verifyRun(repo);
  assert.equal(r.code, 0, r.out + r.err);
  assert.deepEqual(startedModules(repo), ['b'], 'a did not start');
  assert.match(r.out, /\[a\] reused/);
  const run = lastRun(repo);
  assert.equal(run.result, 'pass');
  assert.equal(run.moduleRuns.a.reused, true);
  assert.equal(run.moduleRuns.a.ranAt, first.moduleRuns.a.ranAt, 'a keeps its earlier run time');
  assert.equal(run.moduleRuns.b.reused, false);
  assert.ok(Date.parse(run.moduleRuns.b.ranAt) > Date.parse(first.moduleRuns.b.ranAt));
  const cmdA = run.commands.find(c => c.module === 'a');
  assert.deepEqual([cmdA.reused, cmdA.ranAt, cmdA.exitCode], [true, first.moduleRuns.a.ranAt, 0]);
  assert.ok(!run.commands.find(c => c.module === 'b').reused);
  assert.equal(statusOf(repo, 1).evidence.fresh, true);
});

test('a changed module re-runs its consumers (SPEC-0155 AC-2)', () => {
  const repo = modulesRepo({ a: { impacts: ['b'] }, b: {} }, { ticket: ['a'] });
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(startedModules(repo), ['a', 'b']);
  clearRuns(repo);
  touch(repo, 'a');
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(startedModules(repo), ['a', 'b'], 'a changed, so its consumer b runs too');
  clearRuns(repo);
  touch(repo, 'b');
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(startedModules(repo), ['b'], 'b changed alone');
});

test('changed commands or a failed result re-run a module (SPEC-0155 AC-3)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  fs.mkdirSync(path.join(repo, 'tmp'), { recursive: true });
  fs.writeFileSync(path.join(repo, 'tmp', 'fail-b'), '');
  const failed = verifyRun(repo);
  assert.equal(failed.code, 1, 'b fails');
  assert.equal(lastRun(repo).moduleRuns.b.result, 'fail');
  fs.rmSync(path.join(repo, 'tmp', 'fail-b'));
  clearRuns(repo);
  const again = verifyRun(repo);
  assert.equal(again.code, 0, again.out);
  assert.deepEqual(startedModules(repo), ['b'], 'the failed module runs again, the passed one is reused');

  clearRuns(repo);
  setConfig(repo, c => { c.modules.a.verify = [markCmd('a'), markCmd('a', 1)]; });
  const changed = verifyRun(repo);
  assert.equal(changed.code, 0, changed.out);
  assert.deepEqual(startedModules(repo), ['a'], 'a has new commands');
  assert.deepEqual(lastRun(repo).moduleRuns.a.commands, [markCmd('a'), markCmd('a', 1)]);
});

test('--all runs every module (SPEC-0155 AC-4)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  assert.equal(verifyRun(repo).code, 0);
  clearRuns(repo);
  const r = verifyRun(repo, '--all');
  assert.equal(r.code, 0, r.out);
  assert.deepEqual(startedModules(repo), ['a', 'b']);
  const run = lastRun(repo);
  assert.ok(Object.values(run.moduleRuns).every(m => m.reused === false));
  assert.ok(run.commands.every(c => !c.reused));
  assert.doesNotMatch(r.out, /reused/);
});

test('stale modules are named (SPEC-0155 AC-5)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(statusOf(repo, 1).evidence.staleModules, []);
  touch(repo, 'b');
  const ev = statusOf(repo, 1).evidence;
  assert.equal(ev.fresh, false);
  assert.deepEqual(ev.staleModules, ['b']);
  assert.deepEqual(ev.moduleRuns.map(m => m.module).sort(), ['a', 'b']);
  assert.match(spec(repo, ['status', '1']).out, /stale: b\b/);
  setStatus(repo, 1, 'verify');
  writeVerification(repo);
  const adv = spec(repo, ['advance', '1']);
  assert.equal(adv.code, 1);
  assert.match(adv.out, /evidence is stale for module\(s\) b:/);
  assert.equal(verifyRun(repo).code, 0);
  const after = statusOf(repo, 1).evidence;
  assert.deepEqual([after.fresh, after.staleModules], [true, []]);
});

test('independent modules run at the same time, locked or related ones do not (SPEC-0155 AC-6)', { timeout: 120000 }, () => {
  const repo = modulesRepo({ a: { arg: 2000 }, b: { arg: 2000 } });
  const run = (...flags) => { clearRuns(repo); const r = verifyRun(repo, '--all', ...flags); assert.equal(r.code, 0, r.out + r.err); };

  run();   // no verify.concurrency: the default is 2
  assert.ok(overlap(interval(repo, 'a'), interval(repo, 'b')), `independent modules overlap: ${JSON.stringify(runMarks(repo))}`);

  setConfig(repo, c => { c.modules.a.lock = 'x'; c.modules.b.lock = 'x'; });
  run();
  assert.ok(!overlap(interval(repo, 'a'), interval(repo, 'b')), 'modules sharing a lock do not overlap');

  setConfig(repo, c => { delete c.modules.a.lock; delete c.modules.b.lock; c.modules.a.impacts = ['b']; });
  run();
  assert.ok(interval(repo, 'b')[0] >= interval(repo, 'a')[1], 'the consumer starts after the module it consumes ended');

  setConfig(repo, c => { delete c.modules.a.impacts; c.verify = { concurrency: 1 }; });
  run();
  assert.ok(!overlap(interval(repo, 'a'), interval(repo, 'b')), 'a limit of 1 runs one module at a time');
});

test('status shows every running command (SPEC-0155 AC-7)', { timeout: 90000 }, async () => {
  const repo = modulesRepo({ a: { arg: 'hold' }, b: { arg: 'hold' } });
  const run = startVerify(repo);
  try {
    const v = await until(() => { const x = verifyOf(repo); return x?.running?.length === 2 && x; }, 'two running commands');
    assert.equal(v.state, 'running');
    assert.deepEqual(v.running.map(c => c.module).sort(), ['a', 'b']);
    for (const c of v.running) {
      assert.equal(c.total, 2);
      assert.ok(Number.isInteger(c.elapsedSeconds), 'elapsed');
      assert.match(c.log, /^evidence\/[ab]-1\.log$/);
      assert.match(c.startedAt, ISO);
    }
    assert.ok(v.command && v.running.some(c => c.index === v.command.index), 'command is one of the running ones');
    const [line] = verifyLines(repo);
    assert.match(line, /commands \d and \d of 2: /);
    assert.match(line, /\[a\] node \.\.\/mark\.mjs a hold, \d+s/);
    assert.match(line, /\[b\] node \.\.\/mark\.mjs b hold, \d+s/);
  } finally {
    fs.mkdirSync(path.join(repo, 'tmp'), { recursive: true });
    fs.writeFileSync(path.join(repo, 'tmp', 'release'), '');
    assert.equal(await run.done, 0);
  }
  const v = verifyOf(repo);
  assert.deepEqual([v.state, v.running, v.command], ['passed', [], null]);
});

test('evidence from before the change still counts (SPEC-0155 AC-8)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  const engine = path.join(repo, 'specs', 'tools', 'spec.mjs');
  const current = fs.readFileSync(engine, 'utf8');
  const legacy = LEGACY_ENGINE();
  const freshUnder = source => { fs.writeFileSync(engine, source); return statusOf(repo, 1).evidence.fresh; };

  fs.writeFileSync(engine, legacy);
  assert.equal(verifyRun(repo).code, 0);
  const old = lastRun(repo);
  assert.ok(old.fingerprint && !old.moduleRuns, 'a legacy file');
  assert.deepEqual([freshUnder(legacy), freshUnder(current)], [true, true]);
  setStatus(repo, 1, 'verify');
  writeVerification(repo);
  const gate = spec(repo, ['gate', '1', 'verify']);
  assert.equal(gate.code, 0, gate.out);

  touch(repo, 'b');
  assert.deepEqual([freshUnder(legacy), freshUnder(current)], [false, false]);
  assert.deepEqual(statusOf(repo, 1).evidence.staleModules, ['a', 'b'], 'a legacy file cannot tell which module changed');
  assert.match(spec(repo, ['gate', '1', 'verify']).out, /evidence is stale: code changed after the last `spec verify`/);

  clearRuns(repo);
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(startedModules(repo), ['a', 'b'], 'the first run after a legacy file runs every module');
  assert.ok(lastRun(repo).moduleRuns);
});

test('README, skill and knowledge base describe module reuse (SPEC-0155 AC-9)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  assert.match(readme, /^## Re-running a verification$/m);
  const rerun = readme.split(/^## Re-running a verification$/m)[1].split(/^## /m)[0];
  for (const phrase of ['--all', 'reused', 'impacts', '"concurrency"', '"lock"', 'stale']) assert.ok(rerun.includes(phrase), `README: ${phrase}`);
  assert.ok(readme.includes('node specs/tools/spec.mjs verify SPEC-0003 --all'), 'README: --all in the commands block');
  const skill = fs.readFileSync(path.join(OMS, '.claude', 'skills', 'spec-verify', 'SKILL.md'), 'utf8');
  assert.match(skill, /only the modules that changed/);
  assert.ok(skill.includes('--all'), 'skill: --all');
  const kb = fs.readFileSync(path.join(OMS, 'oms-knowledge-base', 'delivery', 'spec-driven-development.md'), 'utf8');
  assert.match(kb, /re-runs only the modules that changed/);
});

for (const name of ['developer-cockpit', 'knowledge-server']) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} has the per-module engine (SPEC-0155 AC-9)`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    assert.ok(fs.readFileSync(path.join(repo, 'specs/tools/spec.mjs'), 'utf8').includes('moduleRuns'));
    assert.match(fs.readFileSync(path.join(repo, 'specs/README.md'), 'utf8'), /^## Re-running a verification$/m);
  });
}

// --- SPEC-0155 review round 1 -------------------------------------------------------------------

test('a consumer listed first still waits for the module it consumes (SPEC-0155 AC-6)', { timeout: 60000 }, () => {
  const repo = modulesRepo({ b: { arg: 1500 }, a: { arg: 1500, impacts: ['b'] } }, { ticket: ['b', 'a'] });
  const r = verifyRun(repo);
  assert.equal(r.code, 0, r.out + r.err);
  assert.ok(interval(repo, 'b')[0] >= interval(repo, 'a')[1], `b started after a ended: ${JSON.stringify(runMarks(repo))}`);
});

test('a module whose run throws fails, with its commands recorded (SPEC-0155 AC-3)', () => {
  const repo = modulesRepo({ a: {}, b: { verify: [markCmd('b'), markCmd('b', 1)] } });
  // The engine cannot open b's first log: the run of module b throws before any command starts.
  fs.mkdirSync(path.join(ticketDirOf(repo, 1), 'evidence', 'b-1.log'), { recursive: true });
  const r = verifyRun(repo);
  assert.equal(r.code, 1, r.out + r.err);
  assert.deepEqual(startedModules(repo), ['a']);
  const run = lastRun(repo);
  assert.equal(run.result, 'fail');
  assert.equal(run.moduleRuns.b.result, 'fail');
  assert.equal(run.moduleRuns.a.result, 'pass');
  assert.deepEqual(run.commands.filter(c => c.module === 'b').map(c => [c.command, c.exitCode]), [[markCmd('b'), null], [markCmd('b', 1), null]]);
  assert.equal(statusOf(repo, 1).evidence.result, 'fail');
  assert.deepEqual(verifyOf(repo).running, []);

  fs.rmSync(path.join(ticketDirOf(repo, 1), 'evidence', 'b-1.log'), { recursive: true });
  clearRuns(repo);
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(startedModules(repo), ['b'], 'the failed module runs again, the passed one is reused');
});

test('a module is reused only with its command entries (SPEC-0155 AC-1)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  assert.equal(verifyRun(repo).code, 0);
  const f = path.join(ticketDirOf(repo, 1), 'evidence', 'last-run.json');
  const run = JSON.parse(fs.readFileSync(f, 'utf8'));
  run.commands = run.commands.filter(c => c.module !== 'b');
  fs.writeFileSync(f, JSON.stringify(run));
  clearRuns(repo);
  assert.equal(verifyRun(repo).code, 0);
  assert.deepEqual(startedModules(repo), ['b']);
  assert.equal(lastRun(repo).commands.filter(c => c.module === 'b').length, 1);
});

test('a module edited after its own commands ended is stale (SPEC-0155 AC-5)', { timeout: 90000 }, async () => {
  const repo = modulesRepo({ a: {}, b: { arg: 'hold' } });
  const run = startVerify(repo);
  try {
    // The engine records a's exit, then takes a's fingerprint; the margin lets it finish before the edit.
    await until(() => verifyOf(repo)?.commands?.find(c => c.module === 'a')?.exitCode === 0
      && runMarks(repo).some(m => m.kind === 'start' && m.mod === 'b'), 'a done while b runs');
    await pause(1500);
    touch(repo, 'a');
  } finally {
    fs.mkdirSync(path.join(repo, 'tmp'), { recursive: true });
    fs.writeFileSync(path.join(repo, 'tmp', 'release'), '');
    assert.equal(await run.done, 0);
  }
  assert.deepEqual(statusOf(repo, 1).evidence.staleModules, ['a'], 'the edit came after a was tested');
});

// --- SPEC-0162: file failures in archive and verify --------------------------------------------------

/** Every file under a folder: { relative path: contents }. */
function filesOf(dir) {
  const out = {};
  const walk = d => fs.readdirSync(d, { withFileTypes: true }).forEach(e => {
    const p = path.join(d, e.name);
    if (e.isDirectory()) walk(p); else out[path.relative(dir, p).replace(/\\/g, '/')] = fs.readFileSync(p);
  });
  walk(dir);
  return out;
}
const archiveTarget = (repo, n = 1) => path.join(repo, 'specs', 'archive', path.basename(ticketDirOf(repo, n)));
/** Makes the move to specs/archive fail: a non-empty folder with the ticket's name is already there. */
function blockArchive(repo, n = 1) {
  fs.mkdirSync(archiveTarget(repo, n), { recursive: true });
  fs.writeFileSync(path.join(archiveTarget(repo, n), 'keep.txt'), 'obstacle\n');
}
const unblockArchive = (repo, n = 1) => fs.rmSync(archiveTarget(repo, n), { recursive: true, force: true });
/** A ticket with a verify run (logs, progress.json, last-run.json) and autopilot on, at the given status. */
function archivableRepo(status = 'done') {
  const repo = verifyRepo([ZERO]);
  assert.equal(spec(repo, ['verify', '1']).code, 0);
  asSession(repo, 'sess-1', AUTOPILOT_ON(1));
  setStatus(repo, 1, status);
  const ev = fs.readdirSync(path.join(ticketDirOf(repo, 1), 'evidence'));
  assert.ok(ev.some(f => f.endsWith('.log')) && ev.includes('progress.json') && ev.includes('last-run.json'), ev.join(','));
  assert.ok(fs.existsSync(stateFile(repo, 1)));
  return repo;
}
const archivedDir = (repo, n = 1) => {
  const d = fs.readdirSync(path.join(repo, 'specs', 'archive')).find(x => x.startsWith(`SPEC-${String(n).padStart(4, '0')}`));
  return d && path.join(repo, 'specs', 'archive', d);
};
const linesMatching = (text, re) => text.split(/\r?\n/).filter(l => re.test(l)).length;

test('an archive that cannot move the folder changes nothing (SPEC-0162 AC-1)', () => {
  const repo = archivableRepo();
  const dir = ticketDirOf(repo, 1);
  blockArchive(repo);
  const before = filesOf(dir);
  const r = spec(repo, ['archive', '1']);
  assert.notEqual(r.code, 0);
  assert.ok(r.err.includes(path.basename(dir)), r.err);
  assert.match(r.err, /EPERM|ENOTEMPTY|EEXIST/);
  assert.match(r.err, /nothing was changed/);
  assert.doesNotMatch(r.err, /^\s+at /m, 'no stack trace');
  assert.deepEqual(filesOf(dir), before);
});

test('a retried archive logs archived once (SPEC-0162 AC-2)', () => {
  const repo = archivableRepo();
  blockArchive(repo);
  assert.notEqual(spec(repo, ['archive', '1']).code, 0);
  assert.notEqual(spec(repo, ['archive', '1']).code, 0);
  unblockArchive(repo);
  const r = spec(repo, ['archive', '1']);
  assert.equal(r.code, 0, r.err);
  const text = fs.readFileSync(path.join(archivedDir(repo), 'ticket.md'), 'utf8');
  assert.equal(linesMatching(text, /— archived$/), 1);
});

test('a successful archive keeps the evidence and drops logs and state (SPEC-0162 AC-3)', () => {
  const repo = archivableRepo();
  const name = path.basename(ticketDirOf(repo, 1));
  const r = spec(repo, ['archive', '1']);
  assert.equal(r.code, 0, r.err);
  assert.ok(!fs.existsSync(path.join(repo, 'specs', 'changes', name)));
  const dir = archivedDir(repo);
  const text = fs.readFileSync(path.join(dir, 'ticket.md'), 'utf8');
  assert.match(text, /^autopilot: false$/m);
  assert.equal(linesMatching(text, /— archived$/), 1);
  assert.ok(fs.existsSync(path.join(dir, 'evidence', 'last-run.json')));
  const left = Object.keys(filesOf(dir));
  assert.ok(!left.some(f => f.endsWith('.log') || f.endsWith('.autopilot.json') || f.endsWith('progress.json')), left.join(','));
});

test('archiving a ticket that is not done changes nothing (SPEC-0162 AC-4)', () => {
  const repo = archivableRepo('verify');
  const dir = ticketDirOf(repo, 1);
  const before = filesOf(dir);
  const r = spec(repo, ['archive', '1']);
  assert.notEqual(r.code, 0);
  assert.match(r.err, /only done tickets can be archived/);
  assert.deepEqual(filesOf(dir), before);
  assert.ok(!fs.existsSync(archiveTarget(repo)));
});

test('a successful withdraw is unchanged, a blocked one changes nothing (SPEC-0162 AC-7)', () => {
  const repo = archivableRepo('design');
  const dir = ticketDirOf(repo, 1);
  blockArchive(repo);
  const before = filesOf(dir);
  const blocked = spec(repo, ['withdraw', '1', 'Dropped']);
  assert.notEqual(blocked.code, 0);
  assert.deepEqual(filesOf(dir), before, 'a withdraw that cannot move changes nothing');
  unblockArchive(repo);
  const r = spec(repo, ['withdraw', '1', 'Dropped']);
  assert.equal(r.code, 0, r.err);
  const text = fs.readFileSync(path.join(archivedDir(repo), 'ticket.md'), 'utf8');
  assert.match(text, /^status: withdrawn$/m);
  assert.equal(linesMatching(text, /— withdrawn: Dropped$/), 1);
  assert.ok(!fs.existsSync(path.join(archivedDir(repo), '.autopilot.json')));
});

// Loaded into the engine with --import: refuses every move into specs/archive with EPERM, as Windows
// does while another program holds the folder open.
const RENAME_FAULT_MJS = `import fs from 'node:fs';
const { renameSync } = fs;
fs.renameSync = (from, to) => {
  if (/[\\\\/]archive[\\\\/]/.test(String(to))) throw Object.assign(new Error('EPERM: operation not permitted, rename'), { code: 'EPERM' });
  return renameSync(from, to);
};
`;
function specRefusingMoves(repo, args) {
  fs.writeFileSync(path.join(repo, 'rename-fault.mjs'), RENAME_FAULT_MJS);
  const r = spawnSync(process.execPath, ['--import', './rename-fault.mjs', path.join('specs', 'tools', 'spec.mjs'), ...args], { cwd: repo, encoding: 'utf8' });
  return { code: r.status, out: r.stdout, err: r.stderr };
}

test('a move refused with EPERM changes nothing, for archive and withdraw (SPEC-0162 AC-1, AC-7)', () => {
  for (const [status, args, line] of [['done', ['archive', '1'], /— archived$/], ['design', ['withdraw', '1', 'Dropped'], /— withdrawn: Dropped$/]]) {
    const repo = archivableRepo(status);
    const dir = ticketDirOf(repo, 1);
    const before = filesOf(dir);
    const refused = specRefusingMoves(repo, args);
    assert.notEqual(refused.code, 0, args[0]);
    assert.match(refused.err, /EPERM; nothing was changed/, args[0]);
    assert.doesNotMatch(refused.err, /^\s+at /m, `${args[0]}: no stack trace`);
    assert.deepEqual(filesOf(dir), before, `${args[0]}: nothing changed`);
    const r = spec(repo, args);
    assert.equal(r.code, 0, `${args[0]} once the folder is free: ${r.err}`);
    assert.equal(linesMatching(fs.readFileSync(path.join(archivedDir(repo), 'ticket.md'), 'utf8'), line), 1, args[0]);
  }
});

// Loaded into the engine with --import: fails the header write of the log whose path contains
// SPEC_FAULT_LOG, and records which .log descriptors were opened and how often each was closed.
// Descriptor numbers are reused once closed, so each open of a log is its own entry.
const FAULT_MJS = `import fs from 'node:fs';
const opens = [], live = new Map();
const { openSync, writeSync, closeSync } = fs;
fs.openSync = (p, ...rest) => {
  const fd = openSync(p, ...rest);
  if (String(p).endsWith('.log')) {
    const entry = { path: String(p), closes: 0 };
    opens.push(entry);
    live.set(fd, entry);
  } else live.delete(fd);
  return fd;
};
fs.writeSync = (fd, ...rest) => {
  if (process.env.SPEC_FAULT_LOG && live.get(fd)?.path.includes(process.env.SPEC_FAULT_LOG)) {
    throw Object.assign(new Error('EIO: i/o error, write'), { code: 'EIO' });
  }
  return writeSync(fd, ...rest);
};
fs.closeSync = fd => {
  const entry = live.get(fd);
  const r = closeSync(fd);
  if (entry) { entry.closes++; live.delete(fd); }
  return r;
};
process.on('exit', () => fs.writeFileSync(process.env.SPEC_FAULT_OUT, JSON.stringify(opens)));
`;
/** Runs `spec verify 1` with fault.mjs loaded; faultLog names the log to fail (or none). */
function faultyVerify(repo, faultLog) {
  fs.writeFileSync(path.join(repo, 'fault.mjs'), FAULT_MJS);
  const out = path.join(repo, 'fault-out.json');
  fs.rmSync(out, { force: true });
  const r = spawnSync(process.execPath, ['--import', './fault.mjs', path.join('specs', 'tools', 'spec.mjs'), 'verify', '1'], {
    cwd: repo, encoding: 'utf8', env: { ...process.env, SPEC_FAULT_OUT: out, SPEC_FAULT_LOG: faultLog || '' },
  });
  return { code: r.status, out: r.stdout, err: r.stderr, fds: JSON.parse(fs.readFileSync(out, 'utf8')) };
}

test('a verify log that cannot be written fails only its module (SPEC-0162 AC-5)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  const r = faultyVerify(repo, 'a-1.log');
  assert.equal(r.code, 1, r.out + r.err);
  assert.doesNotMatch(r.err, /^\s+at /m, 'no stack trace');
  const run = lastRun(repo);
  assert.equal(run.result, 'fail');
  assert.equal(run.moduleRuns.a.result, 'fail');
  assert.equal(run.commands.find(c => c.module === 'a').exitCode, null);
  assert.equal(run.commands.find(c => c.module === 'b').exitCode, 0);
  assert.equal(run.moduleRuns.b.result, 'pass');
  assert.equal(JSON.parse(fs.readFileSync(path.join(ticketDirOf(repo, 1), 'evidence', 'progress.json'), 'utf8')).state, 'failed');
});

test('every verify log the run opened is closed once (SPEC-0162 AC-6)', () => {
  for (const faultLog of [null, 'a-1.log']) {
    const repo = modulesRepo({ a: {}, b: {} });
    const { fds: opens } = faultyVerify(repo, faultLog);
    const label = faultLog || 'no fault';
    assert.deepEqual(opens.map(o => path.basename(o.path)).sort(), ['a-1.log', 'b-1.log'], `opened (${label})`);
    for (const o of opens) assert.equal(o.closes, 1, `${path.basename(o.path)} closed once (${label})`);
  }
});

test('README describes archiving (SPEC-0162 AC-1)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  assert.match(readme, /^## Archiving a ticket$/m);
  const section = readme.split(/^## Archiving a ticket$/m)[1].split(/^## /m)[0];
  assert.match(section, /changes nothing/);
  assert.ok(readme.indexOf('## Archiving a ticket') < readme.indexOf('## Withdrawing a ticket'));
});

for (const name of ['developer-cockpit', 'knowledge-server']) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} has the archive-safe engine (SPEC-0162 AC-8)`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    const src = fs.readFileSync(path.join(repo, 'specs/tools/spec.mjs'), 'utf8');
    const move = src.slice(src.indexOf('function moveToArchive'));
    assert.ok(move.slice(0, move.indexOf('\n}\n')).includes('nothing was changed'));
  });
}

// --- SPEC-0166: --words in free text ------------------------------------------------------------------

function textRepo() {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  const created = spec(repo, ['new', 'T', '--modules', 'app', '--goal', 'g']);
  assert.equal(created.code, 0, created.err);
  return repo;
}
const lastLog = repo => ticketText(repo).trimEnd().split(/\r?\n/).pop();
const unquote = v => String(v ?? '').replace(/^(["'])(.*)\1$/, '$2');
const ok = r => assert.equal(r.code, 0, r.out + r.err);

test('a note keeps a --word and the words after it (SPEC-0166 AC-1)', () => {
  const repo = textRepo();
  ok(spec(repo, ['note', '1', 'use', '--no-wait', 'for', 'callers']));
  assert.match(lastLog(repo), / — use --no-wait for callers$/);
});

test('a note may start or end with a --word (SPEC-0166 AC-2)', () => {
  const repo = textRepo();
  ok(spec(repo, ['note', '1', '--all is the only answer']));
  assert.match(lastLog(repo), / — --all is the only answer$/);
  ok(spec(repo, ['note', '1', 'run', 'it', 'with', '--all']));
  assert.match(lastLog(repo), / — run it with --all$/);
});

test('a block reason keeps its --words (SPEC-0166 AC-3)', () => {
  const repo = textRepo();
  ok(spec(repo, ['block', '1', 'waiting', 'for', '--base', 'support']));
  assert.equal(unquote(meta(repo).blocked_reason), 'waiting for --base support');
  assert.match(lastLog(repo), /waiting for --base support$/);
});

test('request-changes keeps --words and reads --by (SPEC-0166 AC-4)', () => {
  const repo = awaitingTicket('design');
  ok(spec(repo, ['request-changes', '1', 'drop', 'the', '--force', 'flag', '--by', 'Ada']));
  assert.equal(unquote(meta(repo).changes_requested), 'drop the --force flag');
  assert.equal(unquote(meta(repo).changes_requested_by), 'Ada');
  assert.match(lastLog(repo), /changes requested on design by Ada: drop the --force flag$/);
});

test('request-changes without --by keeps --words (SPEC-0166 AC-5)', () => {
  const repo = awaitingTicket('design');
  ok(spec(repo, ['request-changes', '1', 'drop', 'the', '--force', 'flag']));
  assert.equal(unquote(meta(repo).changes_requested), 'drop the --force flag');
  assert.equal(unquote(meta(repo).changes_requested_by), 'Spec Test');
});

test('reopen, withdraw and step keep --words (SPEC-0166 AC-6)', () => {
  const text = ['see', '--all', 'in', 'the', 'notes'];
  const reopened = textRepo();
  setStatus(reopened, 1, 'plan');
  ok(spec(reopened, ['reopen', '1', 'design', ...text]));
  assert.match(lastLog(reopened), /reopened at design: see --all in the notes$/);

  const withdrawn = textRepo();
  ok(spec(withdrawn, ['withdraw', '1', ...text]));
  const dir = fs.readdirSync(path.join(withdrawn, 'specs', 'archive')).find(d => d.startsWith('SPEC-0001'));
  const archivedText = fs.readFileSync(path.join(withdrawn, 'specs', 'archive', dir, 'ticket.md'), 'utf8');
  assert.match(archivedText, /withdrawn: see --all in the notes$/m);
  assert.match(archivedText, /^withdrawn_reason: ["']?see --all in the notes["']?$/m);

  const stepped = textRepo();
  setStatus(stepped, 1, 'verify');
  ok(spec(stepped, ['step', '1', 'trace', ...text]));
  assert.equal(statusOf(stepped, 1).verify.note, 'see --all in the notes');
});

test('set title keeps --words (SPEC-0166 AC-7)', () => {
  const repo = textRepo();
  ok(spec(repo, ['set', '1', 'title', 'Use', '--all', 'for', 'a', 'full', 'run']));
  assert.equal(unquote(meta(repo).title), 'Use --all for a full run');
});

test('a note without text still fails with its usage (SPEC-0166 AC-8)', () => {
  const repo = textRepo();
  const before = ticketText(repo);
  const r = spec(repo, ['note', '1']);
  assert.notEqual(r.code, 0);
  assert.match(r.err, /usage: .*note <id>/);
  assert.equal(ticketText(repo), before);
});

test('commands without free text read their options as before (SPEC-0166 AC-9)', () => {
  const repo = textRepo();
  ok(spec(repo, ['new', 'Second', '--modules', 'app', '--goal', 'g']));
  ok(spec(repo, ['withdraw', '2', 'dropped']));
  const listed = spec(repo, ['list', '--all', '--json']);
  ok(listed);
  assert.deepEqual(JSON.parse(listed.out).tickets.map(t => t.id).sort(), ['SPEC-0001', 'SPEC-0002']);
  const status = spec(repo, ['status', '1', '--json']);
  ok(status);
  assert.equal(JSON.parse(status.out).id, 'SPEC-0001');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'base');
  const check = spec(repo, ['check', '--base', 'HEAD']);
  assert.equal(check.code, 0, check.out + check.err);
  assert.match(check.out, /HEAD/);
});

// --- SPEC-0163: extra verify inputs -------------------------------------------------------------------

/** modulesRepo with modules a and b, where a lists `inputs`; shared/x.txt is committed. Ticket 1 has both. */
function inputsRepo(inputs) {
  const repo = modulesRepo({ a: {}, b: {} });
  fs.mkdirSync(path.join(repo, 'shared'));
  fs.writeFileSync(path.join(repo, 'shared', 'x.txt'), 'one\ntwo\n');
  fs.appendFileSync(path.join(repo, '.gitignore'), '*.ignored\n');
  setConfig(repo, c => { c.modules.a.inputs = inputs; });
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'inputs');
  return repo;
}
/** Runs verify, which must pass, and returns the modules whose commands started. */
function rerunOf(repo) {
  clearRuns(repo);
  const r = verifyRun(repo);
  assert.equal(r.code, 0, r.out + r.err);
  return startedModules(repo);
}
const editShared = repo => fs.appendFileSync(path.join(repo, 'shared', 'x.txt'), 'changed\n');

test('an input change re-runs its module (SPEC-0163 AC-1)', () => {
  const repo = inputsRepo(['shared/x.txt']);
  assert.deepEqual(rerunOf(repo), ['a', 'b']);
  editShared(repo);
  assert.ok(rerunOf(repo).includes('a'));
  assert.equal(lastRun(repo).moduleRuns.a.reused, false);
});

test('an input change leaves other modules reused (SPEC-0163 AC-2)', () => {
  const repo = inputsRepo(['shared/x.txt']);
  rerunOf(repo);
  editShared(repo);
  assert.deepEqual(rerunOf(repo), ['a']);
  assert.equal(lastRun(repo).moduleRuns.b.reused, true);
});

test('an input change makes the evidence stale (SPEC-0163 AC-3)', () => {
  const repo = inputsRepo(['shared/x.txt']);
  rerunOf(repo);
  setStatus(repo, 1, 'verify');
  writeVerification(repo);
  const before = spec(repo, ['gate', '1', 'verify']);
  assert.equal(before.code, 0, before.out);
  editShared(repo);
  const gate = spec(repo, ['gate', '1', 'verify']);
  assert.equal(gate.code, 1, gate.out);
  assert.match(gate.out, /evidence is stale for module\(s\) a:/);
  assert.deepEqual(statusOf(repo, 1).evidence.staleModules, ['a']);
});

test('a folder input counts changes, additions and deletions, not ignored files (SPEC-0163 AC-4)', () => {
  const repo = inputsRepo(['shared']);
  const file = name => path.join(repo, 'shared', name);
  rerunOf(repo);
  editShared(repo);
  assert.deepEqual(rerunOf(repo), ['a'], 'a changed file');
  fs.writeFileSync(file('new.txt'), 'new\n');
  assert.deepEqual(rerunOf(repo), ['a'], 'an added, uncommitted file');
  fs.rmSync(file('x.txt'));
  assert.deepEqual(rerunOf(repo), ['a'], 'a deleted file');
  fs.writeFileSync(file('é.txt'), 'new\n');
  assert.deepEqual(rerunOf(repo), ['a'], 'a file whose name git would quote');
  fs.writeFileSync(file('build.ignored'), 'output\n');
  assert.deepEqual(rerunOf(repo), [], 'an ignored file');
});

test('unchanged inputs are reused across commits and line endings (SPEC-0163 AC-5)', () => {
  const repo = inputsRepo(['shared/x.txt']);
  editShared(repo);
  rerunOf(repo);
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'same content');
  assert.deepEqual(rerunOf(repo), [], 'after a commit');
  const f = path.join(repo, 'shared', 'x.txt');
  fs.writeFileSync(f, fs.readFileSync(f, 'utf8').replace(/\n/g, '\r\n'));
  assert.deepEqual(rerunOf(repo), [], 'with CRLF line endings');
});

test('evidence from before inputs is still valid without inputs (SPEC-0163 AC-6)', () => {
  const repo = modulesRepo({ a: {}, b: {} });
  const engine = path.join(repo, 'specs', 'tools', 'spec.mjs');
  // The engine as committed before SPEC-0163: per-module evidence, no inputs.
  const before = git(OMS, 'show', '5174520:specs/tools/spec.mjs');
  assert.ok(!before.includes('moduleInputs'));
  fs.writeFileSync(engine, before);
  assert.deepEqual(rerunOf(repo), ['a', 'b']);
  fs.writeFileSync(engine, NEW_ENGINE());
  assert.deepEqual(rerunOf(repo), []);
});

test('a missing input is no error and counts once it appears (SPEC-0163 AC-7)', () => {
  const repo = inputsRepo(['shared/later.txt']);
  assert.deepEqual(rerunOf(repo), ['a', 'b']);
  assert.deepEqual(rerunOf(repo), []);
  fs.writeFileSync(path.join(repo, 'shared', 'later.txt'), 'here\n');
  assert.deepEqual(rerunOf(repo), ['a']);
});

test('an unusable input fails before any command (SPEC-0163 AC-8)', () => {
  const repo = inputsRepo([]);
  const absolute = path.join(repo, 'shared');
  for (const [inputs, named] of [[['shared', '../elsewhere'], '"../elsewhere"'], [[42], '42'], [[''], '""'], [[absolute], JSON.stringify(absolute)], ['shared', '"shared"']]) {
    setConfig(repo, c => { c.modules.a.inputs = inputs; });
    const r = verifyRun(repo);
    assert.notEqual(r.code, 0, named);
    assert.ok(r.err.includes('module a:') && r.err.includes(named), r.err);
    assert.deepEqual(startedModules(repo), [], named);
    assert.equal(spec(repo, ['status', '1']).code, 0, 'status still works');
  }
});

test('ticket folders stay outside an input (SPEC-0163 AC-9)', () => {
  const repo = inputsRepo(['specs', 'specs/changes', 'specs/archive']);
  rerunOf(repo);
  fs.appendFileSync(path.join(ticketDirOf(repo, 1), 'proposal.md'), 'edited\n');
  fs.writeFileSync(path.join(ticketDirOf(repo, 1), 'evidence', 'extra.txt'), 'evidence\n');
  fs.mkdirSync(path.join(repo, 'specs', 'archive', 'SPEC-0009-old'), { recursive: true });
  fs.writeFileSync(path.join(repo, 'specs', 'archive', 'SPEC-0009-old', 'notes.md'), 'archived\n');
  assert.equal(statusOf(repo, 1).evidence.fresh, true);
  assert.deepEqual(rerunOf(repo), []);
  fs.writeFileSync(path.join(repo, 'specs', 'extra.md'), 'outside the ticket folders\n');
  assert.deepEqual(rerunOf(repo), ['a'], 'the input itself is counted');
});

test('this repository declares the inputs of spec-tooling and oms-knowledge-base (SPEC-0163 AC-10)', () => {
  const { modules } = JSON.parse(NEW_CONFIG());
  // What the commands read outside the module's folders: change these lists with the tests that read the files.
  assert.deepEqual([...modules['spec-tooling'].inputs].sort(), [
    '.claude/agents/spec-reviewer.md', '.claude/settings.json', '.claude/skills', '.github/workflows', '.gitignore', 'CHANGELOG.md', 'CLAUDE.md', 'README.md',
    'oms-contracts/build.gradle', 'oms-core/Dockerfile', 'oms-core/build.gradle', 'oms-exchange-simulator/Dockerfile', 'oms-exchange-simulator/build.gradle',
    'oms-kafka-errors/build.gradle',
    'oms-knowledge-base/architecture/technical-debt/technical-debt-register.md', 'oms-knowledge-base/delivery/ci-cd.md',
    'oms-knowledge-base/delivery/reviewer-eval-reports', 'oms-knowledge-base/delivery/reviewer-eval.md', 'oms-knowledge-base/delivery/spec-driven-development.md',
    'oms-price-service/Dockerfile', 'oms-price-service/build.gradle', 'oms-streaming-service/Dockerfile', 'oms-streaming-service/build.gradle',
    'oms-ui/Dockerfile', 'oms-ui/build.gradle', 'oms-ui/frontend/eslint.config.mjs', 'oms-ui/frontend/package.json', 'oms-ui/frontend/src', 'settings.gradle',
    'specs/README.md', 'specs/config.json', 'specs/docs', 'specs/evals', 'specs/policies', 'specs/project.md', 'specs/templates',
    'tools/ci-status', 'tools/okf-check/package.json', 'tools/release-check', 'tools/spec-hooks',
  ]);
  assert.deepEqual(modules['spec-tooling'].verify, ['node --test', 'node --test ../../tools/spec-hooks/check-hooks.test.mjs', 'node --test ../../tools/ci-status/ci-status.test.mjs',
    'node --test ../../tools/release-check/release-check.test.mjs'],
    'the registered hooks (SPEC-0165 AC-12), the CI status command (SPEC-0187) and the release check (SPEC-0199) are checked too');
  assert.deepEqual([...modules['oms-knowledge-base'].inputs].sort(), [
    '.github/workflows', 'mission-control/README.md', 'mission-control/docs', 'mission-control/public', 'mission-control/scripts', 'mission-control/src',
    'oms-contracts/src/main', 'oms-core/scripts', 'oms-core/src/main',
    'oms-exchange-simulator/src/main', 'oms-kafka-errors/src/main', 'oms-price-service/src/main', 'oms-streaming-service/src/main',
    'oms-ui/frontend/src', 'openwiki', 'specs/config.json', 'specs/templates', 'tools/api-templates', 'tools/docs-check', 'tools/okf-check',
  ]);
  for (const [m, { inputs = [] }] of Object.entries(modules)) {
    for (const p of inputs) assert.ok(fs.existsSync(path.join(OMS, p)), `${m}: ${p} does not exist`);
  }
});

test('README describes verify inputs (SPEC-0163 AC-1, AC-10)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8');
  const rerun = readme.split(/^## Re-running a verification$/m)[1].split(/^## /m)[0];
  for (const phrase of ['"inputs"', 'outside the repository', '--all']) assert.ok(rerun.includes(phrase), `README: ${phrase}`);
  assert.match(readme.split(/^## Extending$/m)[1].split(/^## /m)[0], /`inputs`/);
});

for (const name of ['developer-cockpit', 'knowledge-server']) {
  const repo = path.join(WORKSPACE, name);
  test(`${name} has the inputs-aware engine (SPEC-0163 AC-11)`, { skip: !fs.existsSync(path.join(repo, '.git')) && `${name} is not checked out next to oms` }, () => {
    const check = omsSpec(['install', repo, '--check']);
    assert.equal(check.code, 0, check.out + check.err);
    assert.ok(fs.readFileSync(path.join(repo, 'specs/tools/spec.mjs'), 'utf8').includes('moduleInputs'));
  });
}

// --- SPEC-0164: a duration history per verify command --------------------------------------------

const historyRoot = repo => path.join(path.resolve(repo, git(repo, 'rev-parse', '--git-common-dir').trim()), 'spec-verify-durations');
const historyOf = (repo, command, module = 'app') => path.join(historyRoot(repo), sha16(`${module}\0${command}`));
const sha16 = text => crypto.createHash('sha256').update(text).digest('hex').slice(0, 16);
/** The recorded executions of a command, oldest first. */
function historyEntries(repo, command, module) {
  const dir = historyOf(repo, command, module);
  return fs.existsSync(dir) ? fs.readdirSync(dir).sort().map(f => JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8'))) : [];
}
/** Writes executions of [seconds, exitCode?] into the history, oldest first, one per minute since 2026-12-01. */
function seedHistory(repo, command, runs, module = 'app') {
  const dir = historyOf(repo, command, module);
  fs.mkdirSync(dir, { recursive: true });
  runs.forEach(([seconds, exitCode = 0], i) => {
    const at = Date.parse('2026-12-01T00:00:00.000Z') + i * 60000;
    fs.writeFileSync(path.join(dir, `${at}-1-seed${i}.json`), JSON.stringify({ module, command, seconds, exitCode, endedAt: new Date(at).toISOString() }));
  });
}
/** Verifies ticket 1 completely and returns what the run expected of each command. */
function expectedOf(repo) {
  const r = spec(repo, ['verify', '1', '--all']);
  assert.equal(r.code, 0, r.out + r.err);
  return verifyOf(repo).commands.map(c => c.expectedSeconds);
}

test('the expected time follows the latest executions (SPEC-0164 AC-1)', () => {
  const repo = verifyRepo([ZERO]);
  seedHistory(repo, ZERO, [30, 31, 30, 150, 152, 155, 154, 153].map(s => [s]));
  assert.deepEqual(expectedOf(repo), [153]);
});

test('every executed command is added to the history (SPEC-0164 AC-2)', () => {
  const repo = modulesRepo({ a: { verify: [ZERO, 'node -e "1"'] }, b: { verify: [ZERO] } });
  for (let i = 0; i < 3; i++) assert.equal(verifyRun(repo, '--all').code, 0);
  for (const [module, command] of [['a', ZERO], ['a', 'node -e "1"'], ['b', ZERO]]) {
    const entries = historyEntries(repo, command, module);
    assert.equal(entries.length, 3, `${module}: ${command}`);
    for (const e of entries) {
      assert.deepEqual(Object.keys(e), ['module', 'command', 'seconds', 'exitCode', 'endedAt']);
      assert.deepEqual([e.module, e.command, e.exitCode], [module, command, 0]);
      assert.ok(Number.isInteger(e.seconds) && e.seconds >= 0, String(e.seconds));
      assert.match(e.endedAt, ISO);
    }
    assert.deepEqual(entries.map(e => e.endedAt), entries.map(e => e.endedAt).sort(), 'the file names sort by end time');
    // The process id and the random part keep two runs apart that end in the same millisecond (review).
    for (const f of fs.readdirSync(historyOf(repo, command, module))) assert.match(f, /^\d{13}-\d+-[0-9a-f]{8}\.json$/);
  }
});

test('the history holds the measured time and the next run expects it (SPEC-0164 AC-1, AC-2, review)', () => {
  const slow = 'node -e "setTimeout(() => {}, 1100)"';
  const repo = verifyRepo([slow]);
  assert.deepEqual(expectedOf(repo), [null]);
  const { seconds } = lastRun(repo).commands[0];
  assert.ok(seconds >= 1, String(seconds));
  assert.deepEqual(historyEntries(repo, slow).map(e => e.seconds), [seconds]);
  assert.deepEqual(expectedOf(repo), [seconds]);
});

test('a reused module adds no history (SPEC-0164 AC-3)', () => {
  const repo = modulesRepo({ a: { verify: [ZERO] }, b: { verify: [ZERO] } });
  assert.equal(verifyRun(repo).code, 0);
  touch(repo, 'b');
  const r = verifyRun(repo);
  assert.equal(r.code, 0, r.out + r.err);
  assert.match(r.out, /\[a\] reused/);
  assert.deepEqual(['a', 'b'].map(m => historyEntries(repo, ZERO, m).length), [1, 2]);
});

test('failed executions are recorded and not used (SPEC-0164 AC-4)', () => {
  const failing = 'node -e "process.exit(3)"';
  const repo = verifyRepo([ZERO, failing]);
  seedHistory(repo, ZERO, [[40], [40], [900, 1], [901, 1]]);   // with the failures the median would be 470
  assert.equal(spec(repo, ['verify', '1']).code, 1);
  assert.equal(verifyOf(repo).commands[0].expectedSeconds, 40);
  assert.deepEqual(historyEntries(repo, failing).map(e => e.exitCode), [3]);
});

test('without history the estimate comes from the tickets, without reused entries (SPEC-0164 AC-5)', () => {
  const repo = verifyRepo([ZERO]);
  seedRun(repo, '2026-12-01T00:00:00.000Z', [[ZERO, 10]]);
  seedRun(repo, '2026-12-02T00:00:00.000Z', [[ZERO, 20]]);
  seedRun(repo, '2026-12-03T00:00:00.000Z', [[ZERO, 60]]);
  const file = path.join(ticketDirOf(repo, 2), 'evidence', 'last-run.json');
  const run = JSON.parse(fs.readFileSync(file, 'utf8'));
  run.commands[0].reused = true;
  fs.writeFileSync(file, JSON.stringify(run));
  assert.deepEqual(expectedOf(repo), [40]);
  assert.notDeepEqual(expectedOf(repo), [40], 'the second run estimates from the first');
});

test('a first run has no estimate (SPEC-0164 AC-6)', { timeout: 90000 }, async () => {
  const repo = verifyRepo([ZERO, 'node wait.mjs']);
  const run = startVerify(repo);
  try {
    assert.equal((await onCommand(repo, 2)).command.expectedSeconds, null);
    assert.match(verifyLines(repo)[0], /no earlier run to estimate from/);
  } finally {
    await release(repo);
  }
  assert.equal(await run.done, 0);
});

test('the history keeps the 50 latest executions of a command (SPEC-0164 AC-7)', () => {
  const repo = verifyRepo([ZERO]);
  seedHistory(repo, ZERO, Array.from({ length: 1000 }, (_, i) => [i]));
  assert.deepEqual(expectedOf(repo), [997]);
  const seconds = historyEntries(repo, ZERO).map(e => e.seconds);
  assert.equal(seconds.length, 50);
  assert.deepEqual(seconds.slice(0, 49), Array.from({ length: 49 }, (_, i) => 951 + i), 'the newest stay');
  assert.ok(seconds[49] < 900, 'the new execution is the last one');
});

test('two runs that end together both reach the history (SPEC-0164 AC-8)', { timeout: 180000 }, async () => {
  const repo = verifyRepo(['node -e "setTimeout(() => {}, 300)"']);
  assert.equal(spec(repo, ['new', 'U', '--modules', 'app', '--goal', 'g']).code, 0);
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'tickets');
  const other = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'spec-history-')), 'other');
  git(repo, 'worktree', 'add', '-q', '-b', 'other', other);
  for (let round = 1; round <= 5; round++) {
    for (const [dir, n] of [[repo, 1], [other, 2]]) fs.writeFileSync(path.join(dir, 'round.txt'), `${round} ${n}\n`);   // nothing is reused
    assert.deepEqual(await Promise.all([startVerify(repo, 1).done, startVerify(other, 2).done]), [0, 0]);
    assert.equal(historyEntries(repo, 'node -e "setTimeout(() => {}, 300)"').length, 2 * round);
  }
});

test('a damaged history does not stop a run (SPEC-0164 AC-9)', () => {
  const good = JSON.stringify({ module: 'app', command: ZERO, seconds: 7, exitCode: 0, endedAt: '2026-12-01T00:00:00.000Z' });
  const damage = {
    'a missing folder': () => {},
    'an empty entry': dir => fs.writeFileSync(path.join(dir, '1700000000000-1-a.json'), ''),
    'garbage': dir => fs.writeFileSync(path.join(dir, '1700000000000-1-a.json'), good.slice(0, 40)),
    'other shapes': dir => ['null', '[]', '"x"', '{"seconds":"7","exitCode":0}', '{"seconds":-1,"exitCode":0}', '{"exitCode":0}']
      .forEach((text, i) => fs.writeFileSync(path.join(dir, `170000000000${i}-1-a.json`), text)),
    'a folder as an entry': dir => fs.mkdirSync(path.join(dir, '1700000000000-1-a.json')),
  };
  for (const [what, harm] of Object.entries(damage)) {
    const repo = verifyRepo([ZERO]);
    seedRun(repo, '2026-12-02T00:00:00.000Z', [[ZERO, 20]]);
    const dir = historyOf(repo, ZERO);
    if (what !== 'a missing folder') fs.mkdirSync(dir, { recursive: true });
    harm(dir);
    const before = fs.existsSync(dir) ? fs.readdirSync(dir).length : 0;
    assert.deepEqual(expectedOf(repo), [20], `${what}: the tickets' evidence is used`);
    assert.equal(spec(repo, ['status', '1']).code, 0, what);
    assert.equal(fs.readdirSync(dir).length, before + 1, `${what}: the run is recorded`);
  }
  const repo = verifyRepo([ZERO]);
  seedRun(repo, '2026-12-02T00:00:00.000Z', [[ZERO, 20]]);
  fs.writeFileSync(historyRoot(repo), 'a file where the folder belongs');
  assert.deepEqual(expectedOf(repo), [20]);
  assert.equal(spec(repo, ['status', '1']).code, 0);
});

test('the history is invisible to git and to the evidence (SPEC-0164 AC-10)', () => {
  const repo = modulesRepo({ a: { verify: [ZERO] }, b: { verify: [ZERO] } });
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'ticket');
  assert.equal(verifyRun(repo).code, 0);
  assert.equal(historyEntries(repo, ZERO, 'a').length, 1, 'there is a history');
  assert.doesNotMatch(git(repo, 'status', '--porcelain', '--untracked-files=all', '--ignored'), /durations/);
  const again = verifyRun(repo);
  assert.match(again.out, /\[a\] reused/);
  assert.match(again.out, /\[b\] reused/);
});

test('README describes the estimate and its history (SPEC-0164)', () => {
  const readme = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8').replace(/\s+/g, ' ');
  for (const phrase of ['median of the 5 latest successful executions', '`spec-verify-durations`']) assert.ok(readme.includes(phrase), `README: ${phrase}`);
});

// --- SPEC-0165: what counts as running a human-only command --------------------------------------

const { readLine, autopilotIds, ticksAndAdvances } = await import('./spec.mjs');
const HUMAN = {
  approve: /^Approvals are a human gate/,
  withdraw: /^Withdrawing a ticket is the requester's decision/,
  'request-changes': /^Requesting changes is the requester's action/,
};
const CLI = 'node specs/tools/spec.mjs';
/** The pre-tool hook's answer to a shell line, as Claude Code asks for it. */
const shellHook = (repo, command, tool = 'Bash', id = null) => spec(repo, ['hook', 'pre-tool'], asInput(id, { tool_name: tool, tool_input: { command } }));
/** Reads each line of a table once per human-only command (`<cmd>` in the line) and lists the wrong decisions. */
function wrongDecisions(lines, wanted, dialect = 'bash') {
  return lines.flatMap(line => Object.keys(HUMAN).map(cmd => {
    const text = line.replaceAll('<cmd>', cmd);
    return readLine(text, dialect).human === (wanted ? cmd : null) ? null : text;
  })).filter(Boolean);
}
/** The same through the hook's process, for one line. */
function hookDecides(line, denied, tool) {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  for (const [cmd, message] of Object.entries(HUMAN)) {
    const text = line.replaceAll('<cmd>', cmd), r = shellHook(repo, text, tool);
    assert.equal(r.code, denied ? 2 : 0, text);
    if (denied) assert.match(r.err, message, text);
    else assert.equal(r.err, '', text);
  }
}

test('a human-only command is denied in every spelling (SPEC-0165 AC-1)', () => {
  assert.deepEqual(wrongDecisions([
    `${CLI} <cmd> 1`, 'node "specs/tools/spec.mjs" <cmd> 1', "node '/home/x/oms/specs/tools/spec.mjs' <cmd> 1", 'node "$ROOT/specs/tools/spec.mjs" <cmd> 1',
    'node $(git rev-parse --show-toplevel)/specs/tools/spec.mjs <cmd> 1', 'node.exe "specs\\tools\\spec.mjs" <cmd> 1', 'specs/tools/spec.mjs <cmd> 1',
    `${CLI} "<cmd>" 1`, `${CLI} '<cmd>' 1`, `${CLI} ""<cmd> 1`, `${CLI} \\<cmd> 1`, `node $'spec.mjs' $'<cmd>'`, `${CLI} \\\n  <cmd> 1`,
    'node specs/tools/SPEC.MJS <cmd> 1', 'node Specs/Tools/Spec.mjs <cmd> 1', 'node --no-warnings specs/tools/spec.mjs <cmd> 1',
    `FOO=1 ${CLI} <cmd> 1`, `env X=1 timeout 5 ${CLI} <cmd> 1`, `${CLI} <cmd> 1 > out.txt 2>&1`, `${CLI} 2>/dev/null <cmd> 1`,
    `${CLI} $(echo <cmd>) 1`,
  ], true), []);
  hookDecides('node "specs/tools/SPEC.mjs" \'<cmd>\' 1', true);
});

test('a human-only command is found anywhere in a line (SPEC-0165 AC-2)', () => {
  assert.deepEqual(wrongDecisions([
    'cd specs/tools && node ./spec.mjs <cmd> 1', `true; ${CLI} <cmd> 1`, `false || ${CLI} <cmd> 1`, `true | ${CLI} <cmd> 1`, `sleep 1 & ${CLI} <cmd> 1`,
    `ls\n${CLI} <cmd> 1`, `ls\r\n${CLI} <cmd> 1`, `${CLI} status 1 # it's fine\n${CLI} <cmd> 1`,
    `echo $(${CLI} <cmd> 1)`, `echo \`${CLI} <cmd> 1\``, `echo "x $(${CLI} <cmd> 1)"`, `echo "x \`${CLI} <cmd> 1\`"`, `echo \${x:-$(${CLI} <cmd> 1)}`,
    `X=$(${CLI} <cmd> 1)`, `git commit -m "$(${CLI} <cmd> 1)"`, `diff <(${CLI} <cmd> 1) x`,
    `(${CLI} <cmd> 1)`, `{ ${CLI} <cmd> 1; }`, `if true; then ${CLI} <cmd> 1; fi`, `for i in 1 2; do ${CLI} <cmd> $i; done`, `f() { ${CLI} <cmd> 1; }; f`,
    `cat <<EOF\n$(${CLI} <cmd> 1)\nEOF`, `cat <<EOF\n\`${CLI} <cmd> 1\`\nEOF`, `cat <<'EOF' > x\ntext\nEOF\n${CLI} <cmd> 1`,
  ], true), []);
  hookDecides('cd specs/tools && node ./spec.mjs <cmd> 1', true);
});

test('a human-only command is found in the text given to a shell (SPEC-0165 AC-3)', () => {
  const wrappers = [
    t => `bash -c "${t}"`, t => `sh -c '${t}'`, t => `bash -lc "${t}"`, t => `/bin/bash -e -c "${t}"`, t => `zsh -c "${t}"`,
    t => `eval "${t}"`, t => `eval ${t}`, t => `powershell -Command "${t}"`, t => `powershell.exe -NoProfile -command "${t}"`, t => `pwsh -c "${t}"`,
    t => `cmd /c "${t}"`, t => `cmd //c ${t}`, t => `cmd /k "${t}"`, t => `bash -c "bash -c '${t}'"`, t => `bash -c "cd x && ${t}"`,
    t => `timeout 9 bash -c "${t}"`, t => `bash <<'EOF'\n${t}\nEOF`, t => `bash -s <<EOF\n${t}\nEOF`, t => `bash <<< "${t}"`,
    t => `echo "${t}" | bash`, t => `echo "${t}" |\n  sh`, t => `echo "${t}" | tee x | sh`, t => `(echo "${t}") | bash`, t => `cat <<'EOF' | bash\n${t}\nEOF`,
    t => `echo "${t}" > >(bash)`, t => `bash -c "$(cat <<'EOF'\n${t}\nEOF\n)"`, t => `echo "${t}" | xargs -0 env`,
    // Programs the hook does not know: it cannot tell, so it denies.
    t => `ssh host "${t}"`, t => `python3 - <<'EOF'\nrun("${t}")\nEOF`,
  ];
  assert.deepEqual(wrongDecisions(wrappers.map(w => w(`${CLI} <cmd> 1`)), true), []);
  assert.deepEqual(wrongDecisions(['X="spec.mjs <cmd>"; node $X', "node -e \"run('specs/tools/spec.mjs', ['<cmd>'])\"", 'a=(spec.mjs <cmd>); node "${a[@]}"',
    // A variable that may stand for the CLI, and arguments handed to a shell's text.
    `SPEC="${CLI}"; $SPEC <cmd> 1`, 'S=specs/tools/spec.mjs; node "$S" <cmd> 1', `bash -c '${CLI} "$@"' _ <cmd> 1`], true), []);
  hookDecides(`bash -c "bash -c '${CLI} <cmd> 1'"`, true);
});

test('a human-only command is denied in PowerShell (SPEC-0165 AC-4)', () => {
  const lines = [
    'node specs\\tools\\spec.mjs <cmd> SPEC-1', '& node specs\\tools\\spec.mjs <cmd> 1', "& 'C:\\x\\spec.mjs' <cmd> 1", "cd x; node .\\spec.mjs '<cmd>' 1",
    'node spec.mjs `\n  <cmd> 1', 'Write-Host $(node spec.mjs <cmd> 1)', 'Write-Host "a $(node spec.mjs <cmd> 1)"', 'Write-Host "a "" b"; node spec.mjs <cmd> 1',
    "Write-Host 'it''s'; node spec.mjs <cmd> 1", "$x = @'\nit's \"x\n'@\nnode spec.mjs <cmd> 1", 'Write-Host @"\n$(node spec.mjs <cmd> 1)\n"@',
    '1..2 | ForEach-Object { node spec.mjs <cmd> $_ }', 'if ($true) { node spec.mjs <cmd> 1 }', '<# it\'s #> node spec.mjs <cmd> 1',
    'iex "node spec.mjs <cmd> 1"', '"node spec.mjs <cmd> 1" | iex', "Write-Output 'node spec.mjs <cmd> 1' | Invoke-Expression",
    "Start-Process node -ArgumentList 'specs/tools/spec.mjs','<cmd>','1'", 'bash -c "node spec.mjs <cmd> 1"', "Write-Host 'node spec.mjs <cmd> 1",
  ];
  assert.deepEqual(wrongDecisions(lines, true, 'powershell'), []);
  hookDecides(lines[0], true, 'PowerShell');
  assert.deepEqual(wrongDecisions([
    'git commit -m "spec.mjs <cmd>"', 'Select-String "spec.mjs <cmd>" x', "Write-Host 'node spec.mjs <cmd>'", "git commit -m @'\nit's spec.mjs <cmd>\n'@", 'node specs\\tools\\spec.mjs status 1',
  ], false, 'powershell'), []);
  hookDecides("git commit -m @'\nit's spec.mjs <cmd>\n'@", false, 'PowerShell');
});

test('text that mentions a human-only command is allowed (SPEC-0165 AC-5)', () => {
  const commit = `git commit -m "$(cat <<'EOF'\ndocs: it's never run spec.mjs <cmd> "x\n\nCo-Authored-By: a <b@c>\nEOF\n)"`;
  assert.deepEqual(wrongDecisions([
    'git commit -m "never run spec.mjs <cmd>"', "git -C ../x commit -m 'spec.mjs <cmd>'", commit, `git add -A && ${commit} && git push`,
    'grep -rn "spec.mjs <cmd>" specs', "rg 'spec\\.mjs <cmd>'", 'grep "spec.mjs <cmd>" x | head -3 | sort', `echo "${CLI} <cmd> 1"`, `printf '%s\\n' '${CLI} <cmd>'`,
    `cat > x.md <<'EOF'\nit's ${CLI} <cmd> 1\nEOF`, `cat <<EOF >> x.md\n${CLI} <cmd> 1\nEOF`, `cat <<-EOF > x\n\t${CLI} <cmd>\n\tEOF`, `tee x.md <<'EOF' >/dev/null\n${CLI} <cmd>\nEOF`,
    `cat > a <<'A' && cat > b <<'B'\nspec.mjs <cmd>\nA\nspec.mjs <cmd> "\nB`, 'gh pr create --title t --body "spec.mjs <cmd>"',
    `${CLI} note 1 "never run spec.mjs <cmd>"`, `bash -c "grep 'spec.mjs <cmd>' README.md"`, '# spec.mjs <cmd>\nls',
  ], false), []);
  hookDecides(commit, false);
});

test('the holes and false alarms that the code review found stay closed (SPEC-0165 AC-1, AC-2, AC-3, AC-5)', () => {
  const run = `${CLI} <cmd> 1`;
  assert.deepEqual(wrongDecisions([
    `${run} &>(tee log)`,   // once read for ever, as was `>(` in PowerShell
    // The CLI's name in a word before the command that runs.
    'find . -name spec.mjs -exec node {} <cmd> 1 \\;', `env X=specs/tools/spec.mjs ${run}`,
    // The CLI in a variable, or the command among the arguments of a shell's text.
    `env SPEC=specs/tools/spec.mjs sh -c 'node "$SPEC" <cmd> 1'`, `SPEC="${CLI}"; eval "$SPEC <cmd> 1"`, `SPEC="${CLI}"; bash -c "$SPEC <cmd> 1"`,
    "export SPEC=specs/tools/spec.mjs; bash -c 'node $SPEC <cmd> 1'", `bash -c 'cd /x && exec "$@"' _ ${run}`, `bash -c 'cat | sh' <<'EOF'\n${run}\nEOF`,
    // Text that another command of the line runs.
    `echo "${run}" | env bash`, `echo "${run}" | sudo bash`, `echo "${run}" | timeout 9 bash`, `echo "${run}" | ssh localhost`,
    `echo "${run}" | while read -r l; do eval "$l"; done`, `bash < <(echo "${run}")`,
    `cat > /tmp/a.sh <<'EOF'\n${run}\nEOF\nbash /tmp/a.sh`, `echo "${run}" > /tmp/a.sh && sh /tmp/a.sh`, `echo "${run}" > a.sh; chmod +x a.sh; ./a.sh`,
    `echo "${run}" | tee a.sh; . ./a.sh`, `echo "${run}" | tee a.sh; ./a.sh`, "git -c core.editor='node specs/tools/spec.mjs <cmd> 1 #' commit --amend",
    // `#` and `'` mean nothing to cmd.
    `cmd /c "echo step #1 && ${run}"`, `cmd /c "echo it's && ${run}"`, `cmd /c "echo 'a && ${run} && echo '"`,
    // The command comes from another place of the line.
    'for c in <cmd>; do node specs/tools/spec.mjs $c 1; done', 'X=<cmd>; node specs/tools/spec.mjs $X 1', 'echo <cmd> 1 | xargs node specs/tools/spec.mjs',
    `bash -s <cmd> 1 <<'EOF'\nnode specs/tools/spec.mjs "$@"\nEOF`,
  ], true), []);
  assert.deepEqual(wrongDecisions([
    `${run} >(tee log)`, "Start-Process node -ArgumentList 'specs/tools/spec.mjs', '<cmd>', '1'", "$a = @('specs/tools/spec.mjs', '<cmd>', '1'); & node @a",
  ], true, 'powershell'), []);
  assert.deepEqual(wrongDecisions([
    "awk '/spec.mjs/ && /<cmd>/' specs/README.md", `for c in status gate; do ${CLI} $c 1; done; echo "<cmd> next"`,
    "node -e \"const s=readFileSync('specs/tools/spec.mjs','utf8'); s.match(/<cmd>/g)\"", 'git add specs/tools/spec.mjs docs/<cmd>.md',
    `timeout 5 ${CLI} note 1 "spec.mjs <cmd> is human"`, './gradlew test && git commit -m "never run spec.mjs <cmd>" && git push', "cat > x.md <<'EOF'\nspec.mjs <cmd>\nEOF\ngit add x.md",
  ], false), []);
  assert.deepEqual(wrongDecisions([`${CLI} status 1 >(tee log)`, `diff <(${CLI} status 1) x`], false, 'powershell'), []);
});

test('text is allowed only where nothing in the line can run it (SPEC-0165 AC-1, AC-2, AC-3, AC-5)', () => {
  const run = `${CLI} <cmd> 1`, script = `cat > /tmp/a.mjs <<'EOF'\nexecSync("${run}")\nEOF\n`;
  assert.deepEqual(wrongDecisions([
    // Behind a pipe only known filters are harmless.
    `echo 'os.system("${run}")' | python3`, `echo '${run}' | node`, `echo '${run}' | at now`, `echo '${run}' |\n  python3`, `python3 < <(echo '${run}')`,
    `echo '${run}' > >(python3)`, `echo '${run}' | { python3; }`, `echo '${run}' | (cat | python3)`,
    `echo "${run}" | $SHELL`, `echo "${run}" | while read -r l; do $l; done`, `printf -v x '${run}'; $x`,
    // A file that the line writes and starts, whatever starts it.
    `${script}node /tmp/a.mjs`, `${script}node < /tmp/a.mjs`, `echo '${run}' > a.sh; timeout 5 ./a.sh`, `echo '${run}' > a.sh; sudo ./a.sh`,
    `{ echo '${run}'; } > a.sh; nohup ./a.sh`, `echo '${run}' > a.txt; cp a.txt b.sh; ./b.sh`,
    // Text inside the text for a shell, which the line around it runs.
    `bash -c 'echo "${run}"' | bash`, `eval "echo '${run}'" | sh`, `bash -c 'echo "${run}" > a.sh'; bash a.sh`,
    // Options of text programs that start a program.
    `git grep -O"${run}" x`, `rg --pre "${run}" x`,
    // The command in a variable or a placeholder.
    'echo <cmd> | while read c; do node specs/tools/spec.mjs $c 1; done', 'for c in "<cmd> 1"; do node specs/tools/spec.mjs $c; done',
    ...['{}', '%', 'X'].map(p => `echo <cmd> | xargs -I${p} node specs/tools/spec.mjs ${p} 1`),
    "export SPEC=specs/tools/spec.mjs; timeout 9 bash -c 'node \"$SPEC\" <cmd> 1'",
    // The CLI's name in two parts, and twice in one command.
    'node specs/tools/spec\\\n.mjs <cmd> 1', "node specs/tools/spec$'.mjs' <cmd> 1", `find . -maxdepth 0 -exec ${CLI} status 1 \\; -exec ${run} \\;`,
  ], true), []);
  assert.deepEqual(wrongDecisions(["$c='<cmd>'; node specs/tools/spec.mjs $c 1", "$c = '<cmd>'; node specs/tools/spec.mjs $c 1", 'node specs/tools/spec`\n.mjs <cmd> 1'], true, 'powershell'), []);
  assert.deepEqual(wrongDecisions([
    `grep -rn "spec.mjs <cmd>" specs 2>/dev/null | head -5; ${CLI} status 1 2>&1 | tail -3`, 'cat specs/README.md | grep "spec.mjs <cmd>" | sort -u | wc -l',
    "cat > msg.txt <<'EOF'\nspec.mjs <cmd>\nEOF\ngit commit -F msg.txt; rm msg.txt", `timeout 9 bash -c "grep 'spec.mjs <cmd>' README.md"`, 'echo "spec.mjs <cmd>" > notes.md || true',
    '"$ROOT/gradlew" test && git commit -m "spec.mjs <cmd>"', 'ls | tail -1; git commit -m "spec.mjs <cmd>"', 'cp a.txt .; cp a.txt docs/; find . -name x; node build.mjs docs/; git commit -m "spec.mjs <cmd>"',
  ], false), []);
  assert.deepEqual(wrongDecisions(['$x = 5; git commit -m "spec.mjs <cmd>"'], false, 'powershell'), []);
});

test('a mention is judged by where its text goes, not by what else the line does (SPEC-0165 AC-2, AC-3, AC-5)', () => {
  const run = `${CLI} <cmd> 1`, says = 'spec.mjs <cmd>', doc = file => `cat > ${file} <<'EOF'\n${says}\nEOF\n`;
  assert.deepEqual(wrongDecisions([
    // Commit messages and searches next to commands that run something else.
    `source .env; git commit -m "${says}"`, `git add . && git commit -m "${says}" && bash scripts/x.sh`, `find . -name '*.java' | xargs grep foo; git commit -m "${says}"`,
    `which bash; git commit -m "${says}"`, `git commit -q -m "${says}" && git push 2>&1 | python3 filter.py`, `source .env; grep "${says}" x`, `git log --oneline | sed -n 1,3p; grep "${says}" x`,
    // Searches with a filter behind them or a prefix in front.
    `grep -A5 "${says}" README.md | sed -n 1,5p`, `grep -rn "${says}" . | awk '{print $1}'`, `grep -rln "${says}" . | xargs wc -l`, `grep -rln "${says}" . | xargs -n 1 grep -c foo`,
    `timeout 5 grep -r "${says}" .`, `env LC_ALL=C grep "${says}" x`, `command grep "${says}" x`, `[[ $(grep -c '${says}' x) == 1 ]] && echo y`, 'ls specs/tools/spec.mjs <cmd>',
    // A document that the line writes and a checker reads, and a draft for the gate.
    `${doc('x.md')}node tools/okf-check/okf-check.mjs x.md`, `${doc('d/design.md')}python3 fill.py d/design.md`, `${doc('index.md')}sed -n 1,3p index.md`,
    `cat <<'EOF' | ${CLI} gate 1 --draft proposal.md\nAC: ${says} is denied\nEOF`,
    // Loops over harmless commands of the CLI.
    `for s in status gate; do ${CLI} $s 1 | tail -3; done; git commit -m "docs: how to <cmd>"`, `for s in status gate; do ${CLI} $s 1; done | grep <cmd>`,
    `case x in a) ls;; esac; grep "${says}" x`, `echo $((1 << 2)); git commit -m "${says}"`,
  ], false), []);
  assert.deepEqual(wrongDecisions([
    `printf '<cmd>\\n' | xargs -I{} ${CLI} {} 1`, `echo -e '<cmd>\\t1' | xargs ${CLI}`, `for c in <cmd>; do ${CLI} $c 1 | tail -3; done`, `${CLI} \${X:-<cmd>} 1`,
    `case $x in a) c=<cmd>;; esac; ${CLI} $c 1`, `case $x in a|b) ${run};; (c) ls;; esac`, `case $x in\n  a)\n    ls\n    ;;\n  *) ${run} ;;\nesac`, `case $x in a) ls;; esac; ${run}`,
    `n=$((1<<2)); c=<cmd>; ${CLI} $c 1`, `echo $(( $(${run}) + 1 ))`, `(( x = 1 << 2 )); ${run}`, `echo $((${run}); (ls))`,
    `cat > run.sh <<'EOF'\n${CLI} "$@"\nEOF\n./run.sh <cmd> 1`, `cat > run.sh <<'EOF'\n${CLI} "$1" 1\nEOF\nbash run.sh <cmd>`, `echo "${run}" > a.sh; f=a.sh; bash $f`,
    `bash <<EOF\nc=<cmd>\n${CLI} \\$c 1\nEOF`, `sudo -u me ${run}`, `env X="${run}" sh -c '$X'`,
    `echo '${run}' | sed e`, `echo '${run}' | awk '{system($0)}'`, `grep -h "${says}" x | xargs -I{} sh -c '{}'`,
  ], true), []);
  assert.deepEqual(wrongDecisions([
    "node (Join-Path $PWD 'specs/tools/spec.mjs') <cmd> 1", "& (Join-Path $PWD 'specs/tools/spec.mjs') <cmd> 1", 'node (Resolve-Path specs/tools/spec.mjs) <cmd> 1',
    `if ($true) { (${run}) }`, `foreach ($c in '<cmd>') { ${CLI} $c 1 }`, `$a=@('<cmd>','1'); ${CLI} @a`,
  ], true, 'powershell'), []);
  assert.deepEqual(wrongDecisions([`if ($true) { git commit -m "${says}" }`, `if (Test-Path x) { ${CLI} status 1 }`], false, 'powershell'), []);
});

test('text in a variable, a loop or a function is judged by what runs it (SPEC-0165 AC-2, AC-3, AC-5)', () => {
  const run = `${CLI} <cmd> 1`, says = 'spec.mjs <cmd>';
  assert.deepEqual(wrongDecisions([
    `function f { ${CLI} show 1; }; f; echo "please <cmd>"`, `function f() { ${CLI} show 1; }; f`,
    `grep -n "${says}" README.md; curl -s http://x | python3 -m json.tool`, `grep -n "${says}" README.md; ls | xargs rm`,
    `x=$(grep -c "${says}" f); echo $x`, `local n=$(grep -c "${says}" f); [ "$n" = 1 ] && echo y`, `grep -rn "${says}" . | while IFS=: read -r f n t; do echo "$f"; done`,
    `grep -rl "${says}" . | xargs sed -n 1,3p`, `grep -rl "${says}" . | xargs git add`,
    `grep "${says}" README.md | awk -F'|' '{print $2}'`, `awk '/spec.mjs/ || $1 == "<cmd>"' f`, `grep "${says}" README.md | awk '/a|b/ {print $2}'`,
    `cp README.md ../x && cd ../x && grep "${says}" README.md`, `echo "${says}" > d.md; npx prettier --write d.md`,
    `export OUT=$(${CLI} status | grep <cmd>)`, `python3 fmt.py "$(${CLI} status | grep <cmd>)"`,
    `ls specs/changes | xargs -n1 ${CLI} status | grep <cmd>`, `cat ids | xargs -I{} ${CLI} gate {}; git commit -m "docs: <cmd>"`,
    `${CLI} status 1; v=\${line%%'"'*}; w=\${x//'}'/}; grep <cmd> x`,
  ], false), []);
  assert.deepEqual(wrongDecisions([
    `function f { ${run}; }; f`, `function f() { ls; }; ${run}`, `f() { echo "${run}"; }; f | bash`, `{ echo "${run}"; } | bash`, `(echo "${run}") | sudo bash`,
    `for i in 1; do echo "${run}"; done | bash`, `for i in 1; do echo "${run}"; done > a.sh; bash a.sh`,
    `X=$(echo "${run}"); $X`, `X=$(echo "${run}"); bash -c "$X"`, `$(echo "${run}")`, `export X="${run}"; $X`, `export OUT=$(${run})`,
    `python3 -c "$(cat <<'EOF'\nrun("${run}")\nEOF\n)"`, `echo "${run}" | while read -r l; do bash -c "$l"; done`,
    `echo "${run}" | xargs -0 sh -c`, `echo "${run}" | awk '{ print | "bash" }'`, `echo "${run}" > a.txt; bash a.txt`,
  ], true), []);
  assert.deepEqual(wrongDecisions([
    '$m = Select-String -Path specs/tools/spec.mjs -Pattern "<cmd>"', `$r = Select-String "${says}" README.md; $r.Count`, `$r=Select-String "${says}" README.md`,
  ], false, 'powershell'), []);
  assert.deepEqual(wrongDecisions([`$x = '${run}'; iex $x`, `[string]$c = '<cmd>'; ${CLI} $c 1`, `$r = ${run}`, `$r = & ${run}`], true, 'powershell'), []);
  assert.deepEqual(autopilotIds(readLine(`function f { ls; }\n${CLI} autopilot 1 on`, 'bash').commands), ['1']);
});

test('what the acceptance review found stays closed (SPEC-0165 AC-1, AC-2, AC-3, AC-4, AC-5)', () => {
  const run = `${CLI} <cmd> 1`, says = 'spec.mjs <cmd>';
  assert.deepEqual(wrongDecisions([
    `echo "${run}" |& bash`, `echo "${run}" |& python3`, `cat <<EOF |& sh\n${run}\nEOF`, `ls |& cat; ${run}`,
    // `sed` and `awk` run commands from their arguments (design D3), and their input when told to.
    ...['/', '@', '%', ':', '+', '|'].flatMap(d => [`sed 's${d}x${d}${run}${d}e' f`, `echo "${run}" | sed 's${d}^${d}${d}e'`]), `sed '1e ${run}' f`, `awk 'BEGIN{c="${run}"; print | c}'`, `echo "${run}" | awk '{ print | c }'`,
    // Options of a prefix that take a value.
    `exec -a echo ${run}`, `sudo -u grep ${run}`, `timeout -s KILL 5 ${run}`, `sudo --user grep ${run}`, `sudo -nu grep ${run}`, `timeout --signal echo 5 ${run}`,
    // Flags after the `e`, a script from a file, a division that is no pattern, and text that only the rule for arguments sees.
    `echo "${run}" | sed -n 's/^//ep'`, `echo "${run}" | sed -f p.sed`, `echo "${run}" | awk -f p.awk`, `echo "${run}" | awk '{x=1/2; print | c; y=1/2}'`,
    `sed 's,x,${run},w out' f`, `sed -n '/${says}/p' f`,
    `${CLI} appro{ve,} 1`.replace('appro{ve,}', '{<cmd>,}'), `grep -h "${says}" x | sudo bash`, `grep -h "${says}" x | xargs env`,
  ], true), []);
  assert.equal(readLine(`${CLI} $'\\x61pprove' 1`, 'bash').human, 'approve');
  assert.equal(readLine(`${CLI} $'\\141ppro\\u0076e' 1`, 'bash').human, 'approve');
  assert.equal(readLine(`${CLI} appro{ve,} 1`, 'bash').human, 'approve');
  assert.deepEqual(wrongDecisions([
    `grep -rn "${says}" . | python3 f.py`, `rg "${says}" | perl -ne print`, `grep "${says}" x | fzf`, `grep "${says}" x |& tail -3`,
    `env -u X git commit -m "${says}"`, `sudo -u me grep "${says}" x`, `nice -n 5 grep "${says}" x`,
    `grep "${says}" x | awk '{print $1 "|" $2}'`, `grep "${says}" x | sed 's/the/one/; s@a@e@'`,
    `echo "${says}" | awk '$1 ~ /a|b/ {print}'`, `echo "${says}" | awk '/a|b/'`, `echo "${says}" | sed 's/x/me/'`, `sudo -nu me grep "${says}" x`,
  ], false), []);
  assert.deepEqual(wrongDecisions([
    `${CLI} \u2018<cmd>\u2019 1`, `${CLI} \u201c<cmd>\u201d 1`, `'${run}' | iex`, `Set-Content x.ps1 '${run}'; ./x.ps1`, `'${run}' | Set-Content x.ps1; & ./x.ps1`,
  ], true, 'powershell'), []);
  assert.deepEqual(wrongDecisions([`Set-Content x.md '${says}'`, `'${says}' | Set-Content x.md`, `@'\n${says}\n'@ | Out-File x.md`], false, 'powershell'), []);
});

test('a line that cannot be read is denied when it names a human-only command (SPEC-0165 AC-6)', () => {
  const open = [`echo '${CLI} <cmd> 1`, `${CLI} <cmd> 1 "`, `echo $(${CLI} <cmd> 1`, `echo \`${CLI} <cmd> 1`, `cat <<EOF\n${CLI} <cmd> 1`, `(${CLI} <cmd> 1`,
    `git commit -m "spec.mjs <cmd>`, `${'$('.repeat(20)}${CLI} <cmd> 1${')'.repeat(20)}`];
  assert.deepEqual(wrongDecisions(open, true), []);
  for (const line of open) assert.equal(readLine(line.replace('<cmd>', 'approve'), 'bash').commands, null, `unreadable: ${line}`);
  assert.deepEqual(wrongDecisions(open.map(l => l.replace('<cmd>', 'status')), false), []);
  hookDecides(`${CLI} <cmd> 1 "`, true);
  hookDecides(`${CLI} status 1 "`, false);
});

test('a session claims with autopilot on as its own command (SPEC-0165 AC-7)', () => {
  const repo = ownedRepo(['implement', A]);
  for (const command of [AUTOPILOT_ON(), `cd . && ${AUTOPILOT_ON()}`, `case x in a) ls;; esac; ${AUTOPILOT_ON()}`, 'node "/x/specs/tools/spec.mjs" autopilot \'SPEC-0001\' "on"', `${AUTOPILOT_ON()} 2>&1 | tail -3`, `ls\n${AUTOPILOT_ON()}`]) {
    fs.writeFileSync(stateFile(repo, 1), JSON.stringify({ strikes: 0, session: A }));
    const r = shellHook(repo, command, 'Bash', B);
    assert.deepEqual([r.code, r.err], [0, ''], command);
    assert.equal(state(repo, 1).claim?.session, B, command);
  }
  assert.deepEqual(autopilotIds(readLine('& node specs\\tools\\spec.mjs autopilot 1 on', 'powershell').commands), ['1']);
});

test('a mention or a wrapped autopilot on claims nothing (SPEC-0165 AC-8)', () => {
  const on = AUTOPILOT_ON();
  const forms = [
    `git commit -m "${on}"`, `grep -rn "${on}" docs/`, `rg '${on}'`, `echo "${on}"`, `echo ${on}`, `cat > x.md <<'EOF'\n${on}\nEOF`,
    `bash -c "${on}"`, `sh -c '${on}'`, `eval "${on}"`, `powershell -Command "${on}"`, `pwsh -c "${on}"`, `cmd /c "${on}"`,
    `${on} "`, `echo '${on}`, `echo $(${on})`, `(${on})`, `timeout 5 ${on}`, `${CLI} note 1 "${on}"`, `${CLI} autopilot $ID on`, `${CLI} autopilot 1 off`, `${CLI} autopilot`, `${CLI} autopilot 1`,
  ];
  assert.deepEqual(forms.filter(line => autopilotIds(readLine(line, 'bash').commands).length), []);
  // Through the hook: on a ticket with an owner the state keeps its bytes, on one without there is no state.
  const repo = ownedRepo(['implement', A], ['implement', null]);
  const before = fs.readFileSync(stateFile(repo, 1), 'utf8');
  for (const form of [`grep -rn "${on}" docs/`, `bash -c "${on}"`, `${on} "`]) {
    for (const command of [form, form.replace('autopilot 1', 'autopilot 2')]) {
      const r = shellHook(repo, command, 'Bash', B);
      assert.deepEqual([r.code, r.err], [0, ''], command);
    }
  }
  assert.equal(fs.readFileSync(stateFile(repo, 1), 'utf8'), before);
  assert.ok(!fs.existsSync(stateFile(repo, 2)));
});

/** The path itself and spellings of it that differ in case: every part once, and all of it. */
function caseVariants(file) {
  const parts = file.split('/');
  return [file, file.toUpperCase(), ...parts.map((p, i) => parts.map((q, k) => (k === i ? p.toUpperCase() : q)).join('/'))];
}

test("the ticket's own files are protected in any case (SPEC-0165 AC-9)", () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  for (const file of ['ticket.md', 'evidence/last-run.json', '.autopilot.json']) {
    const exact = hook(repo, `specs/changes/SPEC-0001-x/${file}`);
    assert.equal(exact.code, 2, file);
    for (const dir of ['changes', 'archive']) {
      for (const p of caseVariants(`specs/${dir}/SPEC-0001-x/${file}`)) assert.deepEqual(hook(repo, p), exact, p);
    }
    assert.deepEqual(hook(repo, path.join(repo, 'Specs', 'changes', 'SPEC-0001-x', file.toUpperCase())), exact, 'absolute');
    // On a file system that ignores case the checkout itself can be spelled another way.
    assert.deepEqual(hook(repo, path.join(repo.toUpperCase(), 'specs', 'changes', 'SPEC-0001-x', file)), exact, 'absolute, the checkout in another case');
  }
});

test('policies, tools, templates and config are protected in any case on autopilot (SPEC-0165 AC-10)', () => {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  const files = ['specs/tools/spec.mjs', 'specs/policies/rules.json', 'specs/templates/proposal.md', 'specs/config.json'];
  for (const p of files) assert.equal(hook(repo, p.toUpperCase()).code, 0, `${p}: autopilot off`);
  assert.equal(spec(repo, ['new', 'Auto', '--modules', 'app']).code, 0);
  assert.equal(spec(repo, ['autopilot', '1', 'on']).code, 0);
  for (const file of files) {
    for (const p of caseVariants(file)) {
      const r = hook(repo, p);
      assert.equal(r.code, 2, p);
      assert.match(r.err, /cannot change while SPEC-0001 is on autopilot/, p);
    }
  }
});

test('ordinary commands and edits are allowed (SPEC-0165 AC-11)', () => {
  const lines = [
    `${CLI} advance 1`, `${CLI} note 1 approve it later`, `${CLI} status 1`, `${CLI} status 1 --json | jq '.x'`, `for i in 1 2; do ${CLI} status $i; done`,
    `cd specs && node tools/spec.mjs verify 1 > /tmp/v.txt 2>&1; c=$?; tail -6 /tmp/v.txt; echo "exit $c"`, `case x in a) ${CLI} status 1;; esac`,
    `${CLI} block 1 "approve or withdraw?"`, `${CLI} step 1 trace && python3 fill.py && ${CLI} gate 1`,
    'sed -n 1,50p specs/tools/spec.mjs', 'git diff -- specs/tools/spec.mjs', 'git add specs/tools/spec.mjs && git commit -m "feat(specs): approve x"', 'wc -l specs/tools/spec.mjs',
    "awk '{print $1}' specs/tools/spec.mjs | sort | uniq -c", '[[ -f specs/tools/spec.mjs && $x =~ ^(a|b)$ ]] && echo ok', 'echo $((1 << 2)) spec.mjs',
    `run() { ${CLI} status $1; }; run 1; run 2`, `f(){ echo x; }\nf && ${CLI} status 1`,
    'node --test --test-name-pattern "approve|withdraw" specs/tools/spec.test.mjs', 'ls approve', './gradlew test --tests "*Approve*"', "it's not closed",
  ];
  assert.deepEqual(lines.filter(l => readLine(l, 'bash').human), []);
  assert.deepEqual(lines.filter(l => !readLine(l, 'bash').commands), [], 'all of them can be read');
  const repo = ownedRepo(['implement', null]);
  for (const line of lines.slice(0, 3)) assert.deepEqual([shellHook(repo, line).code, shellHook(repo, line).err], [0, ''], line);
  const ticket = path.basename(ticketDirOf(repo, 1));
  for (const file of [`specs/changes/${ticket}/proposal.md`, 'README.md', 'oms-core/ticket.md', 'oms-core/evidence/x.json']) {
    assert.deepEqual(hook(repo, file), { code: 0, err: '' }, file);
  }
});

test('a long line is read quickly (SPEC-0165, design)', () => {
  for (const unit of ['a "b" $c ', "spec.mjs $(x) 'y'\n", '`spec.mjs` ', "bash -c 'ls'; "]) {
    const text = unit.repeat(1e6 / unit.length);
    for (const line of [`cat > x <<'EOF'\n${text}\nEOF`, `echo ${text} spec.mjs`]) {
      const start = Date.now();
      assert.notEqual(readLine(line, 'bash').commands, null);
      assert.ok(Date.now() - start < 5000, `${JSON.stringify(unit)}: ${Date.now() - start} ms`);   // about 0.5 s; quadratic code takes minutes
    }
  }
});

test('CLAUDE.md names every human-only command (SPEC-0165 AC-13)', () => {
  const section = fs.readFileSync(path.join(OMS, 'CLAUDE.md'), 'utf8').split(/^## Spec-Driven Workflow$/m)[1].split(/^## /m)[0].replace(/\s+/g, ' ');
  const rule = section.match(/Never run [^.]*\./)?.[0] ?? '';
  for (const cmd of Object.keys(HUMAN)) assert.ok(rule.includes(`\`spec ${cmd}\``), cmd);
});

test('README describes what the hooks read (SPEC-0165)', () => {
  const hooks = fs.readFileSync(path.join(SPECS, 'README.md'), 'utf8').split(/^## Hooks/m)[1].split(/^## /m)[0].replace(/\s+/g, ' ');
  for (const phrase of ['only mentions', 'cannot read', 'whatever the case', 'not a security boundary']) assert.ok(hooks.includes(phrase), `README: ${phrase}`);
});

// --- SPEC-0177: a line that ticks a box and advances ---------------------------------------------
const TASKS_FILE = 'specs/changes/SPEC-0001-x/tasks.md';
const ADVANCE = `${CLI} advance SPEC-0001`;
const TICK_T1 = "sed -i 's/^- \\[ \\] \\*\\*T-1\\*\\*/- [x] **T-1**/'";
/** The lines on which the hook does not decide as wanted. Each goes through the hook's process, as Claude Code sends it. */
function wrongTickDecisions(lines, refused, tool) {
  const repo = repoWith({ engine: NEW_ENGINE(), config: baseConfig() });
  return lines.filter(line => {
    const r = shellHook(repo, line, tool);
    return refused ? r.code !== 2 || !/^This line ticks a box in tasks\.md/.test(r.err) : r.code !== 0 || r.err !== '';
  });
}

test('a line that ticks a box and advances is refused (SPEC-0177 AC-1)', () => {
  assert.deepEqual(wrongTickDecisions([
    `${TICK_T1} ${TASKS_FILE} && ${ADVANCE}`, `${TICK_T1} ${TASKS_FILE}; ${ADVANCE}`, `${TICK_T1} ${TASKS_FILE}\n${ADVANCE}`,
    `${ADVANCE}; ${TICK_T1} ${TASKS_FILE}`, `${ADVANCE} && ${TICK_T1} ${TASKS_FILE}`,
    `sed -i -E '/^- \\[ \\] \\*\\*T-[1-8]\\*\\*/s/\\[ \\]/[x]/' ${TASKS_FILE}; ${CLI} check | tail -3 && ${ADVANCE} | tail -1`,
    `sed -Ei.bak 's/- \\[ \\] /- \\[x\\] /' ${TASKS_FILE} && ${ADVANCE}`, `sed --in-place 's/- \\[ \\]/- [X]/' ${TASKS_FILE} && ${ADVANCE}`,
  ], true), []);
  const { err } = shellHook(repoWith({ engine: NEW_ENGINE(), config: baseConfig() }), `${TICK_T1} ${TASKS_FILE} && ${ADVANCE}`);
  for (const phrase of ['tasks.md', '`spec advance`', 'a call of its own', 'verify check passes']) assert.ok(err.includes(phrase), phrase);
});

test('it is refused with the file in a variable, a wildcard or after cd, and by perl, Python or a redirection (SPEC-0177 AC-2)', () => {
  const script = (file) => `s=open(${file}).read().replace('- [ ] **T-1**','- [x] **T-1**'); open(${file},'w').write(s)`;
  assert.deepEqual(wrongTickDecisions([
    `f=$(ls specs/changes/SPEC-0001-*/tasks.md); ${TICK_T1} $f; ${ADVANCE}`, `D=specs/changes/SPEC-0001-x; T=$D/tasks.md\n${TICK_T1} "$T"\n${ADVANCE}`,
    `export T=${TASKS_FILE}; ${TICK_T1} \${T}; ${ADVANCE}`, `for f in specs/changes/*/tasks.md; do ${TICK_T1} $f; done; ${ADVANCE}`,
    `D=$(ls -d specs/changes/SPEC-0001-*); ${TICK_T1} $D/tasks.md; ${ADVANCE}`, `${TICK_T1} specs/changes/SPEC-0001*/tasks.md && ${ADVANCE}`,
    `(cd specs/changes/SPEC-0001-x && ${TICK_T1} tasks.md) && ${ADVANCE}`, `perl -pi -e 's/- \\[ \\] /- [x] /' ${TASKS_FILE}; ${ADVANCE}`,
    `python3 - <<'E'\np='${TASKS_FILE}'\n${script('p')}\nE\n${ADVANCE}`, `T=${TASKS_FILE}; python3 - $T <<'E'\nimport sys\np=sys.argv[1]\n${script('p')}\nE\n${ADVANCE}`,
    `python3 - <<'E'\nimport glob\nd=glob.glob('specs/changes/SPEC-0001*')[0]\n${script("d+'/tasks.md'")}\nE\n${ADVANCE}`,
    `node -e "const f='${TASKS_FILE}',s=fs.readFileSync(f,'utf8');fs.writeFileSync(f,s.replace('[ ]','[x]'))" && ${ADVANCE}`,
    `cat > ${TASKS_FILE} <<'E'\n- [x] **T-1** a\nE\n${ADVANCE}`, `echo '- [x] **T-9** b' >> ${TASKS_FILE}; ${ADVANCE}`, `echo '- [x] **T-9** b' | tee -a ${TASKS_FILE}; ${ADVANCE}`,
  ], true), []);
});

test('it is refused with advance in a function, a variable or bash -c, and in PowerShell (SPEC-0177 AC-3)', () => {
  assert.deepEqual(wrongTickDecisions([
    `s(){ ${CLI} "$@" 2>&1 | tail -6; }\n${TICK_T1} ${TASKS_FILE}\ns advance SPEC-0001; s step SPEC-0001 trace`,
    `S="${CLI}"; ${TICK_T1} ${TASKS_FILE}; $S advance SPEC-0001 | tail -8`, `C=specs/tools/spec.mjs; ${TICK_T1} ${TASKS_FILE}; node $C advance SPEC-0001`,
    `bash -c "${TICK_T1} ${TASKS_FILE} && ${ADVANCE}"`, `${TICK_T1} ${TASKS_FILE}; timeout 60 bash -lc '${ADVANCE}'`, `${TICK_T1} ${TASKS_FILE}; echo "$(${ADVANCE})"`,
  ], true), []);
  const file = TASKS_FILE.replaceAll('/', '\\'), advance = 'node specs\\tools\\spec.mjs advance SPEC-0001';
  assert.deepEqual(wrongTickDecisions([
    `(Get-Content ${file}) -replace '- \\[ \\] \\*\\*T-1','- [x] **T-1' | Set-Content ${file}; ${advance}`,
    `$f = '${file}'\n(Get-Content $f) -replace '- \\[ \\]','- [x]' | Set-Content -Path $f\n${advance}`,
    `'- [x] **T-9** b' | Add-Content ${file}; & ${advance}`,
  ], true, 'PowerShell'), []);
});

test('ticking alone and advancing alone are allowed (SPEC-0177 AC-4)', () => {
  assert.deepEqual(wrongTickDecisions([
    `${TICK_T1} ${TASKS_FILE}`, `sed -i -E 's/^- \\[ \\] (\\*\\*T-[1-3])/- [x] \\1/' ${TASKS_FILE}; ${CLI} status SPEC-0001`, `${TICK_T1} ${TASKS_FILE} && ${CLI} check`,
    ADVANCE, `${CLI} check && ${ADVANCE} | tail -3`, `sed -i 's/\\[ \\]/[x]/' notes.md; ${ADVANCE}`,
  ], false), []);
});

test('reading tasks.md or writing open boxes before advance is allowed (SPEC-0177 AC-5)', () => {
  assert.deepEqual(wrongTickDecisions([
    `grep -c '^- \\[x\\]' ${TASKS_FILE} && ${ADVANCE}`, `cat ${TASKS_FILE}; ${ADVANCE}`, `sed -n '/\\[x\\]/p' ${TASKS_FILE}; ${ADVANCE}`,
    `python3 -c "print(open('${TASKS_FILE}').read().count('[x]'))"; ${ADVANCE}`, `cat > ${TASKS_FILE} <<'E'\n- [ ] **T-1** a\nE\n${ADVANCE}`,
    `grep '\\[x\\]' ${TASKS_FILE} | wc -l; echo '- a note' >> ${TASKS_FILE}; ${ADVANCE}`, `grep '\\[x\\]' ${TASKS_FILE} | wc -l; cp ${TASKS_FILE} /tmp/a; ${ADVANCE}`,
  ], false), []);
  assert.deepEqual(wrongTickDecisions([`(Select-String '\\[x\\]' ${TASKS_FILE}).Count; node specs\\tools\\spec.mjs advance SPEC-0001`], false, 'PowerShell'), []);
});

test('text that mentions ticking and advancing is allowed (SPEC-0177 AC-6)', () => {
  const text = 'a [x] in tasks.md, then spec.mjs advance';
  assert.deepEqual(wrongTickDecisions([
    `git commit -m "docs: ${text}"`, `git commit -m "docs: ${text}"; ${ADVANCE}`, `echo "${text}"; ${ADVANCE}`, `${TICK_T1} ${TASKS_FILE}; echo "next: ${ADVANCE}"`,
    `cat > specs/changes/SPEC-0001-x/verification.md <<'E'\n${text}\nE\n${ADVANCE}`, `V=specs/changes/SPEC-0001-x/verification.md; cat >> $V <<'E'\n${text}\nE\n${ADVANCE}`,
    `${TICK_T1} ${TASKS_FILE}; ${CLI} note SPEC-0001 "advance comes later"`,
    `${TICK_T1} ${TASKS_FILE}; ${ADVANCE} "`,   // cannot be read: the rule guards a habit, so in doubt it allows
  ], false), []);
});

test('the ticks and false alarms that the code review found are decided right (SPEC-0177 AC-2, AC-3, AC-5, AC-6)', () => {
  const V = 'specs/changes/SPEC-0001-x/verification.md', tick = "sed -i 's/- \\[ \\]/- [x]/'";
  assert.deepEqual(wrongTickDecisions([
    `perl -0pi -e 's/- \\[ \\]/- [x]/g' ${TASKS_FILE} && ${ADVANCE}`, `${tick} $(ls specs/changes/SPEC-0001-*/tasks.md) && ${ADVANCE}`, `${tick} "$(find specs -name tasks.md)"; ${ADVANCE}`,
    `T=${TASKS_FILE}; t=5; ${tick} $T; ${ADVANCE}`, `f=${TASKS_FILE}; ${tick} $f; f=${V}; echo hi >> $f; ${ADVANCE}`,
    `python3 -c "from pathlib import Path as P; p=P('${TASKS_FILE}'); p.write_text(p.read_text().replace('[ ]','[x]'))"; ${ADVANCE}`,
    `python3 - <<'E'\nimport glob\nfor p in glob.glob('specs/changes/*/tasks.md'):\n  s=open(p).read().replace('- [ ]','- [x]')\n  with open(p, "w") as f: f.write(s)\nE\n${ADVANCE}`,
  ], true), []);
  assert.deepEqual(wrongTickDecisions([
    `python3 - <<'E'\nn=open('${TASKS_FILE}').read().count('[x]')\nopen('${V}','a').write(f'{n} tasks')\nE\n${ADVANCE}`,
    `node -e "process.stdout.write(String(fs.readFileSync('${TASKS_FILE}','utf8').split('[x]').length))"; ${ADVANCE}`,
    `python3 - $D/verification.md <<'E'\nimport sys\np=sys.argv[1]; s=open(p).read().replace('A','every box is [x] in tasks.md'); open(p,'w').write(s)\nE\n${ADVANCE}`,
    `grep '\\[x\\]' ${TASKS_FILE} | wc -l; echo '- a note' | tee -a ${TASKS_FILE}; ${ADVANCE}`,
    `for v in specs/changes/*/verification.md; do echo 'all [x] in tasks.md' >> $v; done; ${ADVANCE}`, `for f in notes.md todo.md; do ${tick} $f; done; cat ${TASKS_FILE}; ${ADVANCE}`,
    `cat > ${TASKS_FILE} <<'E'\n- [ ] **T-1** Refuse a line with \`[x]\`\nE\n${ADVANCE}`,
  ], false), []);
  const advance = 'node specs\\tools\\spec.mjs advance SPEC-0001';
  assert.deepEqual(wrongTickDecisions([
    `$v = '${V}'\nAdd-Content $v 'a [x] in tasks.md'\n${advance}`, `$n = (Select-String '\\[x\\]' ${TASKS_FILE}).Count; Add-Content ${TASKS_FILE} 'a note'; ${advance}`,
  ], false, 'PowerShell'), []);
});

test('the second round of the code review: no harmless line is refused (SPEC-0177 AC-4, AC-5, AC-6)', () => {
  const V = 'specs/changes/SPEC-0001-x/verification.md', tick = "sed -i 's/- \\[ \\]/- [x]/'", py = (body) => `python3 - <<'E'\n${body}\nE\n${ADVANCE}`;
  assert.deepEqual(wrongTickDecisions([
    `sed -i "s/^AC-1.*/- [x] AC-1, see tasks.md, $N tests/" ${V}; ${ADVANCE}`, `V=$(dirname ${TASKS_FILE})/verification.md; ${tick} $V; ${ADVANCE}`,
    `T=${TASKS_FILE}; V=\${T%tasks.md}verification.md; echo '- [x] AC-1' >> $V; ${ADVANCE}`, py(`d=os.path.dirname('${TASKS_FILE}'); open(d+'/verification.md','a').write('- [x] AC-1')`),
    `echo "- $(grep -c '\\[x\\]' ${TASKS_FILE}) done" | tee -a ${TASKS_FILE}; ${ADVANCE}`, `(grep -c '\\[x\\]' ${TASKS_FILE}; echo '- a note' | tee -a ${TASKS_FILE}); ${ADVANCE}`,
    `sed -i '/\\[x\\] \\*\\*T-1/s/foo/bar/' ${TASKS_FILE}; ${ADVANCE}`, `sed -i 's/^- \\[x\\] \\*\\*T-1\\*\\* old/- [x] **T-1** new/' ${TASKS_FILE}; ${ADVANCE}`,
    `sed -i 's/^- \\[x\\] \\*\\*T-1/- [ ] **T-1/' ${TASKS_FILE}; ${ADVANCE}`,
    py(`p='${TASKS_FILE}'; s=open(p).read(); assert s.count('[x]')==3; open(p,'w').write(s.replace('foo','bar'))`), py(`n=open('${TASKS_FILE}').read().count('[x]'); open('/tmp/tasks.txt','w').write(str(n))`),
    py(`print(open('${TASKS_FILE}').read().replace('[ ]','[x]')[:80])`),
    `sed 's/\\[ \\]/[x]/' ${TASKS_FILE} > /tmp/tasks.md; ${ADVANCE}`, `${tick} /tmp/fixture/tasks.md; ${ADVANCE}`,
    `${tick} ${TASKS_FILE}; mkdir advance; ${CLI} check`, `${tick} ${TASKS_FILE}; ${CLI} note "$ID" advance`, `${tick} ${TASKS_FILE}; python3 x.py "$ID" advance; ${CLI} check`,
    `perl -Mstrict -ne 'print if /\\[x\\]/' ${TASKS_FILE}; ${ADVANCE}`, `grep -o 'T-[0-9]' ${TASKS_FILE} | xargs -I{} sed -i 's/- \\[ \\] {}/- [x] {}/' ${V}; ${ADVANCE}`,
    `tick(){ sed -i 's/- \\[ \\]/- [x]/' "$1"; }; tick ${V}; cat ${TASKS_FILE}; ${ADVANCE}`,
  ], false), []);
  const advance = 'node specs\\tools\\spec.mjs advance SPEC-0001';
  assert.deepEqual(wrongTickDecisions([
    `Add-Content ${V} "- [x] boxes of tasks.md at $(Get-Date)"; ${advance}`, `$t = "- [x] every box of tasks.md"; Add-Content ${V} $t; ${advance}`, `Add-Content ${V} '- [x] all of tasks.md'; ${advance}`,
    `$V = '${V}'; Add-Content $v '- [x] AC-1'; cat ${TASKS_FILE}; ${advance}`,
  ], false, 'PowerShell'), []);
  assert.deepEqual(wrongTickDecisions([
    `printf '# Tasks\\n- [x] b\\n' > ${TASKS_FILE}; ${ADVANCE}`, py(`p=Path('${TASKS_FILE}'); s=p.read_text().replace('- [ ]','- [x]')\nwith p.open('w') as f: f.write(s)`),
  ], true), []);
});

test('the third round of the code review: likely forms are refused, other files stay allowed (SPEC-0177 AC-2, AC-3, AC-4, AC-5)', () => {
  const V = 'specs/changes/SPEC-0001-x/verification.md', tick = "sed -i 's/- \\[ \\]/- [x]/'", py = (body) => `python3 - <<'E'\n${body}\nE\n${ADVANCE}`;
  assert.deepEqual(wrongTickDecisions([
    `f=$(ls specs/changes/SPEC-0001-*/tasks.md | head -1); ${tick} "$f"; ${ADVANCE}`, `f=$(ls specs/changes/SPEC-0001-*/tasks.md 2>/dev/null); ${tick} "$f"; ${ADVANCE}`,
    `T=${TASKS_FILE} V=${V}; ${tick} $T; ${ADVANCE}`, `function s { ${CLI} "$@"; }; ${tick} ${TASKS_FILE}; s advance SPEC-0001`, `run-spec() { ${CLI} "$@"; }; ${tick} ${TASKS_FILE}; run-spec advance SPEC-0001`,
    `sed -i 's@- \\[ \\]@- [x]@' ${TASKS_FILE}; ${ADVANCE}`, `sed -i 's:\\[ \\]:[x]:' ${TASKS_FILE}; ${ADVANCE}`, `perl -lpi -e 's/\\[ \\]/[x]/' ${TASKS_FILE}; ${ADVANCE}`,
    py(`import re\np='${TASKS_FILE}'; s=open(p).read()\ns=re.sub(r'- \\[ \\] (\\*\\*T-[1-3])', r'- [x] \\1', s)\nopen(p,'w').write(s)`),
    `node -e "const f='${TASKS_FILE}';fs.writeFileSync(f,fs.readFileSync(f,'utf8').replace(/- \\[ \\] (T-1)/,'- [x] T-1'))"; ${ADVANCE}`,
    `T=${TASKS_FILE}; python3 -c "p='$T'; s=open(p).read().replace('[ ]','[x]'); open(p,'w').write(s)"; ${ADVANCE}`,
  ], true), []);
  assert.deepEqual(wrongTickDecisions([
    `V=${V} T=${TASKS_FILE}; ${tick} $V; ${ADVANCE}`, `f=${TASKS_FILE}; cat $f; f=${V}; echo '- [x] AC-1' >> $f; ${ADVANCE}`,
  ], false), []);
  const file = TASKS_FILE.replaceAll('/', '\\'), advance = 'node specs\\tools\\spec.mjs advance SPEC-0001';
  assert.deepEqual(wrongTickDecisions([
    `(Get-Content ${file}) -replace '\\[ \\]','[x]' | Set-Content ${file}; ${advance}`, `(Get-Content ${file}) -replace '- \\[ \\]','- [x]' | Set-Content -Encoding utf8 ${file}; ${advance}`,
    `Get-Content ${file} | ForEach-Object { $_ -replace '- \\[ \\]','- [x]' } | Set-Content -NoNewline ${file}; ${advance}`,
    `function s { node specs\\tools\\spec.mjs @args }; (Get-Content ${file}) -replace '\\[ \\]','[x]' | Set-Content ${file}; s advance SPEC-0001`,
  ], true, 'PowerShell'), []);
  assert.deepEqual(wrongTickDecisions([`(Get-Content ${file}) -replace '- \\[x\\] old','- [x] new' | Set-Content ${file}; ${advance}`], false, 'PowerShell'), []);
});

test('the acceptance review and the fourth code review: ordinary scripts and Set-Content forms are decided right (SPEC-0177 AC-2, AC-3, AC-5)', () => {
  const V = 'specs/changes/SPEC-0001-x/verification.md', tick = "sed -i 's/- \\[ \\]/- [x]/'", py = (body) => `python3 - <<'E'\np='${TASKS_FILE}'; s=open(p).read()\n${body}\nopen(p,'w').write(s)\nE\n${ADVANCE}`;
  assert.deepEqual(wrongTickDecisions([
    py(`old='- [ ] **T-1**'\nnew='- [x] **T-1**'\nassert s.count(old)==1\ns=s.replace(old,new)`), py(`s=s.replace(\n  '- [ ] **T-1**',\n  '- [x] **T-1**')`),
    py(`for a,b in [('- [ ] **T-1**','- [x] **T-1**')]: s=s.replace(a,b)`), `python3 - <<'E'\nopen('${TASKS_FILE}','w').write("""# Tasks\n- [x] **T-1** a\n""")\nE\n${ADVANCE}`,
    `node -e "fs.writeFileSync('${TASKS_FILE}', '- [x] **T-1** a')"; ${ADVANCE}`, `perl -pi -e 's{- \\[ \\]}{- [x]}' ${TASKS_FILE}; ${ADVANCE}`,
  ], true), []);
  assert.deepEqual(wrongTickDecisions([
    py(`s=s.replace('foo','bar'); print(s.count('[ ]'), s.count('[x]'))`), py(`s=s.replace('- [x] **T-1**','- [ ] **T-1**'); assert '- [x]' not in s`), py(`s=s.replace('- [x] old','- [x] new')`),
    `cat > ${TASKS_FILE} <<'E'\n- [ ] **T-1** Refuse \`sed -i 's/\\[ \\]/[x]/'\`\nE\n${ADVANCE}`, `cat > ${TASKS_FILE} <<'E'\n> - [x] means done\n- [ ] **T-1** Tick the task(s) (see D1) as [x] (later)\nE\n${ADVANCE}`,
    `f=${TASKS_FILE}; grep -c x $f; for f in ${V} notes.md; do ${tick} $f; done; ${ADVANCE}`, `sed -i -e 's/- \\[ \\] AC-1/- [x] AC-1/' -e '$a Tasks: see tasks.md' ${V}; ${ADVANCE}`,
  ], false), []);
  const file = TASKS_FILE.replaceAll('/', '\\'), advance = 'node specs\\tools\\spec.mjs advance SPEC-0001';
  assert.deepEqual(wrongTickDecisions([
    `$f = '${file}'\n$c = (Get-Content $f -Raw) -replace '- \\[ \\]','- [x]'\nSet-Content $f $c\n${advance}`, `(Get-Content ${file} -Raw).Replace('- [ ]','- [x]') | Set-Content ${file}; ${advance}`,
    `Set-Content -Path ${file} -Value ((Get-Content ${file}) -replace '- \\[ \\]','- [x]'); ${advance}`, `Set-Content ${file} ((Get-Content ${file}) -replace '- \\[ \\]','- [x]'); ${advance}`,
  ], true, 'PowerShell'), []);
});

test('the last review round: the order of the boxes decides, and PowerShell paths from cmdlets count (SPEC-0177 AC-2, AC-3, AC-5)', () => {
  const py = (body) => `python3 - <<'E'\nimport re,sys\np='${TASKS_FILE}'; s=open(p).read()\n${body}\nE\n${ADVANCE}`, save = "\nopen(p,'w').write(s)";
  assert.deepEqual(wrongTickDecisions([
    py(`s=re.compile(r'- \\[ \\]').sub('- [x]', s)${save}`), py(`L=s.split('\\n')\nfor i,l in enumerate(L):\n  if l.startswith('- [ ] **T-1'): L[i]='- [x]'+l[5:]\nopen(p,'w').write('\\n'.join(L))`),
    py(`s=s.replace('- [ ] **T-1','- [x] **T-1'); print('ticked [x]', s.count('- [x]'))${save}`),
  ], true), []);
  assert.deepEqual(wrongTickDecisions([
    py(`old='- [x] **T-1**'; new='- [ ] **T-1**'\ns=s.replace(old,new)${save}`), py(`for a,b in [('- [x] **T-1**','- [ ] **T-1**')]: s=s.replace(a,b)${save}`), py(`s=s.replace(old, old.replace("[x]","[ ]"))${save}`),
    py(`s=s.replace('- [ ] **T-3** Old','- [ ] **T-3** New'); print('open', s.count('- [ ]'), 'ticked [x]', s.count('- [x]'))${save}`),
    py(`s=s.replace('- [ ] **T-3** Old','- [ ] **T-3** New')  # keep the [x] boxes${save}`), py(`o=len(re.compile(r'- \\[ \\]').findall(s)); n=len(re.compile(r'- \\[x\\]').findall(s))\nopen('/tmp/n','w').write(f'{o} {n}')`),
    py(`n=sum(l[:5]=='- [ ]' for l in s); m=sum(l[:5]=='- [x]' for l in s)\nopen('/tmp/n','w').write(f'{n} {m}')`), py(`sys.stdout.write(s.replace('- [ ]','- [x]'))`),
    `node -e "process.stdout.write(fs.readFileSync('${TASKS_FILE}','utf8').replace('[ ]','[x]'))"; ${ADVANCE}`,
  ], false), []);
  const dir = 'specs\\changes\\SPEC-0001-x', advance = 'node specs\\tools\\spec.mjs advance SPEC-0001', write = `(Get-Content $f) -replace '\\[ \\]','[x]' | Set-Content $f; ${advance}`;
  assert.deepEqual(wrongTickDecisions([
    `$d = '${dir}'; $f = Join-Path $d 'tasks.md'; ${write}`, `$f = Join-Path '${dir}' 'tasks.md'\n${write}`, `$f = Resolve-Path specs\\changes\\SPEC-0001-*\\tasks.md; ${write}`,
    `$f = (Get-ChildItem specs\\changes\\SPEC-0001-*\\tasks.md).FullName; ${write}`,
    `$old='- [ ] **T-1**'; $new='- [x] **T-1**'\n(Get-Content ${dir}\\tasks.md -Raw).Replace($old,$new) | Set-Content ${dir}\\tasks.md\n${advance}`,
  ], true, 'PowerShell'), []);
  assert.deepEqual(wrongTickDecisions([`(Get-Content ${dir}\\tasks.md) -replace '- \\[x\\] \\*\\*T-1','- [ ] **T-1' | Set-Content ${dir}\\tasks.md; ${advance}`], false, 'PowerShell'), []);
});

test('a long line that ticks is judged quickly (SPEC-0177, code review)', () => {
  for (const unit of ["open(p,'w') ", "replace('[ ] ", 'QUJD', "s/a/b/ '", 'T=x ', 'for p in a ', 's@a ', 's/a ', '$T ', 'replace([ ] [ ] ', "replace('", "write('", 'write(', 's{a}{', '-replace [ ] ', '# ', 'print(', "=='", '[ ] [ ]']) {
    const line = `python3 - <<'E'\ns='[x]' # tasks.md\n${unit.repeat(3e5 / unit.length)}\nE\nT=1; sed -i 's/a/[x]/${unit.replaceAll("'", '').repeat(1e4)}' $T; ${ADVANCE}`;
    const { commands } = readLine(line, 'bash'), start = Date.now();
    assert.equal(ticksAndAdvances(line, commands), false, unit);
    assert.ok(Date.now() - start < 2000, `${unit}: ${Date.now() - start} ms`);   // some ms; quadratic code takes many seconds
  }
});
