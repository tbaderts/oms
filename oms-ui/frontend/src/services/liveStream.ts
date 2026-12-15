// liveStream.ts - The stream the detail dialogs listen to (SPEC-0128): the blotters' shared RSocket
// connection, at the URL the backend configures. Tests replace this module (setupTests.ts).
import { ConfigService, DEFAULT_STREAMING_URL } from './ConfigService';
import { RSocketStreamingService } from './RSocketStreamingService';

/** What a live dialog needs from the stream. */
export type LiveStream = Pick<RSocketStreamingService,
  | 'addConnectionStateListener'
  | 'removeConnectionStateListener'
  | 'getConnectionState'
  | 'connect'
  | 'subscribeToOrders'
  | 'subscribeToExecutions'>;

/** The shared streaming connection, created at the configured URL if no blotter created it yet. */
export async function getLiveStream(): Promise<LiveStream> {
  let wsUrl = DEFAULT_STREAMING_URL;
  try {
    const config = await ConfigService.getConfig();
    wsUrl = config.streamingUrl || DEFAULT_STREAMING_URL;
  } catch {
    // the default URL, as the streaming blotter does
  }
  return RSocketStreamingService.getInstance({ wsUrl });
}
