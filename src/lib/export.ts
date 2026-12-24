/** Word list → CSV (imports into Anki), highlights and notebook → Markdown, book → text; shared or downloaded. */
import type { BookText, Heading } from './booktext'
import { fmtDate, t } from './i18n'
import type { BookInfo } from './library'
import type { Highlight, Place, Word } from './store'

const csv = (s: string) => '"' + s.replaceAll('"', '""').replaceAll('\n', ' ') + '"'
const esc = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

/** Columns: word, meaning, sentence (the word in bold), pronunciation, book. */
export function wordsCsv(words: Word[], title: (book: string) => string): string {
  return words
    .map((w) => {
      const sentence = w.sentence.replace(new RegExp(`(?<![\\p{L}\\p{N}_])(${esc(w.word)}[\\p{L}\\p{N}_]*)`, 'giu'), '<b>$1</b>')
      return [w.word, w.meaning, sentence, w.ipa, title(w.book)].map(csv).join(';') + '\n'
    })
    .join('')
}

const quoted = (s: string) => '> ' + s.trim().replaceAll('\n', '\n> ')

export function highlightsMarkdown(items: Highlight[], title: (book: string) => string, header: string): string {
  const books = new Map<string, Highlight[]>()
  for (const h of items) books.set(h.book, [...(books.get(h.book) ?? []), h])
  let s = `# ${header}\n`
  for (const [book, list] of books) {
    s += `\n## ${title(book)}\n`
    for (const h of list.sort((a, b) => a.b1 - b.b1 || a.o1 - b.o1)) {
      s += `\n${quoted(h.text)}\n`
      if (h.note.trim()) s += `\n${h.note.trim()}\n`
      s += `\n*${fmtDate(h.created)}*\n`
    }
  }
  return s
}

/** One line of the book's notebook. */
export type Entry = { block: number; off: number; time: number } & ({ h: Highlight } | { w: Word } | { p: Place })

export function notebookMarkdown(info: BookInfo, doc: BookText, entries: Entry[]): string {
  let s = `# ${info.title}\n`
  if (info.author.trim()) s += `\n*${info.author}*\n`
  let last: Heading | undefined
  entries.forEach((e, i) => {
    const ch = doc.chapterOf(e.block)
    if ((i === 0 || ch !== last) && ch?.title.trim()) s += `\n## ${ch.title.trim()}\n`
    last = ch
    if ('h' in e) {
      s += `\n${quoted(e.h.text)}\n`
      if (e.h.note.trim()) s += `\n${e.h.note.trim()}\n`
    } else if ('w' in e) {
      s += `\n- **${e.w.word}**${e.w.meaning.trim() ? ' — ' + e.w.meaning : ''}`
      if (e.w.sentence.trim()) s += `  \n  *„${e.w.sentence.trim()}”*`
      s += '\n'
    } else {
      s += `\n📍 ${fmtDate(e.p.time, { dateStyle: 'medium', timeStyle: 'short' })} · ${Math.floor(e.p.progress * 100)}% · ${t(e.p.source === 'listen' ? 'history_listen' : 'history_read')}`
      if (e.p.snippet.trim()) s += `  \n*„${e.p.snippet.trim()}”*`
      s += '\n'
    }
  })
  return s
}

export function plainText(info: BookInfo, doc: BookText): string {
  let s = info.title + (info.author.trim() ? '\n' + info.author : '') + '\n'
  for (const i of doc.items) {
    const x = i.text.trim()
    if (i.type === 'para' && x) s += i.heading ? `\n\n${x}\n` : `\n${x}\n`
  }
  return s
}

export const safeName = (s: string) => s.replace(/[\\/:*?"<>|]/g, '').trim().slice(0, 80) || 'ReadLex'

/** Phones: the share sheet (save to Files, send, open in Anki…); computers: a download. */
export async function shareFile(name: string, mime: string, content: BlobPart) {
  const file = new File([content], name, { type: mime })
  if (matchMedia('(pointer: coarse)').matches && navigator.canShare?.({ files: [file] })) {
    try {
      await navigator.share({ files: [file] })
      return
    } catch (e) {
      if ((e as Error).name === 'AbortError') return
    }
  }
  const a = document.createElement('a')
  a.href = URL.createObjectURL(file)
  a.download = name
  document.body.append(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(a.href), 60_000)
}

export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    return false
  }
}

/** True when it went to the share sheet, false when it was copied instead. */
export async function shareText(text: string): Promise<boolean> {
  if (navigator.share) {
    try {
      await navigator.share({ text })
      return true
    } catch (e) {
      if ((e as Error).name === 'AbortError') return true
    }
  }
  await copyText(text)
  return false
}

/** A highlight as a quote: the text and the book. */
export const quote = (h: Highlight, source: string) => `„${h.text.trim()}”${source.trim() ? `\n— ${source}` : ''}`
