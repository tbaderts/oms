import { spawn, type ChildProcess } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { StackFaults } from '../stack/support/StackFaults';

/** With a stand-in for `docker` that writes down each call. `exec` plays psql: it finds the order O1 only. */
describe.skipIf(process.platform === 'win32')('Faults of the stack (SPEC-0202 AC-9)', () => {
  let dir: string;
  let marker: string;
  let path: string | undefined;
  let children: ChildProcess[];

  beforeEach(() => {
    children = [];
    dir = mkdtempSync(join(tmpdir(), 'stack-faults-'));
    marker = join(dir, 'results/broker-down');
    mkdirSync(join(dir, 'bin'));
    docker();
    path = process.env.PATH;
    process.env.PATH = join(dir, 'bin') + delimiter + path;
  });
  afterEach(() => {
    process.env.PATH = path;
    children.forEach((c) => c.kill('SIGKILL'));
    rmSync(dir, { recursive: true, force: true });
  });

  function docker({ stop = '', start = '', brokerPort = '9092' } = {}): void {
    const file = join(dir, 'bin/docker');
    writeFileSync(
      file,
      `#!/bin/sh
echo "$*" >> "${dir}/calls"
case "$*" in
  *" port broker "*) echo "0.0.0.0:${brokerPort}" ;;
  *" port oms-core "*) echo "127.0.0.1:8090" ;;
  *" stop "*) ${stop || ':'} ;;
  *" start "*) ${start || ':'} ;;
  *" ps -q") echo a; echo b ;;
  "inspect "*) printf 'oms-core 10:00\\nbroker 10:01\\nkafka-exporter 10:02\\noms-query 10:03\\n' ;;
  *" exec "*) trap 'echo "psql ended" >> "${dir}/calls"; exit' INT TERM
    while read -r line; do
      echo "sql $line" >> "${dir}/calls"
      case "$line $*" in
        *"for update"*id=O1*) echo "pid 77" ;;
        *"select count"*) echo 2 ;;
        *"delete from held_command_keys"*id=O1*) echo 12 ;;
        *"echo end"*) echo end ;;
      esac
    done
    echo "psql ended" >> "${dir}/calls" ;;
esac
`,
    );
    chmodSync(file, 0o755);
  }
  const calls = () => (existsSync(join(dir, 'calls')) ? readFileSync(join(dir, 'calls'), 'utf8') : '');
  const count = (text: string) => calls().split(text).length - 1;
  const faults = (more: Partial<ConstructorParameters<typeof StackFaults>[0]> = {}) =>
    new StackFaults({ kafkaBrokers: ['localhost:9092'], omsUrl: 'http://localhost:8090', brokerProblem: async () => null, compose: ['-p', 'oms'], marker, ...more });

  it('the broker is down while the body runs, and back afterwards', async () => {
    let asked = 0;
    const brokerProblem = async () => (++asked < 3 ? 'no answer' : null);
    const result = await faults({ brokerProblem }).brokerDown(async () => {
      expect(calls()).toContain('compose -p oms stop -t 10 broker');
      expect(calls()).not.toContain('start broker');
      expect(existsSync(marker)).toBe(true);
      return 'done';
    });
    expect(result).toBe('done');
    expect(count('compose -p oms start broker')).toBe(1);
    expect(asked).toBe(3);
    expect(existsSync(marker)).toBe(false);
  });

  it('a failing body ends the outage and the lock', async () => {
    await expect(faults().brokerDown(() => Promise.reject(new Error('boom')))).rejects.toThrow('boom');
    expect(count('start broker')).toBe(1);
    await expect(faults().orderLocked('O1', () => Promise.reject(new Error('boom')))).rejects.toThrow('boom');
    expect(calls()).toContain('sql rollback;\npsql ended');
  });

  it('a broker that cannot be stopped is started all the same', async () => {
    docker({ stop: 'echo "permission denied" >&2; exit 1' });
    await expect(faults().brokerDown(async () => {})).rejects.toThrow('could not be stopped: failed permission denied');
    expect(count('start broker')).toBe(1);
  });

  it('a broker that cannot be started again leaves the reason in the marker file', async () => {
    docker({ start: 'echo "port is taken" >&2; exit 1' });
    const brokerProblem = async () => (calls().includes('start broker') ? null : 'no answer');
    await faults({ brokerProblem }).brokerDown(async () => {});
    expect(count('start broker')).toBe(3);
    expect(readFileSync(marker, 'utf8')).toBe('port is taken');
  }, 15_000);

  it('the start times are those of all services but the broker and its exporter, which restarts without a broker', async () => {
    expect(await faults().startTimes()).toEqual(['oms-core 10:00', 'oms-query 10:03']);
  });

  it('a row lock is held while the body runs', async () => {
    await faults().orderLocked('O1', async (lock) => {
      expect(calls()).toContain("where order_id = :'id' for update");
      expect(calls()).not.toContain('psql ended');
      expect(await lock.waiters()).toBe(2);
      expect(calls()).toContain('-v pid=77');
    });
    expect(calls().trimEnd().endsWith('sql rollback;\npsql ended')).toBe(true);
  });

  it('an order of another database is not locked', async () => {
    await expect(faults().orderLocked('O9', async () => {})).rejects.toThrow('order O9 is not in the database');
  });

  it('releases the hold of one order, which must have one', async () => {
    await faults().releaseHold('O1');
    await expect(faults().releaseHold('O9')).rejects.toThrow('order O9 was not held');
  });

  it.each<[string, Partial<ConstructorParameters<typeof StackFaults>[0]>]>([
    ['another port', { kafkaBrokers: ['localhost:19092'] }],
    ['another host', { kafkaBrokers: ['kafka.example:9092'] }],
    ['several brokers', { kafkaBrokers: ['localhost:9092', 'localhost:9093'] }],
    ['another oms-core', { omsUrl: 'http://oms.example:8090' }],
  ])('%s: nothing is stopped or locked', async (_, settings) => {
    const never = vi.fn(async () => {});
    for (const fault of [(f: StackFaults) => f.brokerDown(never), (f: StackFaults) => f.orderLocked('O1', never), (f: StackFaults) => f.releaseHold('O1')])
      await expect(fault(faults(settings))).rejects.toThrow('no fault was caused');
    expect(never).not.toHaveBeenCalled();
    expect(calls()).not.toMatch(/ stop | exec /);
  });

  describe('the suite ends in the middle of a fault', () => {
    /** A process of its own that causes the fault and says so. */
    async function during(fault: string): Promise<ChildProcess> {
      const script = join(dir, 'suite.mts');
      const module = resolve(__dirname, '../stack/support/StackFaults.ts');
      writeFileSync(
        script,
        `import { StackFaults } from ${JSON.stringify(module)};
const faults = new StackFaults({ kafkaBrokers: ['localhost:9092'], omsUrl: 'http://localhost:8090', brokerProblem: async () => null, compose: ['-p', 'oms'], marker: ${JSON.stringify(marker)} });
await faults.${fault}(async () => { console.log('active'); await new Promise((r) => setTimeout(r, 60_000)); });
`,
      );
      // tsx is found from the folder of mission-control. A group of its own, as in a terminal.
      const child = spawn(process.execPath, ['--import', 'tsx', script], { cwd: resolve(__dirname, '../..'), detached: true });
      children.push(child);
      let output = '';
      child.stdout.on('data', (d) => (output += d));
      child.stderr.on('data', (d) => (output += d));
      await vi.waitFor(() => expect(output).toContain('active'), { timeout: 15_000 });
      return child;
    }

    it.each(['SIGINT', 'SIGTERM', 'SIGKILL'] as const)('%s: the broker is started again', async (signal) => {
      const child = await during('brokerDown');
      expect(existsSync(marker)).toBe(true);
      process.kill(-child.pid!, signal);
      await vi.waitFor(() => expect(existsSync(marker)).toBe(false), { timeout: 10_000 });
      expect(count('start broker')).toBe(1);
    }, 30_000);

    it.each(['SIGINT', 'SIGTERM'] as const)('%s: the database session that holds the lock ends', async (signal) => {
      const child = await during("orderLocked.bind(faults, 'O1')");
      expect(calls()).not.toContain('psql ended');
      process.kill(-child.pid!, signal);
      await vi.waitFor(() => expect(calls()).toContain('psql ended'), { timeout: 10_000 });
    }, 30_000);

    it('SIGKILL of the suite alone: psql gets the end of its input', async () => {
      const child = await during("orderLocked.bind(faults, 'O1')");
      child.kill('SIGKILL');
      await vi.waitFor(() => expect(calls()).toContain('psql ended'), { timeout: 10_000 });
    }, 30_000);

    it('while the broker is still stopping: it is started after that', async () => {
      docker({ stop: `sleep 2; echo "stopped" >> "${dir}/calls"` });
      const begin = faults().brokerDown(async () => {});
      await begin;
      expect(calls().indexOf('stopped')).toBeLessThan(calls().indexOf('start broker'));
    }, 30_000);
  });
});
