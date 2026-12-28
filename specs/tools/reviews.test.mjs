// Tests for the reviews of the verify stage (SPEC-0156): the `## Reviews` record in verification.md,
// the verify gate that checks it, the security-relevant paths, and the review steps of `spec step`.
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
const OMS = path.dirname(SPECS);

const tmpDirs = [];
process.on('exit', () => tmpDirs.forEach(d => fs.rmSync(d, { recursive: true, force: true })));

function git(cwd, ...args) {
  const r = spawnSync('git', args, { cwd, encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')}: ${r.stderr}`);
  return r.stdout;
}
function spec(repo, ...args) {
  const r = spawnSync(process.execPath, [path.join(repo, 'specs', 'tools', 'spec.mjs'), ...args], { cwd: repo, encoding: 'utf8' });
  return { code: r.status, out: r.stdout, err: r.stderr };
}
const ticketDir = (repo) => path.join(repo, 'specs', 'changes', fs.readdirSync(path.join(repo, 'specs', 'changes')).find(d => d.startsWith('SPEC-0001')));
const progressPath = (repo) => path.join(ticketDir(repo), 'evidence', 'progress.json');
const verifyOf = (repo) => JSON.parse(spec(repo, 'status', '1', '--json').out).verify;
const verifyLine = (repo) => spec(repo, 'status', '1').out.split(/\r?\n/).find(l => l.startsWith('  verify:')) ?? '';
function setStatus(repo, status) {
  const file = path.join(ticketDir(repo), 'ticket.md');
  fs.writeFileSync(file, fs.readFileSync(file, 'utf8').replace(/^status: .*$/m, `status: ${status}`));
}

// A verify command that holds the run open until the test writes app/release.
const WAIT = 'node -e "const fs=require(\'fs\'),t=Date.now();const i=setInterval(()=>{if(fs.existsSync(\'release\')||Date.now()-t>60000){clearInterval(i)}},50)"';

/** A throwaway repository with module `app` and ticket 1 at the verify stage; `ran`: with evidence that passed. */
function ticketAtVerify({ securityPaths, ran = true, command = 'node -e "process.exit(0)"' } = {}) {
  const repo = fs.mkdtempSync(path.join(os.tmpdir(), 'spec-reviews-'));
  tmpDirs.push(repo);
  git(repo, 'init', '-q', '-b', 'main');
  git(repo, 'config', 'user.name', 'Spec Test');
  git(repo, 'config', 'user.email', 'spec-test@example.invalid');
  for (const dir of ['templates', 'policies']) fs.cpSync(path.join(SPECS, dir), path.join(repo, 'specs', dir), { recursive: true });
  fs.mkdirSync(path.join(repo, 'specs', 'tools'));
  fs.mkdirSync(path.join(repo, 'specs', 'changes'));
  fs.copyFileSync(path.join(TOOLS, 'spec.mjs'), path.join(repo, 'specs', 'tools', 'spec.mjs'));
  const { reviews, ...config } = JSON.parse(fs.readFileSync(path.join(SPECS, 'config.json'), 'utf8'));
  fs.writeFileSync(path.join(repo, 'specs', 'config.json'), JSON.stringify({
    ...config, hooks: { deny: [] }, modules: { app: { verify: [command] } }, ...(securityPaths && { reviews: { securityPaths } }),
  }, null, 2));
  fs.mkdirSync(path.join(repo, 'app'));
  fs.writeFileSync(path.join(repo, 'app', 'main.txt'), 'app\n');
  fs.mkdirSync(path.join(repo, 'auth'));
  fs.writeFileSync(path.join(repo, 'auth', 'Login.txt'), 'who are you, and may you do this?\n');
  fs.writeFileSync(path.join(repo, '.gitignore'), 'specs/*/*/evidence/*.log\nspecs/*/*/evidence/progress.json\napp/release\n');
  git(repo, 'add', '-A');
  git(repo, 'commit', '-qm', 'fixture');
  const created = spec(repo, 'new', 'T', '--modules', 'app', '--goal', 'g');
  assert.equal(created.code, 0, created.err);
  if (ran) assert.equal(spec(repo, 'verify', '1').code, 0);
  setStatus(repo, 'verify');
  return repo;
}

const FOUND_NOTHING = { code: ['yes', '0'], security: ['n/a — no security-relevant path is changed', '0'], acceptance: ['yes', '0'] };
/** A `## Reviews` section: [ran, findings] per review, and the F- rows [id, source, what, resolution, notes]. */
function reviews(ran = {}, findings = []) {
  const r = { ...FOUND_NOTHING, ...ran };
  return ['## Reviews', '', '| Review | Ran | Findings |', '|---|---|---|',
    ...Object.entries(r).filter(([, v]) => v).map(([k, v]) => `| ${k}-review | ${v[0]} | ${v[1]} |`), '',
    '| Finding | Source | What | Resolution | Notes |', '|---|---|---|---|---|', ...findings.map(f => `| ${f.join(' | ')} |`), ''].join('\n');
}
const OLD_FORM = '## Independent Review\n\nThe reviewer found nothing.\n';
/** A verification.md that passes the gate apart from the given review section. */
function writeVerification(repo, reviewSection) {
  const ids = [...fs.readFileSync(path.join(SPECS, 'policies', 'architecture-policies.md'), 'utf8').matchAll(/^###\s+(P-\d+)\s+[—–-]/gm)].map(m => m[1]);
  fs.writeFileSync(path.join(ticketDir(repo), 'verification.md'), ['# Verification', '', '## Acceptance Criteria Results', '',
    '| AC | Criterion | Evidence | Result |', '|---|---|---|---|', '| AC-1 | c | fixture test | PASS |', '',
    '## Goal Assessment', '', 'Met.', '', '## Policy Review', '', '| Policy | Title | Result | Notes |', '|---|---|---|---|',
    ...ids.map(p => `| ${p} | t | N/A | fixture |`), '', reviewSection, '## Automated Evidence', '', 'Passed.', '', '## Verdict', '', 'Verdict: GOAL MET', ''].join('\n'));
}
function gate(repo, reviewSection, ...args) {
  if (reviewSection !== undefined) writeVerification(repo, reviewSection);
  return spec(repo, 'gate', '1', 'verify', ...args);
}
const errors = (r) => r.out.split(/\r?\n/).filter(l => l.includes('ERROR'));
function passes(r, what) { assert.deepEqual(errors(r), [], what); assert.equal(r.code, 0, what); }
function failsWith(r, re, what) {
  assert.equal(r.code, 1, what ?? r.out);
  assert.equal(errors(r).length, 1, `${what ?? ''} ${r.out}`);
  assert.match(errors(r)[0], re, what);
}

test('the verify gate requires the Reviews section (SPEC-0156 AC-1)', () => {
  const repo = ticketAtVerify();
  failsWith(gate(repo, ''), /verification\.md: section "## Reviews" is missing/);
  failsWith(gate(repo, OLD_FORM), /section "## Reviews" is missing/, 'a ticket at verify cannot keep the old form');
  // The section as the template has it: the fill markers are named, and nothing in it counts as an answer.
  const template = fs.readFileSync(path.join(SPECS, 'templates', 'verification.md'), 'utf8');
  const untouched = gate(repo, template.match(/^## Reviews\n[\s\S]*?(?=^## )/m)[0]);
  assert.equal(untouched.code, 1);
  assert.match(untouched.out, /template placeholders left on line\(s\) [\d, …]+ \(## Reviews\)/);
  failsWith(gate(repo, `${reviews()}<!-- FILL: one row per finding -->\n`), /placeholders left on line\(s\) \d+ \(## Reviews\)/, 'one marker left');
  assert.match(untouched.out, /code-review did not run/);

  for (const review of ['code', 'security', 'acceptance']) {
    failsWith(gate(repo, reviews({ [review]: null })), new RegExp(`Reviews has no row for ${review}-review`));
  }
  for (const review of ['code', 'acceptance']) {
    for (const ran of ['no', '', 'n/a — small change', 'yesterday', 'yes, still to do']) failsWith(gate(repo, reviews({ [review]: [ran, '0'] })), new RegExp(`${review}-review did not run`), ran);
  }
  for (const ran of ['no', '', 'n/a', 'n/a —']) {
    failsWith(gate(repo, reviews({ security: [ran, '0'] })), /security-review must be yes or n\/a with a reason/, ran);
  }
});

test('a finding needs a resolution (SPEC-0156 AC-2)', () => {
  const repo = ticketAtVerify();
  const with1 = (...row) => reviews({ code: ['yes', '1'] }, [['F-1', ...row]]);
  for (const resolution of ['', 'open', 'will be fixed']) {
    failsWith(gate(repo, with1('code-review', 'off by one', resolution, 'later')), /F-1 has no resolution/, resolution);
  }
  passes(gate(repo, with1('code-review', 'off by one', 'fixed', '`FooTest#bar`')));
  passes(gate(repo, with1('`code-review`', 'off by one', '**Fixed**', '')), 'formatting does not matter');
  // A row that is not a well-formed finding is refused, not ignored: it may hold an open finding.
  for (const id of ['F1', 'F-1a', '1', '']) failsWith(gate(repo, reviews({}, [[id, 'code-review', 'bad bug', 'fixed', '']])), /needs an id of the form F-1/, id);
  failsWith(gate(repo, reviews({ code: ['yes', '2'] }, [['F-1', 'code-review', 'a', 'fixed', ''], ['F-1', 'code-review', 'b', 'fixed', '']])), /F-1 is listed more than once/);
  failsWith(gate(repo, reviews({}, [['code-review', 'no', '3', '', '']])), /code-review has more than one row/);
  failsWith(gate(repo, reviews({}, [['other-review', 'x', 'open', '', '']])), /finding "other-review" needs an id/);
  for (const stray of ['- F-2 code-review: bug, open', '### F-2 open bug']) {
    failsWith(gate(repo, `${reviews()}${stray}\n\n`), /F-2 is mentioned but has no row in the findings table/, stray);
  }
  failsWith(gate(repo, `${reviews()}## Reviews (round 2)\n\nMore.\n\n`), /more than one "## Reviews" section/);
  passes(gate(repo, `${with1('code-review', 'off by one', 'fixed', '')}F-1 was found twice.\n\n`));
  failsWith(gate(repo, reviews({}, [['F-1', 'my cat', 'x', 'fixed', '']])), /F-1 has no valid source/);
});

test('a rejected finding needs a reason (SPEC-0156 AC-3)', () => {
  const repo = ticketAtVerify();
  const rejected = (notes) => reviews({ acceptance: ['yes', '1'] }, [['F-1', 'acceptance-review', 'x', 'rejected', notes]]);
  failsWith(gate(repo, rejected('')), /F-1 is rejected without a reason/);
  failsWith(gate(repo, rejected('—')), /F-1 is rejected without a reason/, 'a dash is no reason');
  passes(gate(repo, rejected('the caller holds the lock')));
});

test('reviews that found nothing pass (SPEC-0156 AC-4)', () => {
  const repo = ticketAtVerify();
  passes(gate(repo, reviews()));
  passes(gate(repo, reviews({ code: ['yes (manual)', '0'] })));
  failsWith(gate(repo, reviews({ code: ['yes', '2'] }, [['F-1', 'code-review', 'x', 'fixed', '']])), /code-review states 2 finding\(s\) but 1 are listed/);
  failsWith(gate(repo, reviews({ code: ['yes', ''] })), /code-review states no number of findings/);
  assert.equal(spec(repo, 'advance', '1').code, 1);
  writeVerification(repo, reviews());
  assert.equal(spec(repo, 'advance', '1').code, 0);
});

test('a security-relevant path requires the security review (SPEC-0156 AC-5)', () => {
  const repo = ticketAtVerify({ securityPaths: ['auth/**'] });
  const step = () => spec(repo, 'step', '1', 'security-review').out;
  passes(gate(repo, reviews()), 'no listed path is changed');
  assert.match(step(), /^not required: no security-relevant path is changed$/m);

  const required = /security-review is required: auth\/Login\.txt is security-relevant/;
  const login = path.join(repo, 'auth', 'Login.txt');
  fs.appendFileSync(login, 'changed\n');
  failsWith(gate(repo, reviews()), required);
  assert.match(step(), /^required: auth\/Login\.txt is security-relevant$/m);
  passes(gate(repo, reviews({ security: ['yes', '0'] })));
  failsWith(gate(repo, reviews({ security: null })), required, 'no entry at all: the path is named too');

  // Committed on a branch, with the same --base as the policy check.
  git(repo, 'switch', '-qc', 'work');
  git(repo, 'commit', '-qam', 'change');
  failsWith(gate(repo, reviews()), required, 'committed on the branch');
  passes(gate(repo, undefined, '--base', 'work'), 'nothing changed since that base');
  // `advance` has no --base: an agent must not be able to choose a base that hides the change.
  const advanced = spec(repo, 'advance', '1', '--base', 'work');
  assert.equal(advanced.code, 1);
  assert.match(advanced.out, required);

  // Moving a file out of a listed folder, or deleting it, touches the listed path as well.
  git(repo, 'switch', '-q', 'main');
  git(repo, 'mv', 'auth/Login.txt', 'app-login.txt');
  failsWith(gate(repo, reviews()), required, 'moved away');
  git(repo, 'reset', '-q', '--hard');
  setStatus(repo, 'verify');
  fs.rmSync(login);
  failsWith(gate(repo, reviews()), required, 'deleted');
  fs.writeFileSync(path.join(repo, 'auth', 'New.txt'), 'untracked\n');
  assert.match(gate(repo, reviews()).out, /security-review is required: auth\//);
});

test('without configured paths the security review is never required (SPEC-0156 AC-9)', () => {
  const repo = ticketAtVerify();
  fs.appendFileSync(path.join(repo, 'auth', 'Login.txt'), 'changed\n');
  passes(gate(repo, reviews()));
  assert.match(spec(repo, 'step', '1', 'security-review').out, /^not required: no security-relevant path is changed$/m);
  failsWith(gate(repo, reviews({ code: ['yes', '1'] }, [['F-1', 'code-review', 'x', '', '']])), /F-1 has no resolution/);
});

test('an unreadable base is a gate error, not a crash (SPEC-0156 AC-5)', () => {
  const repo = ticketAtVerify({ securityPaths: ['auth/**'] });
  git(repo, 'branch', '-m', 'main', 'trunk');   // config.json still says main
  const unknown = /security-review is required: the changes since "main" cannot be read/;
  failsWith(gate(repo, reviews()), unknown);
  passes(gate(repo, reviews({ security: ['yes', '0'] })));
  assert.equal(verifyOf(repo).state, 'passed', 'status still answers');
  assert.match(spec(repo, 'step', '1', 'security-review').out, /^required: the changes since "main" cannot be read$/m);
});

test('every security-relevant path of this repository matches a file (SPEC-0156 AC-5)', () => {
  const globs = JSON.parse(fs.readFileSync(path.join(SPECS, 'config.json'), 'utf8')).reviews?.securityPaths;
  assert.ok(globs?.length, 'reviews.securityPaths is set');
  for (const g of globs) assert.ok(git(OMS, 'ls-files', '--', `:(glob)${g}`).trim(), `${g} matches no file`);
});

test('the Java paths of the policy rules match a file (SPEC-0180 AC-7)', () => {
  // A pattern left behind by a renamed package would switch its rule off without a word.
  const { rules } = JSON.parse(fs.readFileSync(path.join(SPECS, 'policies', 'rules.json'), 'utf8'));
  const java = rules.flatMap((r) => [...(r.paths ?? []), ...(r.allow ?? [])].map((g) => ({ rule: r.id, g })))
    .filter(({ g }) => g.includes('/src/main/java/') && !g.endsWith('/java/**'));
  // R02 forbids files under the generated models' packages, so it matches none; that the packages are
  // the real ones shows in the contracts' build file.
  const models = java.filter(({ rule }) => rule === 'R02');
  assert.equal(models.length, 1);
  const pkg = models[0].g.match(/^\*\/src\/main\/java\/(.+)\/\{cmd,query,msg\}\/\*\*$/)?.[1].replaceAll('/', '.');
  assert.ok(pkg && fs.readFileSync(path.join(OMS, 'oms-contracts', 'build.gradle'), 'utf8').includes(`modelPackage = "${pkg}.cmd"`), models[0].g);
  const others = java.filter(({ rule }) => rule !== 'R02');
  assert.ok(others.length >= 3, 'the allow list of R04 names classes');
  for (const { rule, g } of others) assert.ok(git(OMS, 'ls-files', '--', `:(glob)${g}`).trim(), `${rule}: ${g} matches no file`);
});

test('spec ci accepts a done ticket in the old form (SPEC-0156 AC-8)', () => {
  // `done` tickets keep all their documents; only the verify gate is of interest here.
  const verifyErrors = (repo) => spec(repo, 'ci').out.split(/^(?=SPEC-)/m).filter(s => s.includes('gate "verify"')).join('');
  const repo = ticketAtVerify({ securityPaths: ['auth/**'] });
  fs.appendFileSync(path.join(repo, 'auth', 'Login.txt'), 'changed\n');
  writeVerification(repo, OLD_FORM);
  const advanced = spec(repo, 'advance', '1');
  assert.equal(advanced.code, 1);
  assert.match(advanced.out, /section "## Reviews" is missing/);

  setStatus(repo, 'done');
  assert.equal(verifyErrors(repo), '', 'the old form, although a security path is changed');
  writeVerification(repo, reviews());
  assert.equal(verifyErrors(repo), '', 'the new form; other tickets\' changes do not count in a re-check');
  writeVerification(repo, reviews({ code: ['no', '0'] }));
  assert.match(verifyErrors(repo), /code-review did not run/);
  writeVerification(repo, '');
  assert.match(verifyErrors(repo), /section "## Reviews" is missing/);
  writeVerification(repo, '## Independent Review\n\n');
  assert.match(verifyErrors(repo), /section "## Independent Review" is empty/, 'the old form is checked as before');
});

test('review steps are accepted before any verify run (SPEC-0156 AC-6)', () => {
  const repo = ticketAtVerify({ ran: false });
  assert.ok(!fs.existsSync(progressPath(repo)));
  const r = spec(repo, 'step', '1', 'code-review');
  assert.equal(r.code, 0, r.err);
  assert.match(r.out, /SPEC-0001: verify step 1 of 7 — code review\./);
  const v = verifyOf(repo);
  assert.deepEqual([v.state, v.step, v.stepIndex, v.stepTotal], ['none', 'code-review', 1, 7]);
  assert.match(verifyLine(repo), /step 1 of 7 — code review, \d+s$/);
  for (const [step, index, label] of [['security-review', 2, 'security review'], ['acceptance-review', 3, 'acceptance review']]) {
    assert.equal(spec(repo, 'step', '1', step).code, 0);
    assert.deepEqual([verifyOf(repo).step, verifyOf(repo).stepIndex], [step, index]);
    assert.ok(verifyLine(repo).includes(`step ${index} of 7 — ${label}`), verifyLine(repo));
  }

  // The old name, announced by a session with the old skill text or kept in an older progress file.
  assert.match(spec(repo, 'step', '1', 'review', 'second round').out, /verify step 3 of 7 — acceptance review/);
  const stored = JSON.parse(fs.readFileSync(progressPath(repo), 'utf8'));
  assert.equal(stored.agentStep.step, 'acceptance-review');
  stored.agentStep.step = 'review';
  fs.writeFileSync(progressPath(repo), JSON.stringify(stored));
  assert.deepEqual([verifyOf(repo).step, verifyOf(repo).stepIndex, verifyOf(repo).note], ['acceptance-review', 3, 'second round']);
});

test('the progress line counts seven steps (SPEC-0156 AC-7)', { timeout: 90000 }, async () => {
  const repo = ticketAtVerify({ ran: false, command: WAIT });
  assert.equal(spec(repo, 'step', '1', 'acceptance-review').code, 0);
  assert.equal(verifyOf(repo).stepIndex, 3);
  const child = spawn(process.execPath, [path.join(repo, 'specs', 'tools', 'spec.mjs'), 'verify', '1'], { cwd: repo, stdio: 'ignore' });
  const ended = new Promise(res => child.on('exit', res));
  try {
    const end = Date.now() + 30000;
    while (!verifyOf(repo)?.command) { assert.ok(Date.now() < end, 'the run starts'); await new Promise(r => setTimeout(r, 100)); }
    const v = verifyOf(repo);
    assert.deepEqual([v.state, v.stepIndex, v.stepTotal], ['running', 4, 7]);
    assert.match(verifyLine(repo), /running, step 4 of 7 — command 1 of 1: \[app\]/);
  } finally {
    fs.writeFileSync(path.join(repo, 'app', 'release'), '');
  }
  assert.equal(await ended, 0);
  for (const [step, index] of [['trace', 5], ['policy', 6], ['write-up', 7]]) {
    assert.equal(spec(repo, 'step', '1', step).code, 0);
    assert.deepEqual([verifyOf(repo).step, verifyOf(repo).stepIndex, verifyOf(repo).stepTotal], [step, index, 7]);
  }
});

test('a finding may contain an escaped pipe (SPEC-0156 AC-2)', () => {
  const repo = ticketAtVerify();
  const row = (resolution) => reviews({ code: ['yes', '1'] }, [['F-1', 'code-review', '`a \\|\\| b` is inverted', resolution, 'x \\|']]);
  passes(gate(repo, row('fixed')));
  failsWith(gate(repo, row('')), /F-1 has no resolution/);
});

test('a review step can follow an interrupted run (SPEC-0156 AC-6)', () => {
  const repo = ticketAtVerify();
  const interrupt = () => {
    const p = JSON.parse(fs.readFileSync(progressPath(repo), 'utf8'));
    fs.writeFileSync(progressPath(repo), JSON.stringify({ ...p, state: 'running', pid: 2 ** 30, endedAt: null }));
    assert.equal(verifyOf(repo).state, 'interrupted');
  };
  interrupt();
  assert.equal(spec(repo, 'step', '1', 'trace').code, 1, 'a step after the run still needs a finished run');
  for (const [step, index] of [['code-review', 1], ['security-review', 2], ['review', 3]]) {
    interrupt();
    const r = spec(repo, 'step', '1', step);
    assert.equal(r.code, 0, r.err);
    assert.deepEqual([verifyOf(repo).state, verifyOf(repo).stepIndex], ['none', index], step);
  }
  assert.match(verifyLine(repo), /step 3 of 7 — acceptance review/);
  assert.match(spec(repo, 'step', '1', 'trace').err, /interrupted; run `.*verify SPEC-0001` again/, 'still no finished run');
  assert.equal(spec(repo, 'verify', '1').code, 0);
  assert.equal(spec(repo, 'step', '1', 'trace').code, 0);
});

test('the skills and templates state the new order (SPEC-0156)', () => {
  const skill = (name) => fs.readFileSync(path.join(OMS, '.claude', 'skills', name, 'SKILL.md'), 'utf8');
  const template = (name) => fs.readFileSync(path.join(SPECS, 'templates', name), 'utf8');
  const inOrder = (text, ...parts) => parts.reduce((from, part) => {
    const at = text.indexOf(part, from);
    assert.ok(at >= 0, `"${part}" is missing or comes too early`);
    return at + part.length;
  }, 0);
  inOrder(skill('spec-verify'), 'spec step <id> code-review', 'spec step <id> security-review', 'spec step <id> acceptance-review',
    'spec.mjs verify <id>', 'spec step <id> trace', 'spec step <id> policy', 'spec step <id> write-up', 'spec.mjs advance <id>');
  assert.match(skill('spec-verify'), /yes \(manual\)/);
  assert.match(skill('spec-verify'), /untracked/, 'new files are part of every review');
  assert.match(skill('spec-verify'), /After a reopen[^.]*, repeat all three reviews/);
  assert.match(skill('spec-verify'), /`## Independent Review`/, 'how to replace the old section');
  assert.match(skill('spec-implement'), /Run the policy check/);
  for (const text of [skill('spec-plan'), template('tasks.md')]) {
    assert.match(text, /Run the policy check/);
    assert.match(text, /node specs\/tools\/spec\.mjs check` exits 0/);
    assert.ok(!/Run spec verify|Full verification|final `spec verify`/.test(text), 'the full run is not a task of the plan');
  }
  assert.match(template('verification.md'), /^## Reviews$/m);
  assert.doesNotMatch(template('verification.md'), /Independent Review/);
});
