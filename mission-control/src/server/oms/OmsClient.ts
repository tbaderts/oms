import { Agent, fetch, type Response } from 'undici';
import type { OmsRole, RoleTokens } from './ClientCredentialsTokens.js';

export type CreateResult =
  | { ok: true; orderId: string }
  | { ok: false; status: number | null; message: string; body?: string };

/** oms-core's answer to a command. `status` is null when no HTTP answer came; `error` says why. */
export interface CommandResponse {
  status: number | null;
  /** The JSON body, or the text of any other. */
  body: unknown;
  error?: string;
}

const MAX_BODY = 2000;

/**
 * oms-core's REST API: the command endpoint, the query API and health for the rest.
 * The API calls carry the bearer token of the role they are made in (SPEC-0097); health needs none.
 */
export class OmsClient {
  private readonly agent: Agent;
  private readonly timeoutMs: number;
  private readonly tokens: RoleTokens | null;

  constructor(
    readonly baseUrl: string,
    opts: { timeoutMs?: number; connections?: number; tokens?: RoleTokens | null } = {},
  ) {
    this.timeoutMs = opts.timeoutMs ?? 5000;
    this.tokens = opts.tokens ?? null;
    this.agent = new Agent({ connections: opts.connections ?? 512, keepAliveTimeout: 30_000, pipelining: 1 });
  }

  /** An API call with the bearer token; on a 401 the token is fetched again and the call repeated once. */
  private async authorized(url: string, init: { method?: string; headers?: Record<string, string>; body?: string }, role: OmsRole = 'client'): Promise<Response> {
    const tokens = this.tokens?.[role];
    const send = async () => {
      const headers = { ...init.headers };
      if (tokens) headers.authorization = `Bearer ${await tokens.token()}`;
      return fetch(url, { ...init, headers, dispatcher: this.agent, signal: AbortSignal.timeout(this.timeoutMs) });
    };
    const res = await send();
    if (res.status !== 401 || !tokens) return res;
    await res.arrayBuffer();
    tokens.invalidate();
    return send();
  }

  /** Any command in the given role. A refusal is an answer like any other. Never throws. */
  async send(command: { type: string; [field: string]: unknown }, role: OmsRole = 'client'): Promise<CommandResponse> {
    const { status, text, error } = await this.execute(command, role);
    return error === undefined ? { status, body: safeJson(text) ?? text } : { status, body: null, error };
  }

  /** An order create; a 201 carries the new order's id. Never throws. */
  async create(command: unknown): Promise<CreateResult> {
    const { status, text, error } = await this.execute(command, 'client');
    if (error !== undefined) return { ok: false, status, message: error };
    const body = text.slice(0, MAX_BODY);
    if (status !== 201) return { ok: false, status, message: `HTTP ${status}`, body };
    const id = safeJson(text)?.id;
    if (typeof id === 'string' && id) return { ok: true, orderId: id };
    return { ok: false, status, message: '201 without an order id', body };
  }

  /** Sends a dead-lettered command back to its topic, in the role `ops` (SPEC-0202). Never throws. */
  async redrive({ topic, partition, offset }: { topic: string; partition: number; offset: string }): Promise<CommandResponse> {
    const { status, text, error } = await this.post(`/admin/dead-letters/${encodeURIComponent(topic)}/records/${partition}/${offset}/redrive`, undefined, 'ops');
    return error === undefined ? { status, body: safeJson(text) ?? text } : { status, body: null, error };
  }

  private execute(command: unknown, role: OmsRole) {
    return this.post('/execute', command, role);
  }

  /** POST /api/command{path}. */
  private async post(path: string, body: unknown, role: OmsRole): Promise<{ status: number | null; text: string; error?: string }> {
    try {
      const init = body === undefined ? { method: 'POST' } : { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) };
      const res = await this.authorized(`${this.baseUrl}/api/command${path}`, init, role);
      return { status: res.status, text: await res.text() };
    } catch (e) {
      const err = e as Error;
      const timedOut = err.name === 'TimeoutError' || err.name === 'AbortError';
      return { status: null, text: '', error: timedOut ? `timeout after ${this.timeoutMs} ms` : err.message };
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

  /** GET /api/query{path} (read-only query API). Throws when no HTTP answer comes. */
  async query(path: string): Promise<{ status: number; body: unknown }> {
    const res = await this.authorized(`${this.baseUrl}/api/query${path}`, {});
    const text = await res.text();
    return { status: res.status, body: safeJson(text) ?? text };
  }

  orderEvents(orderId: string): Promise<{ status: number; body: unknown }> {
    return this.query(`/orders/${encodeURIComponent(orderId)}/events`);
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
