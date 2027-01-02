import { fmtMs, issuesOf, type RunListItem } from '../api';
import { StatusBadge } from '../components/StatusBadge';

/** Past runs, newest first; an unreadable run is listed with the reason (AC-7). */
export function RunList({ runs, onOpen }: { runs: RunListItem[]; onOpen: (runId: string) => void }) {
  if (runs.length === 0) return <p className="text-sm text-text-muted">No runs yet.</p>;
  return (
    <section className="panel">
      <table className="data-table">
        <thead>
          <tr>
            <th>Run</th>
            <th>Status</th>
            <th>Rate</th>
            <th>Sent</th>
            <th>Filled p99</th>
            <th>Issues</th>
          </tr>
        </thead>
        <tbody>
          {runs.map((r) =>
            r.readable ? (
              <tr key={r.runId} className="cursor-pointer hover:bg-hover" onClick={() => onOpen(r.runId)}>
                <td className="font-mono text-xs">
                  {r.runId} {r.summary.label && <span className="font-sans text-text-muted">— {r.summary.label}</span>}
                </td>
                <td>
                  <StatusBadge status={r.summary.status} />
                </td>
                <td>
                  {r.summary.achievedRate ?? '–'} / {r.summary.targetRate}
                  {r.summary.generatorLimited && <span className="ml-1 text-warning">⚠</span>}
                </td>
                <td>{r.summary.sent}</td>
                <td>{fmtMs(r.summary.figures.toFilled.p99)}</td>
                <td>
                  {Object.values(issuesOf(r.summary)).reduce((a, b) => a + b, 0) || '–'}
                </td>
              </tr>
            ) : (
              <tr key={r.runId} className="text-text-muted">
                <td className="font-mono text-xs">{r.runId}</td>
                <td colSpan={5}>unreadable: {r.reason}</td>
              </tr>
            ),
          )}
        </tbody>
      </table>
    </section>
  );
}
