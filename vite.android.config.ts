import { resolve } from 'node:path';
import { defineConfig } from 'vite';

/** The reader page that the Android app serves to its WebView. */
export default defineConfig({
  root: resolve(__dirname, 'src/android-reader'),
  base: '',
  build: {
    outDir: resolve(__dirname, 'android/app/build/generated/reader'),
    emptyOutDir: true,
    sourcemap: false,
    target: 'es2022',
  },
});
