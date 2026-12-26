import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { defineConfig, type Plugin } from 'vite'

/** Writes sw.js with the list of files to keep for offline use. */
const offline = (): Plugin => ({
  name: 'offline',
  apply: 'build',
  generateBundle(_, bundle) {
    const built = Object.keys(bundle)
      .filter((f) => f !== 'index.html' && !f.includes('latin-ext'))
      .map((f) => '/' + f)
    const files = ['/', '/look.js', '/icon.svg', '/icon-192.png', '/manifest.webmanifest', ...built]
    const source = readFileSync('src/sw.js', 'utf8')
    const id = createHash('sha256')
      .update(
        source +
          JSON.stringify(Object.keys(bundle)) +
          readFileSync('index.html', 'utf8') +
          readFileSync('public/look.js', 'utf8'),
      )
      .digest('hex')
      .slice(0, 12)
    this.emitFile({
      type: 'asset',
      fileName: 'sw.js',
      source: source.replace('__CACHE__', id).replace('__FILES__', JSON.stringify(files)),
    })
  },
})

export default defineConfig({
  plugins: [offline()],
  build: { outDir: '../server/web/dist', emptyOutDir: true, target: 'es2022' },
  server: { proxy: { '/api': 'http://127.0.0.1:8080' } },
})
