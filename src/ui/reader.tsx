/** The reader: the page of the book and everything around it. */
import { useSignal } from '@preact/signals'
import { useEffect, useRef, useState } from 'preact/hooks'
import { checkTrophies, message, openBook, pop, push, stack, type Screen } from '../app'
import type { BookText, Pos, Span } from '../lib/booktext'
import { before } from '../lib/booktext'
import { copyText, plainText, safeName, shareFile, shareText } from '../lib/export'
import { history } from '../lib/history'
import { cap, fmtNum, langName, t } from '../lib/i18n'
import { library, type BookInfo } from '../lib/library'
import { checkOcr, onOcrDone } from '../lib/ocr'
import { finishedBooks, prefs } from '../lib/prefs'
import { readingTime } from '../lib/reading'
import { readAloud } from '../lib/speech'
import { localDay, store, type Highlight } from '../lib/store'
import { allWords, learningKey, lemmaKey, sentenceAt } from '../lib/text'
import { Button, Chip, ChoiceDialog, Icon, IconButton, Menu, moreButton, READ_LANGS, Slider, Spinner, useBack, type IconName } from './kit'
import { Colors, LookupPanel, removeHighlight, SentencePanel, type Query, type SentenceQuery } from './lookup'
import { Page, type Hit, type Place } from './page'
import { DisplaySheet, finishedCard, FinishedDialog, HistorySheet, NoteDialog, NotesSheet, SearchSheet, TocSheet, TranslateDialog, type Finished } from './sheets'
import { barColor, Brightness, isDark, pageColors } from './theme'

type At = Extract<Screen, { name: 'reader' }>

export function ReaderScreen({ s }: { s: At }) {
  const [book, setBook] = useState<{ text: BookText; images: Record<string, Blob> } | null>(null)
  const info = library.get(s.id)
  useEffect(() => {
    let on = true
    library
      .read(s.id)
      .catch(() => null)
      .then((b) => {
        if (!on) return
        if (b) {
          library.update(s.id, { opened: Date.now() })
          // one frame for the title, then the page is laid out
          requestAnimationFrame(() => setTimeout(() => on && setBook(b)))
        } else {
          message(t('err_damaged', library.get(s.id)?.title ?? ''))
          pop()
        }
      })
    return () => void (on = false)
  }, [])
  if (!info) return null
  if (!book)
    return (
      <div class="loading">
        <Spinner />
        <b>{info.title}</b>
      </div>
    )
  return <Reader s={s} info={info} doc={book.text} images={book.images} />
}

/** Measures how fast the reader reads (characters a minute), from steady forward movement. */
class SpeedMeter {
  private pos = -1
  private time = 0
  sample(pos: number) {
    const now = Date.now()
    const dc = pos - this.pos
    const dt = now - this.time
    if (this.pos >= 0 && dc >= 1 && dc <= 6000 && dt >= 2000 && dt <= 180_000) {
      const cpm = (dc * 60_000) / dt
      if (cpm >= 200 && cpm <= 6000) {
        const min = dt / 60_000
        const have = Math.min(60, prefs.readMinutes)
        prefs.readSpeed = prefs.readSpeed <= 0 ? cpm : (prefs.readSpeed * have + cpm * min) / (have + min)
        prefs.readMinutes += min
      }
    }
    this.pos = pos
    this.time = now
  }
}

type SheetName = 'toc' | 'search' | 'notes' | 'display' | 'history' | 'lang'

function Reader({ s, info, doc, images }: { s: At; info: BookInfo; doc: BookText; images: Record<string, Blob> }) {
  const host = useRef<HTMLDivElement>(null)
  const page = useRef<Page>(null as unknown as Page)
  const bars = useSignal(false)
  const lookup = useSignal<Query | null>(null)
  const sentence = useSignal<SentenceQuery | null>(null)
  const selected = useSignal<Span | null>(null)
  const sheet = useSignal<SheetName | null>(null)
  const noteFor = useSignal<Highlight | null>(null)
  const translating = useSignal<string | null>(null)
  const returnTo = useSignal<Place | null>(null)
  const place = useSignal<Place>({ block: info.block, frac: info.frac })
  const perPage = useSignal(0)
  const caught = useSignal<string | null>(null)
  const finished = useSignal<Finished | null>(null)
  /** Where listening stopped, to the sentence: reading aloud goes on there until the page is scrolled. */
  const resumeAt = useRef<Pos | null>(s.block === undefined && info.at > 0 ? { block: info.block, off: info.at } : null)
  const userScroll = useRef(0)
  const session = useRef({ start: info.progress, upTo: -1, moved: false, looked: new Set<string>(), speed: new SpeedMeter() }).current

  const bright = prefs.brightAuto ? null : prefs.brightness
  const sun = bright !== null && Brightness.sun(bright)
  const colors = pageColors(sun ? 'sun' : prefs.page, isDark())
  const reading = readAloud.active.value && readAloud.bookId.value === info.id
  const spoken = reading ? readAloud.current.value : null
  const version = store.version.value

  const listening = () => readAloud.active.value && readAloud.bookId.value === info.id
  const historyAt = (p: Place) => ({ book: info.id, block: p.block, off: 0, progress: doc.progress(p.block, p.frac), source: listening() ? ('listen' as const) : ('read' as const), snippet: doc.text(p.block) })

  const clearSelection = () => {
    page.current.select(null)
    selected.value = null
  }
  const closeLookup = () => {
    lookup.value = null
    page.current.setFocus(null)
  }
  const closeSentence = () => {
    sentence.value = null
    clearSelection()
  }

  function startReading(at?: Pos) {
    let p = at ?? resumeAt.current
    if (!p) {
      const r = page.current.el.getBoundingClientRect()
      const top = page.current.hit(r.left + r.width / 2, r.top + 72, false)
      p = top ? { block: top.block, off: sentenceAt(doc.text(top.block), top.off, info.lang)[0] } : { block: page.current.now().block, off: 0 }
    }
    readAloud.start(doc, library.get(info.id) ?? info, p.block, p.off)
  }

  /** Words being learned in paragraphs read past, without looking them up, are "caught". */
  function readPast(from: number, to: number) {
    const keys = store.learningKeys()
    if (!keys.size) return
    const day = localDay()
    for (let b = from; b < to; b++) {
      const text = doc.text(b)
      for (const [a, e] of allWords(text)) {
        const word = text.slice(a, e)
        const key = learningKey(word, keys, info.lang)
        if (key && !session.looked.has(key) && store.addCaught(key, day, info.id)) {
          caught.value = word
          setTimeout(() => caught.value === word && (caught.value = null), 2600)
        }
      }
    }
  }

  function celebrate(last: number, p: number) {
    const seen = new Set(prefs.milestones.split(',').filter(Boolean))
    for (const m of [25, 50, 75]) {
      const k = `${info.id}:${m}`
      if (p * 100 >= m && session.start * 100 < m && !seen.has(k)) {
        prefs.milestones = [...seen.add(k)].join(',')
        message(t('milestone_' + m))
      }
    }
    if ((last >= doc.items.length - 1 || p >= 0.995) && session.moved && session.start < 0.995 && !finishedBooks().has(info.id)) {
      const day = Math.floor(new Date(localDay() + 'T00:00Z').getTime() / 86_400_000)
      prefs.finished = [...prefs.finished.split(';').filter(Boolean), `${info.id}=${day}`].join(';')
      finished.value = finishedCard(info)
    }
  }

  function settle() {
    const pg = page.current
    if (!pg?.el.isConnected || !pg.height) return
    const p = pg.now()
    const progress = doc.progress(p.block, p.frac)
    place.value = p
    // while this book is read aloud, reading aloud keeps the place (to the sentence)
    if (!listening()) library.update(info.id, { ...p, progress, ...(resumeAt.current ? {} : { at: -1 }) })
    history.moved(historyAt(p))
    if (session.upTo < 0) session.upTo = p.block
    else if (p.block > session.upTo) {
      if (p.block - session.upTo <= 40) readPast(session.upTo, p.block)
      session.upTo = p.block
      session.moved = true
    }
    const last = pg.bottom()
    celebrate(last.block, progress)
    const pos = doc.charAt(p.block, p.frac)
    session.speed.sample(pos)
    const shown = doc.charAt(last.block, last.frac) - pos
    if (shown > 200) perPage.value = perPage.value ? Math.round((perPage.value * 3 + shown) / 4) : shown
  }

  function openLookup(w: Span) {
    const text = doc.text(w.start.block)
    const [a, b] = sentenceAt(text, w.start.off, info.lang)
    page.current.setFocus(w)
    const word = doc.textOf(w).replace(/\s+/g, ' ')
    lookup.value = { word, sentence: text.slice(a, b), book: info.id, block: w.start.block, off: w.start.off, from: info.lang, paragraph: text }
    // keep the word above the panel
    const r = page.current.lineOf(w.start)
    if (r && r.y > page.current.height * 0.4) page.current.reveal(w.start, page.current.height * 0.26, true)
  }

  function tap(n: number, h: Hit | null) {
    if (n === 1) {
      // the dictionary opened from a sentence closes first, then the sentence
      if (lookup.value) return closeLookup()
      if (selected.value || sentence.value) return closeSentence()
      if (h?.onText) {
        let at = 0
        const run = doc.items[h.block].runs.find((r) => (at += r.text.length) > h.off)
        if (run?.href) {
          if (run.href.startsWith('#')) {
            const to = doc.anchors.get(run.href.slice(1))
            if (to !== undefined) jump(() => page.current.go({ block: to, frac: 0 }))
          } else if (/^https?:/.test(run.href)) window.open(run.href, '_blank', 'noopener')
          return
        }
      }
      bars.value = !bars.value
      return
    }
    if (!h?.onText) return
    bars.value = false
    if (n === 2) {
      const w = page.current.wordAt(h)
      if (!w) return
      closeSentence()
      openLookup(w)
      return
    }
    const text = doc.text(h.block)
    const [a, b] = sentenceAt(text, h.off, info.lang)
    if (b <= a) return
    closeLookup()
    page.current.select({ start: { block: h.block, off: a }, end: { block: h.block, off: b } })
    sentence.value = { text: text.slice(a, b), block: h.block, start: a, end: b, lang: info.lang }
  }

  /** Goes somewhere else in the book; "back to where I was" is offered for a while. */
  function jump(go: () => void) {
    const from = page.current.now()
    resumeAt.current = null
    go()
    returnTo.value = from
    setTimeout(() => returnTo.value === from && (returnTo.value = null), 12_000)
  }

  // events of the page call the functions of the last rendering
  const live = useRef({ tap, settle })
  live.current = { tap, settle }

  useEffect(() => {
    const pg = new Page(doc, images, info.lang, {
      onTap: (n, h) => live.current.tap(n, h),
      onSelect: (done) => {
        sentence.value = null
        lookup.value = null
        pg.setFocus(null)
        bars.value = false
        selected.value = done ? pg.selection : null
      },
      onUserScroll: () => {
        userScroll.current = Date.now()
        resumeAt.current = null
      },
      onSettle: () => live.current.settle(),
      onTouch: () => readingTime.touch(),
    })
    page.current = pg
    host.current!.append(pg.el)
    applyStyle()
    const max = doc.items.length - 1
    pg.start(s.block !== undefined ? { block: s.block, frac: 0 } : { block: Math.min(info.block, max), frac: info.frac })
    if (s.block !== undefined) pg.reveal({ block: s.block, off: s.off ?? 0 })
    else if (resumeAt.current && !listening()) pg.reveal(resumeAt.current)
    pg.el.focus({ preventScroll: true })

    readingTime.readerBook = info.id
    readingTime.touch()
    checkOcr(info.id)
    const ocr = onOcrDone((id) => id === info.id && message(t('ocr_done'), t('ocr_reload'), () => openBook(id)))
    // read aloud since you last read on the screen: say where that was
    const places = store.places(info.id)
    const read = places.find((p) => p.source === 'read')
    if (!listening() && read && places[0].source === 'listen' && Math.abs(read.progress - info.progress) >= 0.003)
      message(t('history_hint', Math.floor(read.progress * 100) + '%'), t('history_title'), () => (sheet.value = 'history'))
    history.begin(historyAt(pg.now()))
    if (s.listen) startReading()

    const hidden = () => document.hidden && live.current.settle()
    const keys = (e: KeyboardEvent) => {
      if ((e.target as Element).closest?.('input,textarea,button') || pg.el.closest('[inert]') || document.querySelector('#over > *') || e.metaKey || e.ctrlKey || e.altKey) return
      const dir = { PageDown: 1, ArrowRight: 1, ' ': e.shiftKey ? -1 : 1, PageUp: -1, ArrowLeft: -1 }[e.key]
      if (e.key === 'Escape') {
        if (lookup.value) closeLookup()
        else if (selected.value || sentence.value) closeSentence()
        else bars.value = !bars.value
      } else if (dir) {
        e.preventDefault()
        pg.turn(dir)
        readingTime.touch()
      } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') pg.el.scrollBy({ top: e.key === 'ArrowDown' ? 60 : -60 })
    }
    document.addEventListener('visibilitychange', hidden)
    addEventListener('keydown', keys)
    return () => {
      live.current.settle()
      if (!listening()) history.end(historyAt(pg.now()))
      // leaving the book stops reading it aloud
      if (readAloud.bookId.value === info.id && !stack.value.some((x) => x.name === 'reader' && x.id === info.id)) readAloud.stop()
      if (readingTime.readerBook === info.id) readingTime.readerBook = null
      ocr()
      document.removeEventListener('visibilitychange', hidden)
      removeEventListener('keydown', keys)
      pg.destroy()
    }
  }, [])

  function applyStyle() {
    page.current?.setStyle({
      fontSize: prefs.fontSize, lineHeight: prefs.lineHeight, sans: prefs.font === 'sans', justify: prefs.justify, side: [14, 24, 40][prefs.margin] ?? 24,
      bold: sun, invert: colors.dark && prefs.invertImages, dark: colors.dark,
    })
  }
  const first = useRef(true)
  useEffect(() => {
    if (first.current) first.current = false
    else applyStyle()
  }, [prefs.fontSize, prefs.lineHeight, prefs.font, prefs.justify, prefs.margin, prefs.invertImages, sun, colors.dark])
  useEffect(() => {
    page.current.setHighlights(store.highlights(info.id))
    page.current.setLearning(prefs.markWords ? store.learningKeys() : new Set())
  }, [version, prefs.markWords])
  useEffect(() => page.current.setLang(info.lang), [info.lang])
  const hl = store.highlights(info.id)
  const noted = hl.filter((h) => h.note).length
  useEffect(() => void (hl.length && checkTrophies()), [hl.length, noted])

  // the page follows the sentence being read, unless the reader has just scrolled
  useEffect(() => {
    page.current.setSpoken(spoken)
    if (!spoken || !prefs.ttsFollow || Date.now() - userScroll.current < 6000) return
    const pg = page.current
    const end = pg.lineOf({ block: spoken.block, off: spoken.end }, true)
    const h = pg.height
    if (!end) return
    if (end.y < -h || end.y > 2 * h) pg.reveal({ block: spoken.block, off: spoken.start }, h * 0.25)
    else if (end.y > h * 0.74 || end.y < h * 0.12) pg.reveal({ block: spoken.block, off: spoken.start }, h * 0.22, true)
  }, [spoken])
  useEffect(() => {
    if (!readAloud.noVoice.value || !reading) return
    readAloud.noVoice.value = false
    message(t('no_voice'))
  }, [readAloud.noVoice.value, reading])

  // the bar of the phone in the colour of the page
  useEffect(() => {
    barColor.value = bars.value ? null : colors.bg
    return () => void (barColor.value = null)
  }, [colors.bg, bars.value])
  useWakeLock(prefs.keepScreenOn)

  const highlightAt = (p: Pos) => hl.find((h) => !before(p, { block: h.b1, off: h.o1 }) && before(p, { block: h.b2, off: h.o2 }))
  const mark = (sp: Span, color: number, text: string) => store.addHighlight({ book: info.id, b1: sp.start.block, o1: sp.start.off, b2: sp.end.block, o2: sp.end.off, color, note: '', text })

  const q = lookup.value
  const sq = sentence.value
  const sel = selected.value
  const quiet = !q && !sq && !sel
  const qh = q && highlightAt(q)
  const shade = bright === null ? 0 : Brightness.shade(bright)
  const chapter = doc.chapterOf(place.value.block)?.title
  const copy = async (text: string) => void ((await copyText(text)) && message(t('copied')))

  return (
    <div class="reader" style={{ '--page-bg': colors.bg, '--page-fg': colors.fg, '--page-dim': colors.dim }}>
      <div class="page-host" ref={host} />
      {bars.value && (
        <>
          <Back on={() => (bars.value = false)} />
          <header class="topbar reader-bar">
            <IconButton icon="arrow_back" label={t('back')} onClick={pop} />
            <div class="grow titles">
              <b class="ellipsis">{info.title}</b>
              {chapter && <span class="small dim ellipsis">{chapter}</span>}
            </div>
            <IconButton icon="search" label={t('search')} onClick={() => (sheet.value = 'search')} />
            <IconButton icon="bookmarks" label={t('book_notes')} onClick={() => (sheet.value = 'notes')} />
            <IconButton icon="format_size" label={t('display')} onClick={() => (sheet.value = 'display')} />
            <Menu
              button={moreButton}
              items={[
                { text: t('book_language_value', cap(langName(info.lang))), icon: 'language', onClick: () => (sheet.value = 'lang') },
                { text: t('read_aloud'), icon: 'headphones', onClick: () => ((bars.value = false), startReading()) },
                { text: t('history_title'), icon: 'history', onClick: () => (sheet.value = 'history') },
                ...(/\.pdf$/i.test(info.file)
                  ? [{ text: t('export_pdf'), icon: 'picture_as_pdf' as IconName, onClick: async () => void shareFile(safeName(info.title) + '.pdf', 'application/pdf', (await library.original(info.id))!) }]
                  : []),
                { text: t('export_text'), icon: 'description', onClick: () => shareFile(safeName(info.title) + '.txt', 'text/plain', plainText(info, doc)) },
                { text: t('settings'), icon: 'settings', onClick: () => push({ name: 'settings' }) },
              ]}
            />
          </header>
        </>
      )}
      {bars.value && quiet && (
        <BottomBar
          doc={doc} place={place.value} reading={reading}
          onToc={() => (sheet.value = 'toc')} onHistory={() => (sheet.value = 'history')}
          onListen={() => ((bars.value = false), startReading())}
          onJump={(p) => jump(() => page.current.go({ block: doc.blockAt(p), frac: 0 }))}
        />
      )}
      {returnTo.value && quiet && (
        <div class={'return' + (bars.value || reading ? ' up' : '')}>
          <Chip icon="undo" onClick={() => (page.current.go(returnTo.value!), (returnTo.value = null))}>{t('jump_back')}</Chip>
        </div>
      )}
      {sel && !sq && (
        <SelectionBar
          onClose={clearSelection}
          onColor={(c) => (mark(sel, c, doc.textOf(sel)), clearSelection())}
          actions={[
            ['edit_note', t('note'), () => ((noteFor.value = mark(sel, 0, doc.textOf(sel))), clearSelection())],
            ['menu_book', t('dictionary'), () => (clearSelection(), openLookup(sel))],
            ['translate', t('translate'), () => ((translating.value = doc.textOf(sel)), clearSelection())],
            ['content_copy', t('copy'), () => (void copy(doc.textOf(sel)), clearSelection())],
            ['ios_share', t('share'), async () => (clearSelection(), (await shareText(doc.textOf(sel) + '\n— ' + info.title)) || message(t('copied')))],
          ]}
        />
      )}
      {quiet && reading && !bars.value && <PlayerBar />}
      {quiet && !reading && !bars.value && <ProgressLine doc={doc} place={place.value} perPage={perPage.value} onListen={() => startReading()} />}
      {sq && !q && (
        <>
          <Back on={closeSentence} />
          <SentencePanel
            q={sq} onClose={closeSentence}
            onHighlight={(c) => (mark({ start: { block: sq.block, off: sq.start }, end: { block: sq.block, off: sq.end } }, c, sq.text), closeSentence())}
            onReadAloud={() => (closeSentence(), startReading({ block: sq.block, off: sq.start }))}
            onWord={(w, l) => {
              const text = doc.text(sq.block)
              const at = text.indexOf(w, sq.start)
              lookup.value = { word: w, sentence: sq.text, book: info.id, block: sq.block, off: at < 0 ? sq.start : at, from: l, paragraph: text }
            }}
          />
        </>
      )}
      {q && (
        <>
          <Back on={closeLookup} />
          <LookupPanel
            q={q} closeOnTap onClose={closeLookup}
            highlight={qh ? { h: qh, onColor: (color) => store.updateHighlight(qh.id, { color }), onNote: () => (noteFor.value = qh), onDelete: () => removeHighlight(qh) } : undefined}
            onResult={(r) => {
              if (prefs.collectLookups && !r.empty) store.addLookup({ word: q.word, lemma: r.lemma, book: q.book, block: q.block, off: q.off, sentence: q.sentence })
              session.looked.add(lemmaKey(r.lemma)).add(lemmaKey(q.word))
            }}
          />
        </>
      )}
      {caught.value && <div class="caught">{t('caught_pill', caught.value)}</div>}
      {shade > 0 && <div class="shade" style={{ opacity: shade }} />}
      {prefs.tipReader && <Tip />}

      {sheet.value === 'toc' && <TocSheet doc={doc} current={place.value.block} onClose={() => (sheet.value = null)} onPick={(b) => ((sheet.value = null), (bars.value = false), jump(() => page.current.go({ block: b, frac: 0 })))} />}
      {sheet.value === 'search' && (
        <SearchSheet
          doc={doc} onClose={() => (sheet.value = null)}
          onPick={(p, len) => {
            sheet.value = null
            bars.value = false
            jump(() => page.current.reveal(p))
            const f = { start: p, end: { block: p.block, off: p.off + len } }
            page.current.setFocus(f)
            setTimeout(() => page.current.focus === f && page.current.setFocus(null), 3000)
          }}
        />
      )}
      {sheet.value === 'notes' && <NotesSheet info={info} doc={doc} onClose={() => (sheet.value = null)} onPick={(p) => ((sheet.value = null), (bars.value = false), jump(() => page.current.reveal(p)))} />}
      {sheet.value === 'history' && <HistorySheet info={info} doc={doc} onClose={() => (sheet.value = null)} onPick={(p) => ((sheet.value = null), (bars.value = false), jump(() => page.current.reveal(p)))} />}
      {sheet.value === 'display' && <DisplaySheet onClose={() => (sheet.value = null)} />}
      {sheet.value === 'lang' && <ChoiceDialog title={t('book_language')} options={READ_LANGS} value={info.lang} label={(l) => cap(langName(l))} onClose={() => (sheet.value = null)} onPick={(lang) => library.update(info.id, { lang })} />}
      {noteFor.value && <NoteDialog initial={noteFor.value.note} onClose={() => (noteFor.value = null)} onSave={(note) => store.updateHighlight(noteFor.value!.id, { note })} />}
      {translating.value && <TranslateDialog text={translating.value} from={info.lang} onClose={() => (translating.value = null)} />}
      {finished.value && <FinishedDialog c={finished.value} onClose={() => ((finished.value = null), checkTrophies())} />}
    </div>
  )
}

/** While it is shown, "back" does this. */
function Back({ on }: { on: () => void }) {
  useBack(on)
  return null
}

/** Keeps the screen on while the page is in front. */
function useWakeLock(on: boolean) {
  useEffect(() => {
    if (!on || !navigator.wakeLock) return
    let lock: WakeLockSentinel | null = null
    let gone = false
    const ask = () => {
      if (document.hidden) return
      navigator.wakeLock.request('screen').then((l) => (gone ? void l.release() : (lock = l)), () => {})
    }
    ask()
    document.addEventListener('visibilitychange', ask)
    return () => {
      gone = true
      document.removeEventListener('visibilitychange', ask)
      void lock?.release()
    }
  }, [on])
}

function BottomBar({ doc, place, reading, onToc, onHistory, onListen, onJump }: { doc: BookText; place: Place; reading: boolean; onToc: () => void; onHistory: () => void; onListen: () => void; onJump: (p: number) => void }) {
  const drag = useSignal<number | null>(null)
  const p = drag.value ?? doc.progress(place.block, place.frac)
  const chapter = doc.chapterOf(drag.value === null ? place.block : doc.blockAt(drag.value))?.title
  return (
    <footer class="bottombar">
      <div class="row">
        <IconButton icon="list" label={t('contents')} disabled={!doc.headings.length} onClick={onToc} />
        <IconButton icon="history" label={t('history_title')} onClick={onHistory} />
        <Slider label={t('contents')} min={0} max={1} step={0.001} value={p} onInput={(v) => (drag.value = v)} onDone={(v) => ((drag.value = null), onJump(v))} />
        <b class="pct">{Math.floor(p * 100)}%</b>
        {!reading && <IconButton icon="headphones" label={t('read_aloud')} onClick={onListen} />}
      </div>
      {chapter && <div class="small dim ellipsis center">{chapter}</div>}
    </footer>
  )
}

function SelectionBar({ onClose, onColor, actions }: { onClose: () => void; onColor: (c: number) => void; actions: [IconName, string, () => void][] }) {
  useBack(onClose)
  return (
    <div class="panel selection">
      <div class="row">
        <b>{t('highlight')}</b>
        <Colors onPick={onColor} />
        <span class="grow" />
        <IconButton icon="close" label={t('close')} onClick={onClose} />
      </div>
      <div class="row between">
        {actions.map(([icon, label, f]) => (
          <button type="button" class="action" key={icon} onClick={f}>
            <Icon name={icon} />
            <span class="ellipsis">{label}</span>
          </button>
        ))}
      </div>
    </div>
  )
}

const duration = (min: number) => (min < 1 ? t('dur_under_min') : min < 60 ? t('dur_min', min) : t('dur_hm', Math.floor(min / 60), min % 60))

/** Bottom line: time left in the chapter, in the book, or the page (a tap changes it), and the percentage. */
function ProgressLine({ doc, place, perPage, onListen }: { doc: BookText; place: Place; perPage: number; onListen: () => void }) {
  const pos = doc.charAt(place.block, place.frac)
  const speed = prefs.readSpeed
  const known = speed > 0 && prefs.readMinutes >= 2
  const left = (end: number) => duration(Math.round(Math.max(0, end - pos) / speed))
  const text = [
    () => (known ? t('left_in_chapter', left(doc.chapterEnd(place.block))) : t('learning_speed')),
    () => (known ? t('left_in_book', left(doc.total)) : t('learning_speed')),
    () => (perPage ? t('page_of', Math.floor(pos / perPage) + 1, Math.floor(doc.total / perPage) + 1) : ''),
    () => '',
  ][prefs.progressMode]?.()
  return (
    <div class="progress-line">
      <button type="button" class="left ellipsis" onClick={() => (prefs.progressMode = (prefs.progressMode + 1) % 4)}>{text || '\u00a0'}</button>
      <button type="button" aria-label={t('read_aloud')} onClick={onListen}><Icon name="headphones" size={20} /></button>
      <span>{Math.round(doc.progress(place.block, place.frac) * 100)}%</span>
    </div>
  )
}

const times = (v: number) => fmtNum(Math.round(v * 10) / 10) + '×'

function PlayerBar() {
  const playing = readAloud.playing.value
  return (
    <div class="player">
      <IconButton icon="skip_previous" label={t('previous_sentence')} onClick={() => readAloud.previous()} />
      <IconButton class="play" icon={playing ? 'pause' : 'play_arrow'} label={t(playing ? 'pause' : 'resume')} onClick={readAloud.toggle} />
      <IconButton icon="skip_next" label={t('next_sentence')} onClick={() => readAloud.next()} />
      <Menu
        items={[0.7, 0.8, 0.9, 1, 1.1, 1.2, 1.3, 1.5, 1.7].map((v) => ({ text: times(v), onClick: () => readAloud.setSpeed(v) }))}
        button={(open) => <Button kind="text" onClick={open}>{times(prefs.ttsSpeed)}</Button>}
      />
      <button type="button" class="voice ellipsis" onClick={() => push({ name: 'voices' })}>{readAloud.voiceName.value || t('phone_voice')}</button>
      <IconButton icon="close" label={t('stop')} onClick={() => readAloud.stop()} />
    </div>
  )
}

function Tip() {
  const close = () => (prefs.tipReader = false)
  useBack(close)
  return (
    <div class="scrim center">
      <div class="dialog tip">
        <h2>{t('tip_title')}</h2>
        {[['👆👆', 'tip_tap_word'], ['👆👆👆', 'tip_triple'], ['🎧', 'tip_listen'], ['✋', 'tip_long_press'], ['☰', 'tip_menu']].map(([i, k]) => (
          <p key={k}><span>{i}</span>{t(k)}</p>
        ))}
        <div class="actions"><Button onClick={close}>{t('got_it')}</Button></div>
      </div>
    </div>
  )
}
