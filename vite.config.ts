import preact from '@preact/preset-vite'
import { defineConfig } from 'vite'
import pkg from './package.json' with { type: 'json' }

export default defineConfig({
  base: './', // works in any folder: GitHub Pages serves it under /readlex-web/
  plugins: [preact()],
  define: { __VERSION__: JSON.stringify(pkg.version) },
  worker: { format: 'es' },
  // iPhones from iOS 16.4 on
  build: { target: ['safari16.4', 'chrome109', 'firefox115'], chunkSizeWarningLimit: 1500 },
})
