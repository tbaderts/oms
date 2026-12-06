import { OmsClient } from '../../src/server/oms/OmsClient';
import { ClientCredentialsTokens } from '../../src/server/oms/ClientCredentialsTokens';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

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
    const client = new OmsClient(oms.url, { tokens: new ClientCredentialsTokens({ tokenUri: `${idp.url}/token`, clientId: 'oms-dev-tools', clientSecret: 's3cret' }) });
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

  it('refetchesTheTokenOnceAfterA401', async () => {
    const idp = await issuer();
    const oms = await stub((req, res) => {
      if (req.headers.authorization === 'Bearer tok-1') return json(res, 401, { type: 'urn:oms:error:unauthorized' });
      return json(res, 201, { id: 'O2' });
    });
    const client = new OmsClient(oms.url, { tokens: new ClientCredentialsTokens({ tokenUri: `${idp.url}/token`, clientId: 'c', clientSecret: 's' }) });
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
    const client = new OmsClient(oms.url, { tokens: new ClientCredentialsTokens({ tokenUri: 'http://127.0.0.1:1/token', clientId: 'c', clientSecret: 's' }) });
    try {
      const result = await client.create({ type: 'OrderCreateCmd' });
      expect(result.ok).toBe(false);
      if (!result.ok) expect(result.message).toMatch(/token/);
    } finally {
      await client.close();
    }
    expect(oms.requests).toHaveLength(0);
  });

  it('readsTheDevDefaultsFromTheEnvironment', () => {
    expect(ClientCredentialsTokens.settingsFrom({})).toEqual({
      tokenUri: 'http://localhost:8180/realms/oms/protocol/openid-connect/token',
      clientId: 'oms-dev-tools',
      clientSecret: 'dev-tools-secret',
    });
    expect(ClientCredentialsTokens.settingsFrom({ OMS_TOKEN_URI: 'http://idp/token', OMS_DEV_TOOLS_CLIENT_ID: 'x', OMS_DEV_TOOLS_CLIENT_SECRET: 'y' })).toEqual({
      tokenUri: 'http://idp/token',
      clientId: 'x',
      clientSecret: 'y',
    });
  });
});
