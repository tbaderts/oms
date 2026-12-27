// filterUtils.ts - Filter helpers that the History and the Live blotter share.
import { FilterCondition } from '../types/types';

const isGiven = (value: unknown): boolean => value !== undefined && value !== null && value !== '';

/** Whether a condition is complete enough to apply (SPEC-0170): a range needs only one of its bounds. */
export function hasValue(operation: string, value: unknown, value2?: unknown): boolean {
  return isGiven(value) || (operation === '__between' && isGiven(value2));
}

/**
 * Whether two filters are the same (SPEC-0171): the same rules in the same order. An upper bound that is not
 * given is the same as an empty one.
 */
export function sameFilters(a: FilterCondition[], b: FilterCondition[]): boolean {
  return a.length === b.length && a.every((rule, i) =>
    rule.field === b[i].field
    && rule.operation === b[i].operation
    && rule.value === b[i].value
    && (rule.value2 ?? '') === (b[i].value2 ?? ''));
}
