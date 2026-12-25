import { preflight, type PreflightChecks } from '../../src/server/run/Preflight';
import { runConfig } from '../../src/shared/types';

function checks(over: Partial<PreflightChecks> = {}) {
  const probed: string[] = [];
  const c: PreflightChecks = {
    allowedHosts: ['localhost'],
    omsHealth: async (url) => (probed.push(url), 200),
    kafka: async () => null,
    registry: async () => null,
    ...over,
  };
  return { c, probed };
}

const config = (targets: string[]) => runConfig.parse({ rate: 1, durationSec: 1, targets });

describe('Preflight with several targets (SPEC-0144 AC-2)', () => {
  it('refuses a second target off the allowlist', async () => {
    const { c, probed } = checks();
    const refusal = await preflight(config(['http://localhost:8090', 'http://oms.example:8090']), c);
    expect(refusal).toMatchObject({ check: 'allowlist', detail: expect.stringContaining('http://oms.example:8090') });
    expect(probed, 'nothing is contacted').toEqual([]);
  });

  it('refuses when the second target is unhealthy, and names it', async () => {
    const { c } = checks({ omsHealth: async (url) => (url.endsWith(':8095') ? 503 : 200) });
    const refusal = await preflight(config(['http://localhost:8090', 'http://localhost:8095']), c);
    expect(refusal).toMatchObject({ check: 'oms-core', detail: expect.stringContaining('http://localhost:8095') });
  });

  it('checks every target of a run it lets through', async () => {
    const { c, probed } = checks();
    expect(await preflight(config(['http://localhost:8090', 'http://localhost:8095']), c)).toBeNull();
    expect(probed).toEqual(['http://localhost:8090', 'http://localhost:8095']);
  });
});
