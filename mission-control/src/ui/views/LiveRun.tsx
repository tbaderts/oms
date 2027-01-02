import { FIGURES, type Snapshot } from '../../shared/types';
import { issuesOf } from '../api';
import { StatusBadge } from '../components/StatusBadge';
import { LatencyChart, StateBars, ThroughputChart } from '../components/charts';

/** The running run: progress, throughput, latency per figure over time, orders by state (AC-4). */
export function LiveRun({ snapshot, onStop }: { snapshot: Snapshot; onStop?: () => void }) {
  const s = snapshot.summary;
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-4">
        <h2 className="text-lg font-semibold text-text-strong">
          Run {s.runId} <StatusBadge status={s.status} />
        </h2>
        <span data-testid="progress" className="text-sm text-text">
          sent {s.sent} / {s.scheduled} · created {s.created} · errors {issuesOf(s).createErrors} · target {s.targetRate}/s · achieved {s.achievedRate ?? '–'}/s
        </span>
        {onStop && !s.endedAt && (s.status === 'RUNNING' || s.status === 'DRAINING') && (
          <button onClick={onStop} className="button button-danger">
            Stop
          </button>
        )}
      </div>
      {s.generatorLimited && <GeneratorLimitedBanner />}
      <p className="text-xs text-text-muted">The percentiles over the whole run are approximate until the run ends (up to 2 % high).</p>
      <div className="grid gap-4 lg:grid-cols-2">
        <ThroughputChart series={snapshot.series} />
        <StateBars counts={s.stateCounts} />
        {FIGURES.map((f) => (
          <LatencyChart key={f} figure={f} series={snapshot.series} stats={s.figures[f]} />
        ))}
      </div>
    </div>
  );
}

export function GeneratorLimitedBanner() {
  return (
    <div role="alert" className="rounded-md border border-warning bg-warning-bg p-3 text-sm text-warning">
      Generator-limited: Mission Control could not keep the target rate (achieved &lt; 95 % or p99 send lateness &gt; 50 ms). These numbers describe Mission Control, not OMS.
    </div>
  );
}
