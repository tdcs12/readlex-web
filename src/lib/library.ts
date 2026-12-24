import { signal } from '@preact/signals'
import type { BookData, Picture } from './booktext'
import { BookText } from './booktext'
import { core } from './core'
import { detectBook } from './detect'
import { t, uiLang } from './i18n'
import { idb } from './idb'
import { extract, layout, letters, MIN_PAGE_LETTERS, openPdf, renderPage } from './pdf'

/** A book on the shelf. The place: block index and the share of that block above the screen; the share read (0..1). */
export interface BookInfo {
  id: string
  title: string
  author: string
  /** Name of the original file. */
  file: string
  format: string
  lang: string
  added: number
  opened: number
  block: number
  frac: number
  progress: number
  /** Start of the sentence last read aloud in the block, or -1: the place is the scroll position. */
  at: number
  hasCover: boolean
  /** PDF: "wait" – scanned pages still to be read, "done". */
  ocr?: 'wait' | 'done'
}
interface Stored {
  data: BookData
  images: Record<string, Blob>
}
export type Problem = 'DRM' | 'PASSWORD' | 'UNSUPPORTED' | 'EMPTY' | 'TOO_LARGE' | 'DAMAGED'
export type Imported = { info: BookInfo; existed: boolean } | { name: string; problem: Problem }

const isPdf = (name: string, head: Uint8Array) => /\.pdf$/i.test(name) || String.fromCharCode(...head.subarray(0, 5)) === '%PDF-'
const buffer = (b: Blob) => b.arrayBuffer()

class Library {
  readonly books = signal<BookInfo[]>([])
  private cache = new Map<string, { text: BookText; images: Record<string, Blob> }>()
  private covers = new Map<string, Promise<string | null>>()
  private saving: ReturnType<typeof setTimeout> | undefined

  async load() {
    this.books.value = (await idb.get<BookInfo[]>('kv', 'library')) ?? []
    addEventListener('pagehide', () => this.save())
    document.addEventListener('visibilitychange', () => document.hidden && this.save())
  }

  private save() {
    clearTimeout(this.saving)
    this.saving = undefined
    idb.put('kv', 'library', this.books.value).catch((e) => console.error('storage', e))
  }

  get = (id: string | null | undefined) => this.books.value.find((b) => b.id === id)

  update(id: string, c: Partial<BookInfo>) {
    this.books.value = this.books.value.map((b) => (b.id === id ? { ...b, ...c } : b))
    // the position changes often: written at most every second
    this.saving ??= setTimeout(() => this.save(), 1000)
  }

  /** Reads a book file, converts it and keeps its text, pictures, cover and the original. */
  async import(file: File): Promise<Imported> {
    const name = file.name || 'book'
    try {
      const data = await buffer(file)
      const sum = new Uint8Array(await crypto.subtle.digest('SHA-1', data))
      const id = Array.from(sum.subarray(0, 8), (x) => x.toString(16).padStart(2, '0')).join('')
      const have = this.get(id)
      if (have) return { info: have, existed: true }

      const original = new Blob([data], { type: file.type })
      let html: string | null = null
      let cover: Blob | null = null
      let ocr: BookInfo['ocr']
      let title: string | null = null
      if (isPdf(name, new Uint8Array(data, 0, Math.min(5, data.byteLength)))) {
        const doc = await openPdf(original)
        try {
          const x = await extract(doc)
          title = x.title
          const empty = x.pages.filter((p) => letters(p) < MIN_PAGE_LETTERS).length
          const all = x.pages.reduce((n, p) => n + letters(p), 0)
          if (all < 200) {
            ocr = 'wait'
            html = placeholder(x.title)
          } else {
            // an empty page or two (title page, a picture) are not worth reading again
            if (empty > Math.max(2, x.pages.length * 0.1)) ocr = 'wait'
            html = await layout(x)
          }
          cover = await toBlob(await renderPage(doc, 0, 360))
        } finally {
          void doc.loadingTask.destroy()
        }
      }
      const r = await core('convert', [data, name, uiLang(), html], [data])
      if ('problem' in r) return { name, problem: r.problem as Problem }
      const stored = await this.keep(id, r.book, r.images)
      cover ??= r.book.cover && stored.images[r.book.cover] ? await thumbnail(stored.images[r.book.cover]) : null
      await idb.put('files', id, original)
      if (cover) await idb.put('covers', id, cover)

      const text = new BookText(stored.data)
      const lang = ocr && !letters([[text.items.map((x) => x.text).join(' ')]]) ? null : await detectBook(text.items.map((x) => x.text))
      const info: BookInfo = {
        id,
        title: title?.trim() || r.book.title || name,
        author: r.book.author || '',
        file: name,
        format: r.book.format || '',
        lang: lang ?? ((r.book.language || 'en').split(/[-_]/)[0].toLowerCase() || 'en'),
        added: Date.now(),
        opened: 0,
        block: 0,
        frac: 0,
        progress: 0,
        at: -1,
        hasCover: !!cover,
        ocr,
      }
      this.books.value = [info, ...this.books.value]
      this.save()
      return { info, existed: false }
    } catch (e) {
      console.error('import', e)
      const x = e as Error
      const problem: Problem = x?.name === 'PasswordException' ? 'PASSWORD' : x?.name === 'QuotaExceededError' ? 'TOO_LARGE' : 'DAMAGED'
      return { name, problem }
    }
  }

  private async keep(id: string, book: BookData, images: { id: string; mime: string; data: ArrayBuffer }[]): Promise<Stored> {
    const blobs: Record<string, Blob> = {}
    const pictures: Record<string, Picture> = {}
    for (const i of images) {
      const blob = new Blob([i.data], { type: mimeOf(new Uint8Array(i.data), i.mime) })
      const p = await measure(blob)
      if (!p) continue
      blobs[i.id] = blob
      pictures[i.id] = p
    }
    const stored = { data: { ...book, pictures }, images: blobs }
    await idb.put('books', id, stored)
    return stored
  }

  /** The text of a PDF was read by OCR: replaces the book's text. */
  async replaceText(id: string, html: string) {
    const info = this.get(id)
    if (!info) return
    const r = await core('convert', [new TextEncoder().encode('%PDF-').buffer as ArrayBuffer, info.file, uiLang(), html])
    if ('problem' in r) throw new Error(r.problem)
    const s = await this.keep(id, r.book, r.images)
    this.cache.delete(id)
    const lang = await detectBook(new BookText(s.data).items.map((x) => x.text))
    this.update(id, { ocr: 'done', ...(lang ? { lang } : {}) })
  }

  /** The text of a book, from the cache when it was opened recently. */
  async read(id: string): Promise<{ text: BookText; images: Record<string, Blob> } | null> {
    const c = this.cache.get(id)
    if (c) return c
    const s = await idb.get<Stored>('books', id)
    if (!s) return null
    const x = { text: new BookText(s.data), images: s.images }
    this.cache.set(id, x)
    if (this.cache.size > 2) this.cache.delete(this.cache.keys().next().value!)
    return x
  }

  original = (id: string) => idb.get<Blob>('files', id)

  /** Address of the cover picture, or null. */
  cover(id: string): Promise<string | null> {
    let c = this.covers.get(id)
    if (!c) {
      c = idb.get<Blob>('covers', id).then((b) => (b ? URL.createObjectURL(b) : null))
      this.covers.set(id, c)
    }
    return c
  }

  async remove(id: string) {
    this.books.value = this.books.value.filter((b) => b.id !== id)
    this.save()
    this.cache.delete(id)
    this.covers.delete(id)
    await Promise.all([idb.del('books', id), idb.del('files', id), idb.del('covers', id)])
  }
}

function placeholder(title: string | null): string {
  const e = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;')
  return `<html><head><meta charset="utf-8">${title?.trim() ? `<title>${e(title)}</title>` : ''}</head><body><h2>${e(t('ocr_title'))}</h2><p>${e(t('ocr_placeholder'))}</p></body></html>`
}

/** The type of a picture from its first bytes (books often give none or a wrong one). */
function mimeOf(d: Uint8Array, given: string): string {
  const s = String.fromCharCode(...d.subarray(0, 12))
  if (s.startsWith('\x89PNG')) return 'image/png'
  if (s.startsWith('\xff\xd8')) return 'image/jpeg'
  if (s.startsWith('GIF8')) return 'image/gif'
  if (s.startsWith('RIFF') && s.endsWith('WEBP')) return 'image/webp'
  if (s.startsWith('BM')) return 'image/bmp'
  if (/<(\?xml|svg|!--|!DOCTYPE)/i.test(s) || given.includes('svg')) return 'image/svg+xml'
  return given || 'application/octet-stream'
}

function decode(b: Blob): Promise<HTMLImageElement | null> {
  return new Promise((ok) => {
    const url = URL.createObjectURL(b)
    const i = new Image()
    i.onload = () => {
      ok(i)
      setTimeout(() => URL.revokeObjectURL(url), 5000)
    }
    i.onerror = () => {
      URL.revokeObjectURL(url)
      ok(null)
    }
    i.src = url
  })
}

/** Size of a picture, and whether it is a drawing or chart (light paper, little colour) rather than a photo. */
async function measure(b: Blob): Promise<Picture | null> {
  const i = await decode(b)
  if (!i) return null
  const c = document.createElement('canvas')
  c.width = c.height = 48
  const g = c.getContext('2d', { willReadFrequently: true })!
  let drawing = false
  try {
    g.drawImage(i, 0, 0, 48, 48)
    const d = g.getImageData(0, 0, 48, 48).data
    let clear = 0
    let light = 0
    let dark = 0
    let colourful = 0
    const n = 48 * 48
    for (let k = 0; k < d.length; k += 4) {
      if (d[k + 3] < 40) {
        clear++
        continue
      }
      const max = Math.max(d[k], d[k + 1], d[k + 2])
      const sat = max ? (max - Math.min(d[k], d[k + 1], d[k + 2])) / max : 0
      const v = max / 255
      if (sat > 0.3 && v > 0.25) colourful++
      else if (v > 0.82) light++
      else if (v < 0.35) dark++
    }
    const opaque = Math.max(1, n - clear)
    drawing = clear > n * 0.3 ? dark > opaque * 0.3 && colourful < opaque * 0.15 : light > n * 0.5 && colourful < n * 0.12
  } catch {
    /* an SVG with foreign content: treated as a photo */
  }
  return { mime: b.type, w: i.naturalWidth || 300, h: i.naturalHeight || 200, drawing }
}

const toBlob = (c: HTMLCanvasElement) => new Promise<Blob | null>((ok) => c.toBlob(ok, 'image/jpeg', 0.85))

async function thumbnail(b: Blob): Promise<Blob | null> {
  const i = await decode(b)
  if (!i || !i.naturalWidth) return null
  const w = Math.min(400, i.naturalWidth)
  const c = document.createElement('canvas')
  c.width = w
  c.height = Math.max(1, Math.round((w * i.naturalHeight) / i.naturalWidth))
  const g = c.getContext('2d')!
  g.fillStyle = '#fff'
  g.fillRect(0, 0, c.width, c.height)
  g.drawImage(i, 0, 0, c.width, c.height)
  return toBlob(c)
}

export const library = new Library()
