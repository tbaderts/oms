import { loadConfig, type AppConfig } from '../../../src/server/config';

/** Where the suite finds the stack: Mission Control's own settings and the services only the suite calls. */
export interface StackConfig extends Pick<AppConfig, 'kafkaBrokers' | 'registryUrl' | 'topics' | 'allowedHosts'> {
  omsUrl: string;
  simulatorUrl: string;
  priceServiceUrl: string;
  missionControlUrl: string;
  /** Where oms-core puts the commands it cannot apply. */
  deadLetterTopic: string;
}

export function loadStackConfig(env: NodeJS.ProcessEnv = process.env): StackConfig {
  const { kafkaBrokers, registryUrl, topics, allowedHosts, port } = loadConfig(env);
  return {
    kafkaBrokers,
    registryUrl,
    topics,
    allowedHosts,
    omsUrl: env.MC_OMS_URL || 'http://localhost:8090',
    simulatorUrl: env.MC_SIMULATOR_URL || 'http://localhost:8094',
    priceServiceUrl: env.MC_PRICE_SERVICE_URL || 'http://localhost:8098',
    missionControlUrl: `http://127.0.0.1:${port}`,
    deadLetterTopic: env.MC_DEAD_LETTER_TOPIC || 'commands.oms-core.DLT',
  };
}
