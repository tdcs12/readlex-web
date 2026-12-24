/** The main screen: books, words, learning. */
import { useSignal } from '@preact/signals'
import { useEffect, useMemo } from 'preact/hooks'
import { checkTrophies, importFiles, importing, openBook, pickFiles, push, tab } from '../app'
import { dicts } from '../lib/dicts'
import { t, tn } from '../lib/i18n'
import { library, type BookInfo } from '../lib/library'
import { ocrRunning } from '../lib/ocr'
import { prefs } from '../lib/prefs'
import { readingTime, saveRecord, streakStats } from '../lib/reading'
import { localDay, store } from '../lib/store'
import { Button, Confirm, Cover, EmptyState, Icon, IconButton, Menu, moreButton, Progress } from './kit'
import { StudyTab, studyQueue } from './study'
import { WordsTab } from './words'

const pick = () => pickFiles((f) => void importFiles(f))

export function MainScreen() {
  const n = tab.value
  store.version.value
  const due = studyQueue().length
  const nav = (i: number, icon: 'menu_book' | 'bookmarks' | 'school', label: string, badge = 0) => (
    <button type="button" class={n === i ? 'on' : ''} aria-current={n === i ? 'page' : undefined} onClick={() => (tab.value = i)}>
      <span class="pill">
        <Icon name={icon} />
        {badge > 0 && <em>{badge > 99 ? '99+' : badge}</em>}
      </span>
      {label}
    </button>
  )
  return (
    <div class="screen">
      <header class="topbar">
        <h1>{['ReadLex', t('tab_words'), t('tab_learn')][n]}</h1>
        <IconButton icon="translate" label={t('dictionaries')} onClick={() => push({ name: 'dictionaries' })} />
        <IconButton icon="settings" label={t('settings')} onClick={() => push({ name: 'settings' })} />
      </header>
      {n === 1 ? <WordsTab /> : n === 2 ? <StudyTab /> : <LibraryTab />}
      {n === 0 && library.books.value.length > 0 && (
        <button type="button" class="fab" onClick={pick}>
          <Icon name="add" />
          {t('add_book')}
        </button>
      )}
      <nav class="tabs">
        {nav(0, 'menu_book', t('tab_books'))}
        {nav(1, 'bookmarks', t('tab_words'))}
        {nav(2, 'school', t('tab_learn'), due)}
      </nav>
    </div>
  )
}

function LibraryTab() {
  const books = library.books.value
  dicts.version.value
  const noDict = dicts.installed.value.every((p) => p.type === 'forms')
  const remove = useSignal<BookInfo | null>(null)
  const sorted = useMemo(() => [...books].sort((a, b) => Math.max(b.opened, b.added) - Math.max(a.opened, a.added)), [books])
  const [first, ...rest] = sorted
  const top = (
    <>
      {importing.value > 0 && <Progress />}
      <InstallCard />
      {noDict && <DictionaryCard />}
    </>
  )
  if (!first)
    return (
      <main class="content column">
        {top}
        <EmptyState icon="menu_book" title={t('library_empty_title')} text={t('library_empty_text')}>
          <Button icon="add" onClick={pick}>{t('open_book')}</Button>
        </EmptyState>
      </main>
    )
  return (
    <main class="content padded has-fab">
      {top}
      {prefs.streakOn && <StreakBar onClick={() => openBook(first.id)} />}
      <div class="card sec continue" role="button" tabIndex={0} onClick={() => openBook(first.id)}>
        <Cover book={first} width={76} />
        <div class="grow">
          <div class="label accent">{t(first.opened ? 'continue_reading' : 'start_reading')}</div>
          <h2 class="clamp3">{first.title}</h2>
          <OcrLine id={first.id} />
          {first.author && <div class="dim ellipsis">{first.author}</div>}
          <Progress value={first.progress} />
          <div class="small dim">{t('percent_read', Math.floor(first.progress * 100))}</div>
          <Button kind="tonal" icon="headphones" onClick={() => openBook(first.id, undefined, undefined, true)}>{t('listen')}</Button>
        </div>
      </div>
      {rest.length > 0 ? (
        <>
          <h3>{t('your_books')}</h3>
          <div class="books">{rest.map((b) => <BookRow key={b.id} b={b} onRemove={() => (remove.value = b)} />)}</div>
        </>
      ) : (
        <Button kind="text" icon="delete" onClick={() => (remove.value = first)}>{t('remove_book')}</Button>
      )}
      {remove.value && <Confirm title={t('remove_book')} text={t('remove_book_text', remove.value.title)} ok={t('remove')} onOk={((id) => () => void library.remove(id))(remove.value.id)} onClose={() => (remove.value = null)} />}
    </main>
  )
}

function BookRow({ b, onRemove }: { b: BookInfo; onRemove: () => void }) {
  return (
    <div class="card low book" role="button" tabIndex={0} onClick={() => openBook(b.id)}>
      <Cover book={b} width={44} />
      <div class="grow">
        <b class="clamp2">{b.title}</b>
        <OcrLine id={b.id} />
        {b.author && <div class="small dim ellipsis">{b.author}</div>}
        <div class="row">
          <Progress value={b.progress} />
          <span class="tiny">{Math.floor(b.progress * 100)}%</span>
        </div>
      </div>
      <Menu
        button={moreButton}
        items={[
          { text: t('listen'), icon: 'headphones', onClick: () => openBook(b.id, undefined, undefined, true) },
          { text: t('remove_book'), icon: 'delete', onClick: onRemove },
        ]}
      />
    </div>
  )
}

function OcrLine({ id }: { id: string }) {
  const p = ocrRunning.value.get(id)
  return p ? <div class="tiny ter">{p.total ? t('ocr_progress', p.done, p.total) : t('ocr_preparing')}</div> : null
}

/** One line: minutes read today, the streak, what is left of today's goal. A tap continues the last book. */
function StreakBar({ onClick }: { onClick: () => void }) {
  readingTime.today.value
  const s = streakStats()
  const start = new Date(localDay() + 'T00:00').getTime()
  const due = store.words().filter((w) => w.status < 2 && w.reps > 0 && w.due <= Date.now()).length
  useEffect(() => {
    saveRecord(s)
    checkTrophies()
  }, [s.streak, s.done, start])
  const parts = [t('streak_today', s.todayMinutes, s.goal)]
  if (s.streak > 0) parts.push(tn('streak_run', s.streak))
  if (s.freezes > 0) parts.push('🧊' + s.freezes)
  if (s.done) {
    parts.push('✓')
    if (s.newRecord) parts.push(t('streak_record'))
    if (due > 0) parts.push('🃏 ' + due)
  } else parts.push(t('streak_left', s.goal - s.todayMinutes))
  return (
    <div class={'card streak row' + (s.done ? '' : ' ter')} role="button" tabIndex={0} onClick={onClick}>
      <span class="grow">{parts.join(' · ')}</span>
      <IconButton icon="emoji_events" label={t('progress_title')} onClick={() => push({ name: 'achievements' })} />
    </div>
  )
}

function DictionaryCard() {
  return (
    <div class="card ter">
      <div class="row">
        <Icon name="download" />
        <b>{t('dict_needed_title')}</b>
      </div>
      <p>{t('dict_needed_text')}</p>
      <Button kind="tonal" onClick={() => push({ name: 'dictionaries' })}>{t('dict_choose')}</Button>
    </div>
  )
}

/** iPhone, in Safari: how to put it on the Home Screen. */
function InstallCard() {
  const ios = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)
  const installed = (navigator as { standalone?: boolean }).standalone || matchMedia('(display-mode: standalone)').matches
  if (!ios || installed || !prefs.tipInstall) return null
  return (
    <div class="card">
      <div class="row">
        <Icon name="ios_share" />
        <b class="grow">{t('install_title')}</b>
        <IconButton icon="close" label={t('close')} onClick={() => (prefs.tipInstall = false)} />
      </div>
      <p>{t('install_text')}</p>
    </div>
  )
}
