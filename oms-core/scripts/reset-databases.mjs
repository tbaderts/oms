// Deletes the OMS databases of the local Docker stack, the primary and the archive replica, so that
// the next start creates them empty. Needed after a change that says so in oms-knowledge-base/log.md.
// To empty the order tables and keep the schema, use db-cleanup.ps1.
//
//   node oms-core/scripts/reset-databases.mjs                     dry run: shows what would go
//   node oms-core/scripts/reset-databases.mjs --execute           asks, then deletes
//   node oms-core/scripts/reset-databases.mjs --execute --start   also builds everything and starts the stack
//   --yes   does not ask
//
// The whole stack is stopped, a second instance (oms-core-2) included. Its containers go, and with
// them the Kafka messages, the registered schemas and the stored logs, metrics and traces. All other volumes stay (prices, Grafana, pgAdmin).
// With --start the build runs first: if it fails, nothing is deleted.
//
// Exit codes: 0 done or dry run, 1 failed or not confirmed, 2 wrong arguments.
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { createInterface } from 'node:readline/promises';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const COMPOSE = ['compose', '--profile', 'two-instances'];
/** The databases' volumes as docker-compose.yml calls them; Docker's own names carry the project name. */
const DATABASES = ['postgres', 'postgres-replica'];

/** Runs a command in the repository root and returns its output; with `show` the output goes to the terminal. */
function run(command, args, { show = false } = {}) {
  const r = spawnSync(command, args, { cwd: ROOT, encoding: 'utf8', stdio: ['ignore', show ? 'inherit' : 'pipe', show ? 'inherit' : 'pipe'] });
  if (r.error) throw new Error(`${command}: ${r.error.message}`);
  if (r.status !== 0) throw new Error(`${command} ${args.join(' ')} ended with exit code ${r.status}${r.stderr ? `: ${r.stderr.trim()}` : ''}`);
  return r.stdout ?? '';
}

function build() {
  if (process.platform === 'win32') run('cmd.exe', ['/d', '/c', 'gradlew.bat', 'buildAll'], { show: true });
  else run('./gradlew', ['buildAll'], { show: true });
}

async function confirmed() {
  if (!process.stdin.isTTY) throw new Error('no terminal to confirm in; pass --yes');
  const prompt = createInterface({ input: process.stdin, output: process.stdout });
  try {
    return (await prompt.question("\nThis cannot be undone. Type 'yes' to delete: ")) === 'yes';
  } finally {
    prompt.close();
  }
}

async function main({ execute, start, yes }) {
  const { volumes } = JSON.parse(run('docker', [...COMPOSE, 'config', '--format', 'json']));
  const names = DATABASES.map((key) => {
    if (!volumes?.[key]?.name) throw new Error(`docker-compose.yml has no volume "${key}"`);
    return volumes[key].name;
  });
  const existing = new Set(run('docker', ['volume', 'ls', '--format', '{{.Name}}']).split(/\r?\n/));
  const doomed = names.filter((name) => existing.has(name));
  const running = run('docker', [...COMPOSE, 'ps', '--services']).split(/\r?\n/).filter(Boolean);

  console.log('Database volumes:');
  for (const name of names) console.log(`  ${name}  ${existing.has(name) ? 'will be deleted, with all orders in it' : 'does not exist'}`);
  console.log(`Running services that will be stopped: ${running.join(', ') || 'none'}`);
  console.log('Kafka messages, registered schemas, logs, metrics and traces go with their containers.');

  if (!execute) {
    console.log('\nDry run: nothing was changed. Pass --execute to delete.');
    return 0;
  }
  if (!yes && !(await confirmed())) {
    console.log('Not confirmed: nothing was changed.');
    return 1;
  }
  if (start) build();
  run('docker', [...COMPOSE, 'down'], { show: true });
  if (doomed.length) run('docker', ['volume', 'rm', ...doomed], { show: true });
  console.log('The databases are deleted; the next start creates them empty.');
  if (start) run('docker', ['compose', 'up', '-d', '--build'], { show: true });
  else console.log('To start: ./gradlew buildAll && docker compose up -d --build');
  return 0;
}

let options;
try {
  options = parseArgs({ options: { execute: { type: 'boolean' }, start: { type: 'boolean' }, yes: { type: 'boolean' } } }).values;
  if ((options.start || options.yes) && !options.execute) throw new Error('--start and --yes need --execute');
} catch (e) {
  console.error(`${e.message}\nUsage: node oms-core/scripts/reset-databases.mjs [--execute [--start] [--yes]]`);
  process.exit(2);
}
try {
  process.exitCode = await main(options);
} catch (e) {
  console.error(`ERROR: ${e.message}`);
  process.exitCode = 1;
}
