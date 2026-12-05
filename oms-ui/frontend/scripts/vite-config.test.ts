// @vitest-environment node
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { loadConfigFromFile } from 'vite';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

describe('vite.config.mts', () => {
  it('dev server listens on 3000 and proxies /api to oms-core', async () => {
    const loaded = await loadConfigFromFile(
      { command: 'serve', mode: 'development' },
      path.join(root, 'vite.config.mts'),
      root,
    );
    expect(loaded).not.toBeNull();
    const server = loaded!.config.server!;
    expect(server.port).toBe(3000);
    expect(server.strictPort).toBe(true);
    const api = server.proxy!['/api'];
    expect(typeof api === 'string' ? api : api.target).toBe('http://localhost:8090');
  });

  it('builds into build/ so Gradle copyReactBuild and bundle-size.js find it', async () => {
    const loaded = await loadConfigFromFile(
      { command: 'build', mode: 'production' },
      path.join(root, 'vite.config.mts'),
      root,
    );
    expect(loaded!.config.build!.outDir).toBe('build');
  });
});
