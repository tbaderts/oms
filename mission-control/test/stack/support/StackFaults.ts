import { spawn, type ChildProcess } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { createInterface } from 'node:readline';
import { setTimeout as sleep } from 'node:timers/promises';
import { brokerMarker, composeOptions, ROOT } from './compose';
import type { StackConfig } from './stackConfig';

const BROKER_BACK_WITHIN_MS = 60_000;
/** PostgreSQL itself ends a lock that is held longer. */
const LOCK_LIMIT = '60s';

interface Options extends Pick<StackConfig, 'kafkaBrokers' | 'omsUrl'> {
  /** Why the broker does not answer, or null. */
  brokerProblem(): Promise<string | null>;
  compose?: string[];
  marker?: string;
}

export interface Lock {
  /** How many database sessions wait for it. */
  waiters(): Promise<number>;
}

/**
 * Faults of the running stack (SPEC-0202). Each lasts as long as the function it is given, and ends as
 * well when this process does, however that happens. Only for the Compose containers of this repository.
 */
export class StackFaults {
  private readonly compose: string[];
  private readonly marker: string;

  constructor(private readonly o: Options) {
    this.compose = o.compose ?? composeOptions().run;
    this.marker = o.marker ?? brokerMarker();
  }

  /** The broker is stopped while `body` runs. Returns when it answers again. */
  async brokerDown<T>(body: () => Promise<T>): Promise<T> {
    await this.checkContainers();
    mkdirSync(dirname(this.marker), { recursive: true });
    writeFileSync(this.marker, '');
    const guard = spawn(process.execPath, [join(ROOT, 'mission-control/test/stack/support/brokerGuard.mjs'), this.marker, ...this.compose], { cwd: ROOT, detached: true, stdio: ['pipe', 'pipe', 'ignore'] });
    const closed = new Promise<void>((done) => guard.on('close', () => done()));
    try {
      const said = await firstLine(guard, () => true);
      if (said !== 'down') throw new Error(`the broker could not be stopped: ${said ?? 'its guard ended'}`);
      return await body();
    } finally {
      guard.stdin!.end();
      await closed;
      await this.brokerBack();
    }
  }

  /** The row of the order is locked by another database session while `body` runs. */
  async orderLocked<T>(orderId: string, body: (lock: Lock) => Promise<T>): Promise<T> {
    await this.checkContainers();
    const session = this.psql({ id: orderId });
    session.stdin!.write(
      `set lock_timeout = '10s'; set idle_in_transaction_session_timeout = '${LOCK_LIMIT}';\n` +
        "begin;\nselect 'pid ' || pg_backend_pid() from (select 1 from orders where order_id = :'id' for update) o;\n\\echo end\n",
    );
    const ended = finished(session);
    try {
      const said = await firstLine(session, (line) => /^(pid \d+|end)$/.test(line));
      if (!said) throw new Error(`order ${orderId} could not be locked: ${(await ended).errors}`);
      if (said === 'end') throw new Error(`order ${orderId} is not in the database of the container postgres; the suite talks to another stack`);
      const pid = said.slice(4);
      return await body({ waiters: async () => Number(await this.sql("select count(*) from pg_stat_activity where :'pid'::int = any(pg_blocking_pids(pid));", { pid })) });
    } finally {
      session.stdin!.end('rollback;\n');
      await ended;
    }
  }

  /** Gives up the dead-lettered commands that hold the order: step 3 of the runbook "A held order tree". */
  async releaseHold(orderId: string): Promise<void> {
    await this.checkContainers();
    const released = await this.sql("delete from held_command_keys where root_order_id = :'id' or record_key = :'id' returning record_offset;", { id: orderId });
    if (!released) throw new Error(`order ${orderId} was not held`);
  }

  /** When each running container was started, except the broker and its exporter, which restarts while there is no broker. */
  async startTimes(): Promise<string[]> {
    const ids = (await docker('compose', ...this.compose, 'ps', '-q')).split(/\s+/).filter(Boolean);
    const times = await docker('inspect', '-f', '{{index .Config.Labels "com.docker.compose.service"}} {{.State.StartedAt}}', ...ids);
    return times.split(/\r?\n/).filter((line) => line && !/^(broker|kafka-exporter) /.test(line)).sort();
  }

  /** Nothing may be stopped or locked when the suite's settings name another stack. */
  private async checkContainers(): Promise<void> {
    const oms = new URL(this.o.omsUrl);
    await Promise.all([this.checkPort('broker', '9092', this.o.kafkaBrokers.join(',')), this.checkPort('oms-core', '8090', `${oms.hostname}:${oms.port}`)]);
  }

  private async checkPort(service: string, port: string, used: string): Promise<void> {
    const published = await docker('compose', ...this.compose, 'port', service, port).catch((e: Error) => e.message);
    const here = published.match(/:(\d+)\s*$/)?.[1];
    if (!here || !['localhost', '127.0.0.1', '[::1]'].some((host) => used === `${host}:${here}`))
      throw new Error(`no fault was caused: the suite uses ${service} at ${used}, and that is not the container of this repository (${published.trim() || 'not running'})`);
  }

  private async brokerBack(): Promise<void> {
    const deadline = Date.now() + BROKER_BACK_WITHIN_MS;
    for (;;) {
      const problem = await this.o.brokerProblem();
      if (!problem) return;
      if (Date.now() >= deadline) throw new Error(`the broker is not back after ${BROKER_BACK_WITHIN_MS / 1000} s: ${problem}; start it with docker compose start broker`);
      await sleep(500);
    }
  }

  /** The values are variables of psql, so none of them becomes part of the SQL. */
  private psql(variables: Record<string, string>): ChildProcess {
    const values = Object.entries(variables).flatMap(([k, v]) => ['-v', `${k}=${v}`]);
    const client = ['sh', '-c', 'exec psql -U "$POSTGRES_USER" -d postgres -qAt -v ON_ERROR_STOP=1 "$@"', 'psql', ...values];
    return spawn('docker', ['compose', ...this.compose, 'exec', '-T', 'postgres', ...client], { cwd: ROOT, stdio: ['pipe', 'pipe', 'pipe'] });
  }

  private async sql(query: string, variables: Record<string, string>): Promise<string> {
    const session = this.psql(variables);
    session.stdin!.end(`${query}\n`);
    const { code, output, errors } = await finished(session);
    if (code !== 0) throw new Error(`the database refused the statement: ${errors}`);
    return output;
  }
}

async function docker(...args: string[]): Promise<string> {
  const { code, output, errors } = await finished(spawn('docker', args, { cwd: ROOT, stdio: ['ignore', 'pipe', 'pipe'] }));
  if (code !== 0) throw new Error(`docker ${args.join(' ')}: ${errors}`);
  return output;
}

function finished(child: ChildProcess): Promise<{ code: number | null; output: string; errors: string }> {
  let output = '';
  let errors = '';
  child.stdout!.on('data', (d) => (output += d));
  child.stderr!.on('data', (d) => (errors += d));
  child.stdin?.on('error', () => {}); // it ended first; its exit code says why
  return new Promise((done, failed) => {
    child.on('error', failed);
    child.on('close', (code) => done({ code, output: output.trim(), errors: errors.trim() }));
  });
}

/** The first line of the output that fits, or null when the process ends without one. */
async function firstLine(child: ChildProcess, fits: (line: string) => boolean): Promise<string | null> {
  return new Promise((done) => {
    createInterface({ input: child.stdout! }).on('line', (line) => fits(line) && done(line)).on('close', () => done(null));
  });
}
