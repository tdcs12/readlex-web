/** Navigation, messages and what the screens share. */
import { allowSpeech } from './lib/speech'
import { signal } from '@preact/signals'
import { dicts } from './lib/dicts'
import { t } from './lib/i18n'
import { library, type Problem } from './lib/library'
import { checkOcr } from './lib/ocr'
import { newTrophies } from './lib/progress'

export type Screen =
  | { name: 'main' }
  | { name: 'reader'; id: string; block?: number; off?: number; listen?: boolean; opening: number }
  | { name: 'settings' }
  | { name: 'dictionaries' }
  | { name: 'voices' }
  | { name: 'achievements' }

export const stack = signal<Screen[]>([{ name: 'main' }])
/** Tab of the main screen: 0 books, 1 words, 2 learning. */
export const tab = signal(0)
/** Books being imported. */
export const importing = signal(0)
/** Language to show first on the dictionaries screen. */
export const dictsFrom = signal<string | null>(null)

export interface Msg {
  id: number
  text: string
  action?: string
  onAction?: () => void
}
export const messages = signal<Msg[]>([])
let msgId = 0
export function message(text: string, action?: string, onAction?: () => void) {
  messages.value = [...messages.value.filter((m) => m.action), { id: ++msgId, text, action, onAction }].slice(-5)
}
export function dismiss(id: number) {
  messages.value = messages.value.filter((m) => m.id !== id)
}

// ------------------------------------------------------------------ back button / swipe
// One extra entry in the browser's history stands for "there is something to go back from".

const handlers: (() => void)[] = []
let armed = false
let leaving = false

function arm() {
  if (armed || (stack.value.length < 2 && !handlers.length)) return
  window.history.pushState({ readlex: 1 }, '')
  armed = true
}
/** Registers what "back" does while something (a sheet, a dialog, a panel) is open; returns the removal. */
export function onBack(f: () => void): () => void {
  handlers.push(f)
  arm()
  return () => {
    const i = handlers.lastIndexOf(f)
    if (i >= 0) handlers.splice(i, 1)
  }
}
addEventListener('popstate', () => {
  armed = false
  if (leaving) {
    leaving = false
    return
  }
  const f = handlers[handlers.length - 1]
  if (f) f()
  else if (stack.value.length > 1) stack.value = stack.value.slice(0, -1)
  // what is left open needs an entry again (after the screen has changed)
  setTimeout(arm, 60)
})

export function push(s: Screen) {
  stack.value = [...stack.value, s]
  arm()
}
export function pop() {
  if (stack.value.length > 1) stack.value = stack.value.slice(0, -1)
}
export function home(to?: number) {
  stack.value = stack.value.slice(0, 1)
  if (to !== undefined) tab.value = to
}

export function openBook(id: string, block?: number, off?: number, listen?: boolean) {
  if (listen) allowSpeech()
  if (!library.get(id)) return message(t('book_missing'))
  stack.value = [{ name: 'main' }, { name: 'reader', id, block, off, listen, opening: Date.now() }]
  arm()
}

// ------------------------------------------------------------------ books

const PROBLEMS: Record<Problem, string> = {
  DRM: 'err_drm', PASSWORD: 'err_password', UNSUPPORTED: 'err_unsupported', EMPTY: 'err_empty', TOO_LARGE: 'err_too_large', DAMAGED: 'err_damaged',
}

/** Books chosen in the file picker or dropped on the page. */
export async function importFiles(files: File[]) {
  if (!files.length) return
  importing.value += files.length
  // Safari clears the storage of pages not used for a week unless they are installed or allowed to keep it
  void navigator.storage?.persist?.()
  const ok: string[] = []
  for (const f of files) {
    const r = await library.import(f)
    importing.value--
    if ('problem' in r) {
      message(t(r.problem === 'EMPTY' && /\.pdf$/i.test(r.name) ? 'err_pdf_scanned' : PROBLEMS[r.problem], r.name))
      continue
    }
    ok.push(r.info.id)
    checkOcr(r.info.id)
    if (r.existed) message(t('book_exists', r.info.title))
  }
  if (files.length === 1 && ok.length) openBook(ok[0])
  else if (ok.length) home(0)
}

export function pickFiles(done: (f: File[]) => void, multiple = true) {
  const i = document.createElement('input')
  i.type = 'file'
  i.multiple = multiple
  // no "accept": iOS greys out the types it does not know (mobi, azw3, fb2, ifo)
  i.style.display = 'none'
  i.onchange = () => {
    done([...(i.files ?? [])])
    i.remove()
  }
  document.body.append(i)
  i.click()
}

// ------------------------------------------------------------------

/** Shows the trophies reached since they were last shown. */
export function checkTrophies() {
  for (const [id, icon] of newTrophies()) message(t('trophy_new', `${icon} ${t('t_' + id)}`), t('progress_title'), () => push({ name: 'achievements' }))
}

export async function downloadPack(p: Parameters<typeof dicts.download>[0]) {
  if (!(await dicts.download(p))) message(t('download_failed', p.name))
}
