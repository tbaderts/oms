import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from '../../src/ui/App';
import { detail, series, summary } from './fixtures';

/** Stands in for the browser's EventSource: the test plays the server's events. */
class FakeEventSource {
  static last: FakeEventSource;
  private readonly listeners = new Map<string, (e: { data: string }) => void>();
  constructor(readonly url: string) {
    FakeEventSource.last = this;
  }
  addEventListener(type: string, fn: (e: { data: string }) => void) {
    this.listeners.set(type, fn);
  }
  close() {}
  emit(type: string, data: unknown) {
    act(() => this.listeners.get(type)!({ data: JSON.stringify(data) }));
  }
}

const RUN = 'r-failed';
const failed = { status: 'FAILED' as const, runId: RUN, failure: 'ENOSPC: no space left on device' };

function serve(routes: Record<string, { status?: number; body: unknown }>) {
  const calls: string[] = [];
  vi.stubGlobal('fetch', async (path: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${path}`;
    calls.push(key);
    const r = routes[key] ?? { status: 404, body: { title: 'Run not found', status: 404, detail: path } };
    return new Response(JSON.stringify(r.body), { status: r.status ?? 200 });
  });
  vi.stubGlobal('EventSource', FakeEventSource);
  return calls;
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('App (SPEC-0196 AC-3)', () => {
  async function startRun() {
    fireEvent.click(screen.getByRole('button', { name: /start/i }));
    await screen.findByText('Waiting for the first snapshot…');
    // The view opens the stream in an effect, which can run after its text is there.
    await waitFor(() => expect(FakeEventSource.last?.url).toBe(`/mc/runs/${RUN}/stream`));
    FakeEventSource.last.emit('snapshot', { summary: summary({ runId: RUN }), series });
    expect(screen.getByTestId('progress')).toBeTruthy();
  }
  const base = { 'GET /mc/runs': { body: [] }, 'GET /mc/ai/status': { body: { available: true, provider: 'anthropic' } }, 'POST /mc/runs': { status: 201, body: { runId: RUN } } };

  it('leaves the live view when a run fails', async () => {
    serve({ ...base, [`GET /mc/runs/${RUN}`]: { body: detail(failed) } });
    render(<App />);
    await startRun();
    FakeEventSource.last.emit('done', { summary: detail(failed).summary, series });

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('ENOSPC: no space left on device');
    expect(screen.queryByTestId('progress')).toBeNull();
    expect(screen.queryByText(/investigat/i)).toBeNull(); // nothing is stored that could be investigated

    // A new run can be started.
    fireEvent.click(screen.getByText('New run'));
    await startRun();
  });

  it('leaves the live view and says why when the result cannot be loaded', async () => {
    serve(base);
    render(<App />);
    await startRun();
    FakeEventSource.last.emit('done', null);
    expect((await screen.findByRole('alert')).textContent).toContain('Run not found');
    expect(screen.queryByText('Loading run…')).toBeNull();
  });
});
