import { useRef, useState } from 'react';
import type { AiEvent, AiStatus } from '../../shared/types';
import type { Investigate as InvestigateFn } from '../api';

interface ToolEntry {
  id: string;
  name: string;
  input: Record<string, unknown>;
  output?: string;
}

const SUGGESTIONS = [
  'Where does the time to filled go? Compare the OMS checkpoint deltas with the market round trip.',
  'Look at the slowest orders and their event history. What do they have in common?',
  'Was the outbox backed up during the run? Check oms_outbox_pending and the oms-core logs.',
];

/** Ask the agent about a run; tool calls and the streamed answer appear as they happen (AC-8). */
export function Investigate({ runId, status, investigate, onStop }: { runId: string; status: AiStatus | null; investigate: InvestigateFn; onStop?: (invId: string) => void }) {
  const [prompt, setPrompt] = useState('');
  const [answer, setAnswer] = useState('');
  const [tools, setTools] = useState<ToolEntry[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState<string | null>(null);
  const invId = useRef<string | null>(null);
  const abort = useRef<AbortController | null>(null);

  const available = status?.available === true;

  const onEvent = (e: AiEvent) => {
    switch (e.type) {
      case 'ai:message':
        setAnswer((a) => a + e.text);
        break;
      case 'ai:tool-call':
        setTools((t) => [...t, { id: e.toolCallId, name: e.name, input: e.input }]);
        break;
      case 'ai:tool-result':
        setTools((t) => t.map((x) => (x.id === e.toolCallId ? { ...x, output: e.output } : x)));
        break;
      case 'ai:error':
        setError(e.message);
        break;
      case 'ai:done':
        if (e.aborted) setNote('Stopped.');
        else if (e.incomplete) setNote('Stopped at the step limit; ask a narrower question or continue.');
        break;
    }
  };

  const ask = async () => {
    setAnswer('');
    setTools([]);
    setError(null);
    setNote(null);
    setBusy(true);
    abort.current = new AbortController();
    try {
      await investigate(runId, prompt, (id) => (invId.current = id), onEvent, abort.current.signal);
    } catch (e) {
      if (!abort.current.signal.aborted) setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="panel space-y-3">
      <h3 className="panel-title">Investigate with AI {status?.model && <span className="text-text-muted">({status.provider} · {status.model})</span>}</h3>
      {!available && <p className="text-sm text-warning">{status?.reason ?? 'AI provider status unknown.'}</p>}
      <textarea
        className="input h-24 w-full"
        placeholder="Ask about this run…"
        value={prompt}
        disabled={!available || busy}
        onChange={(e) => setPrompt(e.target.value)}
      />
      <div className="flex flex-wrap gap-2">
        <button
          className="button button-primary"
          disabled={!available || busy || !prompt.trim()}
          onClick={ask}
        >
          Ask
        </button>
        {busy && (
          <button
            className="button"
            onClick={() => {
              if (invId.current) onStop?.(invId.current);
              abort.current?.abort();
            }}
          >
            Stop
          </button>
        )}
        {available &&
          !busy &&
          SUGGESTIONS.map((s) => (
            <button key={s} className="button text-xs font-normal" onClick={() => setPrompt(s)}>
              {s.split('?')[0]}?
            </button>
          ))}
      </div>
      {tools.length > 0 && (
        <ol className="space-y-1 text-xs">
          {tools.map((t) => (
            <li key={t.id} data-testid={`tool-${t.id}`} className="rounded-md bg-bg p-2 font-mono">
              <div className="text-info">
                {t.name}({JSON.stringify(t.input)})
              </div>
              {t.output !== undefined ? <div className="mt-1 max-h-32 overflow-auto whitespace-pre-wrap text-text-muted">{t.output}</div> : <div className="text-text-muted">…</div>}
            </li>
          ))}
        </ol>
      )}
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
      {answer && (
        <div data-testid="answer" className="whitespace-pre-wrap text-sm leading-relaxed">
          {answer}
        </div>
      )}
      {note && <p className="text-xs text-text-muted">{note}</p>}
    </section>
  );
}
