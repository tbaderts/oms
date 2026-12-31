import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';

const src = resolve(__dirname, '../../src');

/** The highest matching layer wins, so `server/index.ts` comes before the other files of `server/`. */
const LAYERS: { name: string; layer: number; matches: (file: string) => boolean }[] = [
  { name: 'server/index.ts', layer: 5, matches: (f) => f === 'server/index.ts' },
  { name: 'server/api', layer: 4, matches: (f) => f.startsWith('server/api/') },
  { name: 'server/ai', layer: 4, matches: (f) => f.startsWith('server/ai/') },
  { name: 'server/run', layer: 3, matches: (f) => f.startsWith('server/run/') },
  { name: 'server/kafka', layer: 2, matches: (f) => f.startsWith('server/kafka/') },
  { name: 'server/oms', layer: 2, matches: (f) => f.startsWith('server/oms/') },
  { name: 'server', layer: 1, matches: (f) => /^server\/[^/]+$/.test(f) },
  { name: 'shared', layer: 0, matches: (f) => f.startsWith('shared/') },
];

/** Static, dynamic, re-exporting and side-effect imports of a relative path. */
const IMPORT = /(?:\bfrom\s*|\bimport\s*\(\s*|\bimport\s+)['"](\.{1,2}\/[^'"]+)['"]/g;

/** The forbidden imports of one file, as "file imports target". Paths are relative to src/. */
function violations(file: string, source: string): string[] {
  const from = LAYERS.find((l) => l.matches(file));
  return [...source.matchAll(IMPORT)]
    .map((m) => join(dirname(file), m[1]).split(sep).join('/'))
    .filter((target) => {
      if (file.startsWith('ui/')) return !target.startsWith('ui/') && !target.startsWith('shared/');
      const to = LAYERS.find((l) => l.matches(target.replace(/\.js$/, '.ts')));
      if (!from || !to) return true;
      return to.name !== from.name && to.layer >= from.layer;
    })
    .map((target) => `${file} imports ${target}`);
}

describe('Layers (SPEC-0196 AC-7)', () => {
  it('layers import downwards only', () => {
    const files = (readdirSync(src, { recursive: true }) as string[]).filter((f) => /\.tsx?$/.test(f)).map((f) => relative(src, join(src, f)).split(sep).join('/'));
    expect(files).toContain('server/run/RunEngine.ts');
    expect(files.flatMap((f) => violations(f, readFileSync(join(src, f), 'utf8')))).toEqual([]);
  });

  it('names a forbidden import', () => {
    expect(violations('server/run/RunEngine.ts', "import { x } from '../api/routes.js';\nimport { y } from '../oms/OmsClient.js';")).toEqual(['server/run/RunEngine.ts imports server/api/routes.js']);
    expect(violations('server/ai/tools.ts', "import {\n  x,\n} from '../api/routes.js';")).toEqual(['server/ai/tools.ts imports server/api/routes.js']);
    expect(violations('server/kafka/EventConsumer.ts', "export * from '../oms/OmsClient.js';")).toHaveLength(1);
    expect(violations('server/config.ts', "const m = await import('./index.js');")).toHaveLength(1);
    expect(violations('shared/types.ts', "import '../server/clock.js';")).toHaveLength(1);
    expect(violations('ui/App.tsx', "import { a } from '../server/config';\nimport { b } from '../shared/types';\nimport { c } from './api';")).toEqual(['ui/App.tsx imports server/config']);
  });
});
