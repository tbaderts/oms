#!/usr/bin/env node
// bundle-size.js - Prints the raw and gzipped size of the main JavaScript entry of the last
// `npm run build` (SPEC-0060 AC-7; Vite build since SPEC-0110).
// Usage: npm run build && node scripts/bundle-size.js [buildDir]
// The main entry is the module script that build/index.html loads (assets/index-<hash>.js).
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

/** The absolute path of the main entry script referenced by <buildDir>/index.html, or null. */
function mainEntry(buildDir) {
  const indexHtml = path.join(buildDir, 'index.html');
  if (!fs.existsSync(indexHtml)) return null;
  const html = fs.readFileSync(indexHtml, 'utf8');
  const tag = html.match(/<script\b[^>]*\btype="module"[^>]*>/);
  const src = tag && tag[0].match(/\bsrc="\/?([^"]+\.js)"/);
  return src ? path.join(buildDir, ...src[1].split('/')) : null;
}

if (require.main === module) {
  const buildDir = path.resolve(process.argv[2] || path.join(__dirname, '..', 'build'));
  const main = mainEntry(buildDir);
  if (!main || !fs.existsSync(main)) {
    console.error(`No main entry script in ${path.join(buildDir, 'index.html')}; run npm run build first.`);
    process.exit(1);
  }
  const raw = fs.readFileSync(main);
  const gzipped = zlib.gzipSync(raw, { level: 9 }).length;
  console.log(
    `${path.relative(buildDir, main).split(path.sep).join('/')}: ${(raw.length / 1024).toFixed(1)} kB raw, ${(gzipped / 1024).toFixed(1)} kB gzipped`,
  );
}

module.exports = { mainEntry };
