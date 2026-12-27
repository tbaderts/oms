// savedBlotterState.ts - The form in which a blotter's state is kept in the browser (SPEC-0171).
//
// The filter is stored as the list of its rules, under `filterRules`. `filters`, which held a map from
// `field + operation` to one value until SPEC-0171, stays as an empty map: an older oms-ui then opens
// without a filter and keeps the columns.
import { BlotterStateSnapshot, FilterCondition } from '../types/types';
import { hasValue } from './filterUtils';

type Json = Record<string, unknown>;

const isObject = (value: unknown): value is Json =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

/** Whether this can be the value of a rule. One that is not given can: `hasValue` says whether that is enough. */
const isPlain = (value: unknown): boolean =>
  value === undefined || value === null || ['string', 'number', 'boolean'].includes(typeof value);

const isSort = (entry: unknown): boolean =>
  isObject(entry) && typeof entry.colId === 'string' && (entry.sort === 'asc' || entry.sort === 'desc');

export function toStored(state: BlotterStateSnapshot): Json {
  return {
    ...state,
    filters: {},
    filterRules: state.filters.map(({ field, operation, value, value2 }) => (
      value2 === undefined ? { field, operation, value } : { field, operation, value, value2 })),
  };
}

/**
 * Reads a stored state of either form. Each part that cannot be read is empty; a filter is read as a whole
 * or not at all, because a part of it would show rows that the user had filtered out.
 *
 * @returns null when it is no state at all
 */
export function fromStored(raw: unknown): BlotterStateSnapshot | null {
  if (!isObject(raw)) return null;
  const { visibleColumns, sortModel, pageSize, currentPage } = raw;
  return {
    filters: 'filterRules' in raw ? readRules(raw.filterRules) : readOldFilters(raw.filters),
    visibleColumns: Array.isArray(visibleColumns) && visibleColumns.every(c => typeof c === 'string') ? visibleColumns : [],
    sortModel: Array.isArray(sortModel) && sortModel.every(isSort) ? sortModel : [],
    pageSize: typeof pageSize === 'number' ? pageSize : 0,
    currentPage: typeof currentPage === 'number' ? currentPage : 0,
  };
}

function readRules(rules: unknown): FilterCondition[] {
  const isRule = (rule: unknown): rule is FilterCondition =>
    isObject(rule) && typeof rule.field === 'string' && typeof rule.operation === 'string'
    && isPlain(rule.value) && isPlain(rule.value2) && hasValue(rule.operation, rule.value, rule.value2);
  return Array.isArray(rules) && rules.every(isRule) ? rules : [];
}

/** The form before SPEC-0171, one entry per `field + operation`. It had no place for a range's upper bound. */
function readOldFilters(filters: unknown): FilterCondition[] {
  if (!isObject(filters) || !Object.values(filters).every(isPlain)) return [];
  return Object.entries(filters).flatMap(([key, value]) => {
    const [, field, operation = ''] = key.match(/^(.+?)(__\w+)?$/) ?? [];
    return field && hasValue(operation, value) ? [{ field, operation, value }] : [];
  });
}
