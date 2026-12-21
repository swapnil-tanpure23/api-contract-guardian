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
      // Sign-in routes are proxied too, so the session cookie stays first-party on the dashboard's origin.
      // changeOrigin must stay false: the backend then sees the dashboard's Host, so requests are
      // same-origin and the OAuth callback URL points back at the dashboard (as in production
      // behind one reverse proxy).
      proxy: Object.fromEntries(
        ['/api', '/oauth2', '/login/oauth2'].map((path) => [
          path,
          { target: env.API_PROXY_TARGET ?? 'http://localhost:8080', changeOrigin: false },
        ]),
      ),
    },
    test: {
      environment: 'jsdom',
      globals: true,
      setupFiles: ['./src/test/setup.ts'],
    },
  };
});
