import { FIGURES, FIGURE_LABELS } from '../../shared/types';
import { issuesOf, type RunDetail } from '../api';
import { Histogram, StateBars, ThroughputChart } from '../components/charts';
import { SpreadSection, StackFiguresSection } from '../components/StackFigures';
import { StatusBadge } from '../components/StatusBadge';
import { FigureTable } from '../components/FigureTable';
import { GeneratorLimitedBanner } from './LiveRun';

/** A finished run: figure table, histograms, errors, rejects and incomplete orders (AC-4, AC-5). */
export function RunResult({ run }: { run: RunDetail }) {
  const s = run.summary;
  const issues = issuesOf(s);
  const duration = s.endedAt ? ((s.endedAt - s.startedAt) / 1000).toFixed(1) : '–';
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-baseline gap-4">
        <h2 className="text-lg font-semibold text-text-strong">
          Run {s.runId} {s.label && <span className="text-text-muted">— {s.label}</span>} <StatusBadge status={s.status} />
        </h2>
        <span className="text-sm text-text" data-testid="result-header">
          {run.config.rate}/s × {run.config.durationSec} s · {run.config.template.ordType} {run.config.template.side} {run.config.template.symbol} · sent {s.sent} · created {s.created} · achieved {s.achievedRate ?? '–'}/s · {duration} s
        </span>
      </div>
      {s.status === 'FAILED' && (
        <div role="alert" className="rounded-md border border-danger bg-danger-bg p-3 text-sm text-danger">
          The run failed: {s.failure ?? 'unknown reason'}. It is not stored, and this report is gone after a restart of Mission Control.
        </div>
      )}
      {s.generatorLimited && <GeneratorLimitedBanner />}
      <section className="panel">
        <FigureTable summary={s} />
      </section>
      <StackFiguresSection summary={s} />
      <SpreadSection summary={s} />
      <div className="grid gap-4 lg:grid-cols-2">
        <ThroughputChart series={run.series} />
        <StateBars counts={s.stateCounts} />
        {FIGURES.map((f) => (
          <Histogram key={f} title={`${FIGURE_LABELS[f]} — distribution`} stats={s.figures[f]} testId={`histogram-${f}`} />
        ))}
      </div>
      <Problems
        title={`Create errors (${issues.createErrors})`}
        testId="create-errors"
        rows={s.createErrors.map((e) => [e.clOrdId, e.status === null ? 'no response' : `HTTP ${e.status}`, e.message + (e.body ? ` — ${e.body}` : '')])}
      />
      <Problems title={`Rejected by the venue (${issues.rejected})`} testId="rejected" rows={s.rejected.map((r) => [r.clOrdId, r.orderId ?? '', r.reason ?? ''])} />
      <Problems title={`Incomplete orders (${issues.incomplete})`} testId="incomplete" rows={s.incomplete.map((r) => [r.clOrdId, r.orderId ?? '', `last state ${r.lastState ?? 'none'}`])} />
      {s.decodeErrors > 0 && <p className="text-sm text-warning">{s.decodeErrors} Kafka records could not be decoded.</p>}
    </div>
  );
}

function Problems({ title, rows, testId }: { title: string; rows: string[][]; testId: string }) {
  return (
    <section data-testid={testId} className="panel">
      <h3 className="panel-title mb-2">{title}</h3>
      {rows.length === 0 ? (
        <p className="text-sm text-text-muted">None.</p>
      ) : (
        <ul className="max-h-48 overflow-auto font-mono text-xs">
          {rows.map((r) => (
            <li key={r[0]}>{r.join(' · ')}</li>
          ))}
        </ul>
      )}
    </section>
  );
}
