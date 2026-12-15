// Tests for the project-neutral spec CLI (SPEC-0086): ticket id prefixes, hook rules from config,
// `install` / `install --check`, generic skills, and the installed copies in the sibling repositories.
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
  assert.deepEqual(listed(after), listed(before));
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
  const old = decisions(before);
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
  assert.equal(ui.cwd, 'oms-ui/frontend');
  assert.deepEqual(ui.verify, ['npm test', 'npm run lint', '..\\gradlew.bat -p .. check']);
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
