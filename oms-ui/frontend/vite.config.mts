// Vite build, dev server and Vitest configuration for oms-ui (SPEC-0110, replaces react-scripts).
import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  base: '/',
  // rsocket needs the npm "buffer" package in the browser, not Node's built-in module.
  resolve: { alias: { buffer: 'buffer/' } },
  server: {
    port: 3000,
    strictPort: true,
    proxy: { '/api': { target: 'http://localhost:8090', changeOrigin: true } },
  },
  // build/ is where Gradle's copyReactBuild and scripts/bundle-size.js look.
  build: { outDir: 'build', emptyOutDir: true, sourcemap: true },
  test: {
    globals: true,
    environment: 'jsdom',
    setupFiles: ['src/setupTests.ts'],
    include: ['src/**/*.test.{js,jsx,ts,tsx}', 'scripts/**/*.test.{js,ts}', 'e2e/**/*.test.ts'],
    mockReset: true, // CRA's Jest preset had resetMocks: true
    css: false,
  },
});
