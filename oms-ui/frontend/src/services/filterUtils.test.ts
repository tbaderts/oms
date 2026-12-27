// filterUtils.test.ts - Tests for the filter helpers both blotters use
import { FilterCondition } from '../types/types';
import { sameFilters } from './filterUtils';

// SPEC-0056: a blotter shown again compares its filter with the saved one. SPEC-0171: rule by rule, so that
// it sees every change the other blotter made, and no change where there is none.
describe('sameFilters', () => {
  const range = (value: unknown, value2?: unknown): FilterCondition[] =>
    [{ field: 'avgPx', operation: '__between', value, value2 }];
  const like = (value: string): FilterCondition => ({ field: 'orderId', operation: '__like', value });

  it('an unchanged filter is the same', () => {
    expect(sameFilters([], [])).toBe(true);
    expect(sameFilters(range('10', '20'), range('10', '20'))).toBe(true);
    expect(sameFilters([like('A'), like('B')], [like('A'), like('B')])).toBe(true);
  });

  it('sees a changed field, operation or value, and one rule more', () => {
    expect(sameFilters([like('A')], [like('B')])).toBe(false);
    expect(sameFilters([like('A')], [{ ...like('A'), field: 'symbol' }])).toBe(false);
    expect(sameFilters([like('A')], [{ ...like('A'), operation: '' }])).toBe(false);
    expect(sameFilters([like('A')], [like('A'), like('B')])).toBe(false);
    expect(sameFilters([like('A'), like('B')], [like('A')])).toBe(false);
  });

  it('sees a changed upper bound', () => {
    expect(sameFilters(range('10', '20'), range('10', '30'))).toBe(false);
    expect(sameFilters(range('10', '20'), range('10'))).toBe(false);
  });

  it('an absent and an empty upper bound are the same', () => {
    expect(sameFilters(range('10'), range('10', ''))).toBe(true);
    expect(sameFilters(range('10', null), range('10', undefined))).toBe(true);
  });

  it('rules in another order are a change', () => {
    expect(sameFilters([like('A'), like('B')], [like('B'), like('A')])).toBe(false);
  });
});
