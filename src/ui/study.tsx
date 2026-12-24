/** Learning: flash cards with spaced repetition. */
import { useSignal } from '@preact/signals'
import { useEffect, useState } from 'preact/hooks'
import type { Result } from '../lib/dict'
import { dicts } from '../lib/dicts'
import { t } from '../lib/i18n'
import { library } from '../lib/library'
import { prefs } from '../lib/prefs'
import { next } from '../lib/srs'
import { addDays, localDay, store, type Word } from '../lib/store'
import { Button, EmptyState, IconButton, Progress } from './kit'
import { pronounce } from './lookup'

const todayStart = () => new Date(localDay() + 'T00:00').getTime()

/** Cards for now: those due, then new words up to today's limit. */
export function studyQueue(now = Date.now()): Word[] {
  const all = store.words()
  const due = all.filter((w) => w.status < 2 && (w.status === 1 || w.reps > 0) && w.due <= now).sort((a, b) => a.due - b.due)
  const left = Math.max(0, prefs.newPerDay - store.newStartedSince(todayStart()))
  return [...due, ...all.filter((w) => w.status === 0 && w.reps === 0).sort((a, b) => a.created - b.created).slice(0, left)]
}

/** Days in a row with at least one review; today may still be missing. */
function reviewStreak(): number {
  const days = store.reviewDays()
  let d = localDay()
  if (!days.has(d)) d = addDays(d, -1)
  let n = 0
  for (; days.has(d); d = addDays(d, -1)) n++
  return n
}

export function StudyTab() {
  const session = useSignal(false)
  store.version.value
  if (session.value) return <Session onClose={() => (session.value = false)} />
  const words = store.words()
  if (!words.length)
    return <main class="content column"><EmptyState icon="school" title={t('learn_empty_title')} text={t('learn_empty_text')} /></main>
  const n = studyQueue().length
  const tomorrow = studyQueue(Date.now() + 86_400_000).length
  const stat = (v: number, label: string) => (
    <div class="card stat">
      <h2>{v}</h2>
      <span class="small dim">{label}</span>
    </div>
  )
  return (
    <main class="content padded">
      <div class="card pri cards-now">
        <div class="huge">{n || '✓'}</div>
        <b>{t(n ? 'cards_now' : 'all_done')}</b>
        {n ? <Button onClick={() => (session.value = true)}>{t('start_learning')}</Button> : tomorrow > 0 && <div>{t('cards_tomorrow', tomorrow)}</div>}
      </div>
      <div class="stats">
        {stat(reviewStreak(), t('streak_days'))}
        {stat(store.reviewsSince(todayStart()), t('reviewed_today'))}
      </div>
      <div class="stats">
        {['status_new', 'status_learning', 'status_known'].map((s, i) => stat(words.filter((w) => w.status === i).length, t(s)))}
      </div>
      <p class="small dim">{t('learn_how')}</p>
    </main>
  )
}

const GRADES: [string, string][] = [['grade_again', 'err'], ['grade_hard', 'ter'], ['grade_good', 'pri'], ['grade_easy', 'sec']]

function delayText(ms: number): string {
  const min = ms / 60_000
  if (min < 1) return t('ivl_now')
  if (min < 60) return t('ivl_min', Math.floor(min))
  if (min < 1440) return t('ivl_hour', Math.floor(min / 60))
  if (min < 43_200) return t('ivl_day', Math.floor((min + 720) / 1440))
  return t('ivl_month', Math.floor(min / 43_200))
}

function Session({ onClose }: { onClose: () => void }) {
  const [queue, setQueue] = useState(() => studyQueue().map((w) => w.id))
  const [done, setDone] = useState(0)
  const [back, setBack] = useState(false)
  const [entry, setEntry] = useState<Result | null>(null)
  store.version.value
  const w = queue.length ? store.wordById(queue[0]) : undefined
  const lang = (w && library.get(w.book)?.lang) ?? 'en'
  useEffect(() => {
    setEntry(null)
    if (!w) return
    let on = true
    void dicts.lookup(w.word, lang, prefs.target).then((r) => {
      if (!on) return
      setEntry(r)
      const m = r.shortTranslation(3) || r.shortDefinition()
      if (!w.meaning && m) store.updateWord(w.id, { meaning: m })
    })
    return () => void (on = false)
  }, [w?.id])
  const top = (
    <div class="row">
      <IconButton icon="close" label={t('close')} onClick={onClose} />
      <Progress value={done + queue.length ? done / (done + queue.length) : 1} />
      <b class="pct">{queue.length}</b>
    </div>
  )
  if (!w)
    return (
      <main class="content column padded">
        {top}
        <div class="empty">
          <div class="huge">🎉</div>
          <h2>{t('session_done', done)}</h2>
          <Button onClick={onClose}>{t('finish')}</Button>
        </div>
      </main>
    )
  const reverse = prefs.direction === 'rev' || (prefs.direction === 'mixed' && w.id % 2 === 1)
  const meaning = w.meaning || (entry ? entry.shortTranslation(3) || entry.shortDefinition() : '')
  const word = (
    <>
      <div class="card-word">{w.word}</div>
      <IconButton icon="volume_up" label={t('pronounce')} onClick={() => pronounce(w.word, lang)} />
    </>
  )
  const def = entry?.shortDefinition()
  const answer = (grade: number) => {
    const s = next(w, grade)
    store.review(w, s, grade)
    const rest = queue.slice(1)
    // cards that come back within the session are asked again at the end
    if (s.due - Date.now() < 20 * 60_000) rest.push(w.id)
    else setDone(done + 1)
    setQueue(rest)
    setBack(false)
  }
  return (
    <main class="content column padded study">
      {top}
      <div class="card low flash" onClick={() => setBack(true)}>
        {reverse ? <h2>{meaning || '…'}</h2> : word}
        {w.sentence && <InSentence s={w.sentence} word={w.word} hide={reverse && !back} />}
        {!back ? (
          <div class="hint">{t('tap_to_show')}</div>
        ) : (
          <div class="answer">
            <hr />
            {reverse ? word : <h2>{meaning}</h2>}
            <div class="ipa">{w.ipa || entry?.ipa}</div>
            {def && def !== meaning && <p class="dim">{def}</p>}
          </div>
        )}
      </div>
      {!back ? (
        <Button kind="tonal" class="wide" onClick={() => setBack(true)}>{t('show_answer')}</Button>
      ) : (
        <div class="grades">
          {GRADES.map(([label, c], i) => (
            <button type="button" class={c} key={label} onClick={() => answer(i)}>
              <b>{t(label)}</b>
              <span class="tiny">{delayText(next(w, i).due - Date.now())}</span>
            </button>
          ))}
        </div>
      )}
    </main>
  )
}

function InSentence({ s, word, hide }: { s: string; word: string; hide: boolean }) {
  const i = s.toLowerCase().indexOf(word.toLowerCase())
  if (i < 0) return <i>{hide ? '' : s}</i>
  return (
    <i>
      {s.slice(0, i)}
      <b class="accent">{hide ? '_'.repeat(Math.min(12, Math.max(3, word.length))) : s.slice(i, i + word.length)}</b>
      {s.slice(i + word.length)}
    </i>
  )
}
