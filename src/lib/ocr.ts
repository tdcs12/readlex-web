/** Text recognition (OCR) for scanned PDF pages, on the device (Tesseract), one book at a time. */
import { signal } from '@preact/signals'
import { detect } from './detect'
import { t, uiLang } from './i18n'
import { library } from './library'
import { extract, layout, letters, MIN_PAGE_LETTERS, openPdf, renderPage } from './pdf'
import { prefs } from './prefs'

const CODES: Record<string, string> = {
  en: 'eng', hu: 'hun', de: 'deu', fr: 'fra', es: 'spa', it: 'ita', pt: 'por', nl: 'nld', pl: 'pol', cs: 'ces', sk: 'slk', ro: 'ron', ru: 'rus', la: 'lat',
}

/** Books being read now or waiting: id → pages done and all (0: preparing). */
export const ocrRunning = signal<ReadonlyMap<string, { done: number; total: number }>>(new Map())
const listeners = new Set<(id: string) => void>()
/** Calls back with the id of every book whose text is ready. */
export function onOcrDone(f: (id: string) => void) {
  listeners.add(f)
  return () => void listeners.delete(f)
}

function show(id: string, p: { done: number; total: number } | null) {
  const m = new Map(ocrRunning.value)
  p ? m.set(id, p) : m.delete(id)
  ocrRunning.value = m
}

let queue: Promise<void> = Promise.resolve()

/** Reads the scanned pages of a PDF, if it has any and they were not read yet. Cheap to call again. */
export function checkOcr(id: string) {
  if (library.get(id)?.ocr !== 'wait' || ocrRunning.value.has(id)) return
  show(id, { done: 0, total: 0 })
  queue = queue.then(async () => {
    try {
      if (await read(id)) listeners.forEach((f) => f(id))
    } catch (e) {
      console.error('ocr', e)
    } finally {
      show(id, null)
    }
  })
}

async function read(id: string): Promise<boolean> {
  const file = await library.original(id)
  if (!file) return false
  const { createWorker } = (await import('tesseract.js')).default
  const doc = await openPdf(file)
  const base = new URL('tesseract/', document.baseURI).href
  // createWorker itself never answers when the language data cannot be loaded, only the error handler is told
  const start = (langs: string[]) =>
    new Promise<Awaited<ReturnType<typeof createWorker>>>((ok, fail) => {
      createWorker(langs, 1, { workerPath: base + 'worker.min.js', corePath: base + 'core', langPath: new URL('ocr', document.baseURI).href, workerBlobURL: false, errorHandler: (e) => fail(new Error(String(e))) }).then(ok, fail)
    })
  // the language is not known yet: English, the app's and the target language first
  const guess = [...new Set(['en', uiLang(), prefs.target])].map((l) => CODES[l]).filter(Boolean)
  let worker = await start(guess)
  let known = false
  try {
    const x = await extract(doc)
    const todo = x.pages.map((p, i) => [letters(p), i]).filter(([n]) => n < MIN_PAGE_LETTERS).map(([, i]) => i)
    show(id, { done: 0, total: todo.length })
    for (const [n, i] of todo.entries()) {
      if (!library.get(id)) return false // taken off the shelf
      const canvas = await renderPage(doc, i, 1800)
      let r = await worker.recognize(canvas, {}, { text: true, blocks: true })
      if (!known && letters([[r.data.text]]) > 200) {
        known = true
        const code = CODES[(await detect(r.data.text))?.lang ?? '']
        if (code && (!guess.includes(code) || guess.length > 2)) {
          await worker.terminate()
          worker = await start([...new Set([code, 'eng'])])
          r = await worker.recognize(canvas, {}, { text: true, blocks: true })
        }
      }
      canvas.width = canvas.height = 0 // iOS frees canvas memory late
      x.pages[i] = (r.data.blocks ?? []).flatMap((b) => b.paragraphs.map((p) => p.lines.map((l) => l.text.trim()).filter(Boolean))).filter((p) => p.length)
      show(id, { done: n + 1, total: todo.length })
    }
    await library.replaceText(id, x.pages.some((p) => p.length) ? await layout(x) : nothing())
    return true
  } finally {
    await worker.terminate()
    void doc.loadingTask.destroy()
  }
}

const nothing = () => `<html><body><p>${t('ocr_nothing')}</p></body></html>`
