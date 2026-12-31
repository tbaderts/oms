import { spawn } from 'node:child_process';
import { chmodSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { summary } from '../ui/fixtures';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

/** The scripts wait for a run to end; one that fails must not leave them waiting (SPEC-0196 AC-3). */
describe('Scripts and a failed run', () => {
  let mc: StubServer;
  let bin: string;
  beforeEach(async () => {
    const failed = summary({ runId: 'r1', status: 'FAILED', failure: 'ENOSPC: no space left on device' });
    mc = await stubHttp((req, res) => {
      if (req.url === '/mc/health') return json(res, 200, { status: 'UP', activeRun: null });
      return req.method === 'POST' ? json(res, 201, { runId: 'r1' }) : json(res, 200, { summary: failed });
    });
    // Stands in for docker, so that the script reaches no real database.
    bin = mkdtempSync(join(tmpdir(), 'mc-bin-'));
    writeFileSync(join(bin, 'docker'), '#!/bin/sh\ncat > /dev/null\n');
    chmodSync(join(bin, 'docker'), 0o755);
  });
  afterEach(async () => {
    await mc.close();
    rmSync(bin, { recursive: true, force: true });
  });

  /** The exit code, or null when the script was still running after 8 s. */
  const run = (script: string, args: string[]) =>
    new Promise<{ code: number | null; output: string }>((done) => {
      const child = spawn(process.execPath, [resolve(__dirname, '../../scripts', script), ...args], { env: { ...process.env, PATH: bin + delimiter + process.env.PATH }, timeout: 8_000 });
      let output = '';
      child.stdout.on('data', (d) => (output += d));
      child.stderr.on('data', (d) => (output += d));
      child.on('close', (code) => done({ code, output }));
    });

  it.each([
    ['e2e-run.mjs', ['--rate', '1', '--duration', '1']],
    ['write-cost-db.mjs', ['--fill-ms', '5']],
    ['target-run.mjs', [resolve(__dirname, '../../presets/target-shape.json')]],
  ])('%s ends with an error and the reason', async (script, args) => {
    const { code, output } = await run(script, [...args, '--mc', mc.url]);
    expect(code, output).toBe(1);
    expect(output).toContain('ENOSPC: no space left on device');
  });
});
