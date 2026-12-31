import { FIGURES, type Figure, type FigureStats, type SeriesPoint } from '../../shared/types.js';
import { LiveStats } from './LiveStats.js';
import { nearestRank, statsOf } from './stats.js';

interface Bucket {
  submitted: number;
  completed: number;
  values: Partial<Record<Figure, number[]>>;
  /** The percentiles of `values`, unless the bucket is dirty. */
  p: SeriesPoint['p'];
}

/**
 * Counts and figure samples of one run. Percentiles are exact over every sample (design D5);
 * the series has one point per second since the run started. The live view reads running statistics
 * instead, so that a snapshot does not sort every sample (SPEC-0196).
 */
export class RunStats {
  private readonly all: Record<Figure, number[]> = Object.fromEntries(FIGURES.map((f) => [f, []])) as unknown as Record<Figure, number[]>;
  private readonly live = Object.fromEntries(FIGURES.map((f) => [f, new LiveStats()])) as unknown as Record<Figure, LiveStats>;
  private readonly buckets = new Map<number, Bucket>();
  /** Seconds with values that `p` does not cover yet. */
  private readonly dirty = new Set<Bucket>();

  constructor(private readonly startedAt: number) {}

  recordSubmitted(at: number): void {
    this.bucket(at).submitted++;
  }

  recordCompleted(at: number): void {
    this.bucket(at).completed++;
  }

  recordFigure(figure: Figure, value: number, at: number): void {
    this.all[figure].push(value);
    this.live[figure].record(value);
    const b = this.bucket(at);
    (b.values[figure] ??= []).push(value);
    this.dirty.add(b);
  }

  figureStats(): Record<Figure, FigureStats> {
    return Object.fromEntries(FIGURES.map((f) => [f, statsOf(this.all[f])])) as Record<Figure, FigureStats>;
  }

  /** Exact counts, maxima and histograms, approximate percentiles (see LiveStats). */
  liveFigureStats(): Record<Figure, FigureStats> {
    return Object.fromEntries(FIGURES.map((f) => [f, this.live[f].stats()])) as Record<Figure, FigureStats>;
  }

  /** Points for every second from the start up to and including the (partial) second holding `now`. */
  series(now: number): SeriesPoint[] {
    this.finishSeconds();
    const last = Math.max(0, Math.floor((now - this.startedAt) / 1000));
    const points: SeriesPoint[] = [];
    for (let t = 0; t <= last; t++) {
      const b = this.buckets.get(t);
      points.push({ t, submitted: b?.submitted ?? 0, completed: b?.completed ?? 0, p: b?.p ?? {} });
    }
    return points;
  }

  /** How many seconds the next `series` has to compute. */
  unfinishedSeconds(): number {
    return this.dirty.size;
  }

  private finishSeconds(): void {
    for (const b of this.dirty) b.p = percentiles(b.values);
    this.dirty.clear();
  }

  private bucket(at: number): Bucket {
    const t = Math.max(0, Math.floor((at - this.startedAt) / 1000));
    let b = this.buckets.get(t);
    if (!b) {
      // Every second pays for the one before, so that a late first snapshot does not pay for them all.
      this.finishSeconds();
      b = { submitted: 0, completed: 0, values: {}, p: {} };
      this.buckets.set(t, b);
    }
    return b;
  }
}

function percentiles(values: Bucket['values']): SeriesPoint['p'] {
  const p: SeriesPoint['p'] = {};
  for (const f of FIGURES) {
    const v = values[f];
    if (!v?.length) continue;
    const s = [...v].sort((x, y) => x - y);
    p[f] = { p50: nearestRank(s, 50), p95: nearestRank(s, 95), p99: nearestRank(s, 99) };
  }
  return p;
}
