// Copies what the app loads at run time from the packages into public/: the translator, the fonts and tables of the
// PDF reader and the text recognition.
import { cp, mkdir, rm } from 'node:fs/promises'
import { dirname } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('..', import.meta.url))
const copy = async (from, to) => {
  await mkdir(dirname(root + 'public/' + to), { recursive: true })
  await cp(root + 'node_modules/' + from, root + 'public/' + to, { recursive: true })
}
for (const d of ['bergamot', 'pdfjs', 'tesseract']) await rm(root + 'public/' + d, { recursive: true, force: true })
for (const f of ['translator-worker.js', 'bergamot-translator-worker.js', 'bergamot-translator-worker.wasm']) await copy('@browsermt/bergamot-translator/worker/' + f, 'bergamot/' + f)
for (const d of ['cmaps', 'standard_fonts', 'wasm']) await copy('pdfjs-dist/' + d, 'pdfjs/' + d)
await copy('tesseract.js/dist/worker.min.js', 'tesseract/worker.min.js')
for (const f of ['tesseract-core-lstm', 'tesseract-core-simd-lstm', 'tesseract-core-relaxedsimd-lstm']) await copy(`tesseract.js-core/${f}.wasm.js`, `tesseract/core/${f}.wasm.js`)
