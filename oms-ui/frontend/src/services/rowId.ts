// rowId.ts - Row identity for the blotters (SPEC-0041)
import { DomainObjectType } from '../types/types';

/**
 * The business key of a blotter row, used as the AG Grid row id and as the key of the streaming
 * blotter's row map, in REST and streaming mode alike.
 *
 * - Order: `orderId` (the surrogate `id` only as a fallback).
 * - Execution: `orderId` + `execId`. A venue's execId is unique per order only, so it cannot
 *   identify a fill on its own.
 */
export function rowIdOf(domainObject: DomainObjectType, row: any): string {
  if (domainObject === 'Execution') {
    return `${row.orderId}|${row.execId}`;
  }
  return row.orderId ?? String(row.id);
}

/**
 * The version of a streamed row (SPEC-0173): of two states of one row, the higher is the newer. Undefined
 * when the row says none.
 *
 * - Order: `eventId`, the version of the order's last event.
 * - Execution: `orderVersion`, the version of the order event that applied the fill or took it off.
 */
export function rowVersionOf(domainObject: DomainObjectType, row: any): number | undefined {
  return (domainObject === 'Execution' ? row.orderVersion : row.eventId) ?? undefined;
}
