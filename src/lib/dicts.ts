/** Downloads, keeps and opens the dictionaries (the packs of readlex-dictionaries, served next to the app). */
import { signal } from '@preact/signals'
import { core } from './core'
import { Dict, type Pack } from './dict'
import { t } from './i18n'
import { idb } from './idb'
import { prefs } from './prefs'
import { Rld } from './rld'

export interface PackInfo {
  id: string
  name: string
  type: string
  from: string
  to: string
  rank: number
  size: number
  entries: number
  sha256: string
  file: string
  source: string
  license: string
  version: string
  date: string
  /** Imported by the user (StarDict). */
  user: boolean
}
interface StoredPack {
  blob: Blob
  sha256: string
}

function info(m: Record<string, unknown>, size?: number): PackInfo {
  const s = (k: string) => String(m[k] ?? '')
  return {
    id: s('id'), name: s('name'), type: s('type'), from: s('from'), to: s('to'), rank: Number(m.rank ?? 50) || 50,
    size: size ?? (Number(m.size) || 0), entries: Number(m.entries) || 0, sha256: s('sha256'), file: s('file') || s('id') + '.rld',
    source: s('source'), license: s('license'), version: s('version'), date: s('date'), user: s('user') === '1',
  }
}

const BASE = () => new URL('packs/', document.baseURI).href

class Dicts {
  /** What can be downloaded. */
  readonly available = signal<PackInfo[]>([])
  readonly installed = signal<PackInfo[]>([])
  /** id → share downloaded. */
  readonly progress = signal<ReadonlyMap<string, number>>(new Map())
  /** Null while loading, then whether the list could be downloaded. */
  readonly indexOk = signal<boolean | null>(null)
  /** Incremented when the set of usable dictionaries changes. */
  readonly version = signal(0)
  private open = new Map<string, { rld: Rld; info: PackInfo; sha256: string }>()
  private dict = new Dict([])
  private ready!: () => void
  /** Lookups wait until the installed dictionaries are open. */
  private loaded = new Promise<void>((ok) => (this.ready = ok))

  async load() {
    try {
      const saved = await idb.get<string>('kv', 'packs-index')
      if (saved) this.parse(saved)
      for (const id of await idb.keys('packs')) await this.add(String(id), (await idb.get<StoredPack>('packs', String(id)))!).catch((e) => console.error(id, e))
      this.changed()
    } finally {
      this.ready()
    }
  }

  private async add(id: string, p: StoredPack) {
    const rld = await Rld.open(p.blob)
    this.open.set(id, { rld, info: info(rld.meta, p.blob.size), sha256: p.sha256 })
  }

  private changed() {
    const off = this.disabled()
    const all = [...this.open.values()]
    this.installed.value = all
      .map((x) => x.info)
      .sort((a, b) => Number(a.type === 'forms') - Number(b.type === 'forms') || a.rank - b.rank || a.name.localeCompare(b.name))
    const packs: Pack[] = all.filter((x) => !off.has(x.info.id)).map(({ info: i, rld }) => ({ id: i.id, name: i.name, type: i.type, from: i.from, to: i.to, rank: i.rank, rld }))
    this.dict = new Dict(packs)
    this.version.value++
  }

  private parse(text: string) {
    this.available.value = (JSON.parse(text).packs as Record<string, unknown>[]).map((o) => info(o)).sort((a, b) => a.rank - b.rank)
  }

  /** Downloads the list of dictionaries. */
  async refresh(): Promise<boolean> {
    this.indexOk.value = null
    try {
      const r = await fetch(BASE() + 'index.json', { cache: 'no-cache' })
      if (!r.ok) throw new Error('HTTP ' + r.status)
      const text = await r.text()
      this.parse(text)
      void idb.put('kv', 'packs-index', text)
      this.indexOk.value = true
    } catch {
      this.indexOk.value = false
    }
    return this.indexOk.value
  }

  private disabled = () => new Set(prefs.disabledDicts.split(',').filter(Boolean))
  enabled = (id: string) => !this.disabled().has(id)
  setEnabled(id: string, on: boolean) {
    const d = this.disabled()
    on ? d.delete(id) : d.add(id)
    prefs.disabledDicts = [...d].join(',')
    this.changed()
  }

  hasUpdate(p: PackInfo) {
    const a = this.available.value.find((x) => x.id === p.id)
    return !p.user && !!a?.sha256 && a.sha256 !== this.open.get(p.id)?.sha256
  }
  isInstalled = (id: string) => this.installed.value.some((p) => p.id === id)
  covers(from: string) {
    this.version.value // follow it
    return this.dict.covers(from)
  }
  /** True when there is a direct dictionary from one language into the other. */
  hasDirect = (from: string, to: string) => this.installed.value.some((p) => p.type === 'tr' && p.from === from && p.to === to && this.enabled(p.id))

  /**
   * Dictionaries that together explain and translate words of `from` in `to`: the explanations of `from`, every direct
   * dictionary, and – when there is none – English → `to` for the translation through English.
   */
  recommended(from: string, to: string): PackInfo[] {
    const all = this.available.value.filter((p) => p.type !== 'forms')
    const out = new Set<PackInfo | undefined>()
    if (from === 'en') {
      out.add(all.find((p) => p.id === 'en-wordnet'))
      if (to === 'en') out.add(all.find((p) => p.id === 'en-wiktionary'))
    } else out.add(all.find((p) => p.type === 'def' && p.from === from))
    const direct = all.filter((p) => p.type === 'tr' && p.from === from && p.to === to)
    direct.forEach((p) => out.add(p))
    if (from !== 'en' && to !== 'en' && !direct.length) all.filter((p) => p.type === 'tr' && p.from === 'en' && p.to === to).forEach((p) => out.add(p))
    return [...out].filter((p) => p !== undefined)
  }
  /** Further dictionaries for the pair. */
  others(from: string, to: string): PackInfo[] {
    const rec = new Set(this.recommended(from, to).map((p) => p.id))
    return this.available.value.filter(
      (p) =>
        p.type !== 'forms' && !rec.has(p.id) &&
        ((p.from === from && (p.type === 'def' || p.to === to)) || (p.from === 'en' && p.to === to && from !== 'en' && to !== 'en')),
    )
  }
  languages(): string[] {
    return [...new Set(['en', ...[...this.available.value, ...this.installed.value].flatMap((p) => [p.from, p.to])])].filter(Boolean)
  }

  async downloadPair(from: string, to: string): Promise<boolean> {
    let ok = true
    for (const p of this.recommended(from, to)) if (!this.isInstalled(p.id) && !(await this.download(p))) ok = false
    return ok
  }

  /** Downloads (or updates) a dictionary, with the table of word forms of its language. */
  async download(p: PackInfo): Promise<boolean> {
    const ok = await this.fetch(p)
    const forms = this.available.value.find((x) => x.type === 'forms' && x.from === p.from)
    if (ok && p.type !== 'forms' && forms && (!this.isInstalled(forms.id) || this.hasUpdate(forms))) await this.fetch(forms)
    return ok
  }

  private setProgress(id: string, v: number | null) {
    const m = new Map(this.progress.value)
    v === null ? m.delete(id) : m.set(id, v)
    this.progress.value = m
  }

  private async fetch(p: PackInfo): Promise<boolean> {
    if (this.progress.value.has(p.id)) return false
    this.setProgress(p.id, 0)
    try {
      const data = await download(BASE() + p.file, p.size, (x) => this.setProgress(p.id, x))
      const sum = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', data)), (x) => x.toString(16).padStart(2, '0')).join('')
      if (p.sha256 && sum !== p.sha256) throw new Error('checksum')
      await this.keep(p.id, { blob: new Blob([data]), sha256: p.sha256 })
      return true
    } catch (e) {
      console.error('dictionary', p.id, e)
      return false
    } finally {
      this.setProgress(p.id, null)
    }
  }

  private async keep(id: string, s: StoredPack) {
    await idb.put('packs', id, s)
    // the copy in the database: the one in memory can go
    await this.add(id, (await idb.get<StoredPack>('packs', id))!)
    this.changed()
  }

  async delete(p: PackInfo) {
    const ids = [p.id]
    // the word forms are only needed while a dictionary of that language is installed
    const rest = this.installed.value.filter((x) => x.id !== p.id && x.from === p.from)
    if (p.type !== 'forms' && rest.every((x) => x.type === 'forms')) ids.push(...rest.map((x) => x.id))
    for (const id of ids) {
      this.open.delete(id)
      await idb.del('packs', id)
    }
    this.changed()
  }

  /** Imports a StarDict dictionary (one .zip / .tar.gz, or its .ifo, .idx and .dict files); its name, or null. */
  async importStarDict(files: File[], from: string, to: string): Promise<string | null> {
    try {
      const data = await Promise.all(files.map(async (f) => ({ name: f.name, data: await f.arrayBuffer() })))
      const id = 'user-' + Date.now()
      const rld = await core('starDict', [data, id, from, to, t('dict_own')], data.map((d) => d.data))
      if (!rld) return null
      await this.keep(id, { blob: new Blob([rld]), sha256: '' })
      return this.open.get(id)!.info.name
    } catch (e) {
      console.error('stardict', e)
      return null
    }
  }

  async lookup(word: string, from: string, to: string) {
    await this.loaded
    return this.dict.lookupAny(word, from, to)
  }
  /** Only in the dictionaries of `from`. */
  async lookupIn(word: string, from: string, to: string) {
    await this.loaded
    return this.dict.lookup(word, from, to)
  }
}

/** A download with progress (0..1). */
export async function download(url: string, size: number, onProgress: (p: number) => void): Promise<ArrayBuffer> {
  const r = await fetch(url)
  if (!r.ok || !r.body) throw new Error('HTTP ' + r.status)
  const parts: Uint8Array<ArrayBuffer>[] = []
  const reader = r.body.getReader()
  let done = 0
  let shown = 0
  for (;;) {
    const x = await reader.read()
    if (x.done) break
    parts.push(x.value)
    done += x.value.length
    const p = size ? Math.min(1, done / size) : 0
    if (p - shown >= 0.01) onProgress((shown = p))
  }
  return new Blob(parts).arrayBuffer()
}

export const dicts = new Dicts()
