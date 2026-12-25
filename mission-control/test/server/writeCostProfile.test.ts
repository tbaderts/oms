import { createReadStream } from 'node:fs';
import { resolve } from 'node:path';
import { createInterface } from 'node:readline';
// @ts-expect-error a plain script, without type declarations
import { countSamples, costs } from '../../scripts/write-cost-profile.mjs';
// @ts-expect-error a plain script, without type declarations
import { fillTransactions, parseLog, pgbenchScript, verdict } from '../../scripts/write-cost-db.mjs';

describe('SPEC-0144 AC-7: the serialization profile', () => {
  const lines = () => createInterface({ input: createReadStream(resolve(__dirname, '../fixtures/jfr-execution-samples.txt')) });

  it('counts the samples per serialization', async () => {
    // 14 recorded samples: 10 in a fill, 2 in another command, 2 outside the dispatcher.
    expect(await countSamples(lines())).toEqual({ samples: 14, fill: 10, remember: 2, toJson: 3, encode: 1 });
  });

  it('gives ms per fill and the share of a fill per method, and their sum', () => {
    const rows = costs({ samples: 14, fill: 10, remember: 2, toJson: 3, encode: 1 }, { periodMs: 10, fills: 20, fillMs: 10 });
    expect(rows.map((r: { name: string }) => r.name)).toEqual(['LoadedOrders.remember', 'LoadedOrders.toJson (outside remember)', 'OrderSnapshotCodec.encode', 'all serializations']);
    expect(rows.map((r: { msPerFill: number }) => r.msPerFill)).toEqual([1, 1.5, 0.5, 3]);
    expect(rows.map((r: { share: number }) => r.share)).toEqual([0.1, 0.15, 0.05, 0.3]);
  });
});

describe('SPEC-0144 AC-7: the statement capture', () => {
  const at = (pid: number, text: string) => `2026-12-24 18:35:43.767 UTC [${pid}] ${text}`;
  const log = [
    at(7, 'LOG:  duration: 0.028 ms  statement: BEGIN'),
    at(7, 'LOG:  duration: 0.100 ms  parse S_10: select x from orders where order_id=$1'),
    at(7, 'LOG:  duration: 0.100 ms  bind S_10: select x from orders where order_id=$1'),
    at(8, 'LOG:  duration: 0.028 ms  statement: BEGIN'),
    at(7, 'LOG:  duration: 0.041 ms  execute S_10: select x'),
    '\tfrom orders where order_id=$1',
    at(7, "DETAIL:  parameters: $1 = 'O1'"),
    at(8, 'LOG:  duration: 0.041 ms  execute S_10: select 1'),
    at(7, 'LOG:  duration: 0.100 ms  execute S_14: insert into executions (note,qty,text) values ($1,$2,$3)'),
    at(7, "DETAIL:  parameters: $1 = 'it''s, $9 = ''x''', $2 = '100', $3 = NULL"),
    at(8, 'LOG:  duration: 3.1 ms  execute S_1: COMMIT'),
    at(7, 'LOG:  duration: 3.1 ms  execute S_1: COMMIT'),
  ].join('\n');

  it('finds the transactions that insert an execution, with their parameters', () => {
    const fills = fillTransactions(parseLog(log));
    expect(fills).toEqual([
      [
        { sql: 'select x from orders where order_id=$1', params: ['O1'] },
        { sql: 'insert into executions (note,qty,text) values ($1,$2,$3)', params: ["it's, $9 = 'x'", '100', null] },
      ],
    ]);
  });

  it('writes the statements as a pgbench script, one by one or in a pipeline', () => {
    const [fill] = fillTransactions(parseLog(log));
    const { script, variables } = pgbenchScript(fill, { pipeline: true });
    expect(script.split('\n')).toEqual([
      '\\startpipeline',
      'BEGIN;',
      'select x from orders where order_id=:s0p1;',
      'insert into executions (note,qty,text) values (:s1p1,:s1p2,NULL);',
      'ROLLBACK;',
      '\\endpipeline',
      '',
    ]);
    expect(variables).toEqual({ s0p1: 'O1', s1p1: "it's, $9 = 'x'", s1p2: '100' });
    expect(pgbenchScript(fill, { pipeline: false }).script).not.toContain('pipeline');
  });

  it('calls for a change from 5% of a fill on', () => {
    expect(verdict(0.05)).toBe('change');
    expect(verdict(0.0499)).toBe('leave');
  });
});
