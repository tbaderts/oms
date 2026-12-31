import { LiveStats } from '../../src/server/run/LiveStats';
import { statsOf } from '../../src/server/run/stats';

function generated(n: number, max: number): number[] {
  let seed = 42;
  return Array.from({ length: n }, () => ((seed = (seed * 1103515245 + 12345) % 2 ** 31) / 2 ** 31) ** 3 * max);
}

describe('LiveStats (SPEC-0196 AC-1)', () => {
  it('has the exact count, maximum and histogram, and percentiles at most 2 % high', () => {
    for (const values of [generated(1, 50), generated(7, 5), generated(1000, 900), generated(20_000, 90_000), [0.5, 1, 1.1, 120_000]]) {
      const live = new LiveStats();
      for (const v of values) live.record(v);
      const exact = statsOf(values);
      const s = live.stats();
      expect({ count: s.count, max: s.max, histogram: s.histogram }).toEqual({ count: exact.count, max: exact.max, histogram: exact.histogram });
      for (const p of ['p50', 'p95', 'p99'] as const) {
        expect(s[p]!, p).toBeGreaterThanOrEqual(exact[p]! * (1 - 1e-9));
        expect(s[p]!, p).toBeLessThanOrEqual(Math.max(exact[p]! * 1.02, 0.01) * (1 + 1e-9));
      }
    }
  });

  it('is empty without values', () => {
    expect(new LiveStats().stats()).toEqual(statsOf([]));
  });

  it('takes zero, negative and very large values', () => {
    const live = new LiveStats();
    for (const v of [-3, 0, 0.001]) live.record(v);
    expect(live.stats()).toMatchObject({ count: 3, max: 0.001, p50: 0.001, p99: 0.001 });
    const negative = new LiveStats();
    negative.record(-3);
    expect(negative.stats()).toMatchObject({ count: 1, max: -3, p50: -3 });
    live.record(5_000_000);
    expect(live.stats()).toMatchObject({ count: 4, max: 5_000_000, p99: 5_000_000 });
  });
});
