// @vitest-environment node
// SPEC-0110 AC-1: bundle-size.js finds the main entry of the Vite build through build/index.html.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { mainEntry } = require('./bundle-size.js');
const script = path.join(path.dirname(fileURLToPath(import.meta.url)), 'bundle-size.js');

const tempDir = () => fs.mkdtempSync(path.join(os.tmpdir(), 'bundle-size-'));

describe('bundle-size.js', () => {
  it('finds the main entry from index.html', () => {
    const dir = tempDir();
    fs.mkdirSync(path.join(dir, 'assets'));
    fs.writeFileSync(
      path.join(dir, 'index.html'),
      '<html><head>' +
        '<script type="module" crossorigin src="/assets/index-AbC123.js"></script>' +
        '<link rel="stylesheet" crossorigin href="/assets/index-XyZ.css">' +
        '</head><body><div id="root"></div></body></html>',
    );
    fs.writeFileSync(path.join(dir, 'assets', 'index-AbC123.js'), 'console.log("x");'.repeat(100));

    expect(mainEntry(dir)).toBe(path.join(dir, 'assets', 'index-AbC123.js'));

    const run = spawnSync(process.execPath, [script, dir], { encoding: 'utf8' });
    expect(run.status).toBe(0);
    expect(run.stdout).toMatch(/index-AbC123\.js: [\d.]+ kB raw, [\d.]+ kB gzipped/);
  });

  it('fails naming index.html when there is no build', () => {
    const dir = tempDir();
    expect(mainEntry(dir)).toBeNull();

    const run = spawnSync(process.execPath, [script, dir], { encoding: 'utf8' });
    expect(run.status).toBe(1);
    expect(run.stderr).toContain(`No main entry script in ${path.join(dir, 'index.html')}`);
    expect(run.stderr).toContain('run npm run build first');
  });
});
