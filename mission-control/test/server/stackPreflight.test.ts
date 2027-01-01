import type { ServerResponse } from 'node:http';
import { roleTokens } from '../../src/server/oms/ClientCredentialsTokens';
import { checkStack } from '../stack/support/preflight';
import { loadStackConfig, type StackConfig } from '../stack/support/stackConfig';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

type Answer = (res: ServerResponse) => void;

/** A stack whose services all answer on one stub server; `answers` replaces the answer of a path. */
describe('checkStack (SPEC-0197 AC-3, AC-4)', () => {
  let server: StubServer;
  let answers: Record<string, Answer>;
  let closedPort: string;

  beforeEach(async () => {
    const gone = await stubHttp(() => {});
    await gone.close();
    closedPort = gone.url;
    answers = {
      '/oms/actuator/health': (res) => json(res, 200, { status: 'UP' }),
      '/simulator/actuator/health': (res) => json(res, 200, { status: 'UP' }),
      '/simulator/api/simulator/instructions': (res) => json(res, 200, []),
      '/prices/api/market-data/quotes/AAPL': (res) => json(res, 200, { symbol: 'AAPL', last: 170 }),
      '/token': (res) => json(res, 200, { access_token: 'tok', expires_in: 300 }),
      '/registry/subjects': (res) => json(res, 200, []),
      '/mc/health': (res) => json(res, 200, { status: 'UP', activeRun: null }),
    };
    server = await stubHttp((req, res) => (answers[req.url] ?? ((r: ServerResponse) => json(r, 404, {})))(res));
  });
  afterEach(() => server.close());

  const check = (more: Partial<StackConfig> = {}, kafka: () => Promise<string | null> = async () => null) => {
    const config: StackConfig = {
      ...loadStackConfig({}),
      omsUrl: `${server.url}/oms`,
      simulatorUrl: `${server.url}/simulator`,
      priceServiceUrl: `${server.url}/prices`,
      registryUrl: `${server.url}/registry`,
      missionControlUrl: server.url,
      ...more,
    };
    return checkStack(config, roleTokens({ OMS_TOKEN_URI: `${server.url}/token` }), { limitMs: 300, kafka });
  };

  it('finds nothing on a healthy stack', async () => {
    expect(await check()).toEqual([]);
  });

  it.each([
    ['oms-core', '/oms/actuator/health', 503, /answered 503/],
    ['exchange-simulator', '/simulator/actuator/health', 503, /answered 503/],
    ['price-service', '/prices/api/market-data/quotes/AAPL', 404, /answered 404/],
    ['keycloak', '/token', 401, /answered HTTP 401/],
    ['schema-registry', '/registry/subjects', 500, /answered 500/],
  ])('names %s when it does not answer as it should', async (service, path, status, text) => {
    answers[path] = (res) => json(res, status, {});
    const problems = await check();
    expect(problems).toHaveLength(1);
    expect(problems[0].startsWith(`${service}: `)).toBe(true);
    expect(problems[0]).toMatch(text);
  });

  it('names the broker, and a quote without a price', async () => {
    answers['/prices/api/market-data/quotes/AAPL'] = (res) => json(res, 200, { symbol: 'AAPL' });
    expect(await check({}, async () => 'connection refused')).toEqual([expect.stringMatching(/^price-service: .*no price for AAPL/), expect.stringMatching(/^broker: connection refused/)]);
  });

  it('lists every problem, also of services that are not there', async () => {
    const problems = await check({ omsUrl: closedPort, simulatorUrl: closedPort });
    expect(problems).toEqual([expect.stringMatching(/^oms-core: .*unreachable/), expect.stringMatching(/^exchange-simulator: .*unreachable/)]);
  });

  it('names the setting of a simulator whose control API is off (SPEC-0200 AC-7)', async () => {
    answers['/simulator/api/simulator/instructions'] = (res) => json(res, 404, {});
    expect(await check()).toEqual(['exchange-simulator: its control API is off, start it with SIMULATOR_CONTROL_API_ENABLED=true']);
    answers['/simulator/api/simulator/instructions'] = (res) => json(res, 500, {});
    expect(await check()).toEqual([expect.stringMatching(/^exchange-simulator: .*instructions answered 500/)]);
  });

  it('gives up on a service that hangs', async () => {
    answers['/simulator/actuator/health'] = () => {};
    const started = Date.now();
    expect(await check()).toEqual([expect.stringMatching(/^exchange-simulator: .*no answer within 300 ms/)]);
    expect(Date.now() - started).toBeLessThan(3000);
  });

  it('refuses a host that is not allowed, without calling it', async () => {
    const problems = await check({ allowedHosts: ['elsewhere'] });
    expect(problems).toEqual([expect.stringMatching(/^oms-core: host 127\.0\.0\.1 .*MC_ALLOWED_HOSTS/)]);
    expect(server.requests.map((r) => r.url)).not.toContain('/oms/actuator/health');
  });

  describe('Mission Control', () => {
    it('may be off', async () => {
      expect(await check({ missionControlUrl: closedPort })).toEqual([]);
    });

    it('names an active load run', async () => {
      answers['/mc/health'] = (res) => json(res, 200, { status: 'UP', activeRun: 'run-7' });
      expect(await check()).toEqual([expect.stringMatching(/^mission-control: .*run-7/)]);
    });

    it.each<[string, Answer]>([
      ['no answer', () => {}],
      ['an error', (res) => json(res, 500, {})],
      ['another service', (res) => json(res, 200, { status: 'UP' })],
    ])('is a problem when a run could be active: %s', async (_name, answer) => {
      answers['/mc/health'] = answer;
      expect(await check()).toEqual([expect.stringMatching(/^mission-control: .*cannot tell/)]);
    });
  });

  it('takes its addresses from the environment', () => {
    expect(loadStackConfig({ MC_OMS_URL: 'http://a:1', MC_SIMULATOR_URL: 'http://b:2', MC_PRICE_SERVICE_URL: 'http://c:3', MC_PORT: '8199' })).toMatchObject({
      omsUrl: 'http://a:1', simulatorUrl: 'http://b:2', priceServiceUrl: 'http://c:3', missionControlUrl: 'http://127.0.0.1:8199', registryUrl: 'http://localhost:8081', allowedHosts: ['localhost', '127.0.0.1'],
    });
  });
});
