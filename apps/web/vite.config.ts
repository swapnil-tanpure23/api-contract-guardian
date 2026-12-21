/// <reference types="vitest/config" />
import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig(({ mode }) => {
  // Optional overrides (env vars or .env.local): WEB_PORT, API_PROXY_TARGET.
  const env = loadEnv(mode, '.', ['WEB_', 'API_']);
  return {
    plugins: [react()],
    server: {
      port: Number(env.WEB_PORT ?? 5173),
      // Same-origin in development: the backend is proxied, so no CORS or credentials in the browser.
      proxy: { '/api': env.API_PROXY_TARGET ?? 'http://localhost:8080' },
    },
    test: {
      environment: 'jsdom',
      globals: true,
      setupFiles: ['./src/test/setup.ts'],
    },
  };
});
