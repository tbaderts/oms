// @vitest-environment node
// SPEC-0110 AC-7: the e2e run fails fast, naming the URL, when nothing answers there.
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { assertReachable } from './reachability';

const listen = (handler: http.RequestListener) =>
  new Promise<http.Server>((resolve) => {
    const server = http.createServer(handler);
    server.listen(0, '127.0.0.1', () => resolve(server));
  });
const urlOf = (server: http.Server) => `http://127.0.0.1:${(server.address() as AddressInfo).port}/`;
const close = (server: http.Server) => new Promise((resolve) => server.close(resolve));

describe('assertReachable', () => {
  it('throws naming the URL when nothing answers', async () => {
    // A port that was just free: bind, read the port, close.
    const server = await listen(() => undefined);
    const url = urlOf(server);
    await close(server);

    const started = Date.now();
    await expect(assertReachable(url, 2_000)).rejects.toThrow(`oms-ui is not reachable at ${url}`);
    expect(Date.now() - started).toBeLessThan(5_000);
  });

  it('throws naming the URL when the request times out', async () => {
    const server = await listen(() => undefined); // accepts, never answers
    const url = urlOf(server);
    try {
      await expect(assertReachable(url, 300)).rejects.toThrow(`oms-ui is not reachable at ${url}`);
    } finally {
      server.closeAllConnections();
      await close(server);
    }
  });

  it('throws naming the URL and the status on a non-2xx answer', async () => {
    const server = await listen((_req, res) => res.writeHead(503).end());
    const url = urlOf(server);
    try {
      await expect(assertReachable(url, 2_000)).rejects.toThrow(/not reachable at .*HTTP 503/);
    } finally {
      await close(server);
    }
  });

  it('resolves when the URL answers', async () => {
    const server = await listen((_req, res) => res.writeHead(200).end('ok'));
    try {
      await expect(assertReachable(urlOf(server), 2_000)).resolves.toBeUndefined();
    } finally {
      await close(server);
    }
  });
});
