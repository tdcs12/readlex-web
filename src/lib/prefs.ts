import { signal, type Signal } from '@preact/signals'

/** App settings; every value is a signal, so the screens follow changes immediately. */
const defaults = {
  // appearance
  mode: 'system', // system, light, dark
  color: 'teal', // teal, blue, green, lavender
  uiLang: '', // '' = the phone's language
  // reader
  page: 'auto', // auto, white, sepia, gray, black
  font: 'serif',
  fontSize: 19,
  lineHeight: 1.5,
  margin: 1, // 0 narrow, 1 normal, 2 wide
  justify: false,
  keepScreenOn: true,
  brightAuto: true,
  brightness: 0.6,
  invertImages: true,
  progressMode: 0, // 0 time left in chapter, 1 in book, 2 page, 3 nothing
  readSpeed: 0,
  readMinutes: 0,
  tipReader: true,
  // streak, trophies
  streakOn: true,
  readGoal: 10,
  streakRecord: 0,
  streakRecordDay: '',
  milestones: '',
  finished: '',
  trophiesSeen: '',
  // dictionary
  target: 'hu',
  translationFirst: true,
  collectLookups: true,
  markWords: true,
  accent: 'us',
  disabledDicts: '',
  tipLibraryDicts: true,
  tipWordJump: true,
  // read aloud
  ttsSpeed: 1,
  ttsFollow: true,
  ttsMixed: true,
  voices: '',
  // learning
  newPerDay: 10,
  direction: 'fwd', // fwd, rev, mixed
  tipInstall: true,
}
export type PrefValues = { [K in keyof typeof defaults]: (typeof defaults)[K] extends number ? number : (typeof defaults)[K] extends boolean ? boolean : string }

const KEY = 'readlex.settings'
let saved: Partial<PrefValues> = {}
try {
  saved = JSON.parse(localStorage.getItem(KEY) ?? '{}')
} catch {
  /* first start or private mode */
}

const signals = {} as Record<string, Signal<unknown>>
export const prefs = {} as PrefValues
for (const k of Object.keys(defaults) as (keyof typeof defaults)[]) {
  const v = saved[k]
  signals[k] = signal(typeof v === typeof defaults[k] ? v : defaults[k])
  Object.defineProperty(prefs, k, {
    enumerable: true,
    get: () => signals[k].value,
    set: (x) => {
      signals[k].value = x
      ;(saved as Record<string, unknown>)[k] = x
      try {
        localStorage.setItem(KEY, JSON.stringify(saved))
      } catch {
        /* storage full or blocked: the setting lives until the page is closed */
      }
    },
  })
}

/** "id=value;id2=value2" settings. */
export function finishedBooks(): Map<string, number> {
  return new Map(
    prefs.finished
      .split(';')
      .map((x) => x.split('='))
      .filter((p) => p.length === 2)
      .map((p) => [p[0], Number(p[1]) || 0]),
  )
}

export function voiceFor(lang: string): string {
  for (const x of prefs.voices.split(';')) if (x.startsWith(lang + '=')) return x.slice(lang.length + 1)
  return ''
}

export function setVoice(lang: string, id: string) {
  const l = prefs.voices.split(';').filter((x) => x && !x.startsWith(lang + '='))
  if (id) l.push(lang + '=' + id)
  prefs.voices = l.join(';')
}
