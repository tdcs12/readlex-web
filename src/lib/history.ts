/**
 * Reading history as bookmarks ("Where was I?"): where a reading or listening session began and ended, and in long
 * sessions a point after real progress. A start is noted unless the last place is recent (20 min) and practically the
 * same (0.3%); an end when the place moved (0.3%); in between only after 30 minutes and 2% of the book. A place within
 * 2 minutes of the previous one replaces it.
 */
import { store } from './store'

const MINUTE = 60_000
export interface At {
  book: string
  block: number
  off: number
  progress: number
  source: 'read' | 'listen'
  snippet: string
}
const near = (a: number, b: number) => Math.abs(a - b) < 0.003

function note(a: At, now: number) {
  const last = store.lastPlace(a.book)
  store.savePlace({ ...a, snippet: a.snippet.trim().slice(0, 160), time: now }, last && now - last.time < 2 * MINUTE ? last.id : undefined)
}

export const history = {
  begin(a: At) {
    const now = Date.now()
    const last = store.lastPlace(a.book)
    if (!last || now - last.time > 20 * MINUTE || !near(last.progress, a.progress)) note(a, now)
  },
  moved(a: At) {
    const now = Date.now()
    const last = store.lastPlace(a.book)
    if (!last || (now - last.time >= 30 * MINUTE && Math.abs(a.progress - last.progress) >= 0.02)) note(a, now)
  },
  end(a: At) {
    const last = store.lastPlace(a.book)
    if (!last || !near(last.progress, a.progress)) note(a, Date.now())
  },
}
