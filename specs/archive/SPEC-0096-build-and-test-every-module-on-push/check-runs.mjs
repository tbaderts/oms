#!/usr/bin/env node
// SPEC-0096 AC-4 to AC-6: reads real runs of the `build` workflow through the public GitHub API
// (no token needed: the repository is public). Run from the repository root:
//   node specs/changes/SPEC-0096-build-and-test-every-module-on-push/check-runs.mjs --push <sha>
//   node specs/changes/SPEC-0096-build-and-test-every-module-on-push/check-runs.mjs --dispatch
// Prints PASS/FAIL per AC and exits 1 if any fails.
const API = 'https://api.github.com/repos/tbaderts/oms';
const WORKFLOW = 'build.yml';
const INTEGRATION_JOB = 'oms-core integration tests';
const INTEGRATION_STEP = 'Integration tests (oms-core integrationTest)';
// One job per module, named by `name:` in build.yml.
const MODULE_JOBS = [
  'oms-contracts', 'oms-core', 'oms-streaming-service', 'oms-exchange-simulator', 'oms-price-service', 'oms-ui',
  'oms-ui (npm)', 'mission-control (npm)', 'oms-knowledge-base', 'spec-tooling',
];

async function get(path) {
  const r = await fetch(`${API}${path}`, { headers: { Accept: 'application/vnd.github+json', 'User-Agent': 'spec-check' } });
  if (!r.ok) throw new Error(`GET ${path}: HTTP ${r.status}`);
  return r.json();
}

const runs = (query) => get(`/actions/workflows/${WORKFLOW}/runs?per_page=20&${query}`).then((j) => j.workflow_runs ?? []).catch((e) => {
  if (/HTTP 404/.test(e.message)) return []; // the workflow is not on GitHub yet
  throw e;
});
const jobs = (run) => get(`/actions/runs/${run.id}/jobs?per_page=50`).then((j) => j.jobs);

function report(ac, problems) {
  console.log(`${problems.length ? 'FAIL' : 'PASS'} ${ac}${problems.length ? '\n  - ' + problems.join('\n  - ') : ''}`);
  return problems.length === 0;
}

async function checkPush(sha) {
  const run = (await runs(`event=push&head_sha=${sha}`))[0];
  if (!run) return [report('AC-4', [`no build run for push ${sha}`]), report('AC-5', ['no run'])];
  console.log(`push run ${run.html_url} (${run.status}/${run.conclusion})`);
  const js = await jobs(run);
  const byName = new Map(js.map((j) => [j.name, j]));
  const ac4 = [];
  if (run.conclusion !== 'success') ac4.push(`run conclusion ${run.conclusion ?? run.status}`);
  for (const name of MODULE_JOBS) {
    const j = byName.get(name);
    if (!j) ac4.push(`no job ${name}`);
    else if (j.conclusion !== 'success') ac4.push(`job ${name}: ${j.conclusion ?? j.status}`);
  }
  const ac5 = [];
  const integ = byName.get(INTEGRATION_JOB);
  if (integ && integ.conclusion !== 'skipped') ac5.push(`${INTEGRATION_JOB}: ${integ.conclusion}, expected skipped`);
  const core = byName.get('oms-core');
  const build = core?.steps?.find((s) => s.name === 'Build and test');
  if (build?.conclusion !== 'success') ac5.push(`oms-core "Build and test": ${build?.conclusion ?? 'missing'}`);
  for (const j of js) {
    for (const s of j.steps ?? []) {
      if (s.name === INTEGRATION_STEP && s.conclusion !== 'skipped') ac5.push(`${j.name} ran "${INTEGRATION_STEP}"`);
    }
  }
  return [report('AC-4', ac4), report('AC-5', ac5)];
}

async function checkDispatch() {
  const run = (await runs('event=workflow_dispatch'))[0];
  if (!run) return [report('AC-6', ['no workflow_dispatch run of build'])];
  console.log(`dispatch run ${run.html_url} (${run.status}/${run.conclusion}) at ${run.head_sha.slice(0, 7)}`);
  const problems = [];
  if (run.conclusion !== 'success') problems.push(`run conclusion ${run.conclusion ?? run.status}`);
  const step = (await jobs(run)).find((j) => j.name === INTEGRATION_JOB)?.steps?.find((s) => s.name === INTEGRATION_STEP);
  if (step?.conclusion !== 'success') problems.push(`"${INTEGRATION_STEP}": ${step?.conclusion ?? 'missing'}`);
  return [report('AC-6', problems)];
}

const args = process.argv.slice(2);
const results = [];
const at = args.indexOf('--push');
if (at >= 0) {
  if (!args[at + 1]) { console.error('usage: --push <sha> [--dispatch]'); process.exit(2); }
  results.push(...await checkPush(args[at + 1]));
}
if (args.includes('--dispatch')) results.push(...await checkDispatch());
if (!results.length) { console.error('usage: check-runs.mjs --push <sha> | --dispatch'); process.exit(2); }
process.exit(results.every(Boolean) ? 0 : 1);
