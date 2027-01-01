import { execFile } from 'node:child_process';
import { readdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { promisify } from 'node:util';

const root = resolve(__dirname, '../..');

/** The files that Vitest would run with a configuration. */
async function files(config: string): Promise<string[]> {
  const { stdout } = await promisify(execFile)(process.execPath, ['node_modules/vitest/vitest.mjs', 'list', '--filesOnly', '--config', config], { cwd: root });
  return stdout.split('\n').map((l) => l.replace(/^\[\w+\] /, '').trim()).filter(Boolean);
}

describe('The scenarios need the running stack (SPEC-0197 AC-8)', () => {
  it('npm test starts no scenario', async () => {
    const scenarios = readdirSync(resolve(root, 'test/stack')).filter((f) => f.endsWith('.ts')).map((f) => `test/stack/${f}`);
    expect(scenarios.length).toBeGreaterThan(0);

    const [normal, stack] = await Promise.all([files('vitest.config.ts'), files('vitest.stack.config.ts')]);

    expect(normal).toContain('test/repo/stackSuite.test.ts');
    expect(normal.filter((f) => f.startsWith('test/stack/') || f.endsWith('.scenario.ts'))).toEqual([]);
    expect(stack.sort()).toEqual(scenarios.sort());
  });
});
