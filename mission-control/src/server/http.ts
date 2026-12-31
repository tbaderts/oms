import type { Context } from 'hono';

/** RFC 7807 Problem+JSON (P-13). */
export function problem(c: Context, status: 400 | 403 | 404 | 409 | 415 | 422 | 500 | 503, title: string, detail?: string, extra: Record<string, unknown> = {}) {
  return c.body(JSON.stringify({ type: 'about:blank', title, status, detail, ...extra }), status, { 'content-type': 'application/problem+json' });
}
