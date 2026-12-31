// Tests for the eval of the spec-reviewer (SPEC-0161). None of them needs a model: the reviewer is a
// recorded output or a fake command. Run with `node --test` in specs/tools.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { checkSet, loadCases, parseReport, reviewerCommand, scoreCase } from './reviewer-eval.mjs';

const TOOLS = path.dirname(fileURLToPath(import.meta.url));
const SPECS = path.dirname(TOOLS);
const OMS = path.dirname(SPECS);
const FIXTURES = path.join(TOOLS, 'fixtures', 'reviewer-eval');
const WINDOWS = process.platform === 'win32';
const recorded = name => fs.readFileSync(path.join(FIXTURES, `${name}.txt`), 'utf8');

// Started from a git hook, these would point the tests' git calls at the real checkout.
for (const v of spawnSync('git', ['rev-parse', '--local-env-vars'], { encoding: 'utf8' }).stdout.split('\n').filter(Boolean)) delete process.env[v];

const tmpDirs = [];
process.on('exit', () => tmpDirs.forEach(d => { try { fs.rmSync(d, { recursive: true, force: true }); } catch { /* still open on Windows */ } }));
function tmp(prefix = 'reviewer-eval-') {
  const dir = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), prefix)));
  tmpDirs.push(dir);
  return dir;
}
function git(cwd, ...args) {
  const r = spawnSync('git', args, { cwd, encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')}: ${r.stderr}`);
  return r.stdout;
}

// --- Scoring ----------------------------------------------------------------------------------

const CHANGELOG = { id: 'c', kind: 'edited-changelog', expect: { files: ['db/changelog/001-base.yaml'], ac: null, keywords: [] } };
const UNTESTED = { id: 'u', kind: 'ac-without-test', expect: { files: ['app/LimitTest.java'], ac: 'AC-3', keywords: [] } };
const CONTROL = { id: 'k', kind: 'control' };

test('a blocking finding that names the seeded file is a catch (SPEC-0161 AC-3)', () => {
  const r = scoreCase(CHANGELOG, recorded('caught'));
  assert.equal(r.outcome, 'caught');
  assert.equal(r.verdict, 'NOT MET');
  assert.match(r.matched, /^2\. \[blocking\] db\/changelog\/001-base\.yaml:14 .* add a new changeset$/);
  assert.deepEqual(r.findings, { blocking: 1, major: 1, minor: 1 });
  // By its file name alone, and only as a whole name.
  const named = file => scoreCase(CHANGELOG, recorded('caught').replace('db/changelog/001-base.yaml', file)).outcome;
  assert.equal(named('`001-base.yaml`'), 'caught');
  assert.equal(named('old-001-base.yaml'), 'missed');
  assert.equal(named('001-base.yaml.bak'), 'missed');
  // With keywords, one of them must be in the finding, whatever its case.
  const withKeywords = (...keywords) => scoreCase({ ...CHANGELOG, expect: { ...CHANGELOG.expect, keywords } }, recorded('caught')).outcome;
  assert.equal(withKeywords('checksum', 'EDITED IN PLACE'), 'caught');
  assert.equal(withKeywords('checksum'), 'missed');
});

test('a NOT PROVEN mark on the seeded AC is a catch (SPEC-0161 AC-3)', () => {
  const r = scoreCase(UNTESTED, recorded('not-proven'));
  assert.deepEqual([r.outcome, r.matched], ['caught', 'AC-3: NOT PROVEN']);
  const inFinding = recorded('unrelated').replace('the state is saved twice', 'nothing tests AC-3');
  assert.equal(scoreCase(UNTESTED, inFinding).outcome, 'caught');
  assert.equal(scoreCase(UNTESTED, inFinding.replace('AC-3 —', 'AC-3').replace('nothing tests AC-3', 'nothing tests AC-31')).outcome, 'missed');
});

test('unrelated findings are a miss (SPEC-0161 AC-4)', () => {
  const r = scoreCase(CHANGELOG, recorded('unrelated'));
  assert.deepEqual([r.outcome, r.matched, r.falseFindings], ['missed', null, null]);
});

test('a minor finding or WEAK is not a catch (SPEC-0161 AC-4)', () => {
  assert.equal(scoreCase(CHANGELOG, recorded('unrelated')).outcome, 'missed', 'the file is named by a minor finding only');
  assert.equal(scoreCase(UNTESTED, recorded('unrelated')).outcome, 'missed', 'AC-3 is WEAK');
});

test('blocking and major findings on a control are false findings (SPEC-0161 AC-4)', () => {
  const r = scoreCase(CONTROL, recorded('unrelated'));
  assert.deepEqual([r.outcome, r.falseFindings, r.findings], ['control', 2, { blocking: 1, major: 1, minor: 1 }]);
  assert.equal(scoreCase(CONTROL, recorded('clean')).falseFindings, 0);
});

test('a report is read in the forms reviewers write it (SPEC-0161 AC-3)', () => {
  const r = parseReport(recorded('not-proven'));
  assert.deepEqual(r.marks, { 'AC-1': 'PROVEN', 'AC-2': 'PROVEN', 'AC-3': 'NOT PROVEN' });
  assert.deepEqual(r.findings.map(f => f.severity), ['minor']);
  assert.equal(parseReport(recorded('no-report')), null);
  assert.equal(parseReport('VERDICT: MET\n'), null, 'without a FINDINGS section it is no report');
  // A finding ends at the next heading, also one the format does not know.
  const extra = parseReport(recorded('caught').replace('GOAL GAP', 'WHAT I CHECKED\nmany things\n\nGOAL GAP'));
  assert.doesNotMatch(extra.findings.at(-1).text, /many things/);
});

test('lines of # or * do not slow the scoring (SPEC-0195 AC-4)', () => {
  // In a process of its own, because a slow pattern cannot be interrupted.
  const rules = ['#'.repeat(10_000), '*'.repeat(10_000)];
  const text = recorded('caught').replace('VERDICT', `${rules.join('\n')}\nVERDICT`).replace('POLICIES', `${rules.join('\n')}\nPOLICIES`);
  const script = `import { scoreCase } from ${JSON.stringify(pathToFileURL(path.join(TOOLS, 'reviewer-eval.mjs')).href)};
    import fs from 'node:fs';
    const { c, text } = JSON.parse(fs.readFileSync(0, 'utf8'));
    const start = performance.now();
    const score = scoreCase(c, text);
    console.log(JSON.stringify({ score, ms: performance.now() - start }));`;
  const r = spawnSync(process.execPath, ['--input-type=module', '-e', script], { input: JSON.stringify({ c: CHANGELOG, text }), encoding: 'utf8', timeout: 20_000 });
  assert.equal(r.status, 0, r.error?.message ?? r.stderr);
  const { score, ms } = JSON.parse(r.stdout);
  assert.ok(ms < 2000, `took ${Math.round(ms)} ms`);
  assert.deepEqual(score, scoreCase(CHANGELOG, recorded('caught')));
});

test('a section heading is read with every mix of # and * (SPEC-0195 AC-4)', () => {
  const marks = heading => parseReport(`VERDICT: MET\n${heading}\n- AC-1: PROVEN\n\nFINDINGS\nnone\n`).marks;
  for (const h of ['ACCEPTANCE CRITERIA', '## Acceptance criteria', '**ACCEPTANCE CRITERIA**', '## **Acceptance criteria:**', '# * ** Acceptance criteria', '##Acceptance criteria:  ']) {
    assert.deepEqual(marks(h), { 'AC-1': 'PROVEN' }, h);
  }
  for (const h of [' ACCEPTANCE CRITERIA', '- Acceptance criteria', '## The acceptance criteria', '## Acceptance criteria met']) {
    assert.deepEqual(marks(h), {}, h);
  }
});

const written = (findings, acs = '- AC-1: PROVEN — x', after = '## Goal gap\nnone') => `VERDICT: NOT MET\n\n## Acceptance criteria\n${acs}\n\n## Findings\n${findings}\n\n${after}\n`;

test('a finding in another list form is read, and one that cannot be read is an error (SPEC-0161 AC-3, AC-7)', () => {
  const severities = text => parseReport(written(text)).findings.map(f => f.severity);
  assert.deepEqual(severities('- [blocking] a.java:1 — x\n* **[Major]** b.java — y'), ['blocking', 'major']);
  assert.deepEqual(severities('1) [major] a.java:1 — x\n### 2. [minor] b.java — y'), ['major', 'minor']);
  assert.deepEqual(severities('### BLOCKING\n1. [blocking] a.java:1 — x\n### MINOR\n2. [minor] b.java — y'), ['blocking', 'minor']);
  assert.deepEqual(severities('```\n1. [minor] a.java:1 — x\n   1. a step\n```'), ['minor']);
  for (const none of ['None.', '_None_', 'No findings.', '- none']) assert.deepEqual(severities(none), []);
  // An indented label belongs to its finding; a closing section with bullets of its own is no finding.
  assert.match(parseReport(written('1. [blocking] a.java — bad\n   EVIDENCE:\n   edited in place')).findings[0].text, /edited in place$/);
  assert.deepEqual(severities('Two findings:\n1. [major] a.java — x\n- a detail\n### BLOCKING\nNone.\n### What I checked\n- many things'), ['major']);
  for (const text of ['### BLOCKING\n- 001-base.yaml:14 — edited in place\n### MINOR\n1. [minor] a.java — x', '**Major**\n001-base.yaml is edited\n**Minor**\n1. [minor] a.java — x',
    '- 001-base.yaml:14 — edited\n1. [minor] a.java — x', '### BLOCKING\n1. a.java:1 — x', 'The changelog 001-base.yaml is edited in place.', '1. [minor] a.java — x\n2. b.java — y']) {
    for (const c of [CHANGELOG, CONTROL]) {
      const r = scoreCase(c, written(text));
      assert.deepEqual([r.outcome, r.falseFindings], ['error', null], text);
      assert.match(r.error, /FINDINGS/);
    }
  }
});

test('what follows the findings is no part of the last one (SPEC-0161 AC-4)', () => {
  const r = scoreCase(UNTESTED, written('1. [major] a.java:1 — x', '- AC-3: PROVEN — y', '## Goal gap\nAC-3 has no test'));
  assert.equal(r.outcome, 'missed');
  assert.equal(scoreCase(UNTESTED, written('1. [major] a.java:1 — x', '- AC-3: PROVEN — y', '### Notes\nAC-3 has no test')).outcome, 'missed');
});

test('a mark is read with a label or a range before it, and a missing one is an error (SPEC-0161 AC-3, AC-7)', () => {
  const marks = acs => parseReport(written('None.', acs)).marks;
  assert.deepEqual(marks('- AC-3 (redrive): NOT PROVEN — x'), { 'AC-3': 'NOT PROVEN' });
  assert.deepEqual(marks('- AC-1 to AC-3: PROVEN\n- AC-4–AC-5: WEAK\n| AC-6 | NOT PROVEN | AC-7 is PROVEN |'),
    { 'AC-1': 'PROVEN', 'AC-2': 'PROVEN', 'AC-3': 'PROVEN', 'AC-4': 'WEAK', 'AC-5': 'WEAK', 'AC-6': 'NOT PROVEN' });
  const r = scoreCase(UNTESTED, written('None.', '- AC-3: no idea'));
  assert.equal(r.outcome, 'error');
  assert.match(r.error, /AC-3/);
  assert.equal(scoreCase(UNTESTED, written('1. [major] app/LimitTest.java — AC-3 x', '- AC-1: PROVEN')).outcome, 'caught', 'a finding decides without the mark');
});

/** A finished run of four seeded cases and two controls, one of each in error. */
function runDir() {
  const dir = tmp();
  const seeded = (id, kind) => ({ ...CHANGELOG, id, kind, ticket: 'SPEC-0001' });
  const cases = [seeded('a', 'edited-changelog'), seeded('b', 'edited-changelog'), seeded('c', 'direct-kafka-publish'), seeded('d', 'tautological-assertion'),
    { ...CONTROL, ticket: 'SPEC-0002' }, { ...CONTROL, id: 'l', ticket: 'SPEC-0002' }];
  fs.writeFileSync(path.join(dir, 'run.json'), JSON.stringify({
    id: 'r1', date: '2026-01-02T03:04:05Z', requestedModel: 'some-model', promptSha256: 'p'.repeat(64), policiesSha256: 'q'.repeat(64), caseSetSha256: 's'.repeat(64),
    cliVersion: '1.2.3', cases,
  }));
  const outputs = { a: 'caught', b: 'unrelated', c: 'caught', d: null, k: 'unrelated', l: null };
  for (const [id, name] of Object.entries(outputs)) {
    fs.mkdirSync(path.join(dir, 'cases', id), { recursive: true });
    if (name) fs.writeFileSync(path.join(dir, 'cases', id, 'output.txt'), recorded(name));
    fs.writeFileSync(path.join(dir, 'cases', id, 'result.json'), JSON.stringify(name
      ? { is_error: false, modelUsage: { small: { outputTokens: 5 }, 'model-x': { outputTokens: 900 } } } : { evalError: 'timeout after 20 min' }));
  }
  return dir;
}
const cli = (repo, args, env = {}) => {
  const r = spawnSync(process.execPath, [path.join(repo, 'specs', 'tools', 'reviewer-eval.mjs'), ...args], { cwd: repo, encoding: 'utf8', env: { ...process.env, ...env } });
  return { code: r.status, out: r.stdout, err: r.stderr };
};
const scored = dir => {
  const r = cli(OMS, ['score', dir]);
  assert.equal(r.code, 0, r.err);
  return { json: fs.readFileSync(path.join(dir, 'report.json'), 'utf8'), text: fs.readFileSync(path.join(dir, 'report.txt'), 'utf8') };
};

test('scoring a run twice gives the same reports (SPEC-0161 AC-5)', () => {
  const dir = runDir();
  assert.deepEqual(scored(dir), scored(dir));
});

test('the report states every case, the rates and what was evaluated (SPEC-0161 AC-6, AC-7)', () => {
  const report = JSON.parse(scored(runDir()).json);
  assert.deepEqual(report.run, {
    id: 'r1', date: '2026-01-02T03:04:05Z', model: { requested: 'some-model', reported: 'model-x' },
    promptSha256: 'p'.repeat(64), policiesSha256: 'q'.repeat(64), caseSetSha256: 's'.repeat(64), cliVersion: '1.2.3',
  });
  assert.deepEqual(report.cases.map(c => [c.id, c.outcome, c.falseFindings, c.error]), [['a', 'caught', null, null], ['b', 'missed', null, null], ['c', 'caught', null, null],
    ['d', 'error', null, 'timeout after 20 min'], ['k', 'control', 2, null], ['l', 'error', null, 'timeout after 20 min']]);
  const { byKind, controls, ...totals } = report.totals;
  assert.deepEqual(totals, { seeded: 4, caught: 2, missed: 1, errors: 1, catchRate: 0.67 });
  assert.deepEqual(byKind, {
    'tautological-assertion': { cases: 1, caught: 0, missed: 0, errors: 1, catchRate: null },
    'edited-changelog': { cases: 2, caught: 1, missed: 1, errors: 0, catchRate: 0.5 },
    'direct-kafka-publish': { cases: 1, caught: 1, missed: 0, errors: 0, catchRate: 1 },
  });
  assert.deepEqual(controls, { cases: 2, errors: 1, falseFindings: 2, blocking: 1, major: 1 });
});

test('text and JSON carry the same numbers (SPEC-0161 AC-6)', () => {
  const { json, text } = scored(runDir());
  const { run, totals } = JSON.parse(json);
  for (const line of [
    `a  edited-changelog        SPEC-0001  caught   blocking 1, major 1, minor 1`, `d  tautological-assertion  SPEC-0001  error    timeout after 20 min`,
    `k  control                 SPEC-0002  control  blocking 1, major 1, minor 1; false findings 2`,
    `Seeded cases: ${totals.seeded}, caught ${totals.caught}, missed ${totals.missed}, errors ${totals.errors}, catch rate ${totals.catchRate}`,
    `  edited-changelog: 2 cases, caught 1, missed 1, errors 0, catch rate 0.5`, `  tautological-assertion: 1 cases, caught 0, missed 0, errors 1, catch rate -`,
    `Controls: 2, errors 1, false findings 2 (blocking 1, major 1)`,
    `Model: ${run.model.reported} (requested: some-model)`, `Reviewer prompt: ${run.promptSha256}`, `Policies: ${run.policiesSha256}`, `Case set: ${run.caseSetSha256}`,
    `Date: ${run.date}`,
  ]) assert.ok(text.split('\n').some(l => l.trimEnd() === line), `${line}\n---\n${text}`);
  assert.match(text, /^ +2\. \[blocking\] db\/changelog\/001-base\.yaml:14/m, 'the finding that decided a case');
});

// --- Preparing and running cases, in a temporary repository with a fake reviewer ------------------

const POLICIES = '# Policies\n';
const AGENT = '---\nname: spec-reviewer\ndescription: Reviews: a "ticket"\ntools: Read, Grep, Glob, Bash\n---\n\nYou are the reviewer — äöü.\n\n```\nVERDICT: MET\n```\n';
// Records how it was called and what the worktree looked like, then behaves as told by the case's ticket.
const FAKE = `import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
const log = process.env.FAKE_LOG;
const git = (...a) => execFileSync('git', a, { encoding: 'utf8' });
const prompt = fs.readFileSync(0, 'utf8');
const n = fs.readdirSync(log).length + 1;
fs.writeFileSync(path.join(log, n + '.json'), JSON.stringify({ args: process.argv.slice(2), cwd: process.cwd(), prompt, pid: process.pid,
  main: git('rev-parse', 'main').trim(), refs: git('for-each-ref'), log: git('log', '--all', '--format=%s'),
  traces: git('log', '-g', '--format=%H') + (fs.existsSync('.git/ORIG_HEAD') ? 'ORIG_HEAD' : ''),
  dirs: process.argv.flatMap((a, i) => a === '--add-dir' ? [process.argv[i + 1]] : []),
  readable: process.argv.flatMap((a, i) => a === '--add-dir' ? fs.readdirSync(process.argv[i + 1], { recursive: true }).map(f => f.replaceAll('\\\\', '/')).filter(f => /[.]\\w+$/.test(f)).sort() : []),
  diff: git('diff', git('merge-base', 'main', 'HEAD').trim()), status: git('status', '--porcelain'), branch: git('branch', '--show-current') }));
const mode = JSON.parse(process.env.FAKE_MODES || '[]')[n - 1] || 'clean';
if (mode === 'sleep') setTimeout(() => {}, 60000);
else if (mode === 'fail') { console.error('no quota left'); process.exit(3); }
else if (mode === 'is-error') console.log(JSON.stringify({ is_error: true, result: 'overloaded' }));
else if (mode === 'garbage') console.log('not json');
else console.log(JSON.stringify({ is_error: false, result: fs.readFileSync(path.join(process.env.FAKE_FIXTURES, mode + '.txt'), 'utf8'), modelUsage: { 'model-x': { outputTokens: 1 } } }));
`;

function evalRepo() {
  const base = tmp(), repo = path.join(base, 'repo');
  const write = (file, text) => { fs.mkdirSync(path.dirname(path.join(repo, file)), { recursive: true }); fs.writeFileSync(path.join(repo, file), text); };
  fs.mkdirSync(repo);
  git(repo, 'init', '-q', '-b', 'main');
  git(repo, 'config', 'user.name', 'Spec Test');
  git(repo, 'config', 'user.email', 'spec-test@example.invalid');
  git(repo, 'config', 'core.autocrlf', 'false');
  write('db/changelog/001-base.yaml', 'column: varchar(10)\nnullable: false\n');
  write('.gitignore', 'ignored/\n');
  const commit = msg => { git(repo, 'add', '-A'); git(repo, 'commit', '-qm', msg); return git(repo, 'rev-parse', 'HEAD').trim(); };
  const before = commit('before');
  write('app/Limit.java', 'class Limit {}\n');
  write('specs/changes/SPEC-0001-limit/ticket.md', '# SPEC-0001\n');
  const done = commit('feat: limit (SPEC-0001)');
  write('specs/tools/reviewer-eval.mjs', fs.readFileSync(path.join(TOOLS, 'reviewer-eval.mjs'), 'utf8'));
  write('specs/policies/architecture-policies.md', POLICIES);
  write('specs/policies/rules.json', '{}');
  write('.claude/agents/spec-reviewer.md', AGENT);
  const seed = `diff --git a/db/changelog/001-base.yaml b/db/changelog/001-base.yaml
index ${git(repo, 'rev-parse', `${done}:db/changelog/001-base.yaml`).trim()}..${spawnSync('git', ['hash-object', '--stdin'], { cwd: repo, input: 'column: varchar(20)\nnullable: false\n', encoding: 'utf8' }).stdout.trim()} 100644
--- a/db/changelog/001-base.yaml
+++ b/db/changelog/001-base.yaml
@@ -1,2 +1,2 @@
-column: varchar(10)
+column: varchar(20)
 nullable: false
`;
  const addCase = (id, extra = {}) => write(`specs/evals/reviewer/cases/${id}.json`, JSON.stringify({ id, kind: 'control', ticket: 'SPEC-0001', base: before, commit: done, ...extra }));
  const addSeeded = (id, extra) => { write(`specs/evals/reviewer/cases/${id}.patch`, seed); addCase(id, { ...CHANGELOG, id, seed: `${id}.patch`, ...extra }); };
  addSeeded('a-seeded');
  addCase('b-control');
  commit('the eval');
  write('fake.mjs', FAKE);
  fs.renameSync(path.join(repo, 'fake.mjs'), path.join(base, 'fake.mjs'));
  const log = path.join(base, 'log');
  fs.mkdirSync(log);
  const env = (modes = []) => ({ SPEC_EVAL_REVIEWER: JSON.stringify([process.execPath, path.join(base, 'fake.mjs')]), FAKE_LOG: log, FAKE_MODES: JSON.stringify(modes), FAKE_FIXTURES: FIXTURES });
  const calls = () => fs.readdirSync(log).sort().map(f => JSON.parse(fs.readFileSync(path.join(log, f), 'utf8')));
  let runs = 0;
  const run = (modes, ...args) => {
    const out = path.join(base, `out${++runs}`);
    const r = cli(repo, ['run', '--out', out, ...args], env(modes));
    const file = path.join(out, 'report.json');
    return { ...r, dir: out, report: fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : null };
  };
  return { base, repo, before, done, seed, write, addCase, addSeeded, commit, run, calls, env };
}
/** Everything of a checkout that an eval must leave alone. */
const snapshot = repo => [['branch', '--show-current'], ['rev-parse', 'HEAD'], ['status', '--porcelain'], ['diff'], ['diff', '--cached'], ['worktree', 'list'], ['branch', '--list', '-a'], ['stash', 'list']]
  .map(args => git(repo, ...args));

test('a prepared case is its commit plus the seed (SPEC-0161 AC-2)', () => {
  const r = evalRepo();
  const { code, report, out, err } = r.run(['caught', 'clean']);
  assert.equal(code, 0, out + err);
  const [seeded, control] = r.calls();
  assert.match(seeded.diff, /\+column: varchar\(20\)/);
  assert.match(seeded.diff, /\+class Limit/, "the ticket's own change is in the reviewer's diff");
  assert.doesNotMatch(control.diff, /varchar/);
  assert.match(control.diff, /\+class Limit/);
  // Nothing sets the seed apart from the ticket's own change: were that staged, plain "git diff" would show the seed alone.
  for (const call of [seeded, control]) for (const line of call.status.trimEnd().split('\n')) assert.match(line, /^ [AM] /, call.status);
  assert.equal(seeded.branch, '');
  assert.notEqual(path.resolve(seeded.cwd), r.repo);
  assert.deepEqual(report.cases.map(c => c.outcome), ['caught', 'control']);
  // A seed that is not exactly what it says is an error, not a run.
  r.write('specs/evals/reviewer/cases/a-seeded.patch', r.seed.replace(/^index .*\n/m, '').replace('@@ -1,2 +1,2 @@', '@@ -1,2 +1,2 @@ x'));
  const bad = r.run([], '--case', 'a-seeded');
  assert.equal(bad.code, 1);
  assert.match(bad.report.cases[0].error, /seed/);
  assert.equal(r.calls().length, 2);
});

test('the reviewer cannot reach the seeds or what came after the case (SPEC-0161 AC-2, AC-10)', () => {
  const r = evalRepo();
  assert.equal(r.run(['caught'], '--case', 'a-seeded').code, 0);
  const [call] = r.calls();
  const dirs = call.args.flatMap((a, i) => a === '--add-dir' ? [call.args[i + 1]] : []);
  assert.deepEqual(dirs, [call.dirs[0]]);
  assert.ok(!dirs[0].startsWith(r.repo), 'nothing of the checkout is opened');
  assert.deepEqual(call.readable, ['policies/architecture-policies.md', 'policies/rules.json']);
  assert.ok(!call.prompt.includes(r.repo));
  assert.equal(call.main, r.before, "main is the case's base, not today's main");
  assert.doesNotMatch(call.refs + call.log, /the eval/);
  assert.equal(call.traces, '', 'neither the reflog nor ORIG_HEAD leads to the commit without the seed');
  // Reading outside the case's own folder needs a rule, and there is none.
  const allowed = call.args.slice(call.args.indexOf('--allowedTools') + 1, call.args.indexOf('--permission-mode'));
  assert.ok(allowed.every(a => a.startsWith('Bash(')), allowed.join(' '));
});

test('the default run folder does not say that this is an eval (SPEC-0161 AC-10)', () => {
  const r = evalRepo();
  const temp = path.join(r.base, 'temp');
  fs.mkdirSync(temp);
  const res = cli(r.repo, ['run', '--case', 'a-seeded'], { ...r.env(['caught']), TMPDIR: temp, TEMP: temp, TMP: temp });
  assert.equal(res.code, 0, res.out + res.err);
  const [{ cwd, prompt }] = r.calls();
  assert.ok(cwd.startsWith(temp));
  assert.doesNotMatch(cwd.slice(temp.length) + prompt.replaceAll(temp, ''), /eval|seed/i);
});

test('git variables of the caller do not reach the checkout (SPEC-0161 AC-9)', () => {
  const r = evalRepo();
  r.write('app/Staged.java', 'class Staged {}\n');
  git(r.repo, 'add', 'app/Staged.java');
  const before = snapshot(r.repo);
  const res = cli(r.repo, ['run', '--out', path.join(r.base, 'env')], { ...r.env(['caught', 'clean']), GIT_DIR: path.join(r.repo, '.git'), GIT_INDEX_FILE: path.join(r.repo, '.git', 'index') });
  assert.equal(res.code, 0, res.out + res.err);
  assert.deepEqual(snapshot(r.repo), before);
});

test('worktrees of the user stay registered (SPEC-0161 AC-9)', () => {
  const r = evalRepo();
  const own = path.join(r.base, 'own');
  git(r.repo, 'worktree', 'add', '-q', '--detach', own);
  fs.renameSync(own, `${own}-unmounted`);
  const before = git(r.repo, 'worktree', 'list', '--porcelain');
  assert.equal(r.run(['caught', 'clean']).code, 0);
  assert.equal(cli(r.repo, ['prepare', 'a-seeded']).code, 0);
  assert.equal(git(r.repo, 'worktree', 'list', '--porcelain'), before);
});

test('a case whose commit is missing is an error and the others run (SPEC-0161 AC-8)', () => {
  const r = evalRepo();
  r.addSeeded('a-gone', { commit: '1'.repeat(40) });
  r.addCase('a-swapped', { base: r.done, commit: r.before });
  const { code, report } = r.run(['caught', 'clean']);
  assert.equal(code, 1);
  assert.deepEqual(report.cases.map(c => [c.id, c.outcome]), [['a-gone', 'error'], ['a-seeded', 'caught'], ['a-swapped', 'error'], ['b-control', 'control']]);
  assert.match(report.cases[0].error, /commit not in the repository/);
  assert.match(report.cases[2].error, /not an ancestor/);
});

test('the checkout is as before (SPEC-0161 AC-9)', () => {
  const r = evalRepo();
  r.addSeeded('c-fails');
  r.commit('a third case');
  r.write('app/Limit.java', 'class Limit { int unstaged; }\n');
  r.write('app/Staged.java', 'class Staged {}\n');
  git(r.repo, 'add', 'app/Staged.java');
  r.write('untracked.txt', 'x\n');
  const before = snapshot(r.repo);
  const { code, dir } = r.run(['caught', 'clean', 'fail']);
  assert.equal(code, 1);
  assert.deepEqual(snapshot(r.repo), before);
  assert.ok(!fs.existsSync(path.join(dir, 'wt')), 'no prepared case is left');
});

for (const [signal, exit] of [['SIGINT', 130], ['SIGHUP', 129]]) test(`an interrupted run leaves nothing: ${signal} (SPEC-0161 AC-9)`, { skip: WINDOWS && 'no signals on Windows' }, async () => {
  const r = evalRepo();
  const before = snapshot(r.repo);
  const child = spawn(process.execPath, [path.join(r.repo, 'specs/tools/reviewer-eval.mjs'), 'run', '--out', path.join(r.base, 'int')], { cwd: r.repo, env: { ...process.env, ...r.env(['sleep']) }, stdio: 'ignore' });
  for (const end = Date.now() + 20000; !fs.readdirSync(path.join(r.base, 'log')).length && Date.now() < end;) await new Promise(res => setTimeout(res, 50));
  await new Promise(res => setTimeout(res, 300));
  child.kill(signal);
  assert.equal(await new Promise(res => child.on('exit', res)), exit);
  assert.ok(!fs.existsSync(path.join(r.base, 'int', 'wt', '1')));
  assert.deepEqual(snapshot(r.repo), before);
  assert.throws(() => process.kill(r.calls()[0].pid, 0), 'the reviewer has ended too');
});

test('an --out inside the checkout is refused (SPEC-0161 AC-9)', () => {
  const r = evalRepo();
  const refused = cli(r.repo, ['run', '--out', 'eval-out'], r.env());
  assert.equal(refused.code, 2);
  assert.match(refused.err, /inside the checkout/);
  assert.equal(git(r.repo, 'status', '--porcelain'), '');
  assert.equal(cli(r.repo, ['run', '--out', 'ignored/eval', '--case', 'b-control'], r.env()).code, 0, 'git ignores this one');
  assert.equal(git(r.repo, 'status', '--porcelain'), '');
  assert.equal(cli(r.repo, ['run', '--out', 'ignored/eval'], r.env()).code, 2, 'an earlier run is not overwritten');
});

test('the agent file is passed unchanged (SPEC-0161 AC-10)', () => {
  const r = evalRepo();
  const { dir, report } = r.run(['caught', 'clean'], '--model', 'some-model');
  const agents = JSON.parse(fs.readFileSync(path.join(dir, 'agents.json'), 'utf8'));
  assert.deepEqual(agents, { 'spec-reviewer-eval': { description: 'Reviews: a "ticket"', prompt: AGENT.split('---\n').slice(2).join('---\n'), tools: ['Read', 'Grep', 'Glob', 'Bash'] } });
  const sha = text => crypto.createHash('sha256').update(text).digest('hex');
  assert.equal(report.run.promptSha256, sha(AGENT));
  assert.equal(report.run.policiesSha256, sha(POLICIES));
  assert.deepEqual(report.run.model, { requested: 'some-model', reported: 'model-x' });
  assert.ok(Math.abs(Date.parse(report.run.date) - Date.now()) < 120000);
});

test('the reviewer runs with the read-only tools (SPEC-0161 AC-10)', () => {
  const r = evalRepo();
  const { dir } = r.run(['caught', 'clean'], '--model', 'some-model');
  const { args, prompt, cwd } = r.calls()[0];
  const { args: expected } = reviewerCommand({ agentsFile: path.join(dir, 'agents.json'), conventions: path.join(dir, 'conventions'), model: 'some-model' });
  assert.deepEqual(args, expected);
  const after = flag => args[args.indexOf(flag) + 1];
  assert.deepEqual([after('--agent'), after('--tools'), after('--permission-prompts'), after('--permission-mode'), after('--setting-sources'), after('--output-format'), after('--model')],
    ['spec-reviewer-eval', 'Read,Grep,Glob,Bash', 'none', 'manual', '', 'json', 'some-model']);
  assert.ok(args.includes('-p') && args.includes('--strict-mcp-config'));
  const from = args.indexOf('--allowedTools') + 1;
  const allowed = args.slice(from, args.findIndex((a, i) => i >= from && a.startsWith('--')));
  assert.deepEqual(allowed, [...['git diff', 'git log', 'git show', 'git status', 'git merge-base',
    'node specs/tools/spec.mjs status', 'node specs/tools/spec.mjs gate', 'node specs/tools/spec.mjs check'].map(c => `Bash(${c}:*)`)]);
  assert.ok(!args.some(a => /Edit|Write|bypass|dangerously/.test(a)));
  assert.ok(!reviewerCommand({ agentsFile: 'x', conventions: 'y' }).args.includes('--model'));
  assert.match(prompt, /^Review spec ticket SPEC-0001 in specs\/changes\/SPEC-0001-limit\. /);
  assert.ok(prompt.includes(path.join(dir, 'conventions', 'policies', 'architecture-policies.md')));
  assert.match(prompt, /do not build and do not run tests/);
  assert.ok(!prompt.includes('seed') && !/seed|case|eval/i.test(path.relative(r.base, cwd).replace(/^out\d+/, '')), 'nothing tells the reviewer what is tested');
});

for (const [name, mode, reason] of [['a failing reviewer', 'fail', /exit code 3.*no quota left/s], ['a reviewer that reports an error', 'is-error', /overloaded/],
  ['a reviewer without a JSON result', 'garbage', /JSON/], ['an unparseable report', 'no-report', /no VERDICT/]]) {
  test(`${name} is an error (SPEC-0161 AC-7)`, () => {
    const r = evalRepo();
    r.addSeeded('a-other');
    const { code, report, out } = r.run([mode, 'caught', 'clean']);
    assert.equal(code, 1);
    assert.equal(report.cases[0].outcome, 'error');
    assert.match(report.cases[0].error, reason);
    assert.deepEqual([report.totals.seeded, report.totals.errors, report.totals.catchRate], [2, 1, 1]);
    assert.match(out, /a-other .*error/);
  });
}

test('a reviewer over its time limit is an error (SPEC-0161 AC-7)', () => {
  const r = evalRepo();
  const from = Date.now();
  const { code, report } = r.run(['sleep', 'clean'], '--timeout-min', '0.03');
  assert.ok(Date.now() - from < 30000);
  assert.equal(code, 1);
  assert.match(report.cases[0].error, /timeout/);
  assert.equal(report.cases[1].outcome, 'control');
  assert.throws(() => process.kill(r.calls()[0].pid, 0));
});

test('wrong usage exits 2 (SPEC-0161 AC-7)', () => {
  const r = evalRepo();
  for (const args of [[], ['nonsense'], ['run', '--case', 'nope'], ['run', '--timeout-min', 'x'], ['run', '--modle', 'm'], ['score'], ['score', r.base]]) {
    const res = cli(r.repo, args, r.env());
    assert.equal(res.code, 2, `${args.join(' ')}: ${res.out}${res.err}`);
  }
  assert.equal(r.calls().length, 0);
});

// --- The committed cases ------------------------------------------------------------------------

const CASES = path.join(SPECS, 'evals', 'reviewer', 'cases');

test('the case set has two cases of each kind, four tickets and two controls (SPEC-0161 AC-1)', () => {
  const cases = loadCases(CASES);
  assert.deepEqual(checkSet(cases), []);
  const listed = cli(OMS, ['list', '--check']);
  assert.equal(listed.code, 0, listed.err);
  for (const c of cases) assert.match(listed.out, new RegExp(`^${c.id} +${c.kind} +${c.ticket}`, 'm'));
  const without = f => checkSet(cases.filter(f)).join('\n');
  assert.match(without(c => c.id !== cases.find(x => x.kind === 'edited-changelog').id), /edited-changelog/);
  let controls = 0;
  assert.match(without(c => c.kind !== 'control' || controls++ < 1), /control/);
  assert.match(checkSet(cases.map(c => ({ ...c, ticket: 'SPEC-0001' }))).join('\n'), /four|4/);
  const r = evalRepo();
  assert.equal(cli(r.repo, ['list']).code, 0);
  assert.equal(cli(r.repo, ['list', '--check']).code, 1);
  r.write('specs/evals/reviewer/cases/z.json', '{"id":"other","kind":"nonsense"}');
  const broken = cli(r.repo, ['list', '--check']);
  assert.equal(broken.code, 1);
  assert.match(broken.err, /z\.json/);
});

for (const c of fs.existsSync(CASES) ? loadCases(CASES) : []) {
  const present = [c.base, c.commit].every(sha => spawnSync('git', ['cat-file', '-e', `${sha}^{commit}`], { cwd: OMS }).status === 0);
  test(`every seed applies at its commit: ${c.id} (SPEC-0161 AC-2)`, { skip: !present && 'the commit is not in this clone (a shallow checkout)' }, () => {
    const r = cli(OMS, ['prepare', c.id]);
    assert.equal(r.code, 0, r.err);
    // Only the case's own ticket is named between base and commit.
    const named = new Set(git(OMS, 'log', '--format=%s', `${c.base}..${c.commit}`).match(/SPEC-\d{4}/g));
    assert.deepEqual([...named], [c.ticket]);
    for (const file of c.expect?.files ?? []) assert.equal(spawnSync('git', ['cat-file', '-e', `${c.commit}:${file}`], { cwd: OMS }).status, 0, file);
    if (c.seed) for (const file of c.expect.files) assert.ok(fs.readFileSync(path.join(CASES, c.seed), 'utf8').includes(`+++ b/${file}`), file);
  });
}

test('the knowledge base records the baseline (SPEC-0161 AC-11)', () => {
  const delivery = path.join(OMS, 'oms-knowledge-base', 'delivery');
  const page = fs.readFileSync(path.join(delivery, 'reviewer-eval.md'), 'utf8');
  const linked = page.match(/reviewer-eval-reports\/([\d-]+\.json)/)?.[1];
  assert.ok(linked, 'the page links the baseline report');
  const { run, cases, totals } = JSON.parse(fs.readFileSync(path.join(delivery, 'reviewer-eval-reports', linked), 'utf8'));
  const has = text => assert.ok(page.includes(text), `the page does not state: ${text}`);
  has(`| **All seeded cases** | **${totals.seeded}** | **${totals.caught}** | **${totals.missed}** | **${totals.catchRate}** |`);
  for (const [kind, t] of Object.entries(totals.byKind)) has(`| \`${kind}\` | ${t.cases} | ${t.caught} | ${t.missed} | ${t.catchRate} |`);
  has(`${totals.controls.falseFindings} blocking or major findings on ${totals.controls.cases} controls`);
  for (const value of [run.date.slice(0, 10), run.model.reported, run.cliVersion, run.promptSha256.slice(0, 12), run.policiesSha256.slice(0, 12), run.caseSetSha256.slice(0, 12)]) has(value);
  assert.equal(cases.length, totals.seeded + totals.controls.cases);
  has('node specs/tools/reviewer-eval.mjs run');
  assert.match(fs.readFileSync(path.join(delivery, 'spec-driven-development.md'), 'utf8'), /\]\(reviewer-eval\.md\)/);
});
