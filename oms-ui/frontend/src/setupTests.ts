import '@testing-library/jest-dom/vitest';

// @testing-library's waitFor advances fake timers only when it sees a global `jest` with
// advanceTimersByTime (it was written for Jest). Give it one backed by Vitest's fake timers, so tests
// that call vi.useFakeTimers() and then waitFor behave as they did under Jest (SPEC-0110).
(globalThis as unknown as { jest: { advanceTimersByTime: (ms: number) => void } }).jest = {
  advanceTimersByTime: (ms: number) => {
    vi.advanceTimersByTime(ms);
  },
};

// Detail dialogs listen to the stream (SPEC-0128). No test opens a real connection: every test gets
// the fake, idle until a test drives it, and fresh for each test.
vi.mock('./services/liveStream', async () => {
  const { fakeLiveStream } = await import('./testing/fakeLiveStream');
  return { getLiveStream: async () => fakeLiveStream };
});

beforeEach(async () => {
  const { fakeLiveStream } = await import('./testing/fakeLiveStream');
  fakeLiveStream.reset();
});
