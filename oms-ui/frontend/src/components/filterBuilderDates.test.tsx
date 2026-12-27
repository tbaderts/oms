// filterBuilderDates.test.tsx - Date rules in the Filter Builder, in one time zone (SPEC-0171 AC-7)
import React from 'react';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { FilterCondition } from '../types/types';
import FilterBuilder from './FilterBuilder';

vi.mock('../services/MetamodelService', () => {
  const fields = [{ name: 'transactTime', displayName: 'Transact Time', type: 'date', required: false, filterable: true, sortable: true }];
  return { MetamodelService: { getInstance: () => ({ getFilterableFields: () => fields }) } };
});

const zone = process.env.TZ;
beforeAll(() => { process.env.TZ = 'Europe/Zurich'; });
afterAll(() => {
  if (zone === undefined) delete process.env.TZ;
  else process.env.TZ = zone;
});

const between = (value: string, value2?: string): FilterCondition => ({ field: 'transactTime', operation: '__between', value, value2 });
const input = (label: string) => screen.getByLabelText(label) as HTMLInputElement;

/** Opens the Filter Builder with a rule, lets the test edit it, and returns what Apply gives. */
const applied = (rule: FilterCondition, edit: () => void = () => undefined): FilterCondition[] => {
  const onApply = vi.fn();
  render(<FilterBuilder domainObject="Order" currentFilters={[rule]} onApply={onApply} onClose={() => undefined} />);
  edit();
  fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
  cleanup();
  return onApply.mock.calls[0][0];
};

describe('a reopened date rule', () => {
  it('a reopened date rule shows its local time', () => {
    render(<FilterBuilder domainObject="Order" currentFilters={[between('2026-12-27T08:30:00.000Z', '2026-07-01T08:30:00.000Z')]}
      onApply={() => undefined} onClose={() => undefined} />);
    expect(input('Value').value).toBe('2026-12-27T09:30');
    expect(input('Value 2').value).toBe('2026-07-01T10:30');
  });

  it('shows the times on either side of the hour left out in spring', () => {
    applied(between('2026-03-29T00:59:00.000Z', '2026-03-29T01:00:00.000Z'), () => {
      expect(input('Value').value).toBe('2026-03-29T01:59');
      expect(input('Value 2').value).toBe('2026-03-29T03:00');
    });
  });

  it('applied without a change it is the same filter', () => {
    // 02:30 comes twice on 2026-10-25: 00:30Z and 01:30Z. The second one stays the second one.
    for (const rule of [
      between('2026-10-25T00:30:00.000Z', '2026-10-25T01:30:00.000Z'),
      between('2026-10-25T01:30:00.000Z', '2026-12-27T08:30:15.250Z'),
      between('2026-12-27T08:30:00.000Z'),
      between('', '2026-12-27T08:30:00.000Z'),
      // Either side of the hour that is left out on 2026-03-29: 01:59 and 03:00.
      between('2026-03-29T00:59:00.000Z', '2026-03-29T01:00:00.000Z'),
      { ...between('2026-10-25T01:30:00.000Z'), operation: '__gte' },
    ]) {
      expect(applied(rule)).toEqual([rule]);
    }
  });

  it('a changed bound is converted, and the other one keeps its instant', () => {
    const rule = between('2026-10-25T01:30:00.000Z', '2026-10-26T12:00:00.000Z');
    expect(applied(rule, () => fireEvent.change(input('Value 2'), { target: { value: '2026-10-27T10:00' } })))
      .toEqual([between('2026-10-25T01:30:00.000Z', '2026-10-27T09:00:00.000Z')]);
  });

  it('a date that cannot be read stays in its input, and in the filter', () => {
    // The browser takes a year of five digits, and the filter keeps it as typed.
    const rule = between('12026-12-27T09:30', '22026-12-27T09:30');
    expect(applied(rule, () => {
      expect(input('Value').value).toBe('12026-12-27T09:30');
      expect(input('Value 2').value).toBe('22026-12-27T09:30');
    })).toEqual([rule]);
  });

  it('a year of two digits is shown, to be corrected', () => {
    const [rule] = applied(between('2026-03-01T07:00:00.000Z'),
      () => fireEvent.change(input('Value'), { target: { value: '0025-03-01T08:00' } }));
    expect(applied(rule, () => expect(input('Value').value).toBe('0025-03-01T08:00'))).toEqual([rule]);
  });
});
