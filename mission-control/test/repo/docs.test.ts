import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// What the documents say about Mission Control is compared with its sources (SPEC-0207).
const read = (path: string) => readFileSync(resolve(__dirname, '../..', path), 'utf8');
const readme = read('README.md');
const page = read('../oms-knowledge-base/tools/mission-control.md');

const headings = (md: string) => [...md.replace(/^```[\s\S]*?^```/gm, '').matchAll(/^##+ (?:\d+\. )?(.+)$/gm)].map((m) => m[1]);
const faults = () => {
  const list = read('../oms-contracts/src/main/openapi/oms-simulator-api.yml').match(/^ +fault:\n +type: string\n +enum:\n((?: +- \w+\n)+)/m)?.[1] ?? '';
  return [...list.matchAll(/- (\w+)/g)].map((m) => m[1]);
};

describe('the README (SPEC-0207 AC-3)', () => {
  it('covers every feature', () => {
    expect(headings(readme)).toEqual(expect.arrayContaining(['Load runs', 'Scenario suite', 'Fault injection', 'Stack verification', 'AI investigation']));
  });

  it('names only scripts that exist, and all that a user runs', () => {
    const named = new Set([...readme.matchAll(/npm run ([\w:-]+)/g)].map((m) => m[1]));
    const scripts = Object.keys(JSON.parse(read('package.json')).scripts);
    expect([...named].filter((s) => !scripts.includes(s))).toEqual([]);
    expect([...named]).toEqual(expect.arrayContaining(['dev', 'build', 'typecheck', 'test:stack', 'verify:stack', 'e2e']));
  });

  it('lists every variable', () => {
    const used = new Set([...(read('src/server/config.ts') + read('test/stack/support/stackConfig.ts')).matchAll(/\bMC_[A-Z_]+\b/g)].map((m) => m[0]));
    expect(used.size).toBeGreaterThan(15);
    const table = readme.split('\n').filter((l) => l.startsWith('|')).map((l) => l.split('|')[1]).join('\n');
    expect([...used].filter((v) => !table.includes(`\`${v}\``))).toEqual([]);
  });

  it('names every fault', () => {
    expect(faults()).toContain('OVERFILL');
    expect(faults().filter((f) => !readme.includes(`\`${f}\``))).toEqual([]);
  });
});

describe('the knowledge base page (SPEC-0207 AC-4)', () => {
  it('covers the suite, the faults and the stack verification', () => {
    expect(headings(page)).toEqual(expect.arrayContaining(['Scenario Suite', 'Faults', 'Stack Verification']));
  });
});

describe('spec verify (SPEC-0207)', () => {
  it('runs these tests again when a file changes that they read in another module', () => {
    const { modules } = JSON.parse(read('../specs/config.json'));
    expect(modules['mission-control'].inputs).toEqual(
      expect.arrayContaining(['oms-ui/frontend/src/theme/_tokens.scss', 'oms-contracts/src/main/openapi/oms-simulator-api.yml', 'oms-knowledge-base/tools/mission-control.md']),
    );
    expect(modules['oms-knowledge-base'].inputs).toEqual(expect.arrayContaining(['mission-control/README.md', 'mission-control/docs', 'mission-control/public', 'mission-control/src']));
  });
});
