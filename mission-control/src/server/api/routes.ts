import { Hono } from 'hono';
import { streamSSE } from 'hono/streaming';
import { z } from 'zod';
import { FIGURES, runConfig } from '../../shared/types.js';
import { ActiveRunError, RunRefusedError, type RunEngine } from '../run/RunEngine.js';
import type { RunStore } from '../run/RunStore.js';
import { sortSamples } from '../run/samples.js';
import { DEFAULT_PORT } from '../config.js';
import { problem } from '../http.js';

export interface ApiDeps {
  engine: RunEngine;
  store: RunStore;
  snapshotIntervalMs?: number;
  /** Browser origins allowed to POST (the UI's own). Default: the server and the Vite dev server on localhost/127.0.0.1. */
  allowedOrigins?: string[];
  /** Extra routes (the AI investigation, T-15) mounted on the same app. */
  extend?: (app: Hono) => void;
}

export function defaultOrigins(port = DEFAULT_PORT, devPort = 5181): string[] {
  return ['localhost', '127.0.0.1'].flatMap((h) => [`http://${h}:${port}`, `http://${h}:${devPort}`]);
}

const samplesQuery = z.object({
  sort: z.enum(FIGURES).optional(),
  limit: z.coerce.number().int().min(1).max(10_000).default(1000),
});

export function createApp(d: ApiDeps): Hono {
  const app = new Hono();
  const interval = d.snapshotIntervalMs ?? 1000;
  const origins = new Set(d.allowedOrigins ?? defaultOrigins());

  // Binding to 127.0.0.1 does not stop a web page in the user's browser from POSTing here: a
  // cross-origin text/plain POST is a CORS "simple request" that is sent without a preflight.
  // Every POST must therefore come from the UI's own origin (or carry none, as CLI clients do)
  // and be application/json, which a foreign page cannot send without a preflight we never grant.
  app.use('/mc/*', async (c, next) => {
    if (c.req.method !== 'POST') return next();
    const origin = c.req.header('origin');
    if (origin && !origins.has(origin)) return problem(c, 403, 'Origin not allowed', origin);
    if (!(c.req.header('content-type') ?? '').toLowerCase().startsWith('application/json')) {
      return problem(c, 415, 'POST requires Content-Type: application/json');
    }
    return next();
  });

  app.get('/mc/health', (c) => c.json({ status: 'UP', activeRun: d.engine.activeRunId() }));

  app.post('/mc/runs', async (c) => {
    let body: unknown;
    try {
      body = await c.req.json();
    } catch {
      return problem(c, 400, 'Malformed JSON body');
    }
    const parsed = runConfig.safeParse(body);
    if (!parsed.success) {
      return problem(c, 422, 'Invalid run configuration', parsed.error.issues.map((i) => `${i.path.join('.') || '(root)'}: ${i.message}`).join('; '));
    }
    try {
      const { runId } = await d.engine.start(parsed.data);
      return c.json({ runId }, 201);
    } catch (e) {
      if (e instanceof RunRefusedError) return problem(c, 422, 'Run refused by preflight', e.refusal.detail, { check: e.refusal.check });
      if (e instanceof ActiveRunError) return problem(c, 409, 'A run is already active', `run ${e.runId}`, { activeRunId: e.runId });
      throw e;
    }
  });

  app.post('/mc/runs/:id/stop', (c) =>
    d.engine.stop(c.req.param('id')) ? c.json({ stopping: true }) : problem(c, 409, 'Run is not active', c.req.param('id')),
  );

  app.get('/mc/runs', async (c) => {
    const stored = await d.store.list();
    const live = d.engine.snapshot();
    // Known to the engine: the active run, and the failed ones, whose folder may be half written.
    const known = new Map([...(live ? [live] : []), ...d.engine.failedRuns()].map(({ summary }) => [summary.runId, { runId: summary.runId, readable: true as const, summary }]));
    const items = [...known.values(), ...stored.filter((r) => !known.has(r.runId))];
    const startedAt = (r: (typeof items)[number]) => (r.readable ? r.summary.startedAt : -Infinity);
    return c.json(items.sort((a, b) => (startedAt(b) > startedAt(a) ? 1 : startedAt(b) < startedAt(a) ? -1 : 0)));
  });

  app.get('/mc/runs/:id', async (c) => {
    const id = c.req.param('id');
    if (d.engine.activeRunId() === id) return c.json({ config: d.engine.activeConfig(), ...d.engine.snapshot()! });
    const failed = d.engine.failedRun(id);
    if (failed) return c.json(failed);
    const run = await d.store.get(id);
    if (!run) return problem(c, 404, 'Run not found', id);
    const { samples: _samples, ...rest } = run;
    return c.json(rest);
  });

  app.get('/mc/runs/:id/samples', async (c) => {
    const id = c.req.param('id');
    const q = samplesQuery.safeParse(c.req.query());
    if (!q.success) return problem(c, 422, 'Invalid query', q.error.issues.map((i) => `${i.path.join('.')}: ${i.message}`).join('; '));
    const samples = d.engine.activeRunId() === id ? d.engine.activeSamples()! : (await d.store.get(id))?.samples;
    if (!samples) return problem(c, 404, 'Run not found', id);
    return c.json(sortSamples(samples, q.data.sort).slice(0, q.data.limit));
  });

  app.get('/mc/runs/:id/stream', (c) => {
    const id = c.req.param('id');
    return streamSSE(c, async (stream) => {
      let aborted = false;
      stream.onAbort(() => {
        aborted = true;
      });
      while (!aborted && d.engine.activeRunId() === id) {
        const snap = d.engine.snapshot();
        if (snap) await stream.writeSSE({ event: 'snapshot', data: JSON.stringify(snap) });
        await stream.sleep(interval);
      }
      if (!aborted) {
        const run = d.engine.failedRun(id) ?? (await d.store.get(id));
        await stream.writeSSE({ event: 'done', data: JSON.stringify(run ? { summary: run.summary, series: run.series } : null) });
      }
    });
  });

  d.extend?.(app);

  app.onError((err, c) => problem(c, 500, 'Internal error', err.message));
  return app;
}
