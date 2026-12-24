/** Reading time, level, week, streak, reading calendar, caught words, finished books, trophies. */
import { useSignal } from '@preact/signals'
import { useEffect, useRef, useState } from 'preact/hooks'
import { cap, fmtDate, readTime, shortDate, t } from '../lib/i18n'
import { library } from '../lib/library'
import { finishedBooks } from '../lib/prefs'
import { level, levelName, need, totals, trophies } from '../lib/progress'
import { MAX_FREEZES, monday, streakStats, type StreakStats } from '../lib/reading'
import { addDays, localDay, store } from '../lib/store'
import { IconButton, Progress, TopBar } from './kit'
import { finishedCard, FinishedDialog, type Finished } from './sheets'

export function AchievementsScreen() {
  const [day, setDay] = useState(localDay())
  const s = streakStats()
  const x = totals()
  const lv = level(x.xp)
  return (
    <div class="screen">
      <TopBar title={t('progress_title')} />
      <main class="content padded gap">
        <TimeCard s={s} day={day} onDay={setDay} />
        <div class="card pri">
          <h2>{t('level_fmt', lv, t(levelName(lv)))}</h2>
          <Progress value={(x.xp - need(lv)) / (need(lv + 1) - need(lv))} />
          <b>{t('xp_fmt', x.xp, need(lv + 1))}</b>
          <div class="small">{t('xp_how')}</div>
        </div>
        <Week s={s} />
        <Heatmap s={s} day={day} onDay={setDay} />
        <div class="card">
          <b>{t('caught_title')}</b>
          <div>{t('caught_fmt', x.caughtToday, x.caught)}</div>
          <div class="small dim">{t('caught_explain')}</div>
        </div>
        <FinishedBooks />
        <h3>{t('trophies_title')}</h3>
        <div class="trophies">
          {trophies.map(([id, icon, ok]) => {
            const reached = ok(x)
            return (
              <div class={'card' + (reached ? ' ter' : ' locked')} key={id}>
                <span class="trophy">{reached ? icon : '🔒'}</span>
                <b class="small">{t('t_' + id)}</b>
                <span class="tiny">{t(`t_${id}_d`)}</span>
              </div>
            )
          })}
        </div>
      </main>
    </div>
  )
}

const daysBetween = (a: string, b: string) => Math.round((Date.parse(b + 'T00:00Z') - Date.parse(a + 'T00:00Z')) / 86_400_000)

function TimeCard({ s, day, onDay }: { s: StreakStats; day: string; onDay: (d: string) => void }) {
  const today = localDay()
  const secs = s.days.get(day) ?? 0
  const mon = monday(today)
  const month = today.slice(0, 8) + '01'
  const lastEnd = addDays(month, -1)
  const lastMonth = lastEnd.slice(0, 8) + '01'
  const periods = [
    ['period_this_week', mon, today],
    ['period_last_week', addDays(mon, -7), addDays(mon, -1)],
    ['period_this_month', month, today],
    ['period_last_month', lastMonth, lastEnd],
  ]
  const sum = (a: string, b: string) => [...s.days].reduce((n, [d, x]) => n + (d >= a && d <= b ? x : 0), 0)
  const first = [...s.days].filter(([, x]) => x > 0).map(([d]) => d).sort()[0]
  const all = sum('', '9')
  const span = first ? Math.max(1, daysBetween(first, today) + 1) : 1
  const label = day === today ? t('time_today') : day === addDays(today, -1) ? t('time_yesterday') : cap(fmtDate(Date.parse(day + 'T12:00'), { weekday: 'long', month: 'long', day: 'numeric' }))
  return (
    <div class="card">
      <b>{t('time_title')}</b>
      <div class="row day">
        <IconButton icon="keyboard_arrow_left" label={t('time_prev_day')} disabled={day <= addDays(today, -730)} onClick={() => onDay(addDays(day, -1))} />
        <div class="grow center">
          <div class="small dim">{label}</div>
          <h2 class={secs >= s.goal * 60 ? 'ter' : ''}>{readTime(secs)}</h2>
        </div>
        <IconButton icon="keyboard_arrow_right" label={t('time_next_day')} disabled={day >= today} onClick={() => onDay(addDays(day, 1))} />
      </div>
      <table>
        <thead>
          <tr><th /><th>{t('col_total')}</th><th>{t('col_avg')}</th></tr>
        </thead>
        <tbody>
          {periods.map(([k, a, b]) => (
            <tr key={k}><td>{t(k)}</td><td>{readTime(sum(a, b))}</td><td>{readTime(Math.floor(sum(a, b) / (daysBetween(a, b) + 1)))}</td></tr>
          ))}
        </tbody>
      </table>
      {first && <div class="small dim">{t('time_overall', readTime(Math.floor((all * 7) / span)), readTime(Math.floor((all * 30.44) / span)))}</div>}
    </div>
  )
}

function Week({ s }: { s: StreakStats }) {
  const share = Math.min(1, s.weekMinutes / Math.max(1, s.weekGoal))
  const len = 2 * Math.PI * 50
  const stat = (icon: string, label: string, v: string | number) => <div class="row"><span class="grow">{icon}  {label}</span><b>{v}</b></div>
  return (
    <div class="card">
      <div class="row week">
        <svg width="112" height="112" viewBox="0 0 112 112" role="img" aria-label={`${s.weekMinutes} / ${s.weekGoal}`}>
          <circle cx="56" cy="56" r="50" class="track" />
          <circle cx="56" cy="56" r="50" class={'arc' + (share >= 1 ? ' full' : '')} stroke-dasharray={`${share * len} ${len}`} transform="rotate(-90 56 56)" />
          <text x="56" y="58" class="n">{s.weekMinutes}</text>
          <text x="56" y="76" class="g">/ {s.weekGoal}</text>
        </svg>
        <div class="grow">
          <b>{t('week_title')}</b>
          <div class="small dim">{t('week_goal_fmt', s.weekGoal)}</div>
          {stat('🔥', t('stat_streak'), s.streak)}
          {stat('🏆', t('stat_record'), s.record)}
          {stat('🧊', t('stat_freezes'), `${s.freezes} / ${MAX_FREEZES}`)}
        </div>
      </div>
      <div class="small dim">{t('freeze_explain')}</div>
    </div>
  )
}

/** Days as squares, a column a week (Monday on top); darker = more reading. */
function Heatmap({ s, day, onDay }: { s: StreakStats; day: string; onDay: (d: string) => void }) {
  const box = useRef<HTMLDivElement>(null)
  const weeks = useSignal(16)
  useEffect(() => {
    const o = new ResizeObserver(([e]) => (weeks.value = Math.max(4, Math.min(53, Math.floor((e.contentRect.width + 3) / 17)))))
    o.observe(box.current!)
    return () => o.disconnect()
  }, [])
  const goal = s.goal * 60
  const grade = (x: number) => (x <= 0 ? 0 : x < goal / 2 ? 1 : x < goal ? 2 : x < goal * 2 ? 3 : 4)
  const today = localDay()
  const start = addDays(monday(today), -7 * (weeks.value - 1))
  return (
    <div class="card">
      <b>{t('heatmap_title')}</b>
      <div class="heat" ref={box}>
        {Array.from({ length: weeks.value * 7 }, (_, i) => {
          const d = addDays(start, i)
          if (d > today) return <i key={d} class="none" />
          const c = (s.frozen.has(d) ? 'frozen' : 'g' + grade(s.days.get(d) ?? 0)) + (d === day ? ' picked' : d === today ? ' today' : '')
          return <i key={d} class={c} title={`${shortDate(d)}: ${readTime(s.days.get(d) ?? 0)}`} onClick={() => onDay(d)} />
        })}
      </div>
      <div class="row tiny legend">
        {t('heat_less')}
        {[0, 1, 2, 3, 4].map((g) => <i key={g} class={'g' + g} />)}
        {t('heat_more')}
        <i class="frozen" />
        {t('heat_frozen')}
      </div>
    </div>
  )
}

function FinishedBooks() {
  const card = useSignal<Finished | null>(null)
  const list = [...finishedBooks()].map(([id, d]) => ({ info: library.get(id), day: new Date(d * 86_400_000).toISOString().slice(0, 10) })).filter((x) => x.info).sort((a, b) => (a.day < b.day ? 1 : -1))
  return (
    <div class="card">
      <b>{t('books_done_title')}</b>
      {!list.length && <div class="small dim">{t('books_done_empty')}</div>}
      {list.map(({ info, day }) => (
        <div class="row done" key={info!.id} role="button" tabIndex={0} onClick={() => (card.value = finishedCard(info!))}>
          <div class="grow">
            <div class="clamp2">{info!.title}</div>
            <div class="tiny">{shortDate(day)}</div>
          </div>
          <b>{readTime(store.bookSeconds(info!.id))}</b>
        </div>
      ))}
      {card.value && <FinishedDialog c={card.value} onClose={() => (card.value = null)} />}
    </div>
  )
}
