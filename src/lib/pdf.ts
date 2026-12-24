/**
 * PDF books: the text of the pages (pdf.js) as paragraphs of lines, laid out into a book by the core (PdfLayout), and
 * the first page as the cover.
 */
import type { PDFDocumentProxy, PDFPageProxy } from 'pdfjs-dist'
import workerUrl from 'pdfjs-dist/legacy/build/pdf.worker.min.mjs?url'
import { core } from './core'

/** Pages → paragraphs → lines. */
export type Pages = string[][][]
export interface Extract {
  pages: Pages
  /** "page TAB level TAB title" lines. */
  marks: string
  title: string | null
  author: string | null
}
export const MIN_PAGE_LETTERS = 40

export async function openPdf(file: Blob): Promise<PDFDocumentProxy> {
  // the "legacy" build also runs on iPhones a few years old
  const pdfjs = (await import('pdfjs-dist/legacy/build/pdf.mjs')) as typeof import('pdfjs-dist')
  pdfjs.GlobalWorkerOptions.workerSrc = workerUrl
  const base = new URL('pdfjs/', document.baseURI).href
  return pdfjs.getDocument({
    data: await file.arrayBuffer(),
    cMapUrl: base + 'cmaps/',
    cMapPacked: true,
    standardFontDataUrl: base + 'standard_fonts/',
    wasmUrl: base + 'wasm/',
  }).promise
}

interface Line {
  text: string
  x: number
  right: number
  y: number
  h: number
}

/** The lines of a page in the order of its text, then cut into paragraphs at gaps and indents. */
async function pageParagraphs(page: PDFPageProxy): Promise<string[][]> {
  const content = await page.getTextContent()
  const lines: Line[] = []
  let cur: Line | null = null
  for (const it of content.items) {
    if (!('str' in it)) continue
    const [, , c, d, x, y] = it.transform as number[]
    const h = Math.hypot(c, d) || it.height || 10
    if (it.str) {
      const sameLine: boolean = !!cur && Math.abs(y - cur.y) < Math.max(h, cur.h) * 0.5 && x >= cur.x - 1
      if (cur && sameLine) {
        if (x - cur.right > h * 0.2 && !/\s$/.test(cur.text) && !/^\s/.test(it.str)) cur.text += ' '
        cur.text += it.str
        cur.right = Math.max(cur.right, x + it.width)
        if (it.str.trim()) cur.h = Math.max(cur.h, h)
      } else if (it.str.trim()) {
        cur = { text: it.str, x, right: x + it.width, y, h }
        lines.push(cur)
      }
    }
  }
  if (!lines.length) return []
  // the usual distance of two lines
  const gaps: number[] = []
  for (let i = 1; i < lines.length; i++) {
    const g = (lines[i - 1].y - lines[i].y) / lines[i].h
    if (g > 0.6 && g < 4) gaps.push(g)
  }
  gaps.sort((a, b) => a - b)
  const usual = gaps[Math.floor(gaps.length * 0.4)] ?? 1.3
  const out: string[][] = []
  lines.forEach((l, i) => {
    const p = lines[i - 1]
    let starts = !p
    if (p) {
      const gap = (p.y - l.y) / l.h
      const sizeChange = Math.abs(l.h - p.h) > Math.max(l.h, p.h) * 0.18
      // a first line set in: further right than the line before and the line after
      const n = lines[i + 1]
      const indent = l.x - p.x > l.h * 0.7 && l.x - p.x < l.h * 6 && (!n || l.x - n.x > l.h * 0.5 || Math.abs(l.y - n.y) > l.h * 4)
      starts = gap > usual * 1.35 || gap < -0.5 || sizeChange || indent
    }
    if (starts) out.push([l.text])
    else out[out.length - 1].push(l.text)
  })
  return out
}

export async function extract(doc: PDFDocumentProxy): Promise<Extract> {
  const pages: Pages = []
  for (let i = 1; i <= doc.numPages; i++) {
    const page = await doc.getPage(i)
    pages.push(await pageParagraphs(page))
    page.cleanup()
  }
  const marks: string[] = []
  type Outline = Awaited<ReturnType<PDFDocumentProxy['getOutline']>>
  const walk = async (items: Outline, level: number): Promise<void> => {
    for (const it of (items ?? []).slice(0, 2000)) {
      try {
        const dest = typeof it.dest === 'string' ? await doc.getDestination(it.dest) : it.dest
        const ref = dest?.[0]
        const idx = typeof ref === 'number' ? ref : ref ? await doc.getPageIndex(ref) : -1
        if (idx >= 0) marks.push(`${idx}\t${level}\t${it.title.replace(/[\t\n]/g, ' ')}`)
      } catch {
        /* a bookmark to nowhere */
      }
      if (level < 2) await walk(it.items as Outline, level + 1)
    }
  }
  await walk(await doc.getOutline().catch(() => null as never), 1)
  const info = (await doc.getMetadata().catch(() => null))?.info as { Title?: string; Author?: string } | undefined
  return { pages, marks: marks.join('\n'), title: info?.Title || null, author: info?.Author || null }
}

export const letters = (page: string[][]) => page.flat().join('').match(/\p{L}/gu)?.length ?? 0

/** The pages as the HTML of a book. */
export function layout(x: Extract): Promise<string> {
  const clean = (s: string) => s.replace(/[\u0001\f\n\0]/g, ' ')
  const text = x.pages.map((p) => p.map((l) => l.map(clean).join('\n')).join('\u0001')).join('\f')
  return core('pdfHtml', [text, x.marks, x.title, x.author])
}

/** A page as a picture, about `width` pixels wide. */
export async function renderPage(doc: PDFDocumentProxy, index: number, width: number): Promise<HTMLCanvasElement> {
  const page = await doc.getPage(index + 1)
  const one = page.getViewport({ scale: 1 })
  // iOS gives no memory for canvases over 16.7 million pixels
  const scale = Math.min(width / one.width, Math.sqrt(12e6 / (one.width * one.height)))
  const viewport = page.getViewport({ scale })
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.floor(viewport.width))
  canvas.height = Math.max(1, Math.floor(viewport.height))
  await page.render({ canvas, viewport, background: '#fff' }).promise
  page.cleanup()
  return canvas
}
