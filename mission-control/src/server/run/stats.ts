import type { FigureStats } from '../../shared/types.js';

/** Display buckets: 1 ms × 2^(k/4) up to the first bound ≥ 60 s, then +Inf. */
export const HISTOGRAM_BOUNDS: readonly number[] = (() => {
  const b: number[] = [];
  for (let k = 0; ; k++) {
    const v = Math.round(2 ** (k / 4) * 1000) / 1000;
    b.push(v);
    if (v >= 60_000) break;
  }
  b.push(Infinity);
  return b;
})();

/** Nearest-rank percentile of an ascending array (exact, no interpolation). */
export function nearestRank(sorted: readonly number[], p: number): number {
  return sorted[Math.max(0, Math.ceil((p / 100) * sorted.length) - 1)];
}

export function statsOf(values: readonly number[]): FigureStats {
  const sorted = [...values].sort((a, b) => a - b);
  const counts = new Array<number>(HISTOGRAM_BOUNDS.length).fill(0);
  let i = 0;
  for (const v of sorted) {
    while (v > HISTOGRAM_BOUNDS[i]) i++;
    counts[i]++;
  }
  const histogram = HISTOGRAM_BOUNDS.map((le, k) => ({ le: Number.isFinite(le) ? le : null, count: counts[k] }));
  if (sorted.length === 0) return { count: 0, p50: null, p95: null, p99: null, max: null, histogram };
  return {
    count: sorted.length,
    p50: nearestRank(sorted, 50),
    p95: nearestRank(sorted, 95),
    p99: nearestRank(sorted, 99),
    max: sorted[sorted.length - 1],
    histogram,
  };
}
