import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { runConfig } from '../../src/shared/types';
// @ts-expect-error a plain script, without type declarations
import { judge } from '../../scripts/target-run.mjs';
import { summary } from '../ui/fixtures';

const root = resolve(__dirname, '../..');
const read = (p: string) => readFileSync(resolve(root, p), 'utf8');

describe('SPEC-0144 AC-5: the target-shape preset', () => {
  const preset = JSON.parse(read('presets/target-shape.json'));

  it('parses as a run configuration at every rate', () => {
    expect(preset.rates).toEqual([50, 100, 150, 200]);
    expect(preset.expectedFillsPerOrder).toBe(5);
    for (const rate of preset.rates) {
      const config = runConfig.parse({ ...preset.run, rate });
      expect(config.targets).toHaveLength(2);
      expect(config).toMatchObject({ durationSec: 120, completionTimeoutSec: 120, template: { symbol: 'AAPL', ordType: 'MARKET', exDestination: 'XSIM' } });
    }
  });

  it('uses 50 active seeded accounts', () => {
    const rows = read('../oms-core/src/main/resources/db/changelog/data/027-accounts.csv').trim().split(/\r?\n/).slice(1);
    const active = new Set(rows.filter((r) => r.endsWith(',true')).map((r) => r.split(',')[0]));
    expect(new Set(preset.run.accounts).size).toBe(50);
    expect(preset.run.accounts.filter((a: string) => !active.has(a))).toEqual([]);
  });
});

describe('SPEC-0144 AC-5: when a step is sustained', () => {
  const stack = { relayPublishRate: 1, relayPublishRateByTopic: null, dbCommitRate: 1, accountLockMs: { p50: 1, p99: 1 }, outboxDwellMs: null, executionsAppliedRate: 96, commandLagMax: 0 };
  const good = () => summary({ status: 'COMPLETED', targetRate: 20, achievedRate: 19.9, sent: 400, created: 400, stateCounts: { FILLED: 400 }, stack });
  const verdict = (over: object) => judge({ ...good(), ...over }, 5);

  it('needs the rate, every order filled and the executions applied', () => {
    expect(judge(good(), 5)).toEqual({ verdict: 'sustained', reasons: [] });
    expect(verdict({ achievedRate: 18.9 }).verdict).toBe('not sustained');
    expect(verdict({ stateCounts: { FILLED: 399, REJ: 1 } }).verdict).toBe('not sustained');
    expect(verdict({ createErrors: [{ clOrdId: 'x', status: 503, message: 'HTTP 503' }] }).verdict).toBe('not sustained');
    expect(verdict({ stack: { ...stack, executionsAppliedRate: 94 } }).reasons[0]).toContain('94');
  });

  it('does not call a step sustained when the applied rate is missing', () => {
    expect(verdict({ stack: { ...stack, executionsAppliedRate: null } }).reasons).toEqual(['executions applied: no data']);
    expect(verdict({ stack: undefined }).verdict).toBe('not sustained');
  });

  it('marks a generator-limited step as such, whatever else holds', () => {
    expect(verdict({ generatorLimited: true }).verdict).toBe('generator-limited');
  });

  it('does not judge a stopped run as sustained', () => {
    expect(verdict({ status: 'STOPPED' }).verdict).toBe('not sustained');
  });
});
