import { signal } from '@preact/signals'
import { idb } from './idb'
import { KNOWN_DAYS, type SrsState } from './srs'
import { lemmaKey } from './text'

/** A place where the reader was at a moment. source: "read" (on the screen), "listen" (read aloud). */
export interface Place {
  id: number
  book: string
  block: number
  off: number
  progress: number
  time: number
  source: string
  snippet: string
}
/** A highlighted passage from (b1, o1) to (b2, o2) – block index and character offset. */
export interface Highlight {
  id: number
  book: string
  b1: number
  o1: number
  b2: number
  o2: number
  color: number
  note: string
  text: string
  created: number
}
export interface Lookup {
  id: number
  word: string
  lemma: string
  book: string
  block: number
  off: number
  sentence: string
  time: number
}
/** A word of the word list with its flash-card schedule; status 0 new, 1 learning, 2 known. */
export interface Word extends SrsState {
  id: number
  key: string
  word: string
  meaning: string
  ipa: string
  sentence: string
  book: string
  block: number
  off: number
  status: number
  created: number
}
interface Review {
  id: number
  word: number
  time: number
  grade: number
}

/** A table held in memory; every change is also written to the database, row by row. */
class Table<T> {
  rows = new Map<string, T>()
  constructor(private name: string) {}
  async load() {
    const all = await idb.range<{ k: string; v: T }>('rows', this.name + ':')
    this.rows = new Map(all.map((r) => [r.k, r.v]))
  }
  set(changes: [string | number, T | undefined][]) {
    if (!changes.length) return
    for (const [k, v] of changes) v === undefined ? this.rows.delete(String(k)) : this.rows.set(String(k), v)
    idb
      .batch('rows', changes.map(([k, v]) => [this.name + ':' + k, v === undefined ? undefined : { k: String(k), v }]))
      .catch((e) => console.error('storage', e))
  }
  put(k: string | number, v: T) {
    this.set([[k, v]])
  }
  del(k: string | number) {
    this.set([[k, undefined]])
  }
  get(k: string | number) {
    return this.rows.get(String(k))
  }
  all() {
    return [...this.rows.values()]
  }
}

let lastId = 0
/** Ids grow with time and are never reused. */
const newId = () => (lastId = Math.max(Date.now(), lastId + 1))

/** Highlights, lookups, the word list, card reviews, places and reading times. */
class Store {
  /** Incremented on every change: screens read it to follow. */
  readonly version = signal(0)
  private hl = new Table<Highlight>('hl')
  private lk = new Table<Lookup>('lk')
  private wd = new Table<Word>('wd')
  private rv = new Table<Review>('rv')
  private pl = new Table<Place>('pl')
  /** Seconds read per day; per book; per book and day ("book|day"); words caught ("key|day" → book). */
  private day = new Table<number>('day')
  private bookTime = new Table<number>('bt')
  private bookDay = new Table<number>('bd')
  private caught = new Table<string>('ct')

  async load() {
    await Promise.all([this.hl, this.lk, this.wd, this.rv, this.pl, this.day, this.bookTime, this.bookDay, this.caught].map((t) => t.load()))
    this.changed()
  }

  private changed() {
    this.version.value++
  }

  // ---------------------------------------------------------------- reading time

  addReading(day: string, seconds: number) {
    this.day.put(day, (this.day.get(day) ?? 0) + seconds)
  }
  readingSeconds = (day: string) => this.day.get(day) ?? 0
  readingDays = () => new Map(this.day.rows)
  totalReadingSeconds = () => this.day.all().reduce((a, b) => a + b, 0)
  addBookTime(book: string, day: string, seconds: number) {
    this.bookTime.put(book, this.bookSeconds(book) + seconds)
    const k = book + '|' + day
    this.bookDay.put(k, (this.bookDay.get(k) ?? 0) + seconds)
  }
  bookSeconds = (book: string) => this.bookTime.get(book) ?? 0
  /** Days a book was read on with the seconds, oldest first. */
  bookDays(book: string): [string, number][] {
    const out: [string, number][] = []
    for (const [k, v] of this.bookDay.rows) if (k.startsWith(book + '|')) out.push([k.slice(book.length + 1), v])
    return out.sort((a, b) => (a[0] < b[0] ? -1 : 1))
  }

  /** Notes a caught word, once a day; true when it is new today. */
  addCaught(key: string, day: string, book: string): boolean {
    const k = key + '|' + day
    if (this.caught.get(k) !== undefined) return false
    this.caught.put(k, book)
    return true
  }
  caughtCount = () => this.caught.rows.size
  caughtOn = (day: string) => [...this.caught.rows.keys()].filter((k) => k.endsWith('|' + day)).length

  // ---------------------------------------------------------------- places

  /** The places of a book, newest first. */
  places = (book: string) => this.pl.all().filter((p) => p.book === book).sort((a, b) => b.time - a.time)
  lastPlace = (book: string): Place | undefined => this.places(book)[0]
  /** Adds a place, or overwrites one of a moment ago; keeps the newest 200 of the book. */
  savePlace(p: Omit<Place, 'id'>, replace?: number) {
    const id = replace ?? newId()
    this.pl.put(id, { ...p, id })
    this.pl.set(this.places(p.book).slice(200).map((x) => [x.id, undefined]))
    this.changed()
  }
  deletePlace(id: number) {
    this.pl.del(id)
    this.changed()
  }
  deletePlaces(book: string) {
    this.pl.set(this.places(book).map((x) => [x.id, undefined]))
    this.changed()
  }

  // ---------------------------------------------------------------- highlights

  highlights = (book: string) => this.hl.all().filter((h) => h.book === book).sort((a, b) => a.b1 - b.b1 || a.o1 - b.o1)
  allHighlights = () => this.hl.all().sort((a, b) => b.created - a.created)
  highlightCount = () => this.hl.rows.size
  notedHighlightCount = () => this.hl.all().filter((h) => h.note.trim()).length
  addHighlight(h: Omit<Highlight, 'id' | 'created'>): Highlight {
    const x = { ...h, id: newId(), created: Date.now() }
    this.restoreHighlight(x)
    return x
  }
  restoreHighlight(h: Highlight) {
    this.hl.put(h.id, h)
    this.changed()
  }
  updateHighlight(id: number, c: Partial<Pick<Highlight, 'color' | 'note'>>) {
    const h = this.hl.get(id)
    if (h) this.restoreHighlight({ ...h, ...c })
  }
  deleteHighlight(id: number) {
    this.hl.del(id)
    this.changed()
  }

  // ---------------------------------------------------------------- lookups

  addLookup(l: Omit<Lookup, 'id' | 'time'>) {
    // the same word in the same paragraph again (e.g. a second tap) is not a new lookup
    const old = this.lk.all().find((x) => x.lemma === l.lemma && x.book === l.book && x.block === l.block)
    const x = old ? { ...old, time: Date.now() } : { ...l, id: newId(), time: Date.now() }
    this.lk.put(x.id, x)
    this.changed()
  }
  lookups = () => this.lk.all().sort((a, b) => b.time - a.time)
  lookupCount = (lemma: string) => this.lk.all().filter((l) => l.lemma.toLowerCase() === lemma.toLowerCase()).length
  /** How many times each word was looked up (lower case). */
  lookupCounts() {
    const m = new Map<string, number>()
    for (const l of this.lk.all()) m.set(l.lemma.toLowerCase(), (m.get(l.lemma.toLowerCase()) ?? 0) + 1)
    return m
  }
  bookLookups = (book: string) => this.lk.all().filter((l) => l.book === book).length
  deleteLookup(id: number) {
    this.lk.del(id)
    this.changed()
  }
  clearLookups() {
    this.lk.set(this.lk.all().map((l) => [l.id, undefined]))
    this.changed()
  }

  // ---------------------------------------------------------------- word list

  words = () => this.wd.all().sort((a, b) => b.created - a.created)
  /** Words read in a book, in the order of the book. */
  bookWordList = (book: string) => this.wd.all().filter((w) => w.book === book).sort((a, b) => a.block - b.block || a.off - b.off)
  word(word: string): Word | undefined {
    const k = lemmaKey(word)
    return this.wd.all().find((w) => w.key === k)
  }
  wordById = (id: number) => this.wd.get(id)
  /** Keys of the words being learned (new or learning): they are underlined in the book. */
  learningKeys = () => new Set(this.wd.all().filter((w) => w.status < 2).map((w) => w.key))
  addWord(w: Pick<Word, 'word' | 'meaning' | 'ipa' | 'sentence' | 'book' | 'block' | 'off'>) {
    if (this.word(w.word)) return
    const now = Date.now()
    this.restoreWord({ ...w, id: newId(), key: lemmaKey(w.word), status: 0, created: now, due: now, ivl: 0, ease: 2.5, reps: 0, lapses: 0 })
  }
  restoreWord(w: Word) {
    this.wd.put(w.id, w)
    this.changed()
  }
  updateWord(id: number, c: { meaning?: string; status?: number }) {
    const w = this.wd.get(id)
    if (!w) return
    this.restoreWord({ ...w, ...c, ...(c.status === 0 ? { due: Date.now(), ivl: 0, reps: 0 } : {}) })
  }
  deleteWord(id: number) {
    this.wd.del(id)
    this.rv.set(this.rv.all().filter((r) => r.word === id).map((r) => [r.id, undefined]))
    this.changed()
  }
  knownCount = () => this.wd.all().filter((w) => w.status === 2).length

  // ---------------------------------------------------------------- reviews

  /** Saves an answer: the new schedule plus a line in the review log. */
  review(w: Word, s: SrsState, grade: number) {
    this.wd.put(w.id, { ...w, ...s, status: s.ivl >= KNOWN_DAYS ? 2 : 1 })
    const id = newId()
    this.rv.put(id, { id, word: w.id, time: Date.now(), grade })
    this.changed()
  }
  reviewCount = () => this.rv.rows.size
  reviewsSince = (time: number) => this.rv.all().filter((r) => r.time >= time).length
  /** Number of new cards started since a time. */
  newStartedSince(time: number) {
    const before = new Set<number>()
    const since = new Set<number>()
    for (const r of this.rv.all()) (r.time < time ? before : since).add(r.word)
    return [...since].filter((w) => !before.has(w)).length
  }
  /** Days (yyyy-mm-dd) with at least one review. */
  reviewDays = () => new Set(this.rv.all().map((r) => localDay(new Date(r.time))))
}

/** yyyy-mm-dd in local time. */
export function localDay(d = new Date()): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}
export function addDays(day: string, n: number): string {
  const d = new Date(day + 'T12:00')
  d.setDate(d.getDate() + n)
  return localDay(d)
}

export const store = new Store()
