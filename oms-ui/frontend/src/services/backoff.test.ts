import { backoffDelay } from './backoff';

// SPEC-0174 AC-1
describe('backoffDelay', () => {
  it('doubles up to sixteen times', () => {
    expect([1, 2, 3, 4, 5, 6, 100].map(attempt => backoffDelay(attempt, 3000)))
      .toEqual([3000, 6000, 12000, 24000, 48000, 48000, 48000]);
  });
});
