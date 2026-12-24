// After the build: the list of files the service worker keeps for offline use (the text recognition and the extra
// tables of the PDF reader only once they are needed).
import { readdir, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'

const dist = fileURLToPath(new URL('../dist/', import.meta.url))
const all = (await readdir(dist, { recursive: true, withFileTypes: true })).filter((f) => f.isFile()).map((f) => `${f.parentPath}/${f.name}`.replaceAll('//', '/').slice(dist.length))
const files = all.filter((f) => /^(assets|bergamot)\//.test(f) || /^(icon.*|manifest\.webmanifest)$/.test(f))
await writeFile(dist + 'files.json', JSON.stringify(files.sort()))
console.log(files.length, 'files for offline use')
