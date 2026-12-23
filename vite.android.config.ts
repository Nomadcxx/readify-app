import { resolve } from 'node:path';
import { build, defineConfig, type Plugin } from 'vite';

/** One self-contained script, because the app runs it inside other sites' pages. */
function captureScript(): Plugin {
  const entry = resolve(__dirname, 'src/android-reader/capture.ts');
  return {
    name: 'readify-capture-script',
    async generateBundle() {
      const built = await build({
        configFile: false,
        logLevel: 'warn',
        build: {
          write: false,
          target: 'es2022',
          lib: { entry, formats: ['iife'], name: 'ReadifyCapture' },
        },
      });
      const [{ output }] = built as Extract<typeof built, unknown[]>;
      this.emitFile({ type: 'asset', fileName: 'capture.js', source: output[0].code });
    },
  };
}

/** The reader page that the Android app serves to its WebView. */
export default defineConfig({
  root: resolve(__dirname, 'src/android-reader'),
  base: '',
  plugins: [captureScript()],
  build: {
    outDir: resolve(__dirname, 'android/app/build/generated/reader'),
    emptyOutDir: true,
    sourcemap: false,
    target: 'es2022',
  },
});
