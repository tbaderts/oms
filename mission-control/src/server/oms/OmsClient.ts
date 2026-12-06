import { Agent, fetch, type Response } from 'undici';
import { ClientCredentialsTokens } from './ClientCredentialsTokens.js';

export type CreateResult =
  | { ok: true; orderId: string }
  | { ok: false; status: number | null; message: string; body?: string };

const MAX_BODY = 2000;

/**
 * oms-core's REST API: the command endpoint for creates, the query API and health for the rest.
 * The API calls carry a bearer token (SPEC-0097); health needs none.
 */
export class OmsClient {
  private readonly agent: Agent;
  private readonly timeoutMs: number;
  private readonly tokens: ClientCredentialsTokens | null;

  constructor(
    readonly baseUrl: string,
    opts: { timeoutMs?: number; connections?: number; tokens?: ClientCredentialsTokens | null } = {},
  ) {
    this.timeoutMs = opts.timeoutMs ?? 5000;
    this.tokens = opts.tokens ?? null;
    this.agent = new Agent({ connections: opts.connections ?? 512, keepAliveTimeout: 30_000, pipelining: 1 });
  }

  /** An API call with the bearer token; on a 401 the token is fetched again and the call repeated once. */
  private async authorized(url: string, init: { method?: string; headers?: Record<string, string>; body?: string }): Promise<Response> {
    const send = async () => {
      const headers = { ...init.headers };
      if (this.tokens) headers.authorization = `Bearer ${await this.tokens.token()}`;
      return fetch(url, { ...init, headers, dispatcher: this.agent, signal: AbortSignal.timeout(this.timeoutMs) });
    };
    const res = await send();
    if (res.status !== 401 || !this.tokens) return res;
    await res.arrayBuffer();
    this.tokens.invalidate();
    return send();
  }

  /** POST /api/command/execute; a 201 carries the new order's id. Never throws. */
  async create(command: unknown): Promise<CreateResult> {
    try {
      const res = await this.authorized(`${this.baseUrl}/api/command/execute`, {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify(command),
      });
      const text = await res.text();
      if (res.status === 201) {
        const id = safeJson(text)?.id;
        if (typeof id === 'string' && id) return { ok: true, orderId: id };
        return { ok: false, status: res.status, message: '201 without an order id', body: text.slice(0, MAX_BODY) };
      }
      return { ok: false, status: res.status, message: `HTTP ${res.status}`, body: text.slice(0, MAX_BODY) };
    } catch (e) {
      const err = e as Error;
      const timedOut = err.name === 'TimeoutError' || err.name === 'AbortError';
      return { ok: false, status: null, message: timedOut ? `timeout after ${this.timeoutMs} ms` : err.message };
    }
  }

  /** GET /actuator/health → HTTP status (0 when unreachable). */
  async health(timeoutMs = 3000): Promise<number> {
    try {
      const res = await fetch(`${this.baseUrl}/actuator/health`, { dispatcher: this.agent, signal: AbortSignal.timeout(timeoutMs) });
      await res.arrayBuffer();
      return res.status;
    } catch {
      return 0;
    }
  }

  /** GET /api/query/orders/{orderId}/events (read-only query API). */
  async orderEvents(orderId: string): Promise<{ status: number; body: unknown }> {
    const res = await this.authorized(`${this.baseUrl}/api/query/orders/${encodeURIComponent(orderId)}/events`, {});
    const text = await res.text();
    return { status: res.status, body: safeJson(text) ?? text };
  }

  async close(): Promise<void> {
    await this.agent.close();
  }
}

function safeJson(text: string): Record<string, unknown> | null {
  try {
    const v = JSON.parse(text);
    return v && typeof v === 'object' ? (v as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}
