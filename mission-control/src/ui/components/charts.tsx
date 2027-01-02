import { Bar, BarChart, CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { FIGURE_LABELS, type Figure, type FigureStats, type SeriesPoint } from '../../shared/types';
import { fmtMs } from '../api';

const INITIAL = { width: 560, height: 220 };
// Spread into the parts of a chart, because Recharts draws in greys of its own whatever is not set.
const AXIS = { stroke: 'var(--color-text-muted)', tick: { fill: 'var(--color-text-muted)', fontSize: 11 } };
const GRID = 'var(--color-border)';
const TOOLTIP = {
  contentStyle: { backgroundColor: 'var(--color-surface-overlay)', border: '1px solid var(--color-border-strong)', fontSize: 'var(--text-xs)' },
  // The marker under the mouse: a line in line charts, a bar behind the bars.
  cursor: { stroke: 'var(--color-border-hover)', fill: 'var(--color-hover)' },
};
const LINE = { type: 'monotone', dot: false, activeDot: { stroke: 'var(--color-surface)' }, isAnimationActive: false } as const;
const LEGEND = { fontSize: 'var(--text-xs)' };
const COLORS = { p50: 'var(--color-info)', p95: 'var(--color-warning)', p99: 'var(--color-danger)', submitted: 'var(--color-info)', completed: 'var(--color-accent)' };

function Panel({ title, testId, children, readout }: { title: string; testId: string; children: React.ReactNode; readout?: React.ReactNode }) {
  return (
    <section data-testid={testId} className="panel">
      <header className="mb-2 flex items-baseline justify-between gap-2">
        <h3 className="panel-title">{title}</h3>
        {readout && <div className="text-xs text-text-muted">{readout}</div>}
      </header>
      <div className="h-[220px] w-full">{children}</div>
    </section>
  );
}

/** Submitted and completed orders per second. */
export function ThroughputChart({ series }: { series: SeriesPoint[] }) {
  const last = series.at(-2) ?? series.at(-1);
  return (
    <Panel
      title="Throughput (orders/s)"
      testId="throughput"
      readout={last ? <span>submitted {last.submitted}/s · completed {last.completed}/s</span> : null}
    >
      <ResponsiveContainer initialDimension={INITIAL}>
        <LineChart data={series}>
          <CartesianGrid stroke={GRID} strokeDasharray="3 3" />
          <XAxis dataKey="t" {...AXIS} unit="s" />
          <YAxis {...AXIS} allowDecimals={false} />
          <Tooltip {...TOOLTIP} />
          <Legend wrapperStyle={LEGEND} />
          <Line {...LINE} dataKey="submitted" stroke={COLORS.submitted} />
          <Line {...LINE} dataKey="completed" stroke={COLORS.completed} />
        </LineChart>
      </ResponsiveContainer>
    </Panel>
  );
}

/** p50/p95/p99 of one figure, per second of the run. */
export function LatencyChart({ figure, series, stats }: { figure: Figure; series: SeriesPoint[]; stats?: FigureStats }) {
  const data = series.map((p) => ({ t: p.t, ...p.p[figure] }));
  return (
    <Panel
      title={FIGURE_LABELS[figure]}
      testId={`latency-${figure}`}
      readout={stats ? <span>p50 {fmtMs(stats.p50)} · p95 {fmtMs(stats.p95)} · p99 {fmtMs(stats.p99)} · n={stats.count}</span> : null}
    >
      <ResponsiveContainer initialDimension={INITIAL}>
        <LineChart data={data}>
          <CartesianGrid stroke={GRID} strokeDasharray="3 3" />
          <XAxis dataKey="t" {...AXIS} unit="s" />
          <YAxis {...AXIS} unit="ms" />
          <Tooltip {...TOOLTIP} formatter={(v: number) => fmtMs(v)} />
          <Legend wrapperStyle={LEGEND} />
          {(['p50', 'p95', 'p99'] as const).map((k) => (
            <Line key={k} {...LINE} dataKey={k} stroke={COLORS[k]} connectNulls />
          ))}
        </LineChart>
      </ResponsiveContainer>
    </Panel>
  );
}

/** Orders by their latest state. */
export function StateBars({ counts }: { counts: Record<string, number> }) {
  const data = Object.entries(counts).map(([state, count]) => ({ state, count }));
  return (
    <Panel
      title="Orders by state"
      testId="states"
      readout={
        <span>
          {data.map((d) => (
            <span key={d.state} className="ml-2">
              {d.state} {d.count}
            </span>
          ))}
        </span>
      }
    >
      <ResponsiveContainer initialDimension={INITIAL}>
        <BarChart data={data}>
          <CartesianGrid stroke={GRID} strokeDasharray="3 3" />
          <XAxis dataKey="state" {...AXIS} />
          <YAxis {...AXIS} allowDecimals={false} />
          <Tooltip {...TOOLTIP} />
          <Bar dataKey="count" fill="var(--color-info)" isAnimationActive={false} />
        </BarChart>
      </ResponsiveContainer>
    </Panel>
  );
}

/** Distribution of one figure over the log-spaced buckets, trimmed to the occupied range. */
export function Histogram({ title, stats, testId }: { title: string; stats: FigureStats; testId: string }) {
  const first = stats.histogram.findIndex((b) => b.count > 0);
  const last = stats.histogram.length - 1 - [...stats.histogram].reverse().findIndex((b) => b.count > 0);
  const data = first < 0 ? [] : stats.histogram.slice(first, last + 1).map((b) => ({ le: b.le === null ? '+Inf' : fmtMs(b.le), count: b.count }));
  return (
    <Panel title={title} testId={testId} readout={<span>n={stats.count}</span>}>
      <ResponsiveContainer initialDimension={INITIAL}>
        <BarChart data={data}>
          <CartesianGrid stroke={GRID} strokeDasharray="3 3" />
          <XAxis dataKey="le" {...AXIS} interval="preserveStartEnd" />
          <YAxis {...AXIS} allowDecimals={false} />
          <Tooltip {...TOOLTIP} />
          <Bar dataKey="count" fill="var(--color-violet)" isAnimationActive={false} />
        </BarChart>
      </ResponsiveContainer>
    </Panel>
  );
}
