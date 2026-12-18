import { defineConfig } from 'vite';

export default defineConfig({
  publicDir: false,
  build: {
    outDir: '../core/lan/build/generated/webAssets/lan-web', emptyOutDir: false, sourcemap: false,
    lib: { entry: 'src/epub-frame/main.ts', name: 'ShenReadEpubFrame', formats: ['iife'], fileName: () => 'reader-frame.js' },
  },
});
