import type { Figure, OrderSample } from '../../shared/types.js';

/** Slowest first by the given figure; orders that never reached it go last. Unsorted keeps seq order. */
export function sortSamples(samples: OrderSample[], figure?: Figure): OrderSample[] {
  if (!figure) return samples;
  return [...samples].sort((a, b) => (b.figures[figure] ?? -Infinity) - (a.figures[figure] ?? -Infinity));
}
