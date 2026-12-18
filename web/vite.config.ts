import { defineConfig } from 'vite';

export default defineConfig({
  build: {
    outDir: '../core/lan/build/generated/webAssets/lan-web',
    emptyOutDir: true,
    sourcemap: false,
  },
});
