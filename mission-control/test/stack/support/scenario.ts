import { randomBytes } from 'node:crypto';
import { test } from 'vitest';
import { checkKafka, KafkaEventSource } from '../../../src/server/kafka/EventConsumer';
import { roleTokens } from '../../../src/server/oms/ClientCredentialsTokens';
import { OmsClient } from '../../../src/server/oms/OmsClient';
import { OrderRecords } from './OrderRecords';
import { readQuote } from './preflight';
import { runScenario, type ScenarioRun, type Stack } from './ScenarioRun';
import { StackFaults } from './StackFaults';
import { loadStackConfig } from './stackConfig';
import { instructVenue } from './VenueControl';

declare module 'vitest' {
  interface TaskMeta {
    /** The orders a scenario created, for the JSON report. */
    orders?: string[];
  }
}

interface OpenStack {
  stack: Stack;
  close(): Promise<void>;
}

/** The function that declares a scenario on the stack that `open` connects to, once for all files. */
export function scenariosOn(open: () => Promise<OpenStack>) {
  const it = test.extend<{ stack: Stack }>({
    stack: [
      async ({}, use) => {
        const { stack, close } = await open();
        await use(stack);
        await close();
      },
      { scope: 'worker' },
    ],
  });
  return (name: string, body: (s: ScenarioRun) => Promise<void>) =>
    it(name, ({ stack, task }) =>
      runScenario(stack, name, async (s) => {
        try {
          await body(s);
        } finally {
          task.meta.orders = s.orders.map((o) => o.orderId);
        }
      }),
    );
}

/** A scenario against the running stack. How to write one: oms-knowledge-base/delivery/testing.md. */
export const scenario = scenariosOn(async () => {
  const config = loadStackConfig();
  // Random, so that a run never meets the orders of another.
  const runId = randomBytes(5).toString('hex');
  const records = new OrderRecords(`stack-${runId}`, config.topics, config.deadLetterTopic);
  const quote = await readQuote(config.priceServiceUrl);
  const kafka = new KafkaEventSource({ brokers: config.kafkaBrokers, registryUrl: config.registryUrl, topics: [config.topics.orders, config.topics.executions, config.deadLetterTopic] });
  const oms = new OmsClient(config.omsUrl, { timeoutMs: 15_000, connections: 4, tokens: roleTokens(process.env) });
  let orders = 0;
  await kafka.start(`mission-control-stack-${runId}`, (record) => records.add(record));
  const stack: Stack = {
    oms,
    faults: new StackFaults({ ...config, brokerProblem: () => checkKafka(config.kafkaBrokers) }),
    instruct: (instruction) => instructVenue(config.simulatorUrl, instruction),
    records,
    quote,
    newClOrdId: () => `stack-${runId}-${++orders}`,
    decodeErrors: () => kafka.decodeErrors,
    limitMs: 30_000,
    warn: (text) => console.warn(text),
  };
  return { stack, close: async () => void (await Promise.all([kafka.stop(), oms.close()])) };
});
