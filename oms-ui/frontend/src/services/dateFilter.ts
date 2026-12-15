// dateFilter.ts - The Filter Builder's relative "Today" filter on a date field (SPEC-0132).
//
// Today is the browser's local calendar day, the zone the blotters display times in
// (DateTimeService.formatForDisplay). The backends compare ISO-8601 instants (the query API's
// __gte/__lt, the stream's GTE/LT), so a day is sent as the instants of its local midnights: from
// today 00:00 local up to, not including, tomorrow 00:00 local.
//
// A Today filter stays relative everywhere in the UI (state, saved state, Filter Builder, filter
// count). Its bounds are worked out only where filters leave the UI, OMSApiService.buildQueryParams
// and RSocketStreamingService.convertToStreamFilter, from the clock at that moment. So a saved Today
// means the day it is sent, and every reload or resubscribe takes the current day.
import { FilterCondition } from '../types/types';

/** The Filter Builder's relative "Today" operator on a date field. */
export const TODAY_OPERATION = '__today';

/** The value a Today condition carries, so it is not dropped as a condition without a value. */
export const TODAY_VALUE = 'today';

/** Local midnight of `day` plus `days`, as an instant. The Date constructor handles month ends and DST. */
function startOf(day: Date, days = 0): string {
  return new Date(day.getFullYear(), day.getMonth(), day.getDate() + days).toISOString();
}

/** Today's local midnight and tomorrow's, as ISO-8601 instants. A DST day is 23 or 25 hours long. */
export function todayBounds(now: Date = new Date()): { from: string; to: string } {
  return { from: startOf(now), to: startOf(now, 1) };
}

/**
 * Replaces each Today condition with field__gte <today's local midnight> and field__lt <tomorrow's>,
 * worked out from `now`. Other conditions pass through unchanged and keep their order. Returns a new array.
 */
export function resolveRelativeFilters(filters: FilterCondition[], now: Date = new Date()): FilterCondition[] {
  return filters.flatMap((filter): FilterCondition[] => {
    if (filter.operation !== TODAY_OPERATION) return [filter];
    const { from, to } = todayBounds(now);
    return [
      { field: filter.field, operation: '__gte', value: from },
      { field: filter.field, operation: '__lt', value: to },
    ];
  });
}
