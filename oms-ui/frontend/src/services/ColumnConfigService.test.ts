import { ColumnConfigService } from './ColumnConfigService';
import IdCell from '../components/IdCell';
import EnumCellRenderer from '../components/EnumCellRenderer';

const mockField = (name: string, type: string, extra: object = {}) => ({ name, displayName: name, type, required: false, width: 150, ...extra });
const mockFields = [
  mockField('execId', 'string'),
  mockField('orderId', 'string'),
  mockField('symbol', 'string'),
  mockField('execType', 'string'),
  mockField('side', 'enum', { enumValues: [{ value: 'BUY', label: 'Buy' }] }),
  mockField('lastPx', 'number', { width: 100 }),
  mockField('avgPx', 'number', { width: 100 }),
  mockField('lastQty', 'number', { width: 100 }),
  mockField('transactTime', 'date'),
  mockField('manual', 'boolean'),
  mockField('notices', 'notices', { displayName: 'Notices', sortable: false }),
];

vi.mock('./MetamodelService', () => ({
  MetamodelService: {
    getInstance: () => ({
      getMetamodel: () => ({ name: 'Execution', displayName: 'Executions', fields: mockFields, defaultColumns: mockFields.map(f => f.name), primaryKey: 'id' }),
    }),
  },
}));

const columns = () => ColumnConfigService.getInstance().getAllColumnConfig('Execution');
const col = (name: string) => columns().find(c => c.field === name)!;
const format = (name: string, value: unknown) => (col(name).valueFormatter as any)({ value });

describe('ColumnConfigService (SPEC-0059)', () => {
  test('right-aligns number columns only', () => {
    for (const name of ['lastPx', 'avgPx', 'lastQty']) expect(col(name).type).toBe('rightAligned');
    for (const name of ['execId', 'symbol', 'side', 'transactTime', 'execType']) expect(col(name).type).toBeUndefined();
  });

  test('uses the price and quantity formatters', () => {
    expect(format('lastPx', 170)).toBe('170.00');
    expect(format('avgPx', 86.96)).toBe('86.96');
    expect(format('lastQty', 1000)).toBe('1,000');
    expect(format('lastQty', null)).toBe('');
  });

  test('labels execType and shows it as a badge', () => {
    expect(format('execType', 'F')).toBe('Trade');
    expect(format('execType', 'Z')).toBe('Z');
    expect(col('execType').cellRenderer).toBe(EnumCellRenderer);
  });

  test('id columns are at least 220 px and use IdCell', () => {
    for (const name of ['execId', 'orderId']) {
      expect(col(name).width).toBeGreaterThanOrEqual(220);
      expect(col(name).minWidth).toBeGreaterThanOrEqual(220);
      expect(col(name).cellRenderer).toBe(IdCell);
    }
    expect(col('symbol').cellRenderer).toBeUndefined();
  });
});

describe('ColumnConfigService (SPEC-0060)', () => {
  test('boolean columns show Yes/No', () => {
    expect(format('manual', true)).toBe('Yes');
    expect(format('manual', false)).toBe('No');
  });
});

// SPEC-0132 AC-1: AG Grid Community filters only the rows the grid holds, so the blotters have no
// column filters; Filters (the Filter Builder) is applied by the query API and the stream.
describe('ColumnConfigService filters (SPEC-0132)', () => {
  test('no blotter column has a filter (SPEC-0132)', () => {
    for (const domainObject of ['Order', 'Execution'] as const) {
      const all = ColumnConfigService.getInstance().getAllColumnConfig(domainObject);
      // Every kind of field: ids, text, the FIX execType, enums, numbers, dates, booleans, notices.
      expect(all.map(c => c.field)).toEqual(mockFields.map(f => f.name));
      for (const c of all) {
        expect(c.filter).toBe(false);
        expect(c.filterParams).toBeUndefined();
        expect(c.filterValueGetter).toBeUndefined();
      }
    }
  });
});

describe('ColumnConfigService notices (SPEC-0094)', () => {
  // AC-8: the Notices column shows the latest notice's text and is neither sorted nor filtered.
  test('notices column shows the latest notice text', () => {
    const notices = col('notices');
    expect(notices.headerName).toBe('Notices');
    expect(notices.sortable).toBe(false);
    expect(notices.filter).toBe(false);
    const first = { type: 'CANCEL_REJECT', severity: 'WARNING', text: 'Too late to cancel', time: '2026-12-04T09:00:00Z' };
    const latest = { type: 'CANCEL_REJECT', severity: 'WARNING', text: 'Still too late', time: '2026-12-04T10:00:00Z' };
    expect(format('notices', [first, latest])).toBe('Still too late');
    expect(format('notices', [])).toBe('');
    expect(format('notices', null)).toBe('');
    expect(format('notices', undefined)).toBe('');
  });
});

describe('ColumnConfigService (SPEC-0068)', () => {
  // AC-5: a saved layout may name a field the metamodel no longer offers (dayAvgPx was offered
  // before SPEC-0068); that column is skipped and the others still show.
  test('skips a saved column that is no longer offered', () => {
    let saved: ReturnType<ColumnConfigService['getColumnConfig']> = [];
    expect(() => {
      saved = ColumnConfigService.getInstance().getColumnConfig('Execution', ['dayAvgPx', 'lastQty']);
    }).not.toThrow();
    expect(saved.map(c => c.field)).toEqual(['lastQty']);
  });
});
