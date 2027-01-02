import { useCallback, useEffect, useState } from 'react';
import type { AiStatus } from '../shared/types';
import { api, investigate, stopInvestigation, useRunStream, type RunDetail, type RunListItem } from './api';
import { MissionControlLogo } from './components/MissionControlLogo';
import { Investigate } from './views/Investigate';
import { LiveRun } from './views/LiveRun';
import { RunLauncher } from './views/RunLauncher';
import { RunList } from './views/RunList';
import { RunResult } from './views/RunResult';

type View = { kind: 'launch' } | { kind: 'runs' } | { kind: 'live'; runId: string } | { kind: 'result'; runId: string };

export function App() {
  const [view, setView] = useState<View>({ kind: 'launch' });
  const [runs, setRuns] = useState<RunListItem[]>([]);
  const [detail, setDetail] = useState<RunDetail | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [aiStatus, setAiStatus] = useState<AiStatus | null>(null);
  const liveId = view.kind === 'live' ? view.runId : null;
  const { snapshot, ended } = useRunStream(liveId);

  const refreshRuns = useCallback(() => api.listRuns().then(setRuns).catch(() => setRuns([])), []);
  useEffect(() => {
    refreshRuns();
    api.aiStatus().then(setAiStatus).catch(() => setAiStatus(null));
  }, [refreshRuns]);

  // A run that ends while it is shown switches to its result.
  useEffect(() => {
    if (liveId && ended) {
      refreshRuns();
      setView({ kind: 'result', runId: liveId });
    }
  }, [ended, liveId, refreshRuns]);

  useEffect(() => {
    setDetail(null);
    setLoadError(null);
    if (view.kind !== 'result') return;
    let current = true;
    api.getRun(view.runId).then(
      (run) => current && setDetail(run),
      (e) => current && setLoadError((e as Error).message),
    );
    return () => {
      current = false;
    };
  }, [view]);

  const open = (runId: string) => {
    const active = runs.find((r) => r.runId === runId && r.readable && ['RUNNING', 'DRAINING', 'PREFLIGHT'].includes(r.summary.status));
    setView(active ? { kind: 'live', runId } : { kind: 'result', runId });
  };

  const tab = (kind: View['kind'], label: string, onClick: () => void) => (
    <button
      onClick={onClick}
      aria-current={view.kind === kind ? 'page' : undefined}
      className={`-mb-px border-b-2 px-2 py-3 text-md font-medium ${view.kind === kind ? 'border-accent text-text-strong' : 'border-transparent text-text-muted hover:text-text'}`}
    >
      {label}
    </button>
  );

  return (
    <div className="min-h-screen">
      <header className="flex h-14 items-center gap-4 border-b border-border bg-surface px-6">
        <h1 className="text-text-strong">
          <MissionControlLogo className="h-9" />
        </h1>
        <span className="h-6 w-px bg-border-strong" aria-hidden="true" />
        <span className="text-lg font-medium text-text-muted">Load runs</span>
      </header>
      <nav className="flex gap-2 border-b border-border px-6">
        {tab('launch', 'New run', () => setView({ kind: 'launch' }))}
        {tab('runs', 'Runs', () => {
          refreshRuns();
          setView({ kind: 'runs' });
        })}
        {liveId && tab('live', 'Live', () => undefined)}
      </nav>
      <main className="space-y-4 p-6">
        {view.kind === 'launch' && (
          <RunLauncher
            onStart={async (config) => {
              const { runId } = await api.startRun(config);
              setView({ kind: 'live', runId });
            }}
          />
        )}
        {view.kind === 'runs' && <RunList runs={runs} onOpen={open} />}
        {view.kind === 'live' &&
          (snapshot ? (
            <>
              <LiveRun snapshot={snapshot} onStop={() => api.stopRun(view.runId).catch(() => undefined)} />
              <Investigate runId={view.runId} status={aiStatus} investigate={investigate} onStop={(id) => void stopInvestigation(id).catch(() => undefined)} />
            </>
          ) : (
            <p className="text-sm text-text-muted">Waiting for the first snapshot…</p>
          ))}
        {view.kind === 'result' &&
          (detail ? (
            <>
              <RunResult run={detail} />
              {/* A failed run is not stored, so there is nothing to investigate. */}
              {detail.summary.status !== 'FAILED' && (
                <Investigate runId={view.runId} status={aiStatus} investigate={investigate} onStop={(id) => void stopInvestigation(id).catch(() => undefined)} />
              )}
            </>
          ) : loadError ? (
            <p role="alert" className="text-sm text-danger">
              The run cannot be shown. {loadError}
            </p>
          ) : (
            <p className="text-sm text-text-muted">Loading run…</p>
          ))}
      </main>
    </div>
  );
}
