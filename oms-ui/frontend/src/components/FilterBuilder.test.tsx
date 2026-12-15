import React from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import FilterBuilder from './FilterBuilder';

vi.mock('../services/MetamodelService', () => {
  const mockMeta = {
    name: 'Order', displayName: 'Orders', primaryKey: 'id', defaultColumns: ['orderId'],
    fields: [
      { name: 'orderId', displayName: 'Order Id', type: 'string', required: false, filterable: true, sortable: true },
      { name: 'symbol', displayName: 'Symbol', type: 'string', required: false, filterable: true, sortable: true },
      {
        name: 'side', displayName: 'Side', type: 'enum', required: false, filterable: true, sortable: true,
        enumValues: [{ value: 'BUY', label: 'Buy' }, { value: 'SELL', label: 'Sell' }],
      },
      { name: 'transactTime', displayName: 'Transact Time', type: 'date', required: false, filterable: true, sortable: true },
    ],
  };
  return {
    MetamodelService: {
      getInstance: () => ({ getMetamodel: () => mockMeta, getFilterableFields: () => mockMeta.fields }),
    },
  };
});

// SPEC-0059 AC-6: Escape closes the dialog; other keys do not.
describe('FilterBuilder keyboard (SPEC-0059)', () => {
  it('Escape closes', () => {
    const onClose = vi.fn();
    render(<FilterBuilder domainObject="Order" currentFilters={[]} onApply={() => undefined} onClose={onClose} />);
    expect(screen.getByRole('dialog').getAttribute('aria-modal')).toBe('true');
    fireEvent.keyDown(document, { key: 'x' });
    expect(onClose).not.toHaveBeenCalled();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});

// SPEC-0132: a relative Today operator on date fields, with no value to enter.
describe('FilterBuilder Today (SPEC-0132)', () => {
  const today = { field: 'transactTime', operation: '__today', value: 'today' };
  const operatorLabels = () =>
    Array.from((screen.getByLabelText('Operator') as HTMLSelectElement).options).map(o => o.textContent);
  const pickField = (name: string) => fireEvent.change(screen.getByLabelText('Field'), { target: { value: name } });

  // AC-4
  it('offers Today only for date fields', () => {
    render(<FilterBuilder domainObject="Order" currentFilters={[]} onApply={() => undefined} onClose={() => undefined} />);
    pickField('transactTime');
    expect(operatorLabels()).toContain('Today');
    pickField('symbol');
    expect(operatorLabels()).not.toContain('Today');
    pickField('side');
    expect(operatorLabels()).not.toContain('Today');
  });

  // AC-4
  it('a Today rule has no value input and counts as active', () => {
    const onApply = vi.fn();
    render(<FilterBuilder domainObject="Order" currentFilters={[]} onApply={onApply} onClose={() => undefined} />);
    pickField('transactTime');
    expect(screen.getByLabelText('Value')).not.toBeNull();
    fireEvent.change(screen.getByLabelText('Operator'), { target: { value: '__today' } });

    expect(screen.queryByLabelText('Value')).toBeNull();
    expect(screen.queryByLabelText('Value 2')).toBeNull();
    expect(screen.getByText('1 active')).not.toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    expect(onApply).toHaveBeenCalledWith([{ ...today, value2: undefined }]);
  });

  it('leaving Today for another operator asks for a value again', () => {
    render(<FilterBuilder domainObject="Order" currentFilters={[today]} onApply={() => undefined} onClose={() => undefined} />);
    fireEvent.change(screen.getByLabelText('Operator'), { target: { value: '__gte' } });
    expect((screen.getByLabelText('Value') as HTMLInputElement).value).toBe('');
    expect(screen.getByText('0 active')).not.toBeNull();
  });

  // AC-7
  it('reopens a Today filter as the Today operator', () => {
    render(<FilterBuilder domainObject="Order" currentFilters={[today]} onApply={() => undefined} onClose={() => undefined} />);
    expect((screen.getByLabelText('Field') as HTMLSelectElement).value).toBe('transactTime');
    const operator = screen.getByLabelText('Operator') as HTMLSelectElement;
    expect(operator.value).toBe('__today');
    expect(operator.selectedOptions[0].textContent).toBe('Today');
    expect(screen.queryByLabelText('Value')).toBeNull();
    expect(screen.getByText('1 active')).not.toBeNull();
  });
});
