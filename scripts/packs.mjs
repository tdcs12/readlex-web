// Downloads the dictionaries of ReadLex into public/packs/ (they are served next to the app: the files of a GitHub
// release cannot be read by web pages). Already downloaded ones are kept.
//   node scripts/packs.mjs [id…]      only these dictionaries
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdir, readFile, stat, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'

const FROM = 'https://github.com/meszarosatilla-hue/readlex-dictionaries/releases/download/packs/'
const dir = fileURLToPath(new URL('../public/packs/', import.meta.url))
const only = process.argv.slice(2)

async function get(file, tries = 4) {
  for (let i = 1; ; i++) {
    try {
      const r = await fetch(FROM + file)
      if (!r.ok) throw new Error(`HTTP ${r.status}`)
      return Buffer.from(await r.arrayBuffer())
    } catch (e) {
      if (i === tries) throw new Error(`${file}: ${e.message}`)
      await new Promise((ok) => setTimeout(ok, 2000 * i))
    }
  }
}
const sha = (b) => createHash('sha256').update(b).digest('hex')

await mkdir(dir, { recursive: true })
const index = JSON.parse(await get('index.json'))
if (only.length) index.packs = index.packs.filter((p) => only.includes(p.id))
const todo = [...index.packs]
let bytes = 0
await Promise.all(
  Array.from({ length: 6 }, async () => {
    for (let p = todo.pop(); p; p = todo.pop()) {
      const file = p.file ?? p.id + '.rld'
      let data = await readFile(dir + file).catch(() => null)
      if (!data || sha(data) !== p.sha256) {
        data = await get(file)
        if (sha(data) !== p.sha256) throw new Error(`${file}: wrong checksum`)
        await writeFile(dir + file, data)
      }
      bytes += data.length
    }
  }),
)
await writeFile(dir + 'index.json', JSON.stringify(index))

// the language data of the text recognition, from its npm packages
const ocr = fileURLToPath(new URL('../public/ocr/', import.meta.url))
await mkdir(ocr, { recursive: true })
await Promise.all(
  ['eng', 'hun', 'deu', 'fra', 'spa', 'ita', 'por', 'nld', 'pol', 'ces', 'slk', 'ron', 'rus', 'lat'].map(async (l) => {
    const file = `${l}.traineddata.gz`
    if ((await stat(ocr + file).catch(() => null))?.size) return
    const r = await fetch(`https://registry.npmjs.org/@tesseract.js-data/${l}/-/${l}-1.0.0.tgz`)
    if (!r.ok) throw new Error(`${l}: HTTP ${r.status}`)
    const data = execFileSync('tar', ['-xzOf', '-', `package/4.0.0_best_int/${file}`], { input: Buffer.from(await r.arrayBuffer()), maxBuffer: 1e8 })
    await writeFile(ocr + file, data)
  }),
)
console.log(`${index.packs.length} dictionaries, ${Math.round(bytes / 1e6)} MB`)
