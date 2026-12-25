import { stackFigures } from '../../src/server/run/StackFigures';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

type Result = { metric: Record<string, string>; value: [number, string] }[];
const value = (v: string, metric: Record<string, string> = {}): Result => [{ metric, value: [0, v] }];

describe('StackFigures (SPEC-0144 AC-3)', () => {
  let mimir: StubServer;
  afterEach(async () => mimir?.close());

  const window = { start: 1_000_000, end: 1_120_000 };
  /** Mimir answering with the first entry whose key is part of the query; a number is an HTTP status. */
  async function answers(byQuery: [string, Result | number][]) {
    mimir = await stubHttp((req, res) => {
      const q = new URL(req.url, 'http://x').searchParams.get('query')!;
      const hit = byQuery.find(([k]) => q.includes(k))?.[1] ?? [];
      if (typeof hit === 'number') return json(res, hit, {});
      json(res, 200, { status: 'success', data: { resultType: 'vector', result: hit } });
    });
    return mimir.url;
  }

  const FULL: [string, Result | number][] = [
    ['by (topic) (rate(oms_outbox_publish_count', [...value('10', { topic: 'oms_orders' }), ...value('5', { topic: 'oms_order_executions' })]],
    ['oms_outbox_publish_count', value('15')],
    ['pg_stat_database_xact_commit', value('321.5')],
    ['histogram_quantile(0.5, sum by (le) (rate(oms_limits_account_lock_bucket', value('1.5')],
    ['histogram_quantile(0.99, sum by (le) (rate(oms_limits_account_lock_bucket', value('9')],
    ['histogram_quantile(0.5, sum by (le, topic) (rate(oms_outbox_dwell_bucket', value('20', { topic: 'oms_orders' })],
    ['histogram_quantile(0.99, sum by (le, topic) (rate(oms_outbox_dwell_bucket', value('80', { topic: 'oms_orders' })],
    ['oms_execution_processor_process_count', value('250')],
    ['kafka_consumergroup_lag', value('42')],
  ];

  it('reads every figure', async () => {
    const f = await stackFigures(await answers(FULL), window);
    expect(f).toEqual({
      relayPublishRate: 15,
      relayPublishRateByTopic: { oms_orders: 10, oms_order_executions: 5 },
      dbCommitRate: 321.5,
      accountLockMs: { p50: 1.5, p99: 9 },
      outboxDwellMs: { oms_orders: { p50: 20, p99: 80 } },
      executionsAppliedRate: 250,
      commandLagMax: 42,
    });
    const urls = mimir.requests.map((r) => new URL(r.url, 'http://x'));
    expect(urls.every((u) => u.pathname === '/api/v1/query' && u.searchParams.get('time') === '1120')).toBe(true);
    // The range is the send window: 120 s.
    expect(urls.every((u) => u.searchParams.get('query')!.includes('[120s'))).toBe(true);
    const queries = urls.map((u) => u.searchParams.get('query')).join('\n');
    expect(queries).toContain('service_name="postgres",datname="postgres"');
    expect(queries).toContain('consumergroup="orders-group"');
  });

  it('takes the database and the consumer group from its options', async () => {
    await stackFigures(await answers(FULL), window, { dbName: 'oms', commandGroup: 'g2' });
    const queries = mimir.requests.map((r) => new URL(r.url, 'http://x').searchParams.get('query')).join('\n');
    expect(queries).toContain('datname="oms"');
    expect(queries).toContain('consumergroup="g2"');
  });

  it('an empty result is missing, not 0', async () => {
    const f = await stackFigures(await answers([['oms_execution_processor', value('0')], ['kafka_consumergroup_lag', value('NaN')]]), window);
    expect(f).toEqual({
      relayPublishRate: null,
      relayPublishRateByTopic: null,
      dbCommitRate: null,
      accountLockMs: { p50: null, p99: null },
      outboxDwellMs: null,
      executionsAppliedRate: 0, // a measured 0 stays 0
      commandLagMax: null,
    });
  });

  it('a failed query is missing', async () => {
    const f = await stackFigures(await answers([['pg_stat_database_xact_commit', 500], ...FULL]), window);
    expect(f.dbCommitRate).toBeNull();
    expect(f.relayPublishRate).toBe(15);
    const url = mimir.url;
    await mimir.close();
    expect((await stackFigures(url, window)).relayPublishRate).toBeNull();
  });
});
