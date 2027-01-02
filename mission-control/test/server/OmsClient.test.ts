import { OmsClient } from '../../src/server/oms/OmsClient';
import { ClientCredentialsTokens, roleTokens, type TokenSettings } from '../../src/server/oms/ClientCredentialsTokens';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

const sameForAll = (settings: TokenSettings) => {
  const tokens = new ClientCredentialsTokens(settings);
  return { client: tokens, venue: tokens, ops: tokens };
};

// SPEC-0097: oms-core's API needs a bearer token; Mission Control gets one with the client-credentials
// grant (client oms-dev-tools) and sends it on creates and query calls, never on health.
describe('OmsClient bearer token (SPEC-0097)', () => {
  const servers: StubServer[] = [];
  afterEach(async () => {
    await Promise.all(servers.splice(0).map((s) => s.close()));
  });

  async function stub(handler: Parameters<typeof stubHttp>[0]) {
    const s = await stubHttp(handler);
    servers.push(s);
    return s;
  }

  let issued = 0;
  const issuer = () =>
    stub((_req, res) => {
      issued++;
      json(res, 200, { access_token: `tok-${issued}`, expires_in: 300, token_type: 'Bearer' });
    });

  beforeEach(() => (issued = 0));

  it('sendsTheTokenOnCreateAndQueryButNotOnHealth', async () => {
    const idp = await issuer();
    const seen: Record<string, string | undefined> = {};
    const oms = await stub((req, res) => {
      seen[req.url] = req.headers.authorization;
      if (req.url === '/actuator/health') return json(res, 200, { status: 'UP' });
      if (req.url === '/api/command/execute') return json(res, 201, { id: 'O1' });
      return json(res, 200, []);
    });
    const client = new OmsClient(oms.url, { tokens: sameForAll({ tokenUri: `${idp.url}/token`, clientId: 'oms-dev-tools', clientSecret: 's3cret' }) });
    try {
      expect(await client.create({ type: 'OrderCreateCmd' })).toEqual({ ok: true, orderId: 'O1' });
      expect((await client.orderEvents('O1')).status).toBe(200);
      expect(await client.health()).toBe(200);
    } finally {
      await client.close();
    }
    expect(seen['/api/command/execute']).toBe('Bearer tok-1');
    expect(seen['/api/query/orders/O1/events']).toBe('Bearer tok-1');
    expect(seen['/actuator/health']).toBeUndefined();
    // Fetched once, with HTTP Basic client authentication and the client-credentials grant.
    expect(idp.requests).toHaveLength(1);
    expect(idp.requests[0].headers.authorization).toBe(`Basic ${Buffer.from('oms-dev-tools:s3cret').toString('base64')}`);
    expect(idp.requests[0].body).toBe('grant_type=client_credentials');
  });

  it('queries any path of the query API with the client token (SPEC-0197)', async () => {
    const idp = await issuer();
    const oms = await stub((_req, res) => json(res, 404, { type: 'urn:oms:error:not-found' }));
    const client = new OmsClient(oms.url, { tokens: sameForAll({ tokenUri: `${idp.url}/token`, clientId: 'oms-dev-tools', clientSecret: 's3cret' }) });
    try {
      expect(await client.query('/search?clOrdId=C1')).toEqual({ status: 404, body: { type: 'urn:oms:error:not-found' } });
      expect(oms.requests[0]).toMatchObject({ method: 'GET', url: '/api/query/search?clOrdId=C1', headers: { authorization: 'Bearer tok-1' } });
      await oms.close();
      servers.splice(servers.indexOf(oms), 1);
      await expect(client.query('/search')).rejects.toThrow();
    } finally {
      await client.close();
    }
  });

  it('redrives a dead letter in the role ops, and returns a refusal (SPEC-0202)', async () => {
    const idp = await issuer();
    const oms = await stub((_req, res) => json(res, 422, { type: 'urn:oms:error:not-redrivable' }));
    const ops = new ClientCredentialsTokens({ tokenUri: `${idp.url}/token`, clientId: 'oms-ops-dev', clientSecret: 's' });
    const never = new ClientCredentialsTokens({ tokenUri: 'http://127.0.0.1:1', clientId: 'x', clientSecret: 'x' });
    const client = new OmsClient(oms.url, { tokens: { client: never, venue: never, ops } });
    try {
      expect(await client.redrive({ topic: 'commands.oms-core.DLT', partition: 2, offset: '41' })).toEqual({ status: 422, body: { type: 'urn:oms:error:not-redrivable' } });
      expect(oms.requests[0]).toMatchObject({ method: 'POST', url: '/api/command/admin/dead-letters/commands.oms-core.DLT/records/2/41/redrive', headers: { authorization: 'Bearer tok-1' } });
    } finally {
      await client.close();
    }
  });

  it('refetchesTheTokenOnceAfterA401', async () => {
    const idp = await issuer();
    const oms = await stub((req, res) => {
      if (req.headers.authorization === 'Bearer tok-1') return json(res, 401, { type: 'urn:oms:error:unauthorized' });
      return json(res, 201, { id: 'O2' });
    });
    const client = new OmsClient(oms.url, { tokens: sameForAll({ tokenUri: `${idp.url}/token`, clientId: 'c', clientSecret: 's' }) });
    try {
      expect(await client.create({ type: 'OrderCreateCmd' })).toEqual({ ok: true, orderId: 'O2' });
    } finally {
      await client.close();
    }
    expect(issued).toBe(2);
    expect(oms.requests.map((r) => r.headers.authorization)).toEqual(['Bearer tok-1', 'Bearer tok-2']);
  });

  it('reportsAnUnreachableTokenEndpointAsAFailedCreate', async () => {
    const oms = await stub((_req, res) => json(res, 201, { id: 'O3' }));
    const client = new OmsClient(oms.url, { tokens: sameForAll({ tokenUri: 'http://127.0.0.1:1/token', clientId: 'c', clientSecret: 's' }) });
    try {
      const result = await client.create({ type: 'OrderCreateCmd' });
      expect(result.ok).toBe(false);
      if (!result.ok) expect(result.message).toMatch(/token/);
    } finally {
      await client.close();
    }
    expect(oms.requests).toHaveLength(0);
  });

  it('sends a command with the token of its role (SPEC-0196 AC-6)', async () => {
    const idp = await stub((req, res) => {
      const [clientId] = Buffer.from(req.headers.authorization!.split(' ')[1], 'base64').toString().split(':');
      json(res, 200, { access_token: `token-of-${clientId}`, expires_in: 300 });
    });
    const oms = await stub((_req, res) => json(res, 200, { id: 'O1', state: 'LIVE' }));
    const client = new OmsClient(oms.url, { tokens: roleTokens({ OMS_TOKEN_URI: `${idp.url}/token`, OMS_OPS_DEV_CLIENT_ID: 'my-ops' }) });
    try {
      expect(await client.send({ type: 'OrderCancelCmd', orderId: 'O1' })).toEqual({ status: 200, body: { id: 'O1', state: 'LIVE' } });
      await client.send({ type: 'OrderAcceptCmd', orderId: 'O1' }, 'venue');
      await client.send({ type: 'OrderSuspendCmd', orderId: 'O1' }, 'ops');
      await client.send({ type: 'OrderAcceptCmd', orderId: 'O2' }, 'venue');
    } finally {
      await client.close();
    }
    expect(oms.requests.map((r) => [r.url, JSON.parse(r.body), r.headers.authorization])).toEqual([
      ['/api/command/execute', { type: 'OrderCancelCmd', orderId: 'O1' }, 'Bearer token-of-oms-dev-tools'],
      ['/api/command/execute', { type: 'OrderAcceptCmd', orderId: 'O1' }, 'Bearer token-of-oms-venue-dev'],
      ['/api/command/execute', { type: 'OrderSuspendCmd', orderId: 'O1' }, 'Bearer token-of-my-ops'],
      ['/api/command/execute', { type: 'OrderAcceptCmd', orderId: 'O2' }, 'Bearer token-of-oms-venue-dev'],
    ]);
    expect(idp.requests).toHaveLength(3); // one per role, on first use
  });

  it('returns a refusal with its status and body, and never throws (SPEC-0196 AC-6)', async () => {
    const answers: [number, unknown][] = [[403, { title: 'Forbidden', errorCode: 'ROLE' }], [400, { title: 'Bad Request' }], [201, { id: 'O1' }]];
    const oms = await stub((_req, res) => json(res, ...answers.shift()!));
    const client = new OmsClient(oms.url);
    expect(await client.send({ type: 'X' }, 'venue')).toEqual({ status: 403, body: { title: 'Forbidden', errorCode: 'ROLE' } });
    expect(await client.send({ type: 'X' })).toEqual({ status: 400, body: { title: 'Bad Request' } });
    expect(await client.send({ type: 'X' })).toEqual({ status: 201, body: { id: 'O1' } });
    await client.close();

    const text = await stub((_req, res) => void res.writeHead(502).end('bad gateway'));
    const other = new OmsClient(text.url);
    expect(await other.send({ type: 'X' })).toEqual({ status: 502, body: 'bad gateway' });
    await other.close();

    const nobody = new OmsClient('http://127.0.0.1:1');
    expect(await nobody.send({ type: 'X' })).toEqual({ status: null, body: null, error: expect.any(String) });
    await nobody.close();
  });

  it('readsTheDevDefaultsFromTheEnvironment', () => {
    const settings = (env: NodeJS.ProcessEnv) => Object.fromEntries(Object.entries(roleTokens(env)).map(([role, t]) => [role, t.settings]));
    const tokenUri = 'http://localhost:8180/realms/oms/protocol/openid-connect/token';
    expect(settings({})).toEqual({
      client: { tokenUri, clientId: 'oms-dev-tools', clientSecret: 'dev-tools-secret' },
      venue: { tokenUri, clientId: 'oms-venue-dev', clientSecret: 'dev-venue-secret' },
      ops: { tokenUri, clientId: 'oms-ops-dev', clientSecret: 'dev-ops-secret' },
    });
    const env = {
      OMS_TOKEN_URI: 'http://idp/token',
      OMS_DEV_TOOLS_CLIENT_ID: 'a', OMS_DEV_TOOLS_CLIENT_SECRET: 'b',
      OMS_VENUE_DEV_CLIENT_ID: 'c', OMS_VENUE_DEV_SECRET: 'd',
      OMS_OPS_DEV_CLIENT_ID: 'e', OMS_OPS_DEV_SECRET: 'f',
    };
    expect(settings(env)).toEqual({
      client: { tokenUri: 'http://idp/token', clientId: 'a', clientSecret: 'b' },
      venue: { tokenUri: 'http://idp/token', clientId: 'c', clientSecret: 'd' },
      ops: { tokenUri: 'http://idp/token', clientId: 'e', clientSecret: 'f' },
    });
  });
});
