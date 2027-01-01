import { spawn } from 'node:child_process';
import { createServer, type AddressInfo, type Socket } from 'node:net';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

const root = resolve(__dirname, '../..');

/** Runs Vitest like `npm run test:stack` does, with the environment of a stack that the test controls. The report of a real run stays. */
async function vitest(config: string, env: Record<string, string> = {}): Promise<{ code: number | null; output: string; ms: number }> {
  const inherited = Object.fromEntries(Object.entries(process.env).filter(([k]) => !/^(VITEST|MC_|OMS_|NODE_ENV$|FORCE_COLOR$)/.test(k)));
  const reports = mkdtempSync(join(tmpdir(), 'stack-suite-'));
  const started = Date.now();
  const child = spawn(process.execPath, ['node_modules/vitest/vitest.mjs', 'run', '--config', config, `--outputFile.json=${join(reports, 'report.json')}`], { cwd: root, env: { ...inherited, NO_COLOR: '1', ...env } });
  let output = '';
  child.stdout.on('data', (d) => (output += d));
  child.stderr.on('data', (d) => (output += d));
  const code = await new Promise<number | null>((done) => child.on('close', done));
  rmSync(reports, { recursive: true, force: true });
  return { code, output, ms: Date.now() - started };
}

describe('npm run test:stack (SPEC-0197)', () => {
  let server: StubServer;
  let activeRun: string | null;
  let gone: string;
  let controlApi: number;

  /** Every HTTP service of the stack on one stub. There is no broker, so the suite never gets past its first check. */
  beforeEach(async () => {
    activeRun = null;
    controlApi = 200;
    server = await stubHttp((req, res) => {
      if (req.url === '/mc/health') return json(res, 200, { status: 'UP', activeRun });
      if (req.url === '/token') return json(res, 200, { access_token: 'tok', expires_in: 300 });
      if (req.url === '/api/simulator/instructions') return json(res, controlApi, []);
      json(res, 200, { status: 'UP', last: 170 });
    });
    const closed = await stubHttp(() => {});
    await closed.close();
    gone = closed.url;
  });
  afterEach(() => server.close());

  const env = (more: Record<string, string> = {}) => ({
    MC_OMS_URL: server.url,
    MC_SIMULATOR_URL: server.url,
    MC_PRICE_SERVICE_URL: server.url,
    MC_SCHEMA_REGISTRY_URL: server.url,
    MC_PORT: new URL(server.url).port,
    MC_KAFKA_BROKERS: gone.replace('http://', ''),
    OMS_TOKEN_URI: `${server.url}/token`,
    ...more,
  });
  const commands = () => server.requests.filter((r) => r.method === 'POST' && r.url !== '/token');

  it('an unmet expectation fails the command and prints the order\'s history', async () => {
    const { code, output } = await vitest('test/fixtures/stack/vitest.config.ts');
    expect(code).toBe(1);
    expect(output).toContain('Scenario "an order that never becomes live": expected state LIVE within 0.05 s');
    expect(output).toContain('seen last: state UNACK');
    expect(output).toMatch(/order O1 \(clOrdId C1\)\s+v1 UNACK {2}qty 100 @ 85 {2}cum 0 {2}leaves 100/);
    expect(output).toMatch(/1 failed \| 1 passed/);
  });

  it('a service that does not answer ends the suite before any command', async () => {
    const { code, output, ms } = await vitest('vitest.stack.config.ts', env({ MC_SIMULATOR_URL: gone }));
    expect(code).toBe(1);
    expect(ms).toBeLessThan(15_000);
    expect(output).toContain('The stack is not ready, no command was sent:');
    expect(output).toContain(`- exchange-simulator: ${gone}/actuator/health is unreachable`);
    expect(commands()).toEqual([]);
  });

  it('a simulator whose control API is off ends the suite before any command (SPEC-0200 AC-7)', async () => {
    controlApi = 404;
    const { code, output } = await vitest('vitest.stack.config.ts', env());
    expect(code).toBe(1);
    expect(output).toContain('- exchange-simulator: its control API is off, start it with SIMULATOR_CONTROL_API_ENABLED=true');
    expect(commands()).toEqual([]);
  });

  it('a broker that accepts the connection and stays silent ends the suite in time as well', async () => {
    const sockets: Socket[] = [];
    const silent = createServer((socket) => void sockets.push(socket.on('error', () => {})));
    await new Promise<void>((done) => silent.listen(0, '127.0.0.1', done));
    try {
      const { code, output, ms } = await vitest('vitest.stack.config.ts', env({ MC_KAFKA_BROKERS: `127.0.0.1:${(silent.address() as AddressInfo).port}` }));
      expect(code).toBe(1);
      expect(output).toMatch(/- broker: .*time/i);
      expect(ms).toBeLessThan(15_000);
      expect(commands()).toEqual([]);
    } finally {
      sockets.forEach((s) => s.destroy());
      silent.close();
    }
  }, 60_000);

  it('an active load run ends the suite before any command', async () => {
    activeRun = 'run-7';
    const { code, output } = await vitest('vitest.stack.config.ts', env());
    expect(code).toBe(1);
    expect(output).toContain('- mission-control: load run run-7 is active');
    expect(commands()).toEqual([]);
  });
});
