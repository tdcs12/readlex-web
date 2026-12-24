/** The sheets and dialogs of the reader: contents, search, notebook, display, history, note, translation, finished. */
import { useSignal } from '@preact/signals'
import { useEffect, useMemo, useRef, useState } from 'preact/hooks'
import { message } from '../app'
import type { BookText, Heading, Pos } from '../lib/booktext'
import { copyText, notebookMarkdown, quote, safeName, shareFile, shareText, type Entry } from '../lib/export'
import { ago, cap, fmtDate, langName, readTime, shortDate, t, tn } from '../lib/i18n'
import type { BookInfo } from '../lib/library'
import { prefs } from '../lib/prefs'
import { readingTime } from '../lib/reading'
import { addDays, localDay, store, type Highlight, type Place, type Word } from '../lib/store'
import { translate } from '../lib/translate'
import { Button, Chip, Confirm, Dialog, Icon, IconButton, Menu, moreButton, Segmented, Sheet, Slider, Toggle } from './kit'
import { removeHighlight, Translating } from './lookup'
import { QuoteCard } from './quote'
import { Brightness, hlColor, isDark, pageColors } from './theme'

export function TocSheet({ doc, current, onClose, onPick }: { doc: BookText; current: number; onClose: () => void; onPick: (b: number) => void }) {
  const now = doc.chapterOf(current)
  const active = useRef<HTMLButtonElement>(null)
  useEffect(() => active.current?.scrollIntoView({ block: 'center' }), [])
  return (
    <Sheet onClose={onClose} header={<h2>{t('contents')}</h2>}>
      {doc.headings.map((h) => (
        <button type="button" key={h.block} ref={h === now ? active : undefined} class={'toc' + (h === now ? ' on' : '')} style={{ paddingLeft: 24 + 16 * Math.min(3, Math.max(0, h.level - 1)) }} onClick={() => onPick(h.block)}>
          <span class="clamp2">{h.title}</span>
        </button>
      ))}
    </Sheet>
  )
}

interface Found {
  block: number
  off: number
  before: string
  hit: string
  after: string
}
const LIMIT = 300
function find(doc: BookText, q: string): Found[] {
  const out: Found[] = []
  const lq = q.toLowerCase()
  for (let i = 0; i < doc.items.length && out.length < LIMIT; i++) {
    const s = doc.text(i)
    const ls = s.toLowerCase()
    for (let k = ls.indexOf(lq); k >= 0 && out.length < LIMIT; k = ls.indexOf(lq, k + lq.length)) {
      const a = Math.max(0, k - 40)
      const e = Math.min(s.length, k + q.length + 60)
      out.push({ block: i, off: k, before: (a > 0 ? '…' : '') + s.slice(a, k), hit: s.slice(k, k + q.length), after: s.slice(k + q.length, e) + (e < s.length ? '…' : '') })
    }
  }
  return out
}

export function SearchSheet({ doc, onClose, onPick }: { doc: BookText; onClose: () => void; onPick: (p: Pos, len: number) => void }) {
  const [query, setQuery] = useState('')
  const [results, setResults] = useState<Found[] | null>(null)
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => input.current?.focus(), [])
  useEffect(() => {
    const q = query.trim()
    if (q.length < 2) return setResults(null)
    const x = setTimeout(() => setResults(find(doc, q)), 250)
    return () => clearTimeout(x)
  }, [query])
  return (
    <Sheet
      tall onClose={onClose}
      header={
        <label class="search">
          <Icon name="search" />
          <input ref={input} type="search" enterkeyhint="search" autocomplete="off" autocapitalize="off" placeholder={t('search_in_book')} value={query} onInput={(e) => setQuery(e.currentTarget.value)} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} />
        </label>
      }
    >
      {results && <div class="label pad">{results.length ? t('matches', results.length >= LIMIT ? LIMIT + '+' : results.length) : t('no_matches')}</div>}
      {results?.map((f) => (
        <button type="button" class="item" key={f.block + ':' + f.off} onClick={() => onPick(f, f.hit.length)}>
          <div class="tiny accent ellipsis">{doc.chapterOf(f.block)?.title}</div>
          <div>{f.before}<mark>{f.hit}</mark>{f.after}</div>
        </button>
      ))}
    </Sheet>
  )
}

export function PlaceRow({ p, doc, withDate, onClick }: { p: Place; doc: BookText; withDate?: boolean; onClick: () => void }) {
  const ch = doc.chapterOf(p.block)?.title
  const time = fmtDate(p.time, withDate ? { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' } : { hour: '2-digit', minute: '2-digit' })
  return (
    <button type="button" class="item with-icon" onClick={onClick}>
      <Icon name={p.source === 'listen' ? 'headphones' : 'auto_stories'} size={20} class="accent" />
      <div class="grow">
        <div class="ellipsis strong small">{[time, Math.round(p.progress * 100) + '%', ch].filter(Boolean).join('  ·  ')}</div>
        {p.snippet.trim() && <i class="clamp2 dim">„{p.snippet.trim()}”</i>}
      </div>
    </button>
  )
}

/** "Where was I?": where reading or listening began and ended, newest first, by day. */
export function HistorySheet({ info, doc, onClose, onPick }: { info: BookInfo; doc: BookText; onClose: () => void; onPick: (p: Place) => void }) {
  const confirm = useSignal(false)
  store.version.value
  const places = store.places(info.id)
  const days = new Map<string, Place[]>()
  for (const p of places) {
    const d = localDay(new Date(p.time))
    days.set(d, [...(days.get(d) ?? []), p])
  }
  const today = localDay()
  const label = (d: string) => {
    const date = fmtDate(new Date(d + 'T12:00').getTime(), { weekday: 'long', month: 'long', day: 'numeric' })
    return d === today ? `${t('time_today')} · ${date}` : d === addDays(today, -1) ? `${t('time_yesterday')} · ${date}` : cap(date)
  }
  return (
    <Sheet
      tall onClose={onClose}
      header={
        <div class="row">
          <div class="grow">
            <h2>{t('history_title')}</h2>
            <div class="small dim">{t('history_sub')}</div>
          </div>
          {places.length > 0 && <IconButton icon="delete_sweep" label={t('history_clear')} onClick={() => (confirm.value = true)} />}
        </div>
      }
    >
      {!places.length && <p class="pad dim">{t('history_empty')}</p>}
      {[...days].map(([d, list]) => (
        <div key={d}>
          <h3 class="pad">{label(d)}</h3>
          {list.map((p) => <PlaceRow key={p.id} p={p} doc={doc} onClick={() => onPick(p)} />)}
        </div>
      ))}
      {confirm.value && <Confirm title={t('history_clear')} text={t('history_clear_text')} ok={t('delete')} onOk={() => store.deletePlaces(info.id)} onClose={() => (confirm.value = false)} />}
    </Sheet>
  )
}

/** A highlight, with a menu to copy, share, draw as a card or delete it. */
export function HighlightRow({ h, book, source, onClick }: { h: Highlight; book?: string; source: string; onClick: () => void }) {
  const card = useSignal(false)
  return (
    <div class="item hl-row" role="button" tabIndex={0} onClick={onClick}>
      <span class="hl-bar" style={{ background: hlColor(h.color) }} />
      <div class="grow">
        {book && <div class="tiny accent ellipsis">{book}</div>}
        <div class="clamp5">{h.text}</div>
        {h.note && <i class="small dim">{h.note}</i>}
        <div class="tiny">{ago(h.created)}</div>
      </div>
      <Menu
        button={moreButton}
        items={[
          { text: t('copy'), icon: 'content_copy', onClick: async () => void ((await copyText(quote(h, source))) && message(t('copied'))) },
          { text: t('share'), icon: 'share', onClick: async () => void ((await shareText(quote(h, source))) || message(t('copied'))) },
          { text: t('qc_title'), icon: 'image', onClick: () => (card.value = true) },
          { text: t('highlight_delete'), icon: 'delete', onClick: () => removeHighlight(h) },
        ]}
      />
      {card.value && <QuoteCard h={h} source={source} onClose={() => (card.value = false)} />}
    </div>
  )
}

function WordRow({ w, onClick }: { w: Word; onClick: () => void }) {
  return (
    <button type="button" class="item with-icon" onClick={onClick}>
      <Icon name="translate" size={20} class="ter" />
      <div class="grow">
        <div class="clamp2"><b>{w.word}</b>{w.meaning && `  —  ${w.meaning}`}</div>
        {w.sentence && <i class="small dim clamp2">„{w.sentence}”</i>}
      </div>
    </button>
  )
}

/** The notebook of a book: highlights, saved words and places together, in the order of the book. */
export function NotesSheet({ info, doc, onClose, onPick }: { info: BookInfo; doc: BookText; onClose: () => void; onPick: (p: Pos) => void }) {
  const filter = useSignal<'all' | 'h' | 'w' | 'p'>('all')
  const v = store.version.value
  const all = useMemo(
    () =>
      [
        ...store.highlights(info.id).map((h): Entry => ({ h, block: h.b1, off: h.o1, time: h.created })),
        ...store.bookWordList(info.id).map((w): Entry => ({ w, block: w.block, off: w.off, time: w.created })),
        ...store.places(info.id).map((p): Entry => ({ p, block: p.block, off: p.off, time: p.time })),
      ].sort((a, b) => a.block - b.block || a.off - b.off || a.time - b.time),
    [v, info.id],
  )
  const count = (k: string) => all.filter((e) => k in e).length
  const shown = filter.value === 'all' ? all : all.filter((e) => filter.value in e)
  const source = info.title + (info.author ? ', ' + info.author : '')
  let last: Heading | undefined
  return (
    <Sheet
      tall onClose={onClose}
      header={
        <>
          <div class="row">
            <div class="grow">
              <h2>{t('nb_title')}</h2>
              <div class="small dim">{t('nb_sub')}</div>
            </div>
            {shown.length > 0 && <IconButton icon="ios_share" label={t('nb_export')} onClick={() => shareFile(safeName(info.title) + '.md', 'text/markdown', notebookMarkdown(info, doc, shown))} />}
          </div>
          <div class="chips scroll">
            <Chip on={filter.value === 'all'} onClick={() => (filter.value = 'all')}>{t('nb_all')} {all.length}</Chip>
            <Chip on={filter.value === 'h'} onClick={() => (filter.value = 'h')}>{t('highlights')} {count('h')}</Chip>
            <Chip on={filter.value === 'w'} onClick={() => (filter.value = 'w')}>{t('tab_words')} {count('w')}</Chip>
            <Chip on={filter.value === 'p'} onClick={() => (filter.value = 'p')}>{t('history_title')} {count('p')}</Chip>
          </div>
        </>
      }
    >
      {!shown.length && <p class="pad dim">{t(filter.value === 'h' ? 'no_highlights_book' : 'nb_empty')}</p>}
      {shown.map((e, i) => {
        const ch = doc.chapterOf(e.block)
        const title = (i === 0 || ch !== last) && ch?.title.trim()
        last = ch
        const pick = () => onPick(e)
        return (
          <div key={('h' in e ? 'h' + e.h.id : 'w' in e ? 'w' + e.w.id : 'p' + e.p.id)}>
            {title && <h3 class="pad clamp2">{title}</h3>}
            {'h' in e ? <HighlightRow h={e.h} source={source} onClick={pick} /> : 'w' in e ? <WordRow w={e.w} onClick={pick} /> : <PlaceRow p={e.p} doc={doc} withDate onClick={pick} />}
          </div>
        )
      })}
    </Sheet>
  )
}

export function DisplaySheet({ onClose }: { onClose: () => void }) {
  const v = prefs.brightness
  const auto = prefs.brightAuto
  const note = auto ? 'brightness_auto_sub' : v < 0.35 ? 'brightness_dim_sub' : Brightness.sun(v) ? 'brightness_sun_sub' : null
  return (
    <Sheet clear onClose={onClose}>
      <div class="pad display">
        <div class="row">
          <b class="grow">{t('brightness')}</b>
          <Chip on={auto} onClick={() => (prefs.brightAuto = !auto)}>{t('brightness_phone')}</Chip>
        </div>
        <div class="row">
          <Icon name="dark_mode" size={20} class="dim" />
          <Slider class={auto ? 'off' : ''} label={t('brightness')} min={0} max={1} step={0.01} value={v} onInput={(x) => ((prefs.brightness = x), (prefs.brightAuto = false))} />
          <Icon name="wb_sunny" size={22} class="dim" />
        </div>
        {note && <div class="small dim">{t(note)}</div>}
        <b>{t('page_color')}</b>
        <div class="row between">
          {['auto', 'white', 'sepia', 'gray', 'black'].map((k) => {
            const c = pageColors(k, isDark())
            return (
              <button type="button" class={'page-color' + (prefs.page === k ? ' on' : '')} key={k} onClick={() => (prefs.page = k)}>
                <i style={{ background: c.bg, color: c.fg }}>Aa</i>
                <span>{t('page_' + k)}</span>
              </button>
            )
          })}
        </div>
        <b>{t('font')}</b>
        <Segmented value={prefs.font} onPick={(k) => (prefs.font = k)} options={[['serif', <span class="serif">{t('font_serif')}</span>], ['sans', t('font_sans')]]} />
        <div class="row">
          <b class="grow">{t('font_size')}</b>
          <button type="button" class="size" aria-label={t('font_size') + ' −'} onClick={() => (prefs.fontSize = Math.max(12, prefs.fontSize - 1))}>A−</button>
          <span class="num">{prefs.fontSize}</span>
          <button type="button" class="size big" aria-label={t('font_size') + ' +'} onClick={() => (prefs.fontSize = Math.min(34, prefs.fontSize + 1))}>A+</button>
        </div>
        <b>{t('line_spacing')}</b>
        <Slider label={t('line_spacing')} min={1.2} max={2.1} step={0.05} value={prefs.lineHeight} onInput={(x) => (prefs.lineHeight = x)} />
        <b>{t('margins')}</b>
        <Segmented value={prefs.margin} onPick={(k) => (prefs.margin = k)} options={[[0, t('margin_narrow')], [1, t('margin_normal')], [2, t('margin_wide')]]} />
      </div>
      <Toggle title={t('justify')} value={prefs.justify} onChange={(x) => (prefs.justify = x)} />
      <Toggle title={t('invert_images')} sub={t('invert_images_sub')} value={prefs.invertImages} onChange={(x) => (prefs.invertImages = x)} />
    </Sheet>
  )
}

export function NoteDialog({ initial, onClose, onSave }: { initial: string; onClose: () => void; onSave: (s: string) => void }) {
  const box = useRef<HTMLTextAreaElement>(null)
  useEffect(() => box.current?.focus(), [])
  return (
    <Dialog
      title={t('note')} onClose={onClose}
      actions={
        <>
          <Button kind="text" onClick={onClose}>{t('cancel')}</Button>
          <Button kind="text" onClick={() => (onSave(box.current!.value.trim()), onClose())}>{t('save')}</Button>
        </>
      }
    >
      <textarea ref={box} rows={4} placeholder={t('note_hint')} defaultValue={initial} />
    </Dialog>
  )
}

export function TranslateDialog({ text, from, onClose }: { text: string; from: string; onClose: () => void }) {
  const [result, setResult] = useState<string | null | undefined>(undefined)
  useEffect(() => void translate(text, from, prefs.target).then(setResult), [])
  return (
    <Dialog title={t('translation_to', langName(prefs.target))} onClose={onClose} actions={<Button kind="text" onClick={onClose}>{t('close')}</Button>}>
      <i class="dim pre">{text}</i>
      {result === undefined ? (
        <Translating />
      ) : result === null ? (
        <p class="error">{t('translate_failed')}</p>
      ) : (
        <div class="result">
          <div class="pre">{result}</div>
          <div class="tiny">{t('machine_translation')}</div>
        </div>
      )}
    </Dialog>
  )
}

export interface Finished {
  title: string
  seconds: number
  lookups: number
  words: number
  days: [string, number][]
}
export function finishedCard(info: BookInfo): Finished {
  readingTime.flush()
  return { title: info.title, seconds: store.bookSeconds(info.id), lookups: store.bookLookups(info.id), words: store.bookWordList(info.id).length, days: store.bookDays(info.id) }
}
export function FinishedDialog({ c, onClose }: { c: Finished; onClose: () => void }) {
  const read = c.days.filter((d) => d[1] >= 60)
  const best = read.reduce((a, b) => (b[1] > a[1] ? b : a), read[0])
  return (
    <Dialog title={t('finished_title')} onClose={onClose} actions={<Button kind="text" onClick={onClose}>{t('finished_ok')}</Button>}>
      <h3>{c.title}</h3>
      <div>{t('finished_time', readTime(c.seconds))}</div>
      {read.length > 0 && (
        <>
          <div>{tn('finished_days', read.length, read.length, shortDate(read[0][0]), shortDate(read[read.length - 1][0]))}</div>
          <div>{t('finished_avg', readTime(Math.floor(read.reduce((a, d) => a + d[1], 0) / read.length)))}</div>
          {read.length > 1 && <div>{t('finished_best', shortDate(best[0]), readTime(best[1]))}</div>}
        </>
      )}
      <div>{t('finished_lookups', c.lookups)}</div>
      <div>{t('finished_words', c.words)}</div>
      <p class="small ter">{t('finished_xp')}</p>
    </Dialog>
  )
}
