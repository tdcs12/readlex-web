/**
 * Spaced repetition (SM-2 as in Anki, simplified): every answer sets when the card comes back.
 * Grades: 0 again, 1 hard, 2 good, 3 easy.
 */
export interface SrsState {
  due: number
  ivl: number
  ease: number
  reps: number
  lapses: number
}
/** A word whose interval reached this many days counts as known. */
export const KNOWN_DAYS = 21
const MIN = 60_000
const DAY = 86_400_000

export function next(w: SrsState, grade: number, now = Date.now()): SrsState {
  let { ease, reps, lapses, ivl } = w
  let delay: number
  if (grade === 0) {
    if (reps > 0) lapses++
    reps = 0
    ease = Math.max(1.3, ease - 0.2)
    ivl = 0
    delay = MIN
  } else if (grade === 1) {
    ease = Math.max(1.3, ease - 0.15)
    if (reps === 0) {
      ivl = 0
      delay = 10 * MIN
    } else {
      ivl = Math.max(1, ivl * 1.2)
      delay = ivl * DAY
    }
  } else if (grade === 2) {
    ivl = reps === 0 ? 1 : reps === 1 ? 3 : Math.max(ivl + 1, ivl * ease)
    reps++
    delay = ivl * DAY
  } else {
    ivl = reps === 0 ? 4 : Math.max(ivl + 2, ivl * ease * 1.3)
    ease += 0.15
    reps++
    delay = ivl * DAY
  }
  return { due: now + Math.round(delay), ivl, ease, reps, lapses }
}
