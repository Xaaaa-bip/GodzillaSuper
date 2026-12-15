import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';
import path from 'node:path';

export default defineConfig({
  plugins: [vue()],
  base: '/',
  build: {
    outDir: path.resolve(__dirname, '../src/data/web'),
    emptyOutDir: true,
    sourcemap: false,
    chunkSizeWarningLimit: 3500
  },
  server: {
    port: 5173,
    proxy: {
      '/api': { target: 'http://127.0.0.1:8088', changeOrigin: true },
      '/ws': { target: 'ws://127.0.0.1:8088', ws: true }
    }
  }
});
