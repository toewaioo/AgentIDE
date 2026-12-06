import { defineConfig } from 'vite'

// AgentIDE editor frontend build.
// Output goes straight into the Android assets directory so the
// WebView loads the editor from local files only — never a CDN.
// Monaco is bundled as ESM (monaco-editor 0.58.0 ships ESM natively;
// the old AMD loader is NOT used).
export default defineConfig({
  base: './',
  build: {
    outDir: '../app/src/main/assets/editor',
    emptyOutDir: true,
    target: 'es2022',
    sourcemap: false,
    rollupOptions: {
      output: {
        // Keep Monaco workers as separate chunks; the WebView loads
        // them from the same local asset directory.
        manualChunks: {
          monaco: ['monaco-editor'],
          xterm: ['@xterm/xterm'],
        },
      },
    },
  },
  worker: {
    format: 'es',
  },
})
