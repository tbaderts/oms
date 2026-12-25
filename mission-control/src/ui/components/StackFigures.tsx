import { EXPORT_INTERVAL_SEC, type RunSummary } from '../../shared/types';
import { fmtMs } from '../api';

const NO_DATA = 'no data';
const rate = (v: number | null) => (v === null ? NO_DATA : `${Number(v.toFixed(1))}/s`);
const ms = (v: number | null) => (v === null ? NO_DATA : fmtMs(v));
const quantiles = (q: { p50: number | null; p99: number | null }) => (q.p50 === null && q.p99 === null ? NO_DATA : `p50 ${ms(q.p50)} · p99 ${ms(q.p99)}`);
const perTopic = <T,>(byTopic: Record<string, T> | null, show: (v: T) => string) =>
  byTopic === null ? NO_DATA : Object.entries(byTopic).map(([topic, v]) => `${topic}: ${show(v)}`).join('; ');

/** What the stack did while the run was sending (SPEC-0144). A missing figure says so; it is not 0. */
export function StackFiguresSection({ summary: s }: { summary: RunSummary }) {
  if (!s.stack) return null;
  const f = s.stack;
  const shortest = 2 * EXPORT_INTERVAL_SEC;
  const tooShort = s.sendEndedAt !== undefined && s.sendEndedAt - s.startedAt < shortest * 1000;
  const rows: [string, string, string][] = [
    ['executionsAppliedRate', 'Executions applied', rate(f.executionsAppliedRate)],
    ['relayPublishRate', 'Outbox relay publishes', rate(f.relayPublishRate)],
    ['relayPublishRateByTopic', 'Outbox relay publishes by topic', perTopic(f.relayPublishRateByTopic, rate)],
    ['outboxDwell', 'Outbox dwell', perTopic(f.outboxDwellMs, quantiles)],
    ['dbCommitRate', 'Database commits', rate(f.dbCommitRate)],
    ['accountLock', 'Account limit lock', quantiles(f.accountLockMs)],
    ['commandLagMax', 'Command topic lag, largest', f.commandLagMax === null ? NO_DATA : String(f.commandLagMax)],
  ];
  return (
    <section data-testid="stack-figures" className="rounded-lg border border-slate-800 bg-slate-900 p-3">
      <h3 className="mb-1 text-sm font-medium">Stack figures while sending</h3>
      {tooShort && (
        <p data-testid="stack-window-note" className="mb-1 text-sm text-amber-300">
          The run sent orders for less than {shortest} s, two metric export intervals, so figures are missing.
        </p>
      )}
      <table className="w-full text-sm">
        <tbody>
          {rows.map(([key, label, text]) => (
            <tr key={key} className="border-t border-slate-800">
              <td className="py-1">{label}</td>
              <td data-testid={`stack-${key}`}>{text}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

/** How the orders were spread; shown when the run used more than one target or account. */
export function SpreadSection({ summary: s }: { summary: RunSummary }) {
  const targets = s.targets ?? [];
  const accounts = s.accounts ?? [];
  if (targets.length < 2 && accounts.length < 2) return null;
  const sent = accounts.map((a) => a.sent);
  return (
    <section data-testid="spread" className="rounded-lg border border-slate-800 bg-slate-900 p-3 text-sm">
      <h3 className="mb-1 font-medium">Spread</h3>
      <ul>
        {targets.map((t) => (
          <li key={t.baseUrl}>
            {t.baseUrl}: sent {t.sent}, created {t.created}, errors {t.errors}
          </li>
        ))}
        {accounts.length > 1 && (
          <li>
            {accounts.length} accounts, {Math.min(...sent)} to {Math.max(...sent)} orders each
          </li>
        )}
      </ul>
    </section>
  );
}
