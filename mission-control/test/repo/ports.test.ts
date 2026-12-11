import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const root = resolve(__dirname, '../..');
const read = (p: string) => readFileSync(resolve(root, p), 'utf8');

describe('AC-2: the dev proxy and the e2e script target 8099', () => {
  it('dev proxy and e2e script target 8099', () => {
    for (const file of ['vite.config.ts', 'scripts/e2e-run.mjs']) {
      const text = read(file);
      expect(text, file).toContain('http://127.0.0.1:8099');
      expect(text, file).not.toContain('8097');
    }
  });
});

describe('AC-3: the mission-control docs state 8099', () => {
  it('mission-control docs state 8099', () => {
    for (const file of ['README.md', '../oms-knowledge-base/tools/mission-control.md']) {
      const text = read(file);
      expect(text, file).toContain('8099');
      expect(text, file).not.toContain('8097');
    }
  });
});
