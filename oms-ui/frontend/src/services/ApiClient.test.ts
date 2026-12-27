// SPEC-0097 AC-7: every API call carries the access token; a 401 starts a new sign-in, once.
import axios from 'axios';
import { ApiClient } from './ApiClient';

const auth = vi.hoisted(() => ({
  getAccessToken: vi.fn(async () => 'access-1' as string | null),
  signInAgain: vi.fn(async () => undefined),
}));

vi.mock('./AuthService', () => ({ AuthService: { getInstance: () => auth } }));

/** A client whose requests are answered by the adapter instead of the network. */
function clientAnswering(status: number, seen: Array<Record<string, unknown>>): ApiClient {
  const client = new ApiClient({ baseURL: 'http://oms-core' });
  const instance = (client as unknown as { axiosInstance: ReturnType<typeof axios.create> }).axiosInstance;
  instance.defaults.adapter = async config => {
    seen.push({ ...config.headers });
    if (status >= 400) {
      const error = new axios.AxiosError('failed', String(status), config, null, {
        status, statusText: '', headers: {}, config, data: {},
      } as never);
      throw error;
    }
    return { data: { ok: true }, status, statusText: 'OK', headers: {}, config };
  };
  return client;
}

describe('ApiClient (SPEC-0097)', () => {
  beforeEach(() => {
    auth.getAccessToken.mockClear();
    auth.signInAgain.mockClear();
    vi.spyOn(console, 'error').mockImplementation(() => {});
  });
  afterEach(() => vi.restoreAllMocks());

  it('sendsTheAccessToken', async () => {
    const seen: Array<Record<string, unknown>> = [];
    const client = clientAnswering(200, seen);

    expect(await client.get('/api/query/search')).toEqual({ ok: true });

    expect(seen[0].Authorization).toBe('Bearer access-1');
    expect(auth.signInAgain).not.toHaveBeenCalled();
  });

  it('sendsNoAuthorizationWithoutAToken', async () => {
    auth.getAccessToken.mockResolvedValueOnce(null);
    const seen: Array<Record<string, unknown>> = [];
    await clientAnswering(200, seen).get('/api/query/search');
    expect(seen[0].Authorization).toBeUndefined();
  });

  // SPEC-0170 AC-3: the query API reads a repeated parameter, not axios' `name[]`.
  it('sendsAListAsARepeatedParameter', async () => {
    const client = new ApiClient({ baseURL: 'http://oms-core' });
    const instance = (client as unknown as { axiosInstance: ReturnType<typeof axios.create> }).axiosInstance;
    let url = '';
    instance.defaults.adapter = async config => {
      url = axios.getUri(config);
      return { data: null, status: 200, statusText: 'OK', headers: {}, config };
    };

    await client.get('/api/query/search', { params: { symbol__like: ['A+B', '50%'], page: 0 } });

    expect(new URL(url).searchParams.getAll('symbol__like')).toEqual(['A+B', '50%']);
    expect(new URL(url).searchParams.get('page')).toBe('0');
  });

  it('signsInAgainOnce401', async () => {
    const seen: Array<Record<string, unknown>> = [];
    const client = clientAnswering(401, seen);

    const results = await Promise.allSettled([
      client.get('/api/query/search'),
      client.get('/api/query/executions/search'),
    ]);

    expect(results.every(r => r.status === 'rejected')).toBe(true);
    // AuthService.signInAgain itself redirects only on its first call of a burst (AuthService.test).
    expect(auth.signInAgain).toHaveBeenCalled();
  });

  it('doesNotSignInAgainOnOtherErrors', async () => {
    await expect(clientAnswering(500, []).get('/api/query/search')).rejects.toBeTruthy();
    expect(auth.signInAgain).not.toHaveBeenCalled();
  });
});
