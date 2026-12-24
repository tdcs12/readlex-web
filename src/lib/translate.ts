/**
 * Sentence translation on the device: Bergamot (the engine of Firefox) with Mozilla's open models. Every language pair
 * goes through English; a model (15–25 MB) is downloaded once and kept.
 */
import { signal } from '@preact/signals'
import { download } from './dicts'
import { idb } from './idb'

const INDEX = 'https://storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data/db/models.json'

interface Entry {
  architecture: string
  releaseStatus: string | null
  files: Record<string, { path: string; uncompressedSize?: number }>
}
interface Index {
  baseUrl: string
  models: Record<string, Entry[]>
}
interface Model {
  model: Blob
  shortlist: Blob
  vocabs: Blob[]
}

/** Languages with models to and from English. */
const LANGS = ['en', 'hu', 'de', 'fr', 'es', 'it', 'pt', 'nl', 'pl', 'cs', 'sk', 'ro', 'ru']
export const translates = (l: string) => LANGS.includes(l)

/** Pairs whose models are kept ("en-hu"). */
export const models = signal<string[]>([])
/** Share of the model being downloaded, or null. */
export const modelProgress = signal<number | null>(null)

export async function loadModels() {
  models.value = (await idb.keys('models')).map(String)
}

/** The models needed from one language to another: directly, or through English. */
function route(from: string, to: string): string[] {
  if (from === 'en' || to === 'en') return [`${from}-${to}`]
  return [`${from}-en`, `en-${to}`]
}
export const modelsReady = (from: string, to: string) => route(from, to).every((p) => models.value.includes(p))

async function unzip(d: ArrayBuffer): Promise<Blob> {
  const b = new Uint8Array(d, 0, 2)
  if (b[0] !== 0x1f || b[1] !== 0x8b) return new Blob([d])
  return new Response(new Blob([d]).stream().pipeThrough(new DecompressionStream('gzip'))).blob()
}

let index: Promise<Index> | null = null
async function fetchModel(pair: string): Promise<Model> {
  index ??= fetch(INDEX).then((r) => {
    if (!r.ok) throw new Error('HTTP ' + r.status)
    return r.json()
  })
  let db: Index
  try {
    db = await index
  } catch (e) {
    index = null
    throw e
  }
  const list = db.models[pair] ?? []
  const released = list.filter((e) => e.releaseStatus?.startsWith('Release'))
  // "base-memory" translates best at a size a phone can hold
  const best = (l: Entry[]) => l.find((e) => e.architecture === 'base-memory') ?? l.find((e) => e.architecture === 'tiny')
  const e = best(released) ?? best(list)
  if (!e) throw new Error('no model ' + pair)
  const get = async (k: string, onP: (p: number) => void = () => {}) =>
    unzip(await download(`${db.baseUrl}/${e.files[k].path}`, (e.files[k].uncompressedSize ?? 0) * 0.73, onP))
  modelProgress.value = 0
  try {
    const [model, shortlist, vocabs] = await Promise.all([
      get('model', (p) => (modelProgress.value = p)),
      get('lexicalShortlist'),
      e.files.vocab ? get('vocab').then((v) => [v]) : Promise.all([get('srcVocab'), get('trgVocab')]),
    ])
    return { model, shortlist, vocabs }
  } finally {
    modelProgress.value = null
  }
}

/** Downloads the models of a language pair that are not kept yet. */
export async function downloadModels(from: string, to: string) {
  for (const pair of route(from, to)) {
    if (models.value.includes(pair)) continue
    await idb.put('models', pair, await fetchModel(pair))
    await loadModels()
  }
}

export async function deleteModels() {
  for (const m of models.value) await idb.del('models', m)
  stop()
  await loadModels()
}

// ------------------------------------------------------------------ the engine's worker

let worker: Worker | null = null
let inEngine = new Set<string>()
let next = 0
const waiting = new Map<number, { ok: (r: unknown) => void; fail: (e: Error) => void }>()

function stop() {
  worker?.terminate()
  worker = null
  inEngine = new Set()
  for (const w of waiting.values()) w.fail(new Error('stopped'))
  waiting.clear()
}

function send(name: string, args: unknown[]): Promise<unknown> {
  const id = ++next
  return new Promise((ok, fail) => {
    waiting.set(id, { ok, fail })
    worker!.postMessage({ id, name, args })
  })
}

let ready: Promise<unknown> = Promise.resolve()
async function call(name: string, ...args: unknown[]): Promise<unknown> {
  if (!worker) {
    worker = new Worker(new URL('bergamot/translator-worker.js', document.baseURI))
    worker.onmessage = (e) => {
      const w = waiting.get(e.data.id)
      waiting.delete(e.data.id)
      e.data.error ? w?.fail(new Error(e.data.error.message)) : w?.ok(e.data.result)
    }
    worker.onerror = stop
    ready = send('initialize', [{ cacheSize: 0 }])
  }
  // the engine answers only once it has started
  await ready
  return send(name, args)
}

let queue: Promise<unknown> = Promise.resolve()
let idle: ReturnType<typeof setTimeout> | undefined

/** Translates a text; downloads the models first when needed. Null on failure. */
export function translate(text: string, from: string, to: string): Promise<string | null> {
  if (from === to) return Promise.resolve(text)
  const job = queue.then(async () => {
    clearTimeout(idle)
    try {
      if (!translates(from) || !translates(to)) return null
      await downloadModels(from, to)
      const pairs = route(from, to)
      // two models in memory at most (a phone has little)
      if ([...inEngine].some((p) => !pairs.includes(p)) && inEngine.size + pairs.length > 2) stop()
      for (const p of pairs) {
        if (inEngine.has(p)) continue
        const m = (await idb.get<Model>('models', p))!
        const [f, t] = p.split('-')
        await call('loadTranslationModel', { from: f, to: t }, {
          model: await m.model.arrayBuffer(),
          shortlist: await m.shortlist.arrayBuffer(),
          vocabs: await Promise.all(m.vocabs.map((v) => v.arrayBuffer())),
        })
        inEngine.add(p)
      }
      const paragraphs = text.split('\n')
      const r = (await call('translate', {
        models: pairs.map((p) => ({ from: p.split('-')[0], to: p.split('-')[1] })),
        texts: paragraphs.map((x) => ({ text: x.replace(/\s+/g, ' ').trim(), html: false, qualityScores: false })),
      })) as { target: { text: string } }[]
      return r
        .map((x, i) => {
          const o = x.target.text
          return /^\P{L}*\p{Lu}/u.test(paragraphs[i]) ? o.replace(/\p{L}/u, (c) => c.toUpperCase()) : o
        })
        .join('\n')
    } catch (e) {
      console.error('translate', e)
      return null
    } finally {
      // the engine takes 150 MB: freed when not used for a while
      idle = setTimeout(stop, 3 * 60_000)
    }
  })
  queue = job
  return job
}
