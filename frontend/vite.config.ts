/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The dev server proxies the API, so the browser stays on one origin and needs no CORS.
const backend = process.env.API_PROXY_TARGET ?? 'http://localhost:8080';

export default defineConfig({
  plugins: [react()],
  server: {
    // localhost unless DEV_HOST is set (the Docker container needs 0.0.0.0)
    host: process.env.DEV_HOST ?? 'localhost',
    port: 5173,
    proxy: { '/api': { target: backend, changeOrigin: true } },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['src/test/setup.ts'],
    // The image build runs these tests while other images build: allow for a loaded CPU.
    testTimeout: 15_000,
  },
});
