import type { FigureStats } from '../../shared/types.js';
import { HISTOGRAM_BOUNDS, statsOf } from './stats.js';

const GROWTH = 1.02;
/** Everything up to this value (ms) shares the first bucket. */
const SMALLEST = 0.01;
/** Longer than the longest run, in ms; anything above shares the last bucket. */
const LARGEST = 700_000;
const LOG_GROWTH = Math.log(GROWTH);
const BUCKETS = Math.ceil(Math.log(LARGEST / SMALLEST) / LOG_GROWTH) + 2;

/**
 * Running statistics of one figure for the live view (SPEC-0196): recording and reading cost the same
 * however many values there are. Count, maximum and histogram are exact; a percentile is the upper
 * bound of its bucket, so up to 2 % high. The final report uses `statsOf` over every value instead.
 */
export class LiveStats {
  private count = 0;
  private max = -Infinity;
  private readonly fine = new Uint32Array(BUCKETS);
  private readonly display = new Array<number>(HISTOGRAM_BOUNDS.length).fill(0);

  record(value: number): void {
    this.count++;
    if (value > this.max) this.max = value;
    this.fine[value <= SMALLEST ? 0 : Math.min(BUCKETS - 1, Math.ceil(Math.log(value / SMALLEST) / LOG_GROWTH))]++;
    this.display[HISTOGRAM_BOUNDS.findIndex((le) => value <= le)]++;
  }

  percentile(p: number): number | null {
    if (!this.count) return null;
    let left = Math.max(1, Math.ceil((p / 100) * this.count));
    for (let i = 0; i < BUCKETS - 1; i++) {
      left -= this.fine[i];
      if (left <= 0) return Math.min(this.max, SMALLEST * GROWTH ** i);
    }
    return this.max;
  }

  stats(): FigureStats {
    if (!this.count) return statsOf([]);
    return {
      count: this.count,
      p50: this.percentile(50),
      p95: this.percentile(95),
      p99: this.percentile(99),
      max: this.max,
      histogram: HISTOGRAM_BOUNDS.map((le, i) => ({ le: Number.isFinite(le) ? le : null, count: this.display[i] })),
    };
  }
}
