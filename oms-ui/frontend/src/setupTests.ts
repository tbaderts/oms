import '@testing-library/jest-dom/vitest';

// @testing-library's waitFor advances fake timers only when it sees a global `jest` with
// advanceTimersByTime (it was written for Jest). Give it one backed by Vitest's fake timers, so tests
// that call vi.useFakeTimers() and then waitFor behave as they did under Jest (SPEC-0110).
(globalThis as unknown as { jest: { advanceTimersByTime: (ms: number) => void } }).jest = {
  advanceTimersByTime: (ms: number) => {
    vi.advanceTimersByTime(ms);
  },
};
