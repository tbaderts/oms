// savedBlotterState.test.ts - The stored form of a blotter's state (SPEC-0171)
import { fromStored, toStored } from './savedBlotterState';
import { BlotterStateSnapshot, FilterCondition } from '../types/types';

const state = (filters: FilterCondition[]): BlotterStateSnapshot => ({
  filters,
  visibleColumns: ['orderId', 'price'],
  sortModel: [{ colId: 'price', sort: 'desc' }],
  pageSize: 100,
  currentPage: 2,
});

/** The state after it was written as text and read again. */
const saved = (snapshot: BlotterStateSnapshot) => fromStored(JSON.parse(JSON.stringify(toStored(snapshot))));

// AC-1
describe('saving a filter', () => {
  const every: FilterCondition[] = [
    { field: 'side', operation: '', value: 'BUY' },
    { field: 'symbol', operation: '__like', value: 'IN' },
    { field: 'orderQty', operation: '__gt', value: '1' },
    { field: 'orderQty', operation: '__gte', value: '2' },
    { field: 'orderQty', operation: '__lt', value: '9' },
    { field: 'orderQty', operation: '__lte', value: '8' },
    { field: 'price', operation: '__between', value: '30', value2: '50' },
    { field: 'cumQty', operation: '__between', value: '5' },
    { field: 'leavesQty', operation: '__between', value: '', value2: '70' },
    { field: 'transactTime', operation: '__today', value: 'today' },
    { field: 'state', operation: '__in', value: 'NEW,LIVE' },
  ];

  it('every rule comes back as it was saved', () => {
    expect(saved(state(every))).toEqual(state(every));
  });

  // SPEC-0175 AC-6
  it('keeps a list of values', () => {
    const list = [{ field: 'state', operation: '__in', value: 'NEW,LIVE' }];
    expect(saved(state(list))?.filters).toEqual(list);
  });

  // AC-2
  it('two rules on one field and operator are both kept', () => {
    const both = [
      { field: 'symbol', operation: '__like', value: 'A' },
      { field: 'symbol', operation: '__like', value: 'B' },
    ];
    expect(saved(state(both))?.filters).toEqual(both);
  });

  it('an older oms-ui finds no filter, and its columns', () => {
    expect(toStored(state(every))).toMatchObject({ filters: {}, visibleColumns: ['orderId', 'price'] });
  });
});

// AC-4: text as SPEC-0170's version and older ones wrote it, not produced by this code.
describe('reading the old form', () => {
  const old = (filters: string) => fromStored(JSON.parse(
    `{"filters":${filters},"visibleColumns":["orderId"],"sortModel":[],"pageSize":250,"currentPage":3}`));

  it('reads the old form', () => {
    expect(old('{"symbol__like":"IN","side":"BUY","orderQty__gte":"100","transactTime__today":"today"}')).toEqual({
      filters: [
        { field: 'symbol', operation: '__like', value: 'IN' },
        { field: 'side', operation: '', value: 'BUY' },
        { field: 'orderQty', operation: '__gte', value: '100' },
        { field: 'transactTime', operation: '__today', value: 'today' },
      ],
      visibleColumns: ['orderId'],
      sortModel: [],
      pageSize: 250,
      currentPage: 3,
    });
  });

  it('an old range keeps its lower bound', () => {
    expect(old('{"price__between":"30"}')?.filters).toEqual([{ field: 'price', operation: '__between', value: '30' }]);
  });

  it('an old condition without a value is left out', () => {
    expect(old('{"price__between":"","side":"BUY"}')?.filters).toEqual([{ field: 'side', operation: '', value: 'BUY' }]);
  });
});

// AC-5
describe('damaged state', () => {
  const good = { field: 'side', operation: '', value: 'BUY' };
  const columns = { visibleColumns: ['orderId'], sortModel: [], pageSize: 100, currentPage: 1 };

  it.each([
    ['a list that is text', { filters: {}, filterRules: 'side' }],
    ['a list that is null', { filters: { side: 'BUY' }, filterRules: null }],
    ['an entry that is null', { filters: {}, filterRules: [good, null] }],
    ['an entry without a field', { filters: {}, filterRules: [good, { operation: '', value: 'BUY' }] }],
    ['an entry whose operation is a number', { filters: {}, filterRules: [good, { field: 'side', operation: 1, value: 'BUY' }] }],
    ['an entry without a value', { filters: {}, filterRules: [good, { field: 'side', operation: '' }] }],
    ['an entry with an empty value', { filters: {}, filterRules: [good, { field: 'side', operation: '', value: '' }] }],
    ['an entry whose value is an object', { filters: {}, filterRules: [good, { field: 'side', operation: '', value: {} }] }],
    ['a range whose upper bound is a list', { filters: {}, filterRules: [good, { field: 'price', operation: '__between', value: '3', value2: ['5'] }] }],
    ['an old condition whose value is an object', { filters: { side: 'BUY', symbol__like: {} } }],
    ['no filter at all', {}],
    ['an old filter that is a list', { filters: [good] }],
    ['an old filter that is text', { filters: 'side' }],
    ['an old filter that is null', { filters: null }],
  ])('%s: no filter, and the columns stay', (_name, stored) => {
    expect(fromStored({ ...stored, ...columns })).toEqual({ filters: [], ...columns });
  });

  it('each other part that cannot be read is empty, and the filter stays', () => {
    const raw = { filters: {}, filterRules: [good], visibleColumns: ['orderId', 7], sortModel: 'price', pageSize: '100', currentPage: null };
    expect(fromStored(raw)).toEqual({ filters: [good], visibleColumns: [], sortModel: [], pageSize: 0, currentPage: 0 });
  });

  it.each([
    [[null]],
    [[{}]],
    [['price']],
    [[{ colId: 7, sort: 'asc' }]],
    [[{ colId: 'price', sort: 'up' }]],
    [[{ colId: 'price', sort: 'asc' }, null]],
  ])('the sort %j is empty, and the filter stays', sortModel => {
    expect(fromStored({ ...columns, filters: {}, filterRules: [good], sortModel })).toEqual({ ...columns, filters: [good] });
  });

  it.each([[null], ['text'], [5], [[]]])('%j is no state', raw => {
    expect(fromStored(raw)).toBeNull();
  });
});
