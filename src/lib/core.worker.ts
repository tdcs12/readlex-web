/** The readers of ReadLex (Java, compiled to JavaScript) run here, off the main thread. */
import * as core from '../generated/core.js'

const signed = (b: ArrayBuffer) => new Int8Array(b)

const api = {
  convert(data: ArrayBuffer, name: string, prefLang: string, pdfHtml: string | null) {
    const json = core.convert(signed(data), name, prefLang, pdfHtml)
    const book = JSON.parse(json)
    if (book.problem) return { problem: book.problem as string }
    const images = (book.images as [string, string][]).map(([id, mime]) => {
      const d = core.image(id)!
      // a copy: the reader keeps its own buffer
      return { id, mime, data: d.slice().buffer as ArrayBuffer }
    })
    delete book.images
    return { book, images }
  },
  pdfHtml: (text: string, marks: string, title: string | null, author: string | null) => core.pdfHtml(text, marks, title, author),
  starDict(files: { name: string; data: ArrayBuffer }[], id: string, from: string, to: string, source: string) {
    files.forEach((f, i) => core.starDictFile(f.name, signed(f.data), i === 0))
    return core.starDict(id, from, to, source)?.slice().buffer ?? null
  },
}
export type CoreApi = typeof api

self.onmessage = (e: MessageEvent<{ id: number; f: keyof CoreApi; args: unknown[] }>) => {
  const { id, f, args } = e.data
  try {
    const r = (api[f] as (...a: unknown[]) => unknown)(...args)
    const move = r && typeof r === 'object' && 'images' in r && r.images ? (r.images as { data: ArrayBuffer }[]).map((x) => x.data) : []
    ;(self as unknown as Worker).postMessage({ id, r }, move)
  } catch (err) {
    ;(self as unknown as Worker).postMessage({ id, error: String((err as Error)?.message ?? err) })
  }
}
