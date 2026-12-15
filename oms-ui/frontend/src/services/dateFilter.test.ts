// dateFilter.test.ts - The Filter Builder's relative "Today" filter (SPEC-0132): a local calendar day,
// sent as the instants of its local midnights, and worked out from the clock each time it is sent.
import { FilterCondition } from '../types/types';
import { TODAY_OPERATION, TODAY_VALUE, resolveRelativeFilters, todayBounds } from './dateFilter';

/** Local midnight of a calendar day, as an instant. Zone-independent tests. */
const startOf = (y: number, m: number, d: number) => new Date(y, m - 1, d).toISOString();

describe('todayBounds (SPEC-0132 AC-5)', () => {
  it("is today's and tomorrow's local midnight", () => {
    expect(todayBounds(new Date(2026, 11, 15, 14, 30))).toEqual({ from: startOf(2026, 12, 15), to: startOf(2026, 12, 16) });
  });

  it('crosses month and year ends by calendar day', () => {
    expect(todayBounds(new Date(2026, 11, 31, 23, 59))).toEqual({ from: startOf(2026, 12, 31), to: startOf(2027, 1, 1) });
  });

  it('at local midnight, today starts at that instant', () => {
    expect(todayBounds(new Date(2026, 11, 15, 0, 0)).from).toBe(startOf(2026, 12, 15));
  });
});

describe('todayBounds on a daylight saving day (SPEC-0132 AC-5)', () => {
  const zone = process.env.TZ;
  beforeAll(() => { process.env.TZ = 'Europe/Zurich'; });
  afterAll(() => { if (zone === undefined) delete process.env.TZ; else process.env.TZ = zone; });

  it('a spring-forward day spans 23 hours between its local midnights', () => {
    const { from, to } = todayBounds(new Date(2026, 2, 29, 12, 0));
    expect(from).toBe('2026-03-28T23:00:00.000Z');
    expect(to).toBe('2026-03-29T22:00:00.000Z');
    expect(Date.parse(to) - Date.parse(from)).toBe(23 * 3600 * 1000);
  });

  it('a fall-back day spans 25 hours between its local midnights', () => {
    const { from, to } = todayBounds(new Date(2026, 9, 25, 12, 0));
    expect(Date.parse(to) - Date.parse(from)).toBe(25 * 3600 * 1000);
  });
});

describe('resolveRelativeFilters (SPEC-0132 AC-5)', () => {
  const now = new Date(2026, 11, 15, 9, 0);
  const today: FilterCondition = { field: 'transactTime', operation: TODAY_OPERATION, value: TODAY_VALUE };

  it('replaces Today with the local day bounds and keeps the other filters in order', () => {
    const symbol: FilterCondition = { field: 'symbol', operation: '__like', value: '%AAP%' };
    const side: FilterCondition = { field: 'side', operation: '', value: 'BUY' };
    expect(resolveRelativeFilters([symbol, today, side], now)).toEqual([
      symbol,
      { field: 'transactTime', operation: '__gte', value: startOf(2026, 12, 15) },
      { field: 'transactTime', operation: '__lt', value: startOf(2026, 12, 16) },
      side,
    ]);
  });

  it('leaves filters without Today as they are, in a new array', () => {
    const filters: FilterCondition[] = [{ field: 'symbol', operation: '', value: 'AAPL' }];
    const resolved = resolveRelativeFilters(filters, now);
    expect(resolved).toEqual(filters);
    expect(resolved).not.toBe(filters);
  });

  it('works the day out from the clock when no time is given', () => {
    vi.useFakeTimers();
    try {
      vi.setSystemTime(new Date(2026, 5, 1, 10, 0));
      expect(resolveRelativeFilters([today])[0].value).toBe(startOf(2026, 6, 1));
    } finally {
      vi.useRealTimers();
    }
  });
});
