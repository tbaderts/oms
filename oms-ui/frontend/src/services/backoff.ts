/**
 * How long to wait before try number `attempt` (from 1): `base`, then twice as long each time, up to
 * sixteen times the base. The connection and the live blotters use it (SPEC-0174).
 */
export function backoffDelay(attempt: number, base: number): number {
  return base * 2 ** Math.min(attempt - 1, 4);
}
