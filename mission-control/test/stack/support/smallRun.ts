import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { systemClock } from '../../../src/server/clock';
import { KafkaEventSource } from '../../../src/server/kafka/EventConsumer';
import { roleTokens } from '../../../src/server/oms/ClientCredentialsTokens';
import { OmsClient } from '../../../src/server/oms/OmsClient';
import { RunEngine } from '../../../src/server/run/RunEngine';
import { RunStore } from '../../../src/server/run/RunStore';
import type { RunSummary } from '../../../src/shared/types';
import { loadStackConfig } from './stackConfig';

/** A load run of Mission Control that is no load: 20 orders of 1, one a second (SPEC-0202 D5). Returns once it sends. */
export async function startSmallRun(): Promise<{ finished: Promise<RunSummary> }> {
  const { kafkaBrokers: brokers, registryUrl, topics, omsUrl } = loadStackConfig();
  const tokens = roleTokens(process.env);
  const dir = await mkdtemp(join(tmpdir(), 'stack-run-'));
  const store = new RunStore(dir);
  const engine = new RunEngine({
    clock: systemClock,
    store,
    topics,
    eventSource: () => new KafkaEventSource({ brokers, registryUrl, topics: [topics.orders, topics.executions] }),
    client: (url, timeoutMs) => new OmsClient(url, { timeoutMs, tokens }),
    preflight: async () => null, // the suite has checked the stack
  });
  const template = { account: 'ACC-SMOKE', orderQty: 1 };
  const { runId } = await engine.start({ omsBaseUrl: omsUrl, rate: 1, durationSec: 20, completionTimeoutSec: 120, requestTimeoutMs: 15_000, template });
  const finished = engine.idle().then(async () => {
    const run = (await store.get(runId)) ?? engine.failedRun(runId);
    await rm(dir, { recursive: true, force: true });
    if (!run) throw new Error(`run ${runId} left no result`);
    return run.summary;
  });
  finished.catch(() => {}); // awaited by the scenario, unless that fails first
  return { finished };
}
