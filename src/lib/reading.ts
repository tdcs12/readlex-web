/**
 * Daily reading time and the reading streak. Seconds count while a book is open in front and was touched within the
 * last 2 minutes, or while a book is read aloud.
 */
import { signal } from '@preact/signals'
import { prefs } from './prefs'
import { addDays, localDay, store } from './store'

const STEP = 5
const IDLE = 2 * 60_000

class ReadingTime {
  /** Seconds read today. */
  readonly today = signal(0)
  /** Changes when the stored days change. */
  readonly version = signal(0)
  readerBook: string | null = null
  /** The book being read aloud now (set by the read-aloud code). */
  listening: () => string | null = () => null
  private lastTouch = 0
  private day = localDay()
  private pending = 0
  private pendingBooks = new Map<string, number>()

  start() {
    this.today.value = store.readingSeconds(this.day)
    setInterval(() => this.step(), STEP * 1000)
    document.addEventListener('visibilitychange', () => (document.hidden ? this.flush() : this.touch()))
    addEventListener('pagehide', () => this.flush())
  }

  touch() {
    this.lastTouch = Date.now()
  }

  private counting(): string | null {
    const l = this.listening()
    if (l) return l
    return this.readerBook && !document.hidden && Date.now() - this.lastTouch < IDLE ? this.readerBook : null
  }

  private step() {
    const now = localDay()
    if (now !== this.day) {
      this.flush()
      this.day = now
      this.today.value = 0
      this.version.value++
    }
    const book = this.counting()
    if (!book) return
    this.today.value += STEP
    this.pending += STEP
    this.pendingBooks.set(book, (this.pendingBooks.get(book) ?? 0) + STEP)
    if (this.pending >= 30) this.flush()
  }

  flush() {
    if (!this.pending) return
    store.addReading(this.day, this.pending)
    for (const [b, s] of this.pendingBooks) store.addBookTime(b, this.day, s)
    this.pending = 0
    this.pendingBooks.clear()
    this.version.value++
  }

  /** Seconds per day, with today's not yet saved ones. */
  days(): Map<string, number> {
    const m = store.readingDays()
    m.set(this.day, Math.max(m.get(this.day) ?? 0, this.today.value))
    return m
  }
}
export const readingTime = new ReadingTime()

export const MAX_FREEZES = 2
export interface StreakRun {
  streak: number
  freezes: number
  frozen: Set<string>
  best: number
}

/**
 * Days in a row with at least the goal. Every 7 days met earn a freeze (at most 2); a missed day uses one up and the
 * streak goes on. Today never breaks the streak. Worked out from the seconds per day, so a new goal applies back in time.
 */
export function streakRun(days: Map<string, number>, today: string, goalSeconds: number): StreakRun {
  let streak = 0
  let met = 0
  let freezes = 0
  let best = 0
  const frozen = new Set<string>()
  const first = [...days].filter(([d, s]) => s >= goalSeconds && d < today).map(([d]) => d).sort()[0]
  for (let d = first; d && d < today; d = addDays(d, 1)) {
    if ((days.get(d) ?? 0) >= goalSeconds) {
      streak++
      if (++met % 7 === 0) freezes = Math.min(MAX_FREEZES, freezes + 1)
    } else if (streak > 0 && freezes > 0) {
      freezes--
      frozen.add(d)
    } else {
      streak = 0
      met = 0
    }
    best = Math.max(best, streak)
  }
  if ((days.get(today) ?? 0) >= goalSeconds) streak++
  return { streak, freezes, frozen, best }
}

/** Monday of the week of a day. */
export function monday(day: string): string {
  const wd = (new Date(day + 'T12:00').getDay() + 6) % 7
  return addDays(day, -wd)
}

export interface StreakStats extends StreakRun {
  todayMinutes: number
  goal: number
  done: boolean
  record: number
  newRecord: boolean
  weekMinutes: number
  weekGoal: number
  days: Map<string, number>
}

export function streakStats(): StreakStats {
  readingTime.version.value // follow it
  const goal = prefs.readGoal
  const today = localDay()
  const days = readingTime.days()
  const secs = days.get(today) ?? 0
  const r = streakRun(days, today, goal * 60)
  let record = prefs.streakRecord
  let recordDay = prefs.streakRecordDay
  if (r.best > record) record = r.best
  if (r.streak > record) {
    record = r.streak
    recordDay = today
  }
  const done = secs >= goal * 60
  const mon = monday(today)
  let week = 0
  for (const [d, s] of days) if (d >= mon && d <= today) week += s
  return {
    ...r, days, goal, done, record, todayMinutes: Math.floor(secs / 60),
    newRecord: done && r.streak >= 2 && r.streak === record && recordDay === today,
    weekMinutes: Math.floor(week / 60), weekGoal: goal * 5,
  }
}

/** Keeps the longest streak in the settings (called outside of rendering). */
export function saveRecord(s: StreakStats) {
  if (s.record <= prefs.streakRecord) return
  if (s.streak === s.record) prefs.streakRecordDay = localDay()
  prefs.streakRecord = s.record
}
