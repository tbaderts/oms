// SPEC-0128 (review finding 6): the live stream is the shared connection at the configured URL.
import { RSocketStreamingService } from './RSocketStreamingService';

const mockGetConfig = vi.fn();
vi.mock('./ConfigService', () => ({
  ConfigService: { getConfig: () => mockGetConfig() },
  DEFAULT_STREAMING_URL: 'ws://default/stream',
}));
vi.mock('./RSocketStreamingService', () => ({
  RSocketStreamingService: { getInstance: vi.fn((config: unknown) => ({ config })) },
}));

// setupTests.ts replaces the module for every test; this one tests the real one.
const real = () => vi.importActual<typeof import('./liveStream')>('./liveStream');

describe('getLiveStream (SPEC-0128)', () => {
  beforeEach(() => {
    vi.mocked(RSocketStreamingService.getInstance).mockClear();
  });

  it('uses the configured streaming URL', async () => {
    mockGetConfig.mockResolvedValue({ streamingUrl: 'ws://configured/stream' });
    const stream = await (await real()).getLiveStream();
    expect(RSocketStreamingService.getInstance).toHaveBeenCalledWith({ wsUrl: 'ws://configured/stream' });
    expect(stream).toEqual({ config: { wsUrl: 'ws://configured/stream' } });
  });

  it('falls back to the default URL without a configured one or without the config', async () => {
    mockGetConfig.mockResolvedValue({});
    await (await real()).getLiveStream();
    mockGetConfig.mockRejectedValue(new Error('down'));
    await (await real()).getLiveStream();
    expect(vi.mocked(RSocketStreamingService.getInstance).mock.calls).toEqual([
      [{ wsUrl: 'ws://default/stream' }], [{ wsUrl: 'ws://default/stream' }],
    ]);
  });
});
