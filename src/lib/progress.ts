/** Experience points, levels and trophies, all worked out from what the app already keeps. */
import { library } from './library'
import { finishedBooks, prefs } from './prefs'
import { readingTime } from './reading'
import { localDay, store } from './store'

export function totals() {
  const fin = [...finishedBooks().keys()]
  const minutes = Math.floor([...readingTime.days().values()].reduce((a, b) => a + b, 0) / 60)
  const t = {
    minutes,
    reviews: store.reviewCount(),
    caught: store.caughtCount(),
    caughtToday: store.caughtOn(localDay()),
    known: store.knownCount(),
    finished: fin.length,
    finishedLangs: new Set(fin.map((id) => library.get(id)?.lang).filter(Boolean)).size,
    record: prefs.streakRecord,
    highlights: store.highlightCount(),
    notes: store.notedHighlightCount(),
  }
  return { ...t, xp: t.minutes + t.reviews * 2 + t.caught * 3 + t.known * 10 + t.finished * 100 }
}
export type Totals = ReturnType<typeof totals>

/** XP needed to reach a level (1-based): 0, 60, 180, 360, 600, … */
export const need = (level: number) => (60 * level * (level - 1)) / 2
export function level(xp: number): number {
  let l = 1
  while (need(l + 1) <= xp) l++
  return l
}
export const levelName = (l: number) => 'level_' + Math.min(10, Math.max(1, l))

/** id, icon, reached; the name is the string "t_<id>", the description "t_<id>_d". */
export const trophies: [string, string, (t: Totals) => boolean][] = [
  ['book1', '📗', (t) => t.finished >= 1],
  ['book5', '📚', (t) => t.finished >= 5],
  ['book10', '🏛', (t) => t.finished >= 10],
  ['langs2', '🌍', (t) => t.finishedLangs >= 2],
  ['streak7', '🔥', (t) => t.record >= 7],
  ['streak30', '🌟', (t) => t.record >= 30],
  ['streak100', '💎', (t) => t.record >= 100],
  ['hours10', '⏳', (t) => t.minutes >= 600],
  ['hours100', '🕰', (t) => t.minutes >= 6000],
  ['caught10', '✨', (t) => t.caught >= 10],
  ['caught100', '🎯', (t) => t.caught >= 100],
  ['hl10', '🖍', (t) => t.highlights >= 10],
  ['hl50', '🌈', (t) => t.highlights >= 50],
  ['hl100', '📒', (t) => t.highlights >= 100],
  ['notes10', '✍️', (t) => t.notes >= 10],
  ['cards100', '🃏', (t) => t.reviews >= 100],
  ['cards1000', '🧠', (t) => t.reviews >= 1000],
]

/** Trophies reached but not shown yet; marks them as shown. */
export function newTrophies() {
  const t = totals()
  const seen = prefs.trophiesSeen.split(',').filter(Boolean)
  const fresh = trophies.filter(([id, , ok]) => !seen.includes(id) && ok(t))
  if (fresh.length) prefs.trophiesSeen = [...seen, ...fresh.map((f) => f[0])].join(',')
  return fresh
}
